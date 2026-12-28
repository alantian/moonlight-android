package com.limelight.nvstream;

import android.app.ActivityManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.RouteInfo;
import android.os.Build;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.Semaphore;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

import org.xmlpull.v1.XmlPullParserException;

import com.limelight.LimeLog;
import com.limelight.nvstream.av.audio.AudioRenderer;
import com.limelight.nvstream.av.video.VideoDecoderRenderer;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.HostHttpResponseException;
import com.limelight.nvstream.http.LimelightCryptoProvider;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.input.MouseButtonPacket;
import com.limelight.nvstream.input.SteamControllerAttributes;
import com.limelight.nvstream.jni.MoonBridge;

public class NvConnection {
    // Context parameters
    private LimelightCryptoProvider cryptoProvider;
    private String uniqueId;
    private ConnectionContext context;
    private static Semaphore connectionAllowed = new Semaphore(1);
    private final boolean isMonkey;
    private final Context appContext;

    // Auto-reconnect: always /resume, and a pending start can be cancelled (see Game)
    private volatile boolean reconnect;
    private final Object startLock = new Object();
    private boolean startCancelled;
    private boolean startCompleted;

    public NvConnection(Context appContext, ComputerDetails.AddressTuple host, int httpsPort, String uniqueId, StreamConfiguration config, LimelightCryptoProvider cryptoProvider, X509Certificate serverCert)
    {
        this(appContext, host, httpsPort, uniqueId, config, cryptoProvider, serverCert, false);
    }

    public NvConnection(Context appContext, ComputerDetails.AddressTuple host, int httpsPort, String uniqueId, StreamConfiguration config, LimelightCryptoProvider cryptoProvider, X509Certificate serverCert, boolean preferHttps)
    {
        this.appContext = appContext;
        this.cryptoProvider = cryptoProvider;
        this.uniqueId = uniqueId;

        this.context = new ConnectionContext();
        this.context.serverAddress = host;
        this.context.httpsPort = httpsPort;
        this.context.streamConfig = config;
        this.context.serverCert = serverCert;
        this.context.preferHttps = preferHttps;

        // This is unique per connection
        this.context.riKey = generateRiAesKey();
        this.context.riKeyId = generateRiKeyId();

        this.isMonkey = ActivityManager.isUserAMonkey();
    }
    
    private static SecretKey generateRiAesKey() {
        try {
            KeyGenerator keyGen = KeyGenerator.getInstance("AES");

            // RI keys are 128 bits
            keyGen.init(128);

            return keyGen.generateKey();
        } catch (NoSuchAlgorithmException e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }
    }
    
    private static int generateRiKeyId() {
        return new SecureRandom().nextInt();
    }

    /**
     * Prepares the next start() as an automatic reconnect of the running stream. It always
     * resumes the running game (never launches or quits one), and gets a fresh remote input
     * AES key/IV: the host restarts its nonce sequence for the new session, so reusing the
     * dead session's key would mean AES-GCM nonce reuse. Call before each attempt, with the
     * previous connection fully stopped.
     */
    public void prepareReconnect() {
        context.riKey = generateRiAesKey();
        context.riKeyId = generateRiKeyId();
        reconnect = true;
        synchronized (startLock) {
            startCancelled = false;
            startCompleted = false;
        }
    }

    /**
     * In-stream resolution / frame rate change: the next start() (after prepareReconnect())
     * requests the new values. Call with the previous connection fully stopped.
     */
    public void setStreamSettings(int width, int height, int launchRefreshRate, int refreshRate,
                                  int clientRefreshRateX100) {
        context.streamConfig.setStreamSettings(width, height, launchRefreshRate, refreshRate,
                clientRefreshRateX100);
    }

    /**
     * Cancels a reconnect attempt started with start(). Returns false if the connection was
     * already established, in which case the caller stops it with stop() as usual. Otherwise
     * the attempt cleans up after itself and reports nothing more that matters.
     */
    public boolean cancelPendingStart() {
        synchronized (startLock) {
            if (startCompleted) {
                return false;
            }
            startCancelled = true;
        }
        MoonBridge.interruptConnection();
        return true;
    }

    private boolean isStartCancelled() {
        synchronized (startLock) {
            return startCancelled;
        }
    }

    public void stop() {
        // Interrupt any pending connection. This is thread-safe.
        MoonBridge.interruptConnection();

        // Moonlight-core is not thread-safe with respect to connection start and stop, so
        // we must not invoke that functionality in parallel.
        synchronized (MoonBridge.class) {
            MoonBridge.stopConnection();
            MoonBridge.cleanupBridge();
        }

        // Now a pending connection can be processed
        connectionAllowed.release();
    }

    private InetAddress resolveServerAddress() throws IOException {
        // Try to find an address that works for this host
        InetAddress[] addrs = InetAddress.getAllByName(context.serverAddress.address);
        for (InetAddress addr : addrs) {
            try (Socket s = new Socket()) {
                s.setSoLinger(true, 0);
                s.connect(new InetSocketAddress(addr, context.serverAddress.port), 1000);
                return addr;
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        // If we made it here, we didn't manage to find a working address. If DNS returned any
        // address, we'll use the first available address and hope for the best.
        if (addrs.length > 0) {
            return addrs[0];
        }
        else {
            throw new IOException("No addresses found for "+context.serverAddress);
        }
    }

    private int detectServerConnectionType() {
        ConnectivityManager connMgr = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                InetAddress host = InetAddress.getByName(context.serverAddress.address);
                HostRoute.Path path = HostRoute.to(host, context.serverAddress.port);
                if (path != null) {
                    int mtu = path.device.getMTU();
                    boolean remote = HostRoute.isTunnelName(path.device.getName()) || path.device.isPointToPoint();
                    for (Network network : connMgr.getAllNetworks()) {
                        LinkProperties link = connMgr.getLinkProperties(network);
                        if (link == null || !path.device.getName().equals(link.getInterfaceName())) continue;
                        NetworkCapabilities caps = connMgr.getNetworkCapabilities(network);
                        remote |= caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN));
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            IpPrefix nat64 = link.getNat64Prefix();
                            remote |= nat64 != null && nat64.contains(host);
                        }
                        break;
                    }
                    return HostRoute.location(host, true, mtu, remote, path.isOnLink(host));
                }
            } catch (IOException | SecurityException ignored) {
                // Keep the existing active-network decision when route lookup is unavailable.
            }
            Network activeNetwork = connMgr.getActiveNetwork();
            if (activeNetwork != null) {
                NetworkCapabilities netCaps = connMgr.getNetworkCapabilities(activeNetwork);
                if (netCaps != null) {
                    if (netCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                            !netCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                        // VPNs are treated as remote connections
                        return StreamConfiguration.STREAM_CFG_REMOTE;
                    }
                    else if (netCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        // Cellular is always treated as remote to avoid any possible
                        // issues with 464XLAT or similar technologies.
                        return StreamConfiguration.STREAM_CFG_REMOTE;
                    }
                }

                // Check if the server address is on-link
                LinkProperties linkProperties = connMgr.getLinkProperties(activeNetwork);
                if (linkProperties != null) {
                    InetAddress serverAddress;
                    try {
                        serverAddress = resolveServerAddress();
                    } catch (IOException e) {
                        e.printStackTrace();

                        // We can't decide without being able to resolve the server address
                        return StreamConfiguration.STREAM_CFG_AUTO;
                    }

                    // If the address is in the NAT64 prefix, always treat it as remote
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        IpPrefix nat64Prefix = linkProperties.getNat64Prefix();
                        if (nat64Prefix != null && nat64Prefix.contains(serverAddress)) {
                            return StreamConfiguration.STREAM_CFG_REMOTE;
                        }
                    }

                    for (RouteInfo route : linkProperties.getRoutes()) {
                        // Skip non-unicast routes (which are all we get prior to Android 13)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && route.getType() != RouteInfo.RTN_UNICAST) {
                            continue;
                        }

                        // Find the first route that matches this address
                        if (route.matches(serverAddress)) {
                            // If there's no gateway, this is an on-link destination
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                // We want to use hasGateway() because getGateway() doesn't adhere
                                // to documented behavior of returning null for on-link addresses.
                                if (!route.hasGateway()) {
                                    return StreamConfiguration.STREAM_CFG_LOCAL;
                                }
                            }
                            else {
                                // getGateway() is documented to return null for on-link destinations,
                                // but it actually returns the unspecified address (0.0.0.0 or ::).
                                InetAddress gateway = route.getGateway();
                                if (gateway == null || gateway.isAnyLocalAddress()) {
                                    return StreamConfiguration.STREAM_CFG_LOCAL;
                                }
                            }

                            // We _should_ stop after the first matching route, but for some reason
                            // Android doesn't always report IPv6 routes in descending order of
                            // specificity and metric. To handle that case, we enumerate all matching
                            // routes, assuming that an on-link route will always be preferred.
                        }
                    }
                }
            }
        }
        else {
            NetworkInfo activeNetworkInfo = connMgr.getActiveNetworkInfo();
            if (activeNetworkInfo != null) {
                switch (activeNetworkInfo.getType()) {
                    case ConnectivityManager.TYPE_VPN:
                    case ConnectivityManager.TYPE_MOBILE:
                    case ConnectivityManager.TYPE_MOBILE_DUN:
                    case ConnectivityManager.TYPE_MOBILE_HIPRI:
                    case ConnectivityManager.TYPE_MOBILE_MMS:
                    case ConnectivityManager.TYPE_MOBILE_SUPL:
                    case ConnectivityManager.TYPE_WIMAX:
                        // VPNs and cellular connections are always remote connections
                        return StreamConfiguration.STREAM_CFG_REMOTE;
                }
            }
        }

        // If we can't determine the connection type, let moonlight-common-c decide.
        return StreamConfiguration.STREAM_CFG_AUTO;
    }
    
    /**
     * Asked after the control stream dropped with -1 (no termination message). Vibeshine (and
     * Sunshine) send the termination and drop the ENet peer right after it when a game exits on
     * the host; if both arrive in one ENet service round, ENet discards the termination and
     * moonlight-common-c reports -1. Returns true if the host answers an authenticated
     * /serverinfo (verified HTTPS, PairStatus 1; no HTTP fallback) with no
     * running game: the game ended on the host. A non-zero game is asked about once more a
     * second later (the host may still be tearing it down); no answer returns false right away
     * so a reconnect isn't delayed. Blocking network I/O: never call it on the UI thread.
     */
    public boolean hostHasNoRunningGame() {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }

            String serverInfo;
            int currentGame;
            try {
                NvHTTP h = new NvHTTP(context.serverAddress, context.httpsPort, uniqueId, context.serverCert, cryptoProvider, context.preferHttps);
                // No fallback to HTTP on a 401.
                serverInfo = h.getAuthenticatedServerInfo(false);
                if (h.getPairState(serverInfo) != PairingManager.PairState.PAIRED) {
                    LimeLog.info("Connection dropped (-1); /serverinfo answer is not authenticated");
                    return false;
                }
                currentGame = h.getCurrentGame(serverInfo);
            } catch (Exception e) {
                LimeLog.info("Connection dropped (-1) and the host did not answer /serverinfo: " + e);
                return false;
            }

            if (currentGame == 0) {
                LimeLog.info("Connection dropped (-1), but the host runs no game any more: the game ended on the host");
                return true;
            }
            LimeLog.info("Connection dropped (-1); host current game: " + currentGame);
        }

        return false;
    }

    private boolean startApp() throws XmlPullParserException, IOException
    {
        NvHTTP h = new NvHTTP(context.serverAddress, context.httpsPort, uniqueId, context.serverCert, cryptoProvider, context.preferHttps);

        String serverInfo = h.getServerInfo(true);
        
        context.serverAppVersion = h.getServerVersion(serverInfo);
        if (context.serverAppVersion == null) {
            context.connListener.displayMessage("Server version malformed");
            return false;
        }

        ComputerDetails details = h.getComputerDetails(serverInfo);
        context.isNvidiaServerSoftware = details.nvidiaServer;
        context.hostVirtualDisplayCapable = details.vDisplaySupported;
        context.hostVirtualDisplayDriverReady = details.vDisplayDriverReady;
        context.hostVirtualDisplayHdrCapable = details.vDisplayHdrCapable;

        // May be missing for older servers
        context.serverGfeVersion = h.getGfeVersion(serverInfo);
                
        if (h.getPairState(serverInfo) != PairingManager.PairState.PAIRED) {
            context.connListener.displayMessage("Device not paired with computer");
            return false;
        }

        context.serverCodecModeSupport = (int)h.getServerCodecModeSupport(serverInfo);

        // Only offer PyroWave to a host that advertises it (rule PW-1, NvHTTP.isPyroWaveAdvertised:
        // SCM_PYROWAVE plus a PyroWave* serverinfo key or an unambiguous SCM bit, as Qt and iOS).
        // moonlight-common-c additionally requires the PyroWave DESCRIBE markers and falls back to
        // H.264/HEVC/AV1 without them.
        boolean pyrowaveOffered = (context.streamConfig.getSupportedVideoFormats() & MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE) != 0;
        if (pyrowaveOffered && !details.pyroWaveAdvertised) {
            context.streamConfig.removeSupportedVideoFormats(MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE);
            context.streamConfig.useStockBitrate();
            pyrowaveOffered = false;
            context.connListener.displayTransientMessage("Your host PC doesn't support PyroWave (it needs Vibeshine). The stream will use another codec.");
        }
        if (pyrowaveOffered && context.streamConfig.getPyrowaveBitrate() > 0) {
            // As iOS and Moonlight Qt: offer PyroWave at the PyroWave bitrate plus the standard
            // formats this launch would use without it. A host can advertise PyroWave in
            // serverinfo yet leave it out of its RTSP DESCRIBE response; moonlight-common-c then
            // negotiates a standard codec at the stock bitrate (pyrowaveFallbackBitrate).
            // The launch HDR mode follows the offered formats, so an 8-bit PyroWave offer only
            // keeps 8-bit standard formats. Stock hosts never get here.
            final int formats = context.streamConfig.getSupportedVideoFormats();
            if ((formats & MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE & MoonBridge.VIDEO_FORMAT_MASK_10BIT) == 0) {
                context.streamConfig.removeSupportedVideoFormats(
                        MoonBridge.VIDEO_FORMAT_MASK_10BIT & ~MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE);
            }
            context.streamConfig.usePyrowaveBitrate();
            final int stockFormats = context.streamConfig.getSupportedVideoFormats() & ~MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE;
            if (stockFormats != 0) {
                LimeLog.info(String.format(java.util.Locale.ROOT,
                        "PyroWave requested with standard codec fallback 0x%x at %d Kbps",
                        stockFormats, context.streamConfig.getPyrowaveFallbackBitrate()));
            }
        }

        // As Moonlight Qt: 4:4:4 was asked for, but the host has none (4:2:0 is still offered)
        if (pyrowaveOffered && (context.streamConfig.getSupportedVideoFormats() & MoonBridge.VIDEO_FORMAT_MASK_YUV444) != 0 &&
                (context.serverCodecModeSupport & (MoonBridge.SCM_PYROWAVE_444 | MoonBridge.SCM_PYROWAVE_10BIT_444)) == 0) {
            context.streamConfig.removeSupportedVideoFormats(MoonBridge.VIDEO_FORMAT_MASK_YUV444);
            context.connListener.displayTransientMessage("Your host PC doesn't support YUV 4:4:4 streaming.");
        }

        context.negotiatedHdr = (context.streamConfig.getSupportedVideoFormats() & MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0;
        int hdrCodecModes = MoonBridge.SCM_HEVC_MAIN10 | MoonBridge.SCM_AV1_MAIN10;
        if (pyrowaveOffered) {
            hdrCodecModes |= MoonBridge.SCM_PYROWAVE_10BIT | MoonBridge.SCM_PYROWAVE_10BIT_444;
        }
        if ((context.serverCodecModeSupport & hdrCodecModes) == 0 && context.negotiatedHdr) {
            context.connListener.displayTransientMessage("Your PC GPU does not support streaming HDR. The stream will be SDR.");
            context.negotiatedHdr = false;
        }
        
        if (context.streamConfig.getVirtualDisplayMode() == StreamConfiguration.VIRTUAL_DISPLAY_ON) {
            if (!context.hostVirtualDisplayCapable) {
                context.connListener.displayTransientMessage("This host does not support virtual displays. The host's default display will be used.");
            }
            else if (!context.hostVirtualDisplayDriverReady) {
                // NvHTTP leaves out virtualDisplay=1 (forcing it would fail), as Qt and iOS
                context.connListener.displayTransientMessage("The virtual display driver on " + details.name +
                        " is not ready. Streaming will use the host's default display.");
            }
            else if (context.negotiatedHdr && !context.hostVirtualDisplayHdrCapable) {
                context.connListener.displayTransientMessage("The host's virtual display does not support HDR. The stream may be SDR.");
            }
        }

        //
        // Decide on negotiated stream parameters now
        //
        
        // Check for a supported stream resolution
        if ((context.streamConfig.getWidth() > 4096 || context.streamConfig.getHeight() > 4096) &&
                (h.getServerCodecModeSupport(serverInfo) & 0x200) == 0 && context.isNvidiaServerSoftware) {
            context.connListener.displayMessage("Your host PC does not support streaming at resolutions above 4K.");
            return false;
        }
        else if ((context.streamConfig.getWidth() > 4096 || context.streamConfig.getHeight() > 4096) &&
                (context.streamConfig.getSupportedVideoFormats() & ~MoonBridge.VIDEO_FORMAT_MASK_H264) == 0) {
            context.connListener.displayMessage("Your streaming device must support HEVC or AV1 to stream at resolutions above 4K.");
            return false;
        }
        else if (context.streamConfig.getHeight() >= 2160 && !h.supports4K(serverInfo)) {
            // Client wants 4K but the server can't do it
            context.connListener.displayTransientMessage("You must update GeForce Experience to stream in 4K. The stream will be 1080p.");
            
            // Lower resolution to 1080p
            context.negotiatedWidth = 1920;
            context.negotiatedHeight = 1080;
        }
        else {
            // Take what the client wanted
            context.negotiatedWidth = context.streamConfig.getWidth();
            context.negotiatedHeight = context.streamConfig.getHeight();
        }

        // We will perform some connection type detection if the caller asked for it
        if (context.streamConfig.getRemote() == StreamConfiguration.STREAM_CFG_AUTO) {
            context.negotiatedRemoteStreaming = detectServerConnectionType();
            context.negotiatedPacketSize = HostRoute.packetSize(context.negotiatedRemoteStreaming, context.streamConfig.getMaxPacketSize());
        }
        else {
            context.negotiatedRemoteStreaming = context.streamConfig.getRemote();
            context.negotiatedPacketSize = context.streamConfig.getMaxPacketSize();
        }

        // PyroWave hosts pace frames to the receiver's wired link (x-ss-video[0].pyrowaveLinkMbps),
        // as Moonlight Qt and iOS send it. moonlight-common-c only sends it when PyroWave is chosen.
        if (pyrowaveOffered && context.negotiatedRemoteStreaming != StreamConfiguration.STREAM_CFG_REMOTE) {
            try {
                context.pyrowaveLinkMbps = WiredLinkSpeed.routedWiredLinkMbps(appContext, resolveServerAddress());
            } catch (IOException e) {
                context.pyrowaveLinkMbps = 0;
            }
            LimeLog.info("PyroWave pacing hints: link " + context.pyrowaveLinkMbps + " Mbps, calibrated pace " +
                    context.streamConfig.getPyrowavePaceMbps() + " Mbps");
        }
        
        //
        // Video stream format will be decided during the RTSP handshake
        //
        
        NvApp app = context.streamConfig.getApp();
        
        // If the client did not provide an exact app ID, do a lookup with the applist
        if (!context.streamConfig.getApp().isInitialized()) {
            LimeLog.info("Using deprecated app lookup method - Please specify an app ID in your StreamConfiguration instead");
            app = h.getAppByName(context.streamConfig.getApp().getAppName());
            if (app == null) {
                context.connListener.displayMessage("The app " + context.streamConfig.getApp().getAppName() + " is not in GFE app list");
                return false;
            }
        }
        
        // Vibeshine host controls (Remote Monitor/Input, Resume, running-game copy) are
        // dispatched by the host from /launch and join beside the running game, so never
        // resume or quit it for them.
        if (app.isHostControl()) {
            try {
                return launchNotRunningApp(h, context);
            } catch (HostHttpResponseException e) {
                if (e.getErrorCode() == 410) {
                    // The host completed an action without a stream; its message is the result
                    context.connListener.displayMessage(e.getErrorMessage());
                    return false;
                }
                if ((e.getErrorCode() == 409 || e.getErrorCode() == 403) &&
                        e.getErrorMessage() != null && !e.getErrorMessage().isEmpty()) {
                    // Remote Monitor admission refusals (Vibeshine canary, e.g. "No Remote
                    // Monitor screen is available to start or resume"): show the host's text
                    context.connListener.displayMessage(e.getErrorMessage());
                    return false;
                }
                throw e;
            }
        }

        // An automatic reconnect always resumes: launching (or quitting and launching) could
        // start a new instance if the host already ended the game. Same as our Qt and iOS
        // clients; the host refuses the resume then, and the attempt fails.
        if (reconnect) {
            if (!h.launchApp(context, "resume", app.getAppId(), context.negotiatedHdr)) {
                context.connListener.displayMessage("Failed to resume existing session");
                return false;
            }
            LimeLog.info("Resumed existing game session (reconnect)");
            notifyClientWarning();
            return true;
        }

        // If there's a game running, resume it
        if (h.getCurrentGame(serverInfo) != 0) {
            try {
                if (h.getCurrentGame(serverInfo) == app.getAppId()) {
                    if (!h.launchApp(context, "resume", app.getAppId(), context.negotiatedHdr)) {
                        context.connListener.displayMessage("Failed to resume existing session");
                        return false;
                    }
                } else {
                    return quitAndLaunch(h, context);
                }
            } catch (HostHttpResponseException e) {
                if (e.getErrorCode() == 470) {
                    // This is the error you get when you try to resume a session that's not yours.
                    // Because this is fairly common, we'll display a more detailed message.
                    context.connListener.displayMessage("This session wasn't started by this device," +
                            " so it cannot be resumed. End streaming on the original " +
                            "device or the PC itself and try again. (Error code: "+e.getErrorCode()+")");
                    return false;
                }
                else if (e.getErrorCode() == 525) {
                    context.connListener.displayMessage("The application is minimized. Resume it on the PC manually or " +
                            "quit the session and start streaming again.");
                    return false;
                } else {
                    throw e;
                }
            }
            
            LimeLog.info("Resumed existing game session");
            notifyClientWarning();
            return true;
        }
        else {
            return launchNotRunningApp(h, context);
        }
    }

    protected boolean quitAndLaunch(NvHTTP h, ConnectionContext context) throws IOException,
            XmlPullParserException {
        try {
            if (!h.quitApp()) {
                context.connListener.displayMessage("Failed to quit previous session! You must quit it manually");
                return false;
            } 
        } catch (HostHttpResponseException e) {
            if (e.getErrorCode() == 599) {
                context.connListener.displayMessage("This session wasn't started by this device," +
                        " so it cannot be quit. End streaming on the original " +
                        "device or the PC itself. (Error code: "+e.getErrorCode()+")");
                return false;
            }
            else {
                throw e;
            }
        }

        return launchNotRunningApp(h, context);
    }
    
    private void notifyClientWarning() {
        if (context.clientWarning != null && !context.clientWarning.trim().isEmpty()) {
            LimeLog.warning("Host client warning: " + context.clientWarning +
                    (context.clientWarningMessage != null ? " (" + context.clientWarningMessage + ")" : ""));
            context.connListener.displayClientWarning(context.clientWarning.trim(), context.clientWarningMessage);
        }
    }

    /**
     * The bitrate this stream runs at (valid once it started): the PyroWave bitrate when PyroWave
     * was negotiated, the stock bitrate when PyroWave was offered but the host chose a standard
     * codec (same rule as moonlight-common-c), otherwise the stock bitrate.
     */
    public int getLaunchBitrateKbps() {
        final int format = MoonBridge.getNegotiatedVideoFormat();
        final int fallback = context.streamConfig.getPyrowaveFallbackBitrate();
        if (format != 0 && (format & MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE) == 0 && fallback > 0) {
            return fallback;
        }
        return context.streamConfig.getBitrate();
    }

    /** True once the host was identified as GFE (NVIDIA server software). */
    public boolean isNvidiaServerSoftware() {
        return context.isNvidiaServerSoftware;
    }

    private boolean launchNotRunningApp(NvHTTP h, ConnectionContext context)
            throws IOException, XmlPullParserException {
        // Launch the app since it's not running
        if (!h.launchApp(context, "launch", context.streamConfig.getApp().getAppId(), context.negotiatedHdr)) {
            context.connListener.displayMessage("Failed to launch application");
            return false;
        }
        
        LimeLog.info("Launched new game session");
        notifyClientWarning();
        
        return true;
    }

    public void start(final AudioRenderer audioRenderer, final VideoDecoderRenderer videoDecoderRenderer, final NvConnectionListener connectionListener)
    {
        new Thread(new Runnable() {
            public void run() {
                context.connListener = connectionListener;
                context.videoCapabilities = videoDecoderRenderer.getCapabilities();

                String appName = context.streamConfig.getApp().getAppName();

                context.connListener.stageStarting(appName);

                try {
                    if (!startApp()) {
                        context.connListener.stageFailed(appName, 0, 0);
                        return;
                    }
                    context.connListener.stageComplete(appName);
                } catch (HostHttpResponseException e) {
                    e.printStackTrace();
                    context.connListener.displayMessage(e.getMessage());
                    context.connListener.stageFailed(appName, 0, e.getErrorCode());
                    return;
                } catch (XmlPullParserException | IOException e) {
                    e.printStackTrace();
                    context.connListener.displayMessage(e.getMessage());
                    context.connListener.stageFailed(appName, MoonBridge.ML_PORT_FLAG_TCP_47984 | MoonBridge.ML_PORT_FLAG_TCP_47989, 0);
                    return;
                }

                ByteBuffer ib = ByteBuffer.allocate(16);
                ib.putInt(context.riKeyId);

                // Acquire the connection semaphore to ensure we only have one
                // connection going at once.
                try {
                    connectionAllowed.acquire();
                } catch (InterruptedException e) {
                    context.connListener.displayMessage(e.getMessage());
                    context.connListener.stageFailed(appName, 0, 0);
                    return;
                }

                // Moonlight-core is not thread-safe with respect to connection start and stop, so
                // we must not invoke that functionality in parallel.
                synchronized (MoonBridge.class) {
                    if (isStartCancelled()) {
                        // A cancelled reconnect attempt: nothing was started
                        connectionAllowed.release();
                        return;
                    }

                    MoonBridge.setupBridge(videoDecoderRenderer, audioRenderer, connectionListener);
                    // Wait through network dropouts: set before every start (reconnects included);
                    // 0 keeps the native 10 s control peer timeout
                    int graceMs = context.streamConfig.getNetworkGracePeriodMs();
                    if (graceMs > 0) {
                        LimeLog.info("Wait through network dropouts: " + (graceMs / 1000) + " s");
                    }
                    MoonBridge.setNetworkGracePeriodMs(graceMs);
                    int ret = MoonBridge.startConnection(context.serverAddress.address,
                            context.serverAppVersion, context.serverGfeVersion, context.rtspSessionUrl,
                            context.serverCodecModeSupport,
                            context.negotiatedWidth, context.negotiatedHeight,
                            context.streamConfig.getRefreshRate(), context.streamConfig.getBitrate(),
                            context.negotiatedPacketSize, context.negotiatedRemoteStreaming,
                            context.streamConfig.getAudioConfiguration().toInt(),
                            context.streamConfig.getSupportedVideoFormats(),
                            context.streamConfig.getClientRefreshRateX100(),
                            context.riKey.getEncoded(), ib.array(),
                            context.videoCapabilities,
                            context.streamConfig.getColorSpace(),
                            context.streamConfig.getColorRange(),
                            context.streamConfig.getSupportedAudioCodecs(),
                            context.streamConfig.getControllerHapticsPcm(),
                            context.pyrowaveLinkMbps,
                            context.streamConfig.getPyrowavePaceMbps(),
                            context.streamConfig.getPyrowaveFallbackBitrate());
                    if (ret != 0) {
                        // LiStartConnection() failed, so the caller is not expected
                        // to stop the connection themselves. We need to release their
                        // semaphore count for them.
                        connectionAllowed.release();
                        return;
                    }

                    synchronized (startLock) {
                        if (!startCancelled) {
                            startCompleted = true;
                            return;
                        }
                    }

                    // The reconnect attempt was cancelled while it connected: undo it here,
                    // since the caller won't stop it
                    MoonBridge.stopConnection();
                    MoonBridge.cleanupBridge();
                    connectionAllowed.release();
                }
            }
        }).start();
    }
    
    public void sendMouseMove(final short deltaX, final short deltaY)
    {
        if (!isMonkey) {
            MoonBridge.sendMouseMove(deltaX, deltaY);
        }
    }

    public void sendMousePosition(short x, short y, short referenceWidth, short referenceHeight)
    {
        if (!isMonkey) {
            MoonBridge.sendMousePosition(x, y, referenceWidth, referenceHeight);
        }
    }

    public void sendMouseMoveAsMousePosition(short deltaX, short deltaY, short referenceWidth, short referenceHeight)
    {
        if (!isMonkey) {
            MoonBridge.sendMouseMoveAsMousePosition(deltaX, deltaY, referenceWidth, referenceHeight);
        }
    }

    public void sendMouseButtonDown(final byte mouseButton)
    {
        if (!isMonkey) {
            MoonBridge.sendMouseButton(MouseButtonPacket.PRESS_EVENT, mouseButton);
        }
    }
    
    public void sendMouseButtonUp(final byte mouseButton)
    {
        if (!isMonkey) {
            MoonBridge.sendMouseButton(MouseButtonPacket.RELEASE_EVENT, mouseButton);
        }
    }
    
    public void sendControllerInput(final short controllerNumber,
            final short activeGamepadMask, final int buttonFlags,
            final byte leftTrigger, final byte rightTrigger,
            final short leftStickX, final short leftStickY,
            final short rightStickX, final short rightStickY)
    {
        if (!isMonkey) {
            MoonBridge.sendMultiControllerInput(controllerNumber, activeGamepadMask, buttonFlags,
                    leftTrigger, rightTrigger, leftStickX, leftStickY, rightStickX, rightStickY);
        }
    }

    public void sendKeyboardInput(final short keyMap, final byte keyDirection, final byte modifier, final byte flags) {
        if (!isMonkey) {
            MoonBridge.sendKeyboardInput(keyMap, keyDirection, modifier, flags);
        }
    }
    
    public void sendMouseScroll(final byte scrollClicks) {
        if (!isMonkey) {
            MoonBridge.sendMouseHighResScroll((short)(scrollClicks * 120)); // WHEEL_DELTA
        }
    }

    public void sendMouseHScroll(final byte scrollClicks) {
        if (!isMonkey) {
            MoonBridge.sendMouseHighResHScroll((short)(scrollClicks * 120)); // WHEEL_DELTA
        }
    }

    public void sendMouseHighResScroll(final short scrollAmount) {
        if (!isMonkey) {
            MoonBridge.sendMouseHighResScroll(scrollAmount);
        }
    }

    public void sendMouseHighResHScroll(final short scrollAmount) {
        if (!isMonkey) {
            MoonBridge.sendMouseHighResHScroll(scrollAmount);
        }
    }

    public int sendTouchEvent(byte eventType, int pointerId, float x, float y, float pressureOrDistance,
                              float contactAreaMajor, float contactAreaMinor, short rotation) {
        if (!isMonkey) {
            return MoonBridge.sendTouchEvent(eventType, pointerId, x, y, pressureOrDistance,
                    contactAreaMajor, contactAreaMinor, rotation);
        }
        else {
            return MoonBridge.LI_ERR_UNSUPPORTED;
        }
    }

    public int sendPenEvent(byte eventType, byte toolType, byte penButtons, float x, float y,
                            float pressureOrDistance, float contactAreaMajor, float contactAreaMinor,
                            short rotation, byte tilt) {
        if (!isMonkey) {
            return MoonBridge.sendPenEvent(eventType, toolType, penButtons, x, y, pressureOrDistance,
                    contactAreaMajor, contactAreaMinor, rotation, tilt);
        }
        else {
            return MoonBridge.LI_ERR_UNSUPPORTED;
        }
    }

    public int sendControllerArrivalEvent(byte controllerNumber, short activeGamepadMask, byte type,
                                          int supportedButtonFlags, short capabilities) {
        return MoonBridge.sendControllerArrivalEvent(controllerNumber, activeGamepadMask, type, supportedButtonFlags, capabilities);
    }

    public int sendControllerSpeakerArrivalEvent(byte controllerNumber, short activeGamepadMask, byte type,
                                                 int supportedButtonFlags, short capabilities, long speakerOwner) {
        return MoonBridge.sendControllerSpeakerArrivalEvent(controllerNumber, activeGamepadMask, type,
                supportedButtonFlags, capabilities, speakerOwner);
    }

    public int sendControllerTouchEvent(byte controllerNumber, byte eventType, int pointerId,
                                        float x, float y, float pressure) {
        if (!isMonkey) {
            return MoonBridge.sendControllerTouchEvent(controllerNumber, eventType, pointerId, x, y, pressure);
        }
        else {
            return MoonBridge.LI_ERR_UNSUPPORTED;
        }
    }

    public int sendControllerTouchEvent2(byte controllerNumber, byte eventType, byte touchpadIndex, int pointerId,
                                         float x, float y, float pressure) {
        if (!isMonkey) {
            return MoonBridge.sendControllerTouchEvent2(controllerNumber, eventType, touchpadIndex, pointerId, x, y, pressure);
        }
        else {
            return MoonBridge.LI_ERR_UNSUPPORTED;
        }
    }

    public int sendControllerMotionEvent(byte controllerNumber, byte motionType,
                                         float x, float y, float z) {
        if (!isMonkey) {
            return MoonBridge.sendControllerMotionEvent(controllerNumber, motionType, x, y, z);
        }
        else {
            return MoonBridge.LI_ERR_UNSUPPORTED;
        }
    }

    public void sendControllerBatteryEvent(byte controllerNumber, byte batteryState, byte batteryPercentage) {
        MoonBridge.sendControllerBatteryEvent(controllerNumber, batteryState, batteryPercentage);
    }

    /** The real Steam Controller's firmware attributes, after its arrival event (Vibepollo extension). */
    public int sendSteamControllerAttributesEvent(byte controllerNumber, SteamControllerAttributes a) {
        return MoonBridge.sendSteamControllerAttributesEvent(controllerNumber, a.transport, (byte) a.validMask,
                a.firmwareBuildTime, a.bootloaderBuildTime, a.boardRevision, a.capabilities,
                a.radioFirmwareBuildTime, a.dongleFirmwareBuildTime, a.buildId, a.unitSerial, a.boardSerial);
    }

    public void sendUtf8Text(final String text) {
        if (!isMonkey) {
            MoonBridge.sendUtf8Text(text);
        }
    }

    public static String findExternalAddressForMdns(String stunHostname, int stunPort) {
        return MoonBridge.findExternalAddressIP4(stunHostname, stunPort);
    }
}

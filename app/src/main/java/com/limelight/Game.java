package com.limelight;


import com.limelight.binding.PlatformBinding;
import com.limelight.binding.audio.AndroidAudioRenderer;
import com.limelight.binding.audio.LowLatencyAudioRenderer;
import com.limelight.binding.input.ControllerHandler;
import com.limelight.binding.input.KeyboardTranslator;
import com.limelight.binding.input.MouseMiddleButtonState;
import com.limelight.binding.input.capture.InputCaptureManager;
import com.limelight.binding.input.capture.InputCaptureProvider;
import com.limelight.binding.input.touch.AbsoluteTouchContext;
import com.limelight.binding.input.touch.RelativeTouchContext;
import com.limelight.binding.input.driver.UsbDriverService;
import com.limelight.binding.input.driver.ble.SteamControllerBleManager;
import com.limelight.binding.input.evdev.EvdevListener;
import com.limelight.binding.input.touch.TouchContext;
import com.limelight.binding.input.virtual_controller.VirtualController;
import com.limelight.binding.video.CrashListener;
import com.limelight.binding.video.MediaCodecDecoderRenderer;
import com.limelight.binding.video.MediaCodecHelper;
import com.limelight.binding.video.PerfOverlayListener;
import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.NvConnectionListener;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.input.ControllerPacket;
import com.limelight.nvstream.input.KeyboardPacket;
import com.limelight.nvstream.input.MouseButtonPacket;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.GlPreferences;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.ui.CompositorKeepalive;
import com.limelight.ui.GameGestures;
import com.limelight.ui.StreamView;
import com.limelight.utils.PyroWaveLinkCalibrator;
import com.limelight.utils.Dialog;
import com.limelight.utils.NetHelper;
import com.limelight.utils.NetworkGrace;
import com.limelight.utils.ServerHelper;
import com.limelight.utils.ShortcutHelper;
import com.limelight.utils.SpinnerDialog;
import com.limelight.utils.HostRuntimeControl;
import com.limelight.utils.AutoReconnect;
import com.limelight.utils.SurfaceSizing;
import com.limelight.utils.UiHelper;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.app.PictureInPictureUiState;
import android.app.Service;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.input.InputManager;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.os.IBinder;
import android.util.Rational;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.View.OnGenericMotionListener;
import android.view.View.OnSystemUiVisibilityChangeListener;
import android.view.View.OnTouchListener;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.view.inputmethod.InputMethodManager;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;


public class Game extends Activity implements SurfaceHolder.Callback,
        OnGenericMotionListener, OnTouchListener, NvConnectionListener, EvdevListener,
        OnSystemUiVisibilityChangeListener, GameGestures, StreamView.InputCallbacks,
        PerfOverlayListener, UsbDriverService.UsbDriverStateListener, View.OnKeyListener {
    private int lastButtonState = 0;
    private final MouseMiddleButtonState mouseMiddleButtonState = new MouseMiddleButtonState();

    // Only 2 touches are supported
    private final TouchContext[] touchContextMap = new TouchContext[2];
    private long threeFingerDownTime = 0;

    private static final int REFERENCE_HORIZ_RES = 1280;
    private static final int REFERENCE_VERT_RES = 720;

    private static final int STYLUS_DOWN_DEAD_ZONE_DELAY = 100;
    private static final int STYLUS_DOWN_DEAD_ZONE_RADIUS = 20;

    private static final int STYLUS_UP_DEAD_ZONE_DELAY = 150;
    private static final int STYLUS_UP_DEAD_ZONE_RADIUS = 50;

    private static final int THREE_FINGER_TAP_THRESHOLD = 300;

    private ControllerHandler controllerHandler;
    private KeyboardTranslator keyboardTranslator;
    private VirtualController virtualController;

    private PreferenceConfiguration prefConfig;
    private SharedPreferences tombstonePrefs;

    private NvConnection conn;
    private SpinnerDialog spinner;
    private boolean displayedFailureDialog = false;
    private boolean connecting = false;
    private boolean connected = false;
    private boolean autoEnterPip = false;
    private boolean surfaceCreated = false;
    private boolean attemptedConnection = false;

    // Auto-reconnect after a dropped connection (same rules as our Qt and iOS clients).
    // UI thread, except the volatile fields, which connection callbacks read too.
    private volatile boolean reconnecting;
    private boolean reconnectAttemptActive;
    private int reconnectAttempt;
    private long reconnectStartMs;
    private int reconnectSecondsLeft;
    private int reconnectErrorCode;
    // The reconnect applies new stream settings from the stream menu (not a dropped connection)
    private boolean reconnectForSettings;
    // Frame pacing as configured; onCreate() may adapt prefConfig.framePacing to the stream FPS
    private int requestedFramePacing;
    private SpinnerDialog reconnectSpinner;
    // Callback gate: bumped whenever a connection is abandoned, so the UI work its callbacks
    // already queued is dropped instead of acting on the next connection
    private volatile int connectionGeneration;
    private final Handler reconnectHandler = new Handler();
    // Inputs of createDecoderRenderer(); each reconnect attempt gets a fresh decoder
    private boolean decoderWillStreamHdr;
    private String decoderGlRenderer;
    private int suppressPipRefCount = 0;
    private String pcName;
    private String appName;
    private NvApp app;
    private float desiredRefreshRate;
    // prepareDisplayForRendering() pinned the window's display mode (preferredDisplayModeId, or
    // preferredRefreshRate before M); a stream settings change must re-pin it for a new FPS
    private boolean displayModePinned;
    // Physical size of the display mode chosen for the stream (M+), 0 when unknown
    private int displayModeWidth;
    private int displayModeHeight;
    // HDR types the pinned mode had to support (null: any mode)
    private int[] pinnedModeHdrTypes;

    private InputCaptureProvider inputCaptureProvider;
    private int modifierFlags = 0;
    private boolean grabbedInput = true;
    private boolean cursorVisible = false;
    private boolean waitingForAllModifiersUp = false;
    private int specialKeyCode = KeyEvent.KEYCODE_UNKNOWN;
    private StreamView streamView;
    private long lastAbsTouchUpTime = 0;
    private long lastAbsTouchDownTime = 0;
    private float lastAbsTouchUpX, lastAbsTouchUpY;
    private float lastAbsTouchDownX, lastAbsTouchDownY;

    private boolean isHidingOverlays;
    private TextView notificationOverlayView;
    private int requestedNotificationOverlayVisibility = View.GONE;
    // The notification overlay's two sources: the stock connection status, and the PyroWave
    // packet-loss warning (null when hidden). The stock warning wins while both apply. UI thread.
    private boolean poorConnectionWarning;
    private String pyroWaveLossWarning;
    private TextView performanceOverlayView;

    // Settings › TV display keepalive; runs while the stream shows in a started, non-PiP window
    private CompositorKeepalive compositorKeepalive;
    private boolean activityStarted;

    // Vibeshine runtime bitrate + hardware metrics (feature-detected)
    private HostRuntimeControl hostRuntimeControl;
    private volatile String hostMetricsText;
    private volatile String hostInfoText;
    private String lastPerfText = "";
    private Toast bitrateToast;
    // Whether the active network was metered when this stream started (fixed for its reconnects)
    private boolean launchNetworkMetered;
    private AlertDialog gameMenuDialog;

    private MediaCodecDecoderRenderer decoderRenderer;
    private boolean reportedCrash;

    private WifiManager.WifiLock highPerfWifiLock;
    private WifiManager.WifiLock lowLatencyWifiLock;

    private boolean connectedToUsbDriverService = false;
    private volatile UsbDriverService.UsbDriverBinder usbDriverBinder;
    private SteamControllerBleManager steamControllerBle;
    private static final int REQUEST_STEAM_CONTROLLER_BLUETOOTH = 0x5C;
    // The 2026 Steam Controller's own HID half. In the firmware's "lizard mode" the controller is a
    // keyboard and a mouse (the right pad moves the pointer), and Android pairs it as exactly that.
    // While the in-app driver owns the controller, its pads and buttons already reach the host through
    // the controller path, so anything this device still sends would arrive at the host a second time:
    // the pad as relative mouse motion on top of Steam Input's trackpad mouse, which reads as a pointer
    // that is far too fast or accelerated. The firmware re-arms lizard mode over Bluetooth LE between the
    // driver's keep-alives, so the leak is real even with the setup write accepted.
    private static final int STEAM_CONTROLLER_VENDOR_ID = 0x28DE;
    private static final int STEAM_CONTROLLER_PID_WIRED = 0x1302;
    private static final int STEAM_CONTROLLER_PID_BLE = 0x1303;
    private static final int STEAM_CONTROLLER_PID_PUCK = 0x1304;
    private static final int STEAM_CONTROLLER_LIZARD_LOG_EVERY = 500;
    private final HashSet<Integer> steamControllerLizardDevicesSeen = new HashSet<>();
    private int steamControllerLizardEventsDropped;
    // Every input device whose pointer motion this stream has forwarded to the host, logged once
    // with its identity and the path it took (20.5.4). A host pointer that moves more than the
    // Steam Controller's pad accounts for has a second source; this line names it, whether that
    // is the controller's own keyboard/mouse with ids the filter above did not expect, a
    // headset's gaze pointer, or a cover touchpad.
    private final HashSet<Integer> pointerSourcesLogged = new HashSet<>();
    private ServiceConnection usbDriverServiceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName componentName, IBinder iBinder) {
            UsbDriverService.UsbDriverBinder binder = (UsbDriverService.UsbDriverBinder) iBinder;
            binder.setListener(controllerHandler);
            binder.setStateListener(Game.this);
            binder.start();
            connectedToUsbDriverService = true;
            usbDriverBinder = binder;
        }

        @Override
        public void onServiceDisconnected(ComponentName componentName) {
            connectedToUsbDriverService = false;
            usbDriverBinder = null;
        }
    };

    public static final String EXTRA_HOST = "Host";
    public static final String EXTRA_PORT = "Port";
    public static final String EXTRA_HTTPS_PORT = "HttpsPort";
    public static final String EXTRA_APP_NAME = "AppName";
    public static final String EXTRA_APP_ID = "AppId";
    public static final String EXTRA_APP_UUID = "AppUuid";
    public static final String EXTRA_UNIQUEID = "UniqueId";
    public static final String EXTRA_PC_UUID = "UUID";
    public static final String EXTRA_PC_NAME = "PcName";
    public static final String EXTRA_APP_HDR = "HDR";
    public static final String EXTRA_SERVER_CERT = "ServerCert";
    public static final String EXTRA_VDISPLAY = "VirtualDisplay";

    // Number of live Game activities (main thread only). Lets moonlight:// links
    // refuse to start a stream while another one is running.
    private static int activeInstances = 0;

    public static boolean isStreamActive() {
        return activeInstances > 0;
    }

    // Dolby passthrough codecs the current output can play, plus the high-quality
    // Dolby request when enabled. 0 (Opus only, stock behaviour) when passthrough is off.
    private int getSupportedAudioCodecs() {
        if (!prefConfig.dolbyPassthrough) {
            return 0;
        }
        int codecs = AndroidAudioRenderer.getSupportedPassthroughCodecs(prefConfig.audioConfiguration);
        if (codecs != 0 && prefConfig.dolbyHighQuality) {
            codecs |= MoonBridge.AUDIO_CODEC_FLAG_DOLBY_HIGH_QUALITY;
        }
        return codecs;
    }
    public static final String EXTRA_PREFER_HTTPS = "PreferHttps";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstances++;

        UiHelper.setLocale(this);

        // We don't want a title bar
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        // Full-screen
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);

        // If we're going to use immersive mode, we want to have
        // the entire screen
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);

        // Listen for UI visibility events
        getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(this);

        // Change volume button behavior
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        // Inflate the content
        setContentView(R.layout.activity_game);

        // Start the spinner
        spinner = SpinnerDialog.displayDialog(this, getResources().getString(R.string.conn_establishing_title),
                getResources().getString(R.string.conn_establishing_msg), true);

        // Read the stream preferences
        prefConfig = PreferenceConfiguration.readPreferences(this);
        tombstonePrefs = Game.this.getSharedPreferences("DecoderTombstone", 0);

        // Enter landscape unless we're on a square screen
        setPreferredOrientationForCurrentDisplay();

        if (prefConfig.stretchVideo || shouldIgnoreInsetsForResolution(prefConfig.width, prefConfig.height)) {
            // Allow the activity to layout under notches if the fill-screen option
            // was turned on by the user or it's a full-screen native resolution
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                getWindow().getAttributes().layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                getWindow().getAttributes().layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
        }

        // Listen for non-touch events on the game surface
        streamView = findViewById(R.id.surfaceView);
        streamView.setOnGenericMotionListener(this);
        streamView.setOnKeyListener(this);
        streamView.setInputCallbacks(this);

        // Listen for touch events on the background touch view to enable trackpad mode
        // to work on areas outside of the StreamView itself. We use a separate View
        // for this rather than just handling it at the Activity level, because that
        // allows proper touch splitting, which the OSC relies upon.
        View backgroundTouchView = findViewById(R.id.backgroundTouchView);
        backgroundTouchView.setOnTouchListener(this);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android 11-13 can lose requests made before the view has a window.
            // Reapply the same source mask on every attach, including reattachment.
            View.OnAttachStateChangeListener unbuffered = new View.OnAttachStateChangeListener() {
                @Override
                @TargetApi(Build.VERSION_CODES.R)
                public void onViewAttachedToWindow(View view) {
                    view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_NONE);
                    view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_BUTTON |
                            InputDevice.SOURCE_CLASS_JOYSTICK | InputDevice.SOURCE_CLASS_POINTER |
                            InputDevice.SOURCE_CLASS_POSITION | InputDevice.SOURCE_CLASS_TRACKBALL);
                }

                @Override
                public void onViewDetachedFromWindow(View view) {}
            };
            for (View view : new View[]{streamView, backgroundTouchView}) {
                view.addOnAttachStateChangeListener(unbuffered);
                if (view.isAttachedToWindow()) {
                    unbuffered.onViewAttachedToWindow(view);
                }
            }
        }

        notificationOverlayView = findViewById(R.id.notificationOverlay);

        performanceOverlayView = findViewById(R.id.performanceOverlay);

        inputCaptureProvider = InputCaptureManager.getInputCaptureProvider(this, this);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            streamView.setOnCapturedPointerListener(new View.OnCapturedPointerListener() {
                @Override
                public boolean onCapturedPointer(View view, MotionEvent motionEvent) {
                    return handleMotionEvent(view, motionEvent);
                }
            });
        }

        // Warn the user if they're on a metered connection. The answer also picks the metered
        // network bitrate (when enabled) for this stream and all its reconnects.
        launchNetworkMetered = NetHelper.isActiveNetworkMetered(this);
        if (launchNetworkMetered && !(prefConfig.meteredBitrateEnabled &&
                prefConfig.videoFormat != PreferenceConfiguration.FormatOption.FORCE_PYROWAVE)) {
            displayTransientMessage(getResources().getString(R.string.conn_metered));
        }

        // Make sure Wi-Fi is fully powered up
        WifiManager wifiMgr = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        try {
            highPerfWifiLock = wifiMgr.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Moonlight High Perf Lock");
            highPerfWifiLock.setReferenceCounted(false);
            highPerfWifiLock.acquire();

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !WifiLockPolicy.isWifi7(wifiMgr)) {
                lowLatencyWifiLock = wifiMgr.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "Moonlight Low Latency Lock");
                lowLatencyWifiLock.setReferenceCounted(false);
                lowLatencyWifiLock.acquire();
            }
        } catch (SecurityException e) {
            // Some Samsung Galaxy S10+/S10e devices throw a SecurityException from
            // WifiLock.acquire() even though we have android.permission.WAKE_LOCK in our manifest.
            e.printStackTrace();
        }

        appName = Game.this.getIntent().getStringExtra(EXTRA_APP_NAME);
        pcName = Game.this.getIntent().getStringExtra(EXTRA_PC_NAME);

        String host = Game.this.getIntent().getStringExtra(EXTRA_HOST);
        int port = Game.this.getIntent().getIntExtra(EXTRA_PORT, NvHTTP.DEFAULT_HTTP_PORT);
        int httpsPort = Game.this.getIntent().getIntExtra(EXTRA_HTTPS_PORT, 0); // 0 is treated as unknown
        int appId = Game.this.getIntent().getIntExtra(EXTRA_APP_ID, StreamConfiguration.INVALID_APP_ID);
        String uniqueId = Game.this.getIntent().getStringExtra(EXTRA_UNIQUEID);
        int vDisplayMode = Game.this.getIntent().getIntExtra(EXTRA_VDISPLAY, StreamConfiguration.VIRTUAL_DISPLAY_DEFAULT);
        boolean appSupportsHdr = Game.this.getIntent().getBooleanExtra(EXTRA_APP_HDR, false);
        byte[] derCertData = Game.this.getIntent().getByteArrayExtra(EXTRA_SERVER_CERT);
        boolean preferHttps = Game.this.getIntent().getBooleanExtra(EXTRA_PREFER_HTTPS, false);

        app = new NvApp(appName != null ? appName : "app", appId, appSupportsHdr);
        app.setUuid(Game.this.getIntent().getStringExtra(EXTRA_APP_UUID));

        X509Certificate serverCert = null;
        try {
            if (derCertData != null) {
                serverCert = (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(derCertData));
            }
        } catch (CertificateException e) {
            e.printStackTrace();
        }

        if (appId == StreamConfiguration.INVALID_APP_ID) {
            finish();
            return;
        }

        // Initialize the MediaCodec helper before creating the decoder
        GlPreferences glPrefs = GlPreferences.readPreferences(this);
        MediaCodecHelper.initialize(this, glPrefs.glRenderer);

        // Check if the user has enabled HDR
        boolean willStreamHdr = false;
        if (prefConfig.enableHdr) {
            // Start our HDR checklist
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Display display = UiHelper.getDisplay(this);
                Display.HdrCapabilities hdrCaps = display.getHdrCapabilities();

                // We must now ensure our display is compatible with HDR10
                if (hdrCaps != null) {
                    // getHdrCapabilities() returns null on Lenovo Lenovo Mirage Solo (vega), Android 8.0
                    for (int hdrType : hdrCaps.getSupportedHdrTypes()) {
                        if (hdrType == Display.HdrCapabilities.HDR_TYPE_HDR10) {
                            willStreamHdr = true;
                            break;
                        }
                    }
                }

                if (!willStreamHdr) {
                    // Nope, no HDR for us :(
                    Toast.makeText(this, "Display does not support HDR10", Toast.LENGTH_LONG).show();
                }
            }
            else {
                Toast.makeText(this, "HDR requires Android 7.0 or later", Toast.LENGTH_LONG).show();
            }
        }

        // Check if the user has enabled performance stats overlay
        if (prefConfig.enablePerfOverlay) {
            performanceOverlayView.setVisibility(View.VISIBLE);
        }

        decoderWillStreamHdr = willStreamHdr;
        decoderGlRenderer = glPrefs.glRenderer;
        compositorKeepalive = new CompositorKeepalive((ViewGroup) streamView.getParent(), streamView,
                prefConfig.tvDisplayKeepalive,
                () -> performanceOverlayView.getVisibility() == View.VISIBLE);
        decoderRenderer = createDecoderRenderer();

        // PyroWave decodes in the Vulkan renderer, and only when it's chosen explicitly
        boolean usePyrowave = false;
        if (prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE) {
            usePyrowave = decoderRenderer.isPyrowaveSupported();
            if (!usePyrowave) {
                Toast.makeText(this, "This device can't decode PyroWave. It needs Vulkan 1.1 with subgroup size control, synchronization2 and timeline semaphores on a 64-bit device.", Toast.LENGTH_LONG).show();
            }
        }

        // One Video bitrate setting, as Moonlight Qt: while PyroWave is the chosen codec it is the
        // PyroWave bitrate (up to 3000 Mbps), and any other codec this launch ends up with (no
        // PyroWave decoder here, a host without PyroWave, the host picking a standard codec)
        // gets the stock default bitrate instead: the default for the resolution and frame rate
        // this launch streams at (as Qt and iOS), which a native resolution or a display cutout
        // makes differ from the stored settings. On a metered network with "Separate bitrate on
        // metered networks" on, any stock codec gets the Metered network bitrate (PyroWave keeps
        // the Video bitrate).
        final boolean meteredBitrate = PreferenceConfiguration.useMeteredBitrate(
                prefConfig.meteredBitrateEnabled, launchNetworkMetered);
        final int stockBitrate = PreferenceConfiguration.stockLaunchBitrate(
                prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE,
                prefConfig.bitrate,
                PreferenceConfiguration.getDefaultBitrate(prefConfig.width, prefConfig.height, prefConfig.fps),
                prefConfig.meteredBitrateEnabled, prefConfig.meteredBitrate, launchNetworkMetered);
        if (meteredBitrate) {
            LimeLog.info("Metered network: stock codec bitrate " + stockBitrate + " Kbps");
            // Also when PyroWave was chosen but this device can't decode it (a stock codec for sure)
            if (!usePyrowave) {
                displayTransientMessage(getString(R.string.conn_metered_bitrate, formatBitrate(this, stockBitrate)));
            }
        }

        // Don't stream HDR if the decoder can't support it
        if (willStreamHdr && !decoderRenderer.isHevcMain10Hdr10Supported() && !decoderRenderer.isAv1Main10Supported() &&
                !usePyrowave) {
            willStreamHdr = false;
            Toast.makeText(this, "Decoder does not support HDR10 profile", Toast.LENGTH_LONG).show();
        }

        // Display a message to the user if HEVC was forced on but we still didn't find a decoder
        if (prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_HEVC && !decoderRenderer.isHevcSupported()) {
            Toast.makeText(this, "No HEVC decoder found", Toast.LENGTH_LONG).show();
        }

        // Display a message to the user if AV1 was forced on but we still didn't find a decoder
        if (prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_AV1 && !decoderRenderer.isAv1Supported()) {
            Toast.makeText(this, "No AV1 decoder found", Toast.LENGTH_LONG).show();
        }

        // H.264 is always supported
        int supportedVideoFormats = MoonBridge.VIDEO_FORMAT_H264;
        if (decoderRenderer.isHevcSupported()) {
            supportedVideoFormats |= MoonBridge.VIDEO_FORMAT_H265;
            if (willStreamHdr && decoderRenderer.isHevcMain10Hdr10Supported()) {
                supportedVideoFormats |= MoonBridge.VIDEO_FORMAT_H265_MAIN10;
            }
        }
        if (decoderRenderer.isAv1Supported()) {
            supportedVideoFormats |= MoonBridge.VIDEO_FORMAT_AV1_MAIN8;
            if (willStreamHdr && decoderRenderer.isAv1Main10Supported()) {
                supportedVideoFormats |= MoonBridge.VIDEO_FORMAT_AV1_MAIN10;
            }
        }
        // Preferred over the others when the host has it. Otherwise HEVC or H.264 is used.
        if (usePyrowave) {
            supportedVideoFormats |= MoonBridge.VIDEO_FORMAT_PYROWAVE;
            // 10-bit needs R16_UNORM planes the GPU can decode into. Without them HDR streams
            // 8-bit PyroWave, and NvConnection drops the other 10-bit formats to match (SDR).
            final boolean pyrowave10Bit = willStreamHdr && decoderRenderer.isPyrowave10BitSupported();
            if (willStreamHdr && !pyrowave10Bit) {
                Toast.makeText(this, "This device can't decode 10-bit PyroWave, so PyroWave streams will be SDR.", Toast.LENGTH_LONG).show();
            }
            if (pyrowave10Bit) {
                supportedVideoFormats |= MoonBridge.VIDEO_FORMAT_PYROWAVE_10BIT;
            }
            // 4:4:4 only when asked for and this device decodes it, as Moonlight Qt. 4:2:0 stays
            // offered: moonlight-common-c prefers 10-bit 4:4:4, then 10-bit 4:2:0, then 8-bit
            // 4:4:4, among what the host supports (NvConnection warns if it has no 4:4:4).
            if (prefConfig.enableYuv444) {
                if (decoderRenderer.isPyrowave444Supported()) {
                    supportedVideoFormats |= MoonBridge.VIDEO_FORMAT_PYROWAVE_444;
                    if (pyrowave10Bit) {
                        supportedVideoFormats |= MoonBridge.VIDEO_FORMAT_PYROWAVE_10BIT_444;
                    }
                }
                else {
                    Toast.makeText(this, "This device can't decode PyroWave 4:4:4. The stream will use 4:2:0.", Toast.LENGTH_LONG).show();
                }
            }
        }

        int gamepadMask = ControllerHandler.getAttachedControllerMask(this);
        if (!prefConfig.multiController) {
            // Always set gamepad 1 present for when multi-controller is
            // disabled for games that don't properly support detection
            // of gamepads removed and replugged at runtime.
            gamepadMask = 1;
        }
        if (prefConfig.onscreenController) {
            // If we're using OSC, always set at least gamepad 1.
            gamepadMask |= 1;
        }

        int playStationGamepadMask = ControllerHandler.getAttachedPlayStationControllerMask(this);
        if (!prefConfig.multiController) {
            // Everything is reported as gamepad 1, so only flag it if the first pad is a PlayStation one
            playStationGamepadMask &= 1;
        }
        playStationGamepadMask &= gamepadMask;

        // Set to the optimal mode for streaming
        float displayRefreshRate = prepareDisplayForRendering(getAcceptableHdrTypes(willStreamHdr));
        LimeLog.info("Display refresh rate: "+displayRefreshRate);

        requestedFramePacing = prefConfig.framePacing;
        int chosenFrameRate = chooseStreamFrameRate(displayRefreshRate);

        // Wired DualSense voice-coil haptics (host 0x5601 PCM): only negotiated when exactly one
        // USB DualSense with a 4-channel audio output is attached now. Otherwise the callback stays
        // unregistered, ML_FF_HAPTICS_PCM is not sent and the session is stock.
        boolean dualSenseHapticsPcm = prefConfig.dualSenseHaptics &&
                com.limelight.binding.audio.DualSenseHaptics.isAvailable(this);
        LimeLog.info("DualSense haptic PCM: " + (dualSenseHapticsPcm ? "offered" :
                (prefConfig.dualSenseHaptics ? "no wired DualSense with 4-channel audio" : "disabled")));

        // Surround sound "Auto": pick the channels from the device's output now. Before building the
        // configuration, so the Dolby passthrough probe sees the resolved layout too.
        if (prefConfig.audioConfigAuto) {
            prefConfig.audioConfiguration = com.limelight.binding.audio.SurroundAuto.configuration(
                    this, prefConfig.dolbyPassthrough);
        }

        StreamConfiguration config = new StreamConfiguration.Builder()
                .setResolution(prefConfig.width, prefConfig.height)
                .setLaunchRefreshRate(prefConfig.fps)
                .setRefreshRate(chosenFrameRate)
                .setVirtualDisplayMode(vDisplayMode)
                .setResolutionScaleFactor(prefConfig.resolutionScaleFactor)
                .setApp(app)
                .setEnableUltraLowLatency(prefConfig.enableUltraLowLatency)
                .setBitrate(stockBitrate)
                .setEnableSops(prefConfig.enableSops)
                .enableLocalAudioPlayback(prefConfig.playHostAudio)
                .setMaxPacketSize(1392)
                .setRemoteConfiguration(StreamConfiguration.STREAM_CFG_AUTO) // NvConnection will perform LAN and VPN detection
                .setSupportedVideoFormats(supportedVideoFormats)
                .setAttachedGamepadMask(gamepadMask)
                .setAttachedPlayStationGamepadMask(playStationGamepadMask)
                .setClientRefreshRateX100((int)(displayRefreshRate * 100))
                .setAudioConfiguration(prefConfig.audioConfiguration)
                .setSupportedAudioCodecs(getSupportedAudioCodecs())
                .setColorSpace(decoderRenderer.getPreferredColorSpace())
                .setColorRange(decoderRenderer.getPreferredColorRange())
                .setPersistGamepadsAfterDisconnect(!prefConfig.multiController)
                .setClientName(PreferenceConfiguration.getClientName(this, prefConfig))
                .setClientVrrRequested(prefConfig.clientVrrRequested)
                .setControllerHapticsPcm(dualSenseHapticsPcm)
                .setNetworkGracePeriodMs(NetworkGrace.nativeMilliseconds(prefConfig.networkGraceSeconds))
                // The Video bitrate while PyroWave is chosen; NvConnection uses it only for a PyroWave host
                .setPyrowaveBitrate(usePyrowave ? prefConfig.bitrate : 0)
                // Only a pace calibrated against this host (Calibrate PyroWave Link); 0 is not sent
                .setPyrowavePaceMbps(usePyrowave ? PyroWaveLinkCalibrator.calibratedPaceMbps(this,
                        getIntent().getStringExtra(EXTRA_PC_UUID)) : 0)
                .build();

        // Initialize the connection
        conn = new NvConnection(getApplicationContext(),
                new ComputerDetails.AddressTuple(host, port),
                httpsPort, uniqueId, config,
                PlatformBinding.getCryptoProvider(this), serverCert, preferHttps);
        hostRuntimeControl = new HostRuntimeControl(hostRuntimeListener,
                new ComputerDetails.AddressTuple(host, port), httpsPort, uniqueId, serverCert, preferHttps,
                PlatformBinding.getCryptoProvider(this), usePyrowave ? prefConfig.bitrate : stockBitrate, prefConfig.enablePerfOverlay);
        controllerHandler = new ControllerHandler(this, conn, this, prefConfig);
        controllerHandler.setWaveformHapticsEnabled(dualSenseHapticsPcm);
        keyboardTranslator = new KeyboardTranslator();

        InputManager inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        inputManager.registerInputDeviceListener(keyboardTranslator, null);

        // Initialize touch contexts
        for (int i = 0; i < touchContextMap.length; i++) {
            if (!prefConfig.touchscreenTrackpad) {
                touchContextMap[i] = new AbsoluteTouchContext(conn, i, streamView);
            }
            else {
                touchContextMap[i] = new RelativeTouchContext(conn, i,
                        REFERENCE_HORIZ_RES, REFERENCE_VERT_RES,
                        streamView, prefConfig);
            }
        }

        if (prefConfig.onscreenController) {
            // create virtual onscreen controller
            virtualController = new VirtualController(controllerHandler,
                    (FrameLayout)streamView.getParent(),
                    this);
            virtualController.refreshLayout();
            virtualController.show();
        }

        if (prefConfig.usbDriver) {
            // Start the USB driver
            bindService(new Intent(this, UsbDriverService.class),
                    usbDriverServiceConnection, Service.BIND_AUTO_CREATE);
        }

        if (!decoderRenderer.isAvcSupported()) {
            if (spinner != null) {
                spinner.dismiss();
                spinner = null;
            }

            // If we can't find an AVC decoder, we can't proceed
            Dialog.displayDialog(this, getResources().getString(R.string.conn_error_title),
                    "This device or ROM doesn't support hardware accelerated H.264 playback.", true);
            return;
        }

        // The connection will be started when the surface gets created
        streamView.getHolder().addCallback(this);
    }

    // If the user requested frame pacing using a capped FPS, we will need to change our
    // desired FPS setting here in accordance with the active display refresh rate.
    // Starts from the configured frame pacing, so it can run again for a new stream FPS.
    private int chooseStreamFrameRate(float displayRefreshRate) {
        prefConfig.framePacing = requestedFramePacing;
        int roundedRefreshRate = Math.round(displayRefreshRate);
        int chosenFrameRate = prefConfig.fps;
        if (prefConfig.framePacing == PreferenceConfiguration.FRAME_PACING_CAP_FPS) {
            if (prefConfig.fps >= roundedRefreshRate) {
                if (prefConfig.fps > roundedRefreshRate + 3) {
                    // Use frame drops when rendering above the screen frame rate
                    prefConfig.framePacing = PreferenceConfiguration.FRAME_PACING_BALANCED;
                    LimeLog.info("Using drop mode for FPS > Hz");
                } else if (roundedRefreshRate <= 49) {
                    // Let's avoid clearly bogus refresh rates and fall back to legacy rendering
                    prefConfig.framePacing = PreferenceConfiguration.FRAME_PACING_BALANCED;
                    LimeLog.info("Bogus refresh rate: " + roundedRefreshRate);
                }
                else {
                    chosenFrameRate = roundedRefreshRate - 1;
                    LimeLog.info("Adjusting FPS target for screen to " + chosenFrameRate);
                }
            }
        }
        return chosenFrameRate;
    }

    private MediaCodecDecoderRenderer createDecoderRenderer() {
        MediaCodecDecoderRenderer renderer = new MediaCodecDecoderRenderer(
                this,
                prefConfig,
                new CrashListener() {
                    @Override
                    public void notifyCrash(Exception e) {
                        // The MediaCodec instance is going down due to a crash
                        // let's tell the user something when they open the app again

                        // We must use commit because the app will crash when we return from this function
                        tombstonePrefs.edit().putInt("CrashCount", tombstonePrefs.getInt("CrashCount", 0) + 1).commit();
                        reportedCrash = true;
                    }

                    @Override
                    public void notifyStreamFailure(final String message) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (displayedFailureDialog) {
                                    return;
                                }
                                displayedFailureDialog = true;
                                LimeLog.severe("Stopping the stream: " + message);

                                // Let the display go to sleep now
                                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                                controllerHandler.stop();
                                setInputGrabState(false);
                                stopConnection();
                                Dialog.displayDialog(Game.this, getResources().getString(R.string.conn_terminated_title),
                                        message, true);
                            }
                        });
                    }
                },
                tombstonePrefs.getInt("CrashCount", 0),
                launchNetworkMetered,
                decoderWillStreamHdr,
                decoderGlRenderer,
                this);
        renderer.setCompositorWatch(compositorKeepalive != null ? compositorKeepalive.watch() : null);
        return renderer;
    }

    private void updateCompositorKeepalive() {
        if (compositorKeepalive == null) {
            return;
        }
        boolean pip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode();
        compositorKeepalive.setStreamActive(connected && activityStarted && !pip && !isFinishing());
    }

    private void setPreferredOrientationForCurrentDisplay() {
        Display display = UiHelper.getDisplay(this);

        // For semi-square displays, we use more complex logic to determine which orientation to use (if any)
        if (PreferenceConfiguration.isSquarishScreen(display)) {
            int desiredOrientation = Configuration.ORIENTATION_UNDEFINED;

            // OSC doesn't properly support portrait displays, so don't use it in portrait mode by default
            if (prefConfig.onscreenController) {
                desiredOrientation = Configuration.ORIENTATION_LANDSCAPE;
            }

            // For native resolution, we will lock the orientation to the one that matches the specified resolution
            if (PreferenceConfiguration.isNativeResolution(prefConfig.width, prefConfig.height)) {
                if (prefConfig.width > prefConfig.height) {
                    desiredOrientation = Configuration.ORIENTATION_LANDSCAPE;
                }
                else {
                    desiredOrientation = Configuration.ORIENTATION_PORTRAIT;
                }
            }

            if (desiredOrientation == Configuration.ORIENTATION_LANDSCAPE) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE);
            }
            else if (desiredOrientation == Configuration.ORIENTATION_PORTRAIT) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT);
            }
            else {
                // If we don't have a reason to lock to portrait or landscape, allow any orientation
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
            }
        }
        else {
            // For regular displays, we always request landscape
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);

        // Set requested orientation for possible new screen size
        setPreferredOrientationForCurrentDisplay();

        if (virtualController != null) {
            // Refresh layout of OSC for possible new screen size
            virtualController.refreshLayout();
        }
    }

    @TargetApi(Build.VERSION_CODES.O)
    private PictureInPictureParams getPictureInPictureParams(boolean autoEnter) {
        PictureInPictureParams.Builder builder =
                new PictureInPictureParams.Builder()
                        .setAspectRatio(new Rational(prefConfig.width, prefConfig.height))
                        .setSourceRectHint(new Rect(
                                streamView.getLeft(), streamView.getTop(),
                                streamView.getRight(), streamView.getBottom()));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter);
            builder.setSeamlessResizeEnabled(true);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (appName != null) {
                builder.setTitle(appName);
                if (pcName != null) {
                    builder.setSubtitle(pcName);
                }
            }
            else if (pcName != null) {
                builder.setTitle(pcName);
            }
        }

        return builder.build();
    }

    private void updatePipAutoEnter() {
        if (!prefConfig.enablePip || isFinishing() || isDestroyed()) {
            return;
        }

        boolean autoEnter = connected && suppressPipRefCount == 0;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                setPictureInPictureParams(getPictureInPictureParams(autoEnter));
            } catch (IllegalArgumentException ignored) {}
        }
        else {
            autoEnterPip = autoEnter;
        }
    }

    public void setMetaKeyCaptureState(boolean enabled) {
        // Android has native keyboard capture support starting in API 36.1
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
            WindowManager.LayoutParams windowLayoutParams = getWindow().getAttributes();
            windowLayoutParams.setKeyboardCaptureEnabled(enabled);
            getWindow().setAttributes(windowLayoutParams);
        }
        else {
            // This uses custom APIs present on some Samsung devices to allow capture of
            // meta key events while streaming.
            try {
                Class<?> semWindowManager = Class.forName("com.samsung.android.view.SemWindowManager");
                Method getInstanceMethod = semWindowManager.getMethod("getInstance");
                Object manager = getInstanceMethod.invoke(null);

                if (manager != null) {
                    Class<?>[] parameterTypes = new Class<?>[2];
                    parameterTypes[0] = ComponentName.class;
                    parameterTypes[1] = boolean.class;
                    Method requestMetaKeyEventMethod = semWindowManager.getDeclaredMethod("requestMetaKeyEvent", parameterTypes);
                    requestMetaKeyEventMethod.invoke(manager, this.getComponentName(), enabled);
                }
                else {
                    LimeLog.warning("SemWindowManager.getInstance() returned null");
                }
            } catch (ClassNotFoundException ignored) {
            } catch (NoSuchMethodException e) {
                e.printStackTrace();
            } catch (InvocationTargetException e) {
                e.printStackTrace();
            } catch (IllegalAccessException e) {
                e.printStackTrace();
            }
        }
    }

    @Override
    public void onUserLeaveHint() {
        super.onUserLeaveHint();

        // PiP is only supported on Oreo and later, and we don't need to manually enter PiP on
        // Android S and later. On Android R, we will use onPictureInPictureRequested() instead.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            if (autoEnterPip) {
                try {
                    // This has thrown all sorts of weird exceptions on Samsung devices
                    // running Oreo. Just eat them and close gracefully on leave, rather
                    // than crashing.
                    enterPictureInPictureMode(getPictureInPictureParams(false));
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }
    }

    private void adjustUiStateForPip(boolean isPip) {
        if (isPip) {
            isHidingOverlays = true;

            if (virtualController != null) {
                virtualController.hide();
            }

            performanceOverlayView.setVisibility(View.GONE);
            notificationOverlayView.setVisibility(View.GONE);

            // Disable sensors while in PiP mode
            if (controllerHandler != null) {
                controllerHandler.disableSensors();
            }

            // Update GameManager state to indicate we're in PiP (still gaming, but interruptible)
            UiHelper.notifyStreamEnteringPiP(this);
        }
        else {
            isHidingOverlays = false;

            // Restore overlays to previous state when leaving PiP

            if (virtualController != null) {
                virtualController.show();
            }

            if (prefConfig.enablePerfOverlay) {
                performanceOverlayView.setVisibility(View.VISIBLE);
            }

            notificationOverlayView.setVisibility(requestedNotificationOverlayVisibility);

            // Enable sensors again after exiting PiP
            if (controllerHandler != null) {
                controllerHandler.enableSensors();
            }

            // Update GameManager state to indicate we're out of PiP (gaming, non-interruptible)
            UiHelper.notifyStreamExitingPiP(this);
        }

        updateCompositorKeepalive();
    }

    @Override
    public void onPictureInPictureUiStateChanged(PictureInPictureUiState pipState) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            if (pipState.isTransitioningToPip()) {
                adjustUiStateForPip(true);
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        adjustUiStateForPip(isInPictureInPictureMode);
    }

    @Override
    @TargetApi(Build.VERSION_CODES.R)
    public boolean onPictureInPictureRequested() {
        // Enter PiP when requested unless we're on Android 12 which supports auto-enter.
        if (autoEnterPip && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            enterPictureInPictureMode(getPictureInPictureParams(false));
        }
        return true;
    }

    @Override
    public void onPointerCaptureChanged(boolean hasCapture) {
        if (!hasCapture && controllerHandler != null) {
            controllerHandler.releaseSystemTouchpads();
        }
        if (inputCaptureProvider != null) {
            inputCaptureProvider.onPointerCaptureChanged(hasCapture);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);

        // We can't guarantee the state of modifiers keys which may have
        // lifted while focus was not on us. Clear the modifier state.
        this.modifierFlags = 0;

        // Likewise, we may never see the release of a middle button that was
        // only reported through ACTION_BUTTON_PRESS.
        if (!hasFocus) {
            cancelMouseMiddleButtonFallback();
            if (controllerHandler != null) {
                controllerHandler.releaseSystemTouchpads();
            }
        }

        // With Android native pointer capture, capture is lost when focus is lost,
        // so it must be requested again when focus is regained.
        inputCaptureProvider.onWindowFocusChanged(hasFocus);
        if (controllerHandler != null) {
            controllerHandler.setStreamFocus(hasFocus);
        }
    }

    private boolean isRefreshRateEqualMatch(float refreshRate) {
        return refreshRate >= prefConfig.fps &&
                refreshRate <= prefConfig.fps + 3;
    }

    private boolean isRefreshRateGoodMatch(float refreshRate) {
        return refreshRate >= prefConfig.fps &&
                Math.round(refreshRate) % prefConfig.fps <= 3;
    }

    private boolean shouldIgnoreInsetsForResolution(int width, int height) {
        // Never ignore insets for non-native resolutions
        if (!PreferenceConfiguration.isNativeResolution(width, height)) {
            return false;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Display display = UiHelper.getDisplay(this);
            for (Display.Mode candidate : display.getSupportedModes()) {
                // Ignore insets if this is an exact match for the display resolution
                if ((width == candidate.getPhysicalWidth() && height == candidate.getPhysicalHeight()) ||
                        (height == candidate.getPhysicalWidth() && width == candidate.getPhysicalHeight())) {
                    return true;
                }
            }
        }

        return false;
    }

    // Whether the stream fits in a display mode at full size. Phones list their modes in portrait,
    // so this compares the long sides and the short sides.
    @TargetApi(Build.VERSION_CODES.M)
    private boolean modeFitsStream(Display.Mode mode) {
        return StreamModeFit.fits(mode.getPhysicalWidth(), mode.getPhysicalHeight(),
                prefConfig.width, prefConfig.height);
    }

    @TargetApi(Build.VERSION_CODES.M)
    private static boolean isSameResolution(Display.Mode a, Display.Mode b) {
        return a.getPhysicalWidth() == b.getPhysicalWidth() && a.getPhysicalHeight() == b.getPhysicalHeight();
    }

    private boolean mayReduceRefreshRate() {
        return prefConfig.framePacing == PreferenceConfiguration.FRAME_PACING_CAP_FPS ||
                prefConfig.framePacing == PreferenceConfiguration.FRAME_PACING_MAX_SMOOTHNESS ||
                (prefConfig.framePacing == PreferenceConfiguration.FRAME_PACING_BALANCED && prefConfig.reduceRefreshRate);
    }

    // HDR types a display mode must advertise to present the stream. Android 14+ reports HDR
    // support per display mode, so a mode switch (e.g. to a higher refresh rate) can otherwise
    // land on a mode that can't show HDR.
    private int[] getAcceptableHdrTypes(boolean willStreamHdr) {
        if (willStreamHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return new int[] {
                    // A mode advertising HDR10+ can also present the static HDR10 base layer.
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS,
                    Display.HdrCapabilities.HDR_TYPE_HDR10,
            };
        }
        return new int[0];
    }

    private static boolean modeSupportsAnyHdrType(Display.Mode mode, int[] acceptableHdrTypes) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return false;
        }
        for (int supportedType : mode.getSupportedHdrTypes()) {
            for (int acceptableType : acceptableHdrTypes) {
                if (supportedType == acceptableType) {
                    return true;
                }
            }
        }
        return false;
    }

    private float prepareDisplayForRendering(int[] acceptableHdrTypes) {
        Display display = UiHelper.getDisplay(this);
        WindowManager.LayoutParams windowLayoutParams = getWindow().getAttributes();
        float displayRefreshRate;

        displayModeWidth = 0;
        displayModeHeight = 0;

        // On M, we can explicitly set the optimal display mode
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Display.Mode currentMode = display.getMode();
            List<Display.Mode> eligibleModes = new ArrayList<>();
            if (acceptableHdrTypes.length > 0) {
                for (Display.Mode mode : display.getSupportedModes()) {
                    if (modeSupportsAnyHdrType(mode, acceptableHdrTypes)) {
                        eligibleModes.add(mode);
                    }
                }
                if (eligibleModes.isEmpty()) {
                    LimeLog.warning("No display mode supports the requested HDR type; using normal mode selection");
                }
            }
            boolean hdrFilterApplied = !eligibleModes.isEmpty();
            if (!hdrFilterApplied) {
                eligibleModes.addAll(Arrays.asList(display.getSupportedModes()));
            }

            // An HDR request must be optimized entirely within the matching HDR set. Keep the
            // current mode as the baseline only when it belongs to that set; otherwise the first
            // candidate that passes the resolution constraints establishes the HDR baseline.
            Display.Mode bestMode = (!hdrFilterApplied || modeSupportsAnyHdrType(currentMode, acceptableHdrTypes)) ?
                    currentMode : null;
            boolean isNativeResolutionStream = PreferenceConfiguration.isNativeResolution(prefConfig.width, prefConfig.height);
            boolean refreshRateIsGood = bestMode != null && isRefreshRateGoodMatch(bestMode.getRefreshRate());
            boolean refreshRateIsEqual = bestMode != null && isRefreshRateEqualMatch(bestMode.getRefreshRate());

            LimeLog.info("Current display mode: "+currentMode.getPhysicalWidth()+"x"+
                    currentMode.getPhysicalHeight()+"x"+currentMode.getRefreshRate());

            for (Display.Mode candidate : eligibleModes) {
                Display.Mode comparisonMode = bestMode != null ? bestMode : currentMode;
                boolean resolutionReduced = candidate.getPhysicalWidth() < comparisonMode.getPhysicalWidth() ||
                        candidate.getPhysicalHeight() < comparisonMode.getPhysicalHeight();
                boolean resolutionFitsStream = modeFitsStream(candidate);

                LimeLog.info("Examining display mode: "+candidate.getPhysicalWidth()+"x"+
                        candidate.getPhysicalHeight()+"x"+candidate.getRefreshRate());

                if (candidate.getPhysicalWidth() > 4096 && prefConfig.width <= 4096) {
                    // Avoid resolutions options above 4K to be safe
                    continue;
                }

                // On non-4K streams, we force the resolution to never change unless it's above
                // 60 FPS, which may require a resolution reduction due to HDMI bandwidth limitations,
                // or it's a native resolution stream.
                if (prefConfig.width < 3840 && prefConfig.fps <= 60 && !isNativeResolutionStream) {
                    if (display.getMode().getPhysicalWidth() != candidate.getPhysicalWidth() ||
                            display.getMode().getPhysicalHeight() != candidate.getPhysicalHeight()) {
                        continue;
                    }
                }

                // Make sure the resolution doesn't regress unless if it's over 60 FPS
                // where we may need to reduce resolution to achieve the desired refresh rate.
                if (resolutionReduced && !(prefConfig.fps > 60 && resolutionFitsStream)) {
                    continue;
                }

                // There is no valid HDR baseline yet. The first resolution-compatible HDR mode
                // must not be compared against an SDR mode's refresh rate.
                if (bestMode == null) {
                    // Accept this candidate as the baseline
                }
                else if (mayReduceRefreshRate() && refreshRateIsEqual && !isRefreshRateEqualMatch(candidate.getRefreshRate())) {
                    // If we had an equal refresh rate and this one is not, skip it. In min latency
                    // mode, we want to always prefer the highest frame rate even though it may cause
                    // microstuttering.
                    continue;
                }
                else if (refreshRateIsGood) {
                    boolean refreshRateReduced = candidate.getRefreshRate() < bestMode.getRefreshRate();

                    // We've already got a good match, so if this one isn't also good, it's not
                    // worth considering at all.
                    if (!isRefreshRateGoodMatch(candidate.getRefreshRate())) {
                        continue;
                    }

                    if (mayReduceRefreshRate()) {
                        // User asked for the lowest possible refresh rate, so don't raise it if we
                        // have a good match already
                        if (candidate.getRefreshRate() > bestMode.getRefreshRate()) {
                            continue;
                        }
                    }
                    else {
                        // User asked for the highest possible refresh rate, so don't reduce it if we
                        // have a good match already
                        if (refreshRateReduced) {
                            continue;
                        }
                    }
                }
                else if (!isRefreshRateGoodMatch(candidate.getRefreshRate())) {
                    // We didn't have a good match and this match isn't good either, so just don't
                    // reduce the refresh rate.
                    if (candidate.getRefreshRate() < bestMode.getRefreshRate()) {
                        continue;
                    }
                } else {
                    // We didn't have a good match and this match is good. Prefer this refresh rate
                    // even if it reduces the refresh rate. Lowering the refresh rate can be beneficial
                    // when streaming a 60 FPS stream on a 90 Hz device. We want to select 60 Hz to
                    // match the frame rate even if the active display mode is 90 Hz.
                }

                bestMode = candidate;
                refreshRateIsGood = isRefreshRateGoodMatch(candidate.getRefreshRate());
                refreshRateIsEqual = isRefreshRateEqualMatch(candidate.getRefreshRate());
            }

            if (bestMode == null) {
                LimeLog.warning("HDR-capable modes exist but none met the display mode constraints");
                bestMode = currentMode;
            }

            // Switching resolution disturbs the display just as the stream starts and gains nothing
            // when the current one already has room for the stream, so only do it for a refresh rate
            // that the current one doesn't have.
            if (!isSameResolution(bestMode, currentMode) && modeFitsStream(currentMode)) {
                for (Display.Mode candidate : eligibleModes) {
                    if (isSameResolution(candidate, currentMode) &&
                            Math.abs(candidate.getRefreshRate() - bestMode.getRefreshRate()) < 0.01f) {
                        LimeLog.info("Keeping the current resolution, which fits the stream");
                        bestMode = candidate;
                        break;
                    }
                }
            }

            LimeLog.info("Best display mode: "+bestMode.getPhysicalWidth()+"x"+
                    bestMode.getPhysicalHeight()+"x"+bestMode.getRefreshRate());

            // Only apply new window layout parameters if we've actually changed the display mode
            if (display.getMode().getModeId() != bestMode.getModeId()) {
                // If we only changed refresh rate and we're on an OS that supports Surface.setFrameRate()
                // use that instead of using preferredDisplayModeId to avoid the possibility of triggering
                // bugs that can cause the system to switch from 4K60 to 4K24 on Chromecast 4K.
                // setFrameRate() requests only a refresh rate, so Android may choose a different
                // same-resolution mode whose HDR types don't match the mode we validated above.
                // Pin the exact mode when the HDR filter actually excluded some modes. If every
                // mode supports the HDR type (typical phones), keep the setFrameRate() path.
                boolean requiresExactHdrMode = hdrFilterApplied &&
                        eligibleModes.size() < display.getSupportedModes().length;
                if (requiresExactHdrMode || Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                        display.getMode().getPhysicalWidth() != bestMode.getPhysicalWidth() ||
                        display.getMode().getPhysicalHeight() != bestMode.getPhysicalHeight()) {
                    // Apply the display mode change
                    windowLayoutParams.preferredDisplayModeId = bestMode.getModeId();
                    getWindow().setAttributes(windowLayoutParams);
                    displayModePinned = true;
                    pinnedModeHdrTypes = requiresExactHdrMode ? acceptableHdrTypes : null;
                }
                else {
                    LimeLog.info("Using setFrameRate() instead of preferredDisplayModeId due to matching resolution");
                }
            }
            else {
                LimeLog.info("Current display mode is already the best display mode");
            }

            displayRefreshRate = bestMode.getRefreshRate();
            displayModeWidth = bestMode.getPhysicalWidth();
            displayModeHeight = bestMode.getPhysicalHeight();
        }
        // On L, we can at least tell the OS that we want a refresh rate
        else {
            float bestRefreshRate = display.getRefreshRate();
            for (float candidate : display.getSupportedRefreshRates()) {
                LimeLog.info("Examining refresh rate: "+candidate);

                if (candidate > bestRefreshRate) {
                    // Ensure the frame rate stays around 60 Hz for <= 60 FPS streams
                    if (prefConfig.fps <= 60) {
                        if (candidate >= 63) {
                            continue;
                        }
                    }

                    bestRefreshRate = candidate;
                }
            }

            LimeLog.info("Selected refresh rate: "+bestRefreshRate);
            windowLayoutParams.preferredRefreshRate = bestRefreshRate;
            displayRefreshRate = bestRefreshRate;
            displayModePinned = true;

            // Apply the refresh rate change
            getWindow().setAttributes(windowLayoutParams);
        }

        // Until Marshmallow, we can't ask for a 4K display mode, so we'll
        // need to hint the OS to provide one.
        boolean aspectRatioMatch = false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            // We'll calculate whether we need to scale by aspect ratio. If not, we'll use
            // setFixedSize so we can handle 4K properly. The only known devices that have
            // >= 4K screens have exactly 4K screens, so we'll be able to hit this good path
            // on these devices. On Marshmallow, we can start changing to 4K manually but no
            // 4K devices run 6.0 at the moment.
            Point screenSize = new Point(0, 0);
            display.getSize(screenSize);

            double screenAspectRatio = ((double)screenSize.y) / screenSize.x;
            double streamAspectRatio = ((double)prefConfig.height) / prefConfig.width;
            if (Math.abs(screenAspectRatio - streamAspectRatio) < 0.001) {
                LimeLog.info("Stream has compatible aspect ratio with output display");
                aspectRatioMatch = true;
            }
        }

        sizeSurfaceForStream(aspectRatioMatch);

        // Set the desired refresh rate that will get passed into setFrameRate() later
        desiredRefreshRate = displayRefreshRate;

        if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_TELEVISION) ||
                getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            // TVs may take a few moments to switch refresh rates, and we can probably assume
            // it will be eventually activated.
            // TODO: Improve this
            return displayRefreshRate;
        }
        else {
            // Use the lower of the current refresh rate and the selected refresh rate.
            // The preferred refresh rate may not actually be applied (ex: Battery Saver mode).
            return Math.min(UiHelper.getDisplay(this).getRefreshRate(), displayRefreshRate);
        }
    }

    private void sizeSurfaceForStream(boolean aspectRatioMatch) {
        if (prefConfig.stretchVideo || aspectRatioMatch) {
            // Set the surface to the size of the video
            streamView.getHolder().setFixedSize(prefConfig.width, prefConfig.height);
        }
        else {
            // Set the surface to scale based on the aspect ratio of the stream
            streamView.setDesiredAspectRatio((double)prefConfig.width / (double)prefConfig.height);

            // Size the backing surface to the stream resolution (capped to the physical display mode)
            // so Android TV UI scaling (1080p view bounds on a 4K mode) doesn't clamp Vulkan's
            // swapchain below the stream's resolution. Uses the mode chosen in prepareDisplayForRendering(),
            // which stays in place across a mid-stream resolution change.
            int[] fixedSize = SurfaceSizing.fitStreamToMode(prefConfig.width, prefConfig.height,
                    displayModeWidth, displayModeHeight);
            if (fixedSize != null) {
                LimeLog.info("Stream surface buffer size: "+fixedSize[0]+"x"+fixedSize[1]);
                streamView.getHolder().setFixedSize(fixedSize[0], fixedSize[1]);
            }
        }
    }

    @SuppressLint("InlinedApi")
    private final Runnable hideSystemUi = new Runnable() {
            @Override
            public void run() {
                // TODO: Do we want to use WindowInsetsController here on R+ instead of
                // SYSTEM_UI_FLAG_IMMERSIVE_STICKY? They seem to do the same thing as of S...

                // In multi-window mode on N+, we need to drop our layout flags or we'll
                // be drawing underneath the system UI.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode()) {
                    Game.this.getWindow().getDecorView().setSystemUiVisibility(
                            View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
                }
                else {
                    // Use immersive mode
                    Game.this.getWindow().getDecorView().setSystemUiVisibility(
                            View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                            View.SYSTEM_UI_FLAG_FULLSCREEN |
                            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
                }
            }
    };

    private void hideSystemUi(int delay) {
        Handler h = getWindow().getDecorView().getHandler();
        if (h != null) {
            h.removeCallbacks(hideSystemUi);
            h.postDelayed(hideSystemUi, delay);
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.N)
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode) {
        super.onMultiWindowModeChanged(isInMultiWindowMode);

        // In multi-window, we don't want to use the full-screen layout
        // flag. It will cause us to collide with the system UI.
        // This function will also be called for PiP so we can cover
        // that case here too.
        if (isInMultiWindowMode) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (decoderRenderer != null) {
                decoderRenderer.notifyVideoBackground();
            }
        }
        else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (decoderRenderer != null) {
                decoderRenderer.notifyVideoForeground();
            }
        }

        // Correct the system UI visibility flags
        hideSystemUi(50);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        activeInstances--;

        if (compositorKeepalive != null) {
            compositorKeepalive.release();
        }

        if (steamControllerBle != null) {
            steamControllerBle.stop();
            steamControllerBle = null;
        }
        if (controllerHandler != null) {
            controllerHandler.destroy();
        }
        if (keyboardTranslator != null) {
            InputManager inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
            inputManager.unregisterInputDeviceListener(keyboardTranslator);
        }

        if (lowLatencyWifiLock != null) {
            lowLatencyWifiLock.release();
        }
        if (highPerfWifiLock != null) {
            highPerfWifiLock.release();
        }

        if (connectedToUsbDriverService) {
            // Unbind from the discovery service
            unbindService(usbDriverServiceConnection);
        }

        // Destroy the capture provider
        inputCaptureProvider.destroy();
    }

    /**
     * Whether an input event comes from the Steam Controller's own keyboard/mouse device while the
     * in-app driver (Bluetooth LE or USB) owns that controller. Such events are dropped by the
     * callers: the controller's input already travels on the controller path, and forwarding the
     * lizard-mode mouse as well doubles the pointer motion on the host. Logged once per device and
     * then every {@link #STEAM_CONTROLLER_LIZARD_LOG_EVERY} dropped events, so a log shows whether
     * the firmware's keyboard/mouse emulation came back during a stream.
     */
    private boolean isSteamControllerLizardInput(InputEvent event) {
        // Only while a link is actually set up: without one the controller is the device's
        // keyboard/mouse by design (the driver restores lizard mode when it lets go).
        boolean bleDriver = steamControllerBle != null && steamControllerBle.hasLiveLink();
        // Only while the USB driver has actually claimed a Steam Controller: with the service
        // bound but no claim (USB permission denied, claim failed) the controller's own
        // keyboard/mouse is its only working input and must not be swallowed.
        UsbDriverService.UsbDriverBinder usbBinder = usbDriverBinder;
        boolean usbDriver = connectedToUsbDriverService && usbBinder != null && usbBinder.ownsSteamController();
        if (!bleDriver && !usbDriver) {
            return false;
        }
        InputDevice device = event.getDevice();
        if (device == null) {
            return false;
        }
        boolean match;
        if (device.getVendorId() == STEAM_CONTROLLER_VENDOR_ID) {
            int pid = device.getProductId();
            match = (pid == STEAM_CONTROLLER_PID_BLE && bleDriver)
                    || ((pid == STEAM_CONTROLLER_PID_WIRED || pid == STEAM_CONTROLLER_PID_PUCK) && usbDriver);
        } else {
            // A Bluetooth HID device without a PnP ID reports vendor 0; the name is what the BLE
            // manager pairs on, so it decides here too.
            match = bleDriver && device.getVendorId() == 0
                    && SteamControllerBleManager.looksLikeSteamControllerName(device.getName());
        }
        if (!match) {
            return false;
        }
        steamControllerLizardEventsDropped++;
        if (steamControllerLizardDevicesSeen.add(device.getId())) {
            LimeLog.warning("Steam Controller: dropping keyboard/mouse input from the controller's own HID device '"
                    + device.getName() + "' (" + Integer.toHexString(device.getVendorId()) + ":"
                    + Integer.toHexString(device.getProductId()) + ", sources 0x" + Integer.toHexString(device.getSources())
                    + ") while the in-app driver owns it: the firmware's lizard mode is on");
        } else if (steamControllerLizardEventsDropped % STEAM_CONTROLLER_LIZARD_LOG_EVERY == 0) {
            LimeLog.info("Steam Controller: " + steamControllerLizardEventsDropped
                    + " keyboard/mouse events from the controller's own HID device dropped so far");
        }
        return true;
    }

    /**
     * Logs, once per input device, that this stream forwards the device's pointer motion to the
     * host, with the device's identity and the path the motion takes. See pointerSourcesLogged.
     */
    private void logPointerSourceOnce(MotionEvent event, String path) {
        InputDevice device = event.getDevice();
        int key = device != null ? device.getId() : event.getDeviceId();
        if (!pointerSourcesLogged.add(key)) {
            return;
        }
        String identity = device == null ? "no InputDevice (id " + event.getDeviceId() + ")"
                : "'" + device.getName() + "' (" + Integer.toHexString(device.getVendorId()) + ":"
                + Integer.toHexString(device.getProductId()) + ", sources 0x" + Integer.toHexString(device.getSources()) + ")";
        LimeLog.info("Pointer motion forwarded to the host from " + identity + " as " + path
                + "; event source 0x" + Integer.toHexString(event.getSource()) + ", tool " + event.getToolType(0)
                + "; Steam Controller driver link: BLE " + (steamControllerBle != null && steamControllerBle.hasLiveLink())
                + ", USB " + connectedToUsbDriverService);
    }

    /**
     * The 2026 Steam Controller is not a gamepad to Android; our driver talks to it over GATT, which
     * needs BLUETOOTH_CONNECT on Android 12+. Ask once per stream start when it is missing.
     */
    private void startSteamControllerDriver() {
        if (controllerHandler == null) {
            return;
        }
        if (!SteamControllerBleManager.hasPermission(this)) {
            // Asking on every stream start after a denial just produces a toast each time
            // (Android stops showing the dialog after two denials). Remember the denial;
            // granting the permission in system settings clears it (hasPermission is true then).
            SharedPreferences blePrefs = getSharedPreferences("SteamControllerBle", MODE_PRIVATE);
            if (blePrefs.getBoolean("permission_denied", false)) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                requestPermissions(new String[]{SteamControllerBleManager.requiredPermission()}, REQUEST_STEAM_CONTROLLER_BLUETOOTH);
            }
            return;
        }
        if (steamControllerBle == null) {
            steamControllerBle = new SteamControllerBleManager(this, controllerHandler, prefConfig.steamControllerMotion,
                    prefConfig.steamControllerSplitPads, SteamControllerBleManager.gripsModeFromPref(prefConfig.steamControllerGrips),
                    SteamControllerBleManager.rumbleHoldFromPref(prefConfig.steamControllerRumbleHold),
                    SteamControllerBleManager.rumbleMethodFromPref(prefConfig.steamControllerRumbleMethod),
                    SteamControllerBleManager.hapticBoostFromPref(prefConfig.steamControllerHapticBoost),
                    SteamControllerBleManager.pulseScaleFromPref(prefConfig.steamControllerHapticPulseScale),
                    SteamControllerBleManager.masterGainFromPref(prefConfig.steamControllerHapticMasterGain),
                    prefConfig.steamControllerHapticSelfTest,
                    prefConfig.steamControllerStickRim,
                    prefConfig.steamControllerPadSmoothing);
            steamControllerBle.start();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_STEAM_CONTROLLER_BLUETOOTH) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startSteamControllerDriver();
            } else {
                getSharedPreferences("SteamControllerBle", MODE_PRIVATE).edit().putBoolean("permission_denied", true).apply();
                Toast.makeText(this, R.string.toast_steam_controller_permission, Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onPause() {
        if (isFinishing()) {
            // Stop any further input device notifications before we lose focus (and pointer capture)
            if (controllerHandler != null) {
                controllerHandler.stop();
            }

            // Ungrab input to prevent further input device notifications
            setInputGrabState(false);

            // Withdraw the display mode request now rather than when the window goes. Android
            // ignores it while the window animates out but honours it again from then until the
            // window is hidden, so a TV whose home screen runs in another mode went 59.94 -> 60
            // -> 59.94 on the way out, freezing the screen for about 0.6 s each time (Shield TV).
            WindowManager.LayoutParams windowLayoutParams = getWindow().getAttributes();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && windowLayoutParams.preferredDisplayModeId != 0) {
                windowLayoutParams.preferredDisplayModeId = 0;
                getWindow().setAttributes(windowLayoutParams);
            }
        }

        super.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();

        activityStarted = true;
        updateCompositorKeepalive();
    }

    @Override
    protected void onStop() {
        activityStarted = false;
        updateCompositorKeepalive();

        super.onStop();

        SpinnerDialog.closeDialogs(this);
        Dialog.closeDialogs();
        dismissGameMenu();

        if (virtualController != null) {
            virtualController.hide();
        }

        if (conn != null) {
            int videoFormat = decoderRenderer.getActiveVideoFormat();

            displayedFailureDialog = true;
            stopConnection();

            if (prefConfig.enableLatencyToast) {
                int averageEndToEndLat = decoderRenderer.getAverageEndToEndLatency();
                int averageDecoderLat = decoderRenderer.getAverageDecoderLatency();
                String message = null;
                if (averageEndToEndLat > 0) {
                    message = getResources().getString(R.string.conn_client_latency)+" "+averageEndToEndLat+" ms";
                    if (averageDecoderLat > 0) {
                        message += " ("+getResources().getString(R.string.conn_client_latency_hw)+" "+averageDecoderLat+" ms)";
                    }
                }
                else if (averageDecoderLat > 0) {
                    message = getResources().getString(R.string.conn_hardware_latency)+" "+averageDecoderLat+" ms";
                }

                // Add the video codec to the post-stream toast
                if (message != null) {
                    message += " [";

                    if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_H264) != 0) {
                        message += "H.264";
                    }
                    else if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_H265) != 0) {
                        message += "HEVC";
                    }
                    else if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_AV1) != 0) {
                        message += "AV1";
                    }
                    else {
                        message += "UNKNOWN";
                    }

                    if ((videoFormat & MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0) {
                        message += " HDR";
                    }

                    message += "]";
                }

                if (message != null) {
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                }
            }

            // Clear the tombstone count if we terminated normally
            if (!reportedCrash && tombstonePrefs.getInt("CrashCount", 0) != 0) {
                tombstonePrefs.edit()
                        .putInt("CrashCount", 0)
                        .putInt("LastNotifiedCrashCount", 0)
                        .apply();
            }
        }

        finish();
    }

    private void setInputGrabState(boolean grab) {
        if (!grab) {
            cancelMouseMiddleButtonFallback();
        }

        // Grab/ungrab the mouse cursor
        if (grab && !isFinishing() && !isDestroyed()) {
            inputCaptureProvider.enableCapture();

            // Enabling capture may hide the cursor again, so
            // we will need to show it again.
            if (cursorVisible) {
                inputCaptureProvider.showCursor();
            }
        }
        else {
            controllerHandler.releaseSystemTouchpads();
            inputCaptureProvider.disableCapture();
        }

        // Grab/ungrab system keyboard shortcuts
        setMetaKeyCaptureState(grab);

        grabbedInput = grab;
    }

    private final Runnable toggleGrab = new Runnable() {
        @Override
        public void run() {
            setInputGrabState(!grabbedInput);
        }
    };

    // Returns true if the key stroke was consumed
    private boolean handleSpecialKeys(int androidKeyCode, boolean down) {
        int modifierMask = 0;
        int nonModifierKeyCode = KeyEvent.KEYCODE_UNKNOWN;

        if (androidKeyCode == KeyEvent.KEYCODE_CTRL_LEFT ||
            androidKeyCode == KeyEvent.KEYCODE_CTRL_RIGHT) {
            modifierMask = KeyboardPacket.MODIFIER_CTRL;
        }
        else if (androidKeyCode == KeyEvent.KEYCODE_SHIFT_LEFT ||
                 androidKeyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            modifierMask = KeyboardPacket.MODIFIER_SHIFT;
        }
        else if (androidKeyCode == KeyEvent.KEYCODE_ALT_LEFT ||
                 androidKeyCode == KeyEvent.KEYCODE_ALT_RIGHT) {
            modifierMask = KeyboardPacket.MODIFIER_ALT;
        }
        else if (androidKeyCode == KeyEvent.KEYCODE_META_LEFT ||
                androidKeyCode == KeyEvent.KEYCODE_META_RIGHT) {
            modifierMask = KeyboardPacket.MODIFIER_META;
        }
        else {
            nonModifierKeyCode = androidKeyCode;
        }

        if (down) {
            this.modifierFlags |= modifierMask;
        }
        else {
            this.modifierFlags &= ~modifierMask;
        }

        // Handle the special combos on the key up
        if (waitingForAllModifiersUp || specialKeyCode != KeyEvent.KEYCODE_UNKNOWN) {
            if (specialKeyCode == androidKeyCode) {
                // If this is a key up for the special key itself, eat that because the host never saw the original key down
                return true;
            }
            else if (modifierFlags != 0) {
                // While we're waiting for modifiers to come up, eat all key downs and allow all key ups to pass
                return down;
            }
            else {
                // When all modifiers are up, perform the special action
                switch (specialKeyCode) {
                    // Toggle input grab
                    case KeyEvent.KEYCODE_Z:
                        Handler h = getWindow().getDecorView().getHandler();
                        if (h != null) {
                            h.postDelayed(toggleGrab, 250);
                        }
                        break;

                    // Quit
                    case KeyEvent.KEYCODE_Q:
                        finish();
                        break;

                    // Vibeshine runtime bitrate up/down
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        hostRuntimeControl.stepBitrate(specialKeyCode == KeyEvent.KEYCODE_DPAD_UP);
                        break;

                    // Toggle cursor visibility
                    case KeyEvent.KEYCODE_C:
                        if (!grabbedInput) {
                            inputCaptureProvider.enableCapture();
                            grabbedInput = true;
                        }
                        cursorVisible = !cursorVisible;
                        if (cursorVisible) {
                            inputCaptureProvider.showCursor();
                        } else {
                            inputCaptureProvider.hideCursor();
                        }
                        break;

                    default:
                        break;
                }

                // Reset special key state
                specialKeyCode = KeyEvent.KEYCODE_UNKNOWN;
                waitingForAllModifiersUp = false;
            }
        }
        // Check if Ctrl+Alt+Shift is down when a non-modifier key is pressed
        else if ((modifierFlags & (KeyboardPacket.MODIFIER_CTRL | KeyboardPacket.MODIFIER_ALT | KeyboardPacket.MODIFIER_SHIFT)) ==
                (KeyboardPacket.MODIFIER_CTRL | KeyboardPacket.MODIFIER_ALT | KeyboardPacket.MODIFIER_SHIFT) &&
                (down && nonModifierKeyCode != KeyEvent.KEYCODE_UNKNOWN)) {
            switch (androidKeyCode) {
                case KeyEvent.KEYCODE_Z:
                case KeyEvent.KEYCODE_Q:
                case KeyEvent.KEYCODE_C:
                    // Remember that a special key combo was activated, so we can consume all key
                    // events until the modifiers come up
                    specialKeyCode = androidKeyCode;
                    waitingForAllModifiersUp = true;
                    return true;

                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    // Only consumed when the host supports runtime bitrate changes
                    if (hostRuntimeControl != null && hostRuntimeControl.isRuntimeBitrateSupported()) {
                        specialKeyCode = androidKeyCode;
                        waitingForAllModifiersUp = true;
                        return true;
                    }
                    return false;

                default:
                    // This isn't a special combo that we consume on the client side
                    return false;
            }
        }

        // Not a special combo
        return false;
    }

    // We cannot simply use modifierFlags for all key event processing, because
    // some IMEs will not generate real key events for pressing Shift. Instead
    // they will simply send key events with isShiftPressed() returning true,
    // and we will need to send the modifier flag ourselves.
    private byte getModifierState(KeyEvent event) {
        // Start with the global modifier state to ensure we cover the case
        // detailed in https://github.com/moonlight-stream/moonlight-android/issues/840
        byte modifier = getModifierState();
        if (event.isShiftPressed()) {
            modifier |= KeyboardPacket.MODIFIER_SHIFT;
        }
        if (event.isCtrlPressed()) {
            modifier |= KeyboardPacket.MODIFIER_CTRL;
        }
        if (event.isAltPressed()) {
            modifier |= KeyboardPacket.MODIFIER_ALT;
        }
        if (event.isMetaPressed()) {
            modifier |= KeyboardPacket.MODIFIER_META;
        }
        return applyKeySpecificModifiers(event.getKeyCode(), modifier);
    }

    private byte getModifierState(int keyCode) {
        return applyKeySpecificModifiers(keyCode, getModifierState());
    }

    private byte applyKeySpecificModifiers(int keyCode, byte modifier) {
        if (keyCode == KeyEvent.KEYCODE_PLUS) {
            // The host protocol has a single US =/+ virtual key, so Android's semantic plus key needs Shift.
            modifier |= KeyboardPacket.MODIFIER_SHIFT;
        }
        return modifier;
    }

    private byte getModifierState() {
        return (byte) modifierFlags;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        return handleKeyDown(event) || super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean handleKeyDown(KeyEvent event) {
        if (isSteamControllerLizardInput(event)) {
            return true;
        }

        // Pass-through virtual navigation keys
        if ((event.getFlags() & KeyEvent.FLAG_VIRTUAL_HARD_KEY) != 0) {
            return false;
        }

        // Handle a synthetic back button event that some Android OS versions
        // create as a result of a right-click. This event WILL repeat if
        // the right mouse button is held down, so we ignore those.
        int eventSource = event.getSource();
        if ((eventSource == InputDevice.SOURCE_MOUSE ||
                eventSource == InputDevice.SOURCE_MOUSE_RELATIVE) &&
                event.getKeyCode() == KeyEvent.KEYCODE_BACK) {

            // Send the right mouse button event if mouse back and forward
            // are disabled. If they are enabled, handleMotionEvent() will take
            // care of this.
            if (!prefConfig.mouseNavButtons) {
                if (conn != null) {
                    conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT);
                }
            }

            // Always return true, otherwise the back press will be propagated
            // up to the parent and finish the activity.
            return true;
        }

        boolean handled = false;

        if (ControllerHandler.isGameControllerDevice(event.getDevice())) {
            // Always try the controller handler first, unless it's an alphanumeric keyboard device.
            // Otherwise, controller handler will eat keyboard d-pad events.
            if (controllerHandler != null) {
                handled = controllerHandler.handleButtonDown(event);
            }
        }

        // Try the keyboard handler if it wasn't handled as a game controller
        if (!handled) {
            // Let this method take duplicate key down events
            if (handleSpecialKeys(event.getKeyCode(), true)) {
                return true;
            }

            // Pass through keyboard input if we're not grabbing
            if (!grabbedInput) {
                return false;
            }

            // We'll send it as a raw key event if we have a key mapping, otherwise we'll send it
            // as UTF-8 text (if it's a printable character).
            short translated = keyboardTranslator.translate(event.getKeyCode(), event.getDeviceId());
            if (translated == 0) {
                // Make sure it has a valid Unicode representation and it's not a dead character
                // (which we don't support). If those are true, we can send it as UTF-8 text.
                //
                // NB: We need to be sure this happens before the getRepeatCount() check because
                // UTF-8 events don't auto-repeat on the host side.
                int unicodeChar = event.getUnicodeChar();
                if ((unicodeChar & KeyCharacterMap.COMBINING_ACCENT) == 0 && (unicodeChar & KeyCharacterMap.COMBINING_ACCENT_MASK) != 0) {
                    conn.sendUtf8Text(""+(char)unicodeChar);
                    return true;
                }

                return false;
            }

            // Eat repeat down events
            if (event.getRepeatCount() > 0) {
                return true;
            }

            conn.sendKeyboardInput(translated, KeyboardPacket.KEY_DOWN, getModifierState(event),
                    keyboardTranslator.hasNormalizedMapping(event.getKeyCode(), event.getDeviceId()) ? 0 : MoonBridge.SS_KBE_FLAG_NON_NORMALIZED);
        }

        return true;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        return handleKeyUp(event) || super.onKeyUp(keyCode, event);
    }

    @Override
    public boolean handleKeyUp(KeyEvent event) {
        if (isSteamControllerLizardInput(event)) {
            return true;
        }

        // Pass-through virtual navigation keys
        if ((event.getFlags() & KeyEvent.FLAG_VIRTUAL_HARD_KEY) != 0) {
            return false;
        }

        // Handle a synthetic back button event that some Android OS versions
        // create as a result of a right-click.
        int eventSource = event.getSource();
        if ((eventSource == InputDevice.SOURCE_MOUSE ||
                eventSource == InputDevice.SOURCE_MOUSE_RELATIVE) &&
                event.getKeyCode() == KeyEvent.KEYCODE_BACK) {

            // Send the right mouse button event if mouse back and forward
            // are disabled. If they are enabled, handleMotionEvent() will take
            // care of this.
            if (!prefConfig.mouseNavButtons) {
                if (conn != null) {
                    conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT);
                }
            }

            // Always return true, otherwise the back press will be propagated
            // up to the parent and finish the activity.
            return true;
        }

        boolean handled = false;
        if (ControllerHandler.isGameControllerDevice(event.getDevice())) {
            // Always try the controller handler first, unless it's an alphanumeric keyboard device.
            // Otherwise, controller handler will eat keyboard d-pad events.
            if (controllerHandler != null) {
                handled = controllerHandler.handleButtonUp(event);
            }
        }

        // Try the keyboard handler if it wasn't handled as a game controller
        if (!handled) {
            if (handleSpecialKeys(event.getKeyCode(), false)) {
                return true;
            }

            // Pass through keyboard input if we're not grabbing
            if (!grabbedInput) {
                return false;
            }

            short translated = keyboardTranslator.translate(event.getKeyCode(), event.getDeviceId());
            if (translated == 0) {
                // If we sent this event as UTF-8 on key down, also report that it was handled
                // when we get the key up event for it.
                int unicodeChar = event.getUnicodeChar();
                return (unicodeChar & KeyCharacterMap.COMBINING_ACCENT) == 0 && (unicodeChar & KeyCharacterMap.COMBINING_ACCENT_MASK) != 0;
            }

            conn.sendKeyboardInput(translated, KeyboardPacket.KEY_UP, getModifierState(event),
                    keyboardTranslator.hasNormalizedMapping(event.getKeyCode(), event.getDeviceId()) ? 0 : MoonBridge.SS_KBE_FLAG_NON_NORMALIZED);
        }

        return true;
    }

    @Override
    public boolean onKeyMultiple(int keyCode, int repeatCount, KeyEvent event) {
        return handleKeyMultiple(event) || super.onKeyMultiple(keyCode, repeatCount, event);
    }

    private boolean handleKeyMultiple(KeyEvent event) {
        if (isSteamControllerLizardInput(event)) {
            return true;
        }

        // We can receive keys from a software keyboard that don't correspond to any existing
        // KEYCODE value. Android will give those to us as an ACTION_MULTIPLE KeyEvent.
        //
        // Despite the fact that the Android docs say this is unused since API level 29, these
        // events are still sent as of Android 13 for the above case.
        //
        // For other cases of ACTION_MULTIPLE, we will not report those as handled so hopefully
        // they will be passed to us again as regular singular key events.
        if (event.getKeyCode() != KeyEvent.KEYCODE_UNKNOWN || event.getCharacters() == null) {
            return false;
        }

        conn.sendUtf8Text(event.getCharacters());
        return true;
    }

    private TouchContext getTouchContext(int actionIndex)
    {
        if (actionIndex < touchContextMap.length) {
            return touchContextMap[actionIndex];
        }
        else {
            return null;
        }
    }

    @Override
    public void toggleKeyboard() {
        LimeLog.info("Toggling keyboard overlay");
        InputMethodManager inputManager = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        inputManager.toggleSoftInput(0, 0);
    }

    private byte getLiTouchTypeFromEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                return MoonBridge.LI_TOUCH_EVENT_DOWN;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if ((event.getFlags() & MotionEvent.FLAG_CANCELED) != 0) {
                    return MoonBridge.LI_TOUCH_EVENT_CANCEL;
                }
                else {
                    return MoonBridge.LI_TOUCH_EVENT_UP;
                }

            case MotionEvent.ACTION_MOVE:
                return MoonBridge.LI_TOUCH_EVENT_MOVE;

            case MotionEvent.ACTION_CANCEL:
                // ACTION_CANCEL applies to *all* pointers in the gesture, so it maps to CANCEL_ALL
                // rather than CANCEL. For a single pointer cancellation, that's indicated via
                // FLAG_CANCELED on a ACTION_POINTER_UP.
                // https://developer.android.com/develop/ui/views/touch-and-input/gestures/multi
                return MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL;

            case MotionEvent.ACTION_HOVER_ENTER:
            case MotionEvent.ACTION_HOVER_MOVE:
                return MoonBridge.LI_TOUCH_EVENT_HOVER;

            case MotionEvent.ACTION_HOVER_EXIT:
                return MoonBridge.LI_TOUCH_EVENT_HOVER_LEAVE;

            case MotionEvent.ACTION_BUTTON_PRESS:
            case MotionEvent.ACTION_BUTTON_RELEASE:
                return MoonBridge.LI_TOUCH_EVENT_BUTTON_ONLY;

            default:
               return -1;
        }
    }

    private float[] getStreamViewRelativeNormalizedXY(View view, MotionEvent event, int pointerIndex) {
        float normalizedX = event.getX(pointerIndex);
        float normalizedY = event.getY(pointerIndex);

        // For the containing background view, we must subtract the origin
        // of the StreamView to get video-relative coordinates.
        if (view != streamView) {
            normalizedX -= streamView.getX();
            normalizedY -= streamView.getY();
        }

        normalizedX = Math.max(normalizedX, 0.0f);
        normalizedY = Math.max(normalizedY, 0.0f);

        normalizedX = Math.min(normalizedX, streamView.getWidth());
        normalizedY = Math.min(normalizedY, streamView.getHeight());

        normalizedX /= streamView.getWidth();
        normalizedY /= streamView.getHeight();

        return new float[] { normalizedX, normalizedY };
    }

    private static float normalizeValueInRange(float value, InputDevice.MotionRange range) {
        return (value - range.getMin()) / range.getRange();
    }

    private static float getPressureOrDistance(MotionEvent event, int pointerIndex) {
        InputDevice dev = event.getDevice();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_HOVER_ENTER:
            case MotionEvent.ACTION_HOVER_MOVE:
            case MotionEvent.ACTION_HOVER_EXIT:
                // Hover events report distance
                if (dev != null) {
                    InputDevice.MotionRange distanceRange = dev.getMotionRange(MotionEvent.AXIS_DISTANCE, event.getSource());
                    if (distanceRange != null) {
                        return normalizeValueInRange(event.getAxisValue(MotionEvent.AXIS_DISTANCE, pointerIndex), distanceRange);
                    }
                }
                return 0.0f;

            default:
                // Other events report pressure
                return event.getPressure(pointerIndex);
        }
    }

    private static short getRotationDegrees(MotionEvent event, int pointerIndex) {
        InputDevice dev = event.getDevice();
        if (dev != null) {
            if (dev.getMotionRange(MotionEvent.AXIS_ORIENTATION, event.getSource()) != null) {
                short rotationDegrees = (short) Math.toDegrees(event.getOrientation(pointerIndex));
                if (rotationDegrees < 0) {
                    rotationDegrees += 360;
                }
                return rotationDegrees;
            }
        }
        return MoonBridge.LI_ROT_UNKNOWN;
    }

    private static float[] polarToCartesian(float r, float theta) {
        return new float[] { (float)(r * Math.cos(theta)), (float)(r * Math.sin(theta)) };
    }

    private static float cartesianToR(float[] point) {
        return (float)Math.sqrt(Math.pow(point[0], 2) + Math.pow(point[1], 2));
    }

    private float[] getStreamViewNormalizedContactArea(MotionEvent event, int pointerIndex) {
        float orientation;

        // If the orientation is unknown, we'll just assume it's at a 45 degree angle and scale it by
        // X and Y scaling factors evenly.
        if (event.getDevice() == null || event.getDevice().getMotionRange(MotionEvent.AXIS_ORIENTATION, event.getSource()) == null) {
            orientation = (float)(Math.PI / 4);
        }
        else {
            orientation = event.getOrientation(pointerIndex);
        }

        float contactAreaMajor, contactAreaMinor;
        switch (event.getActionMasked()) {
            // Hover events report the tool size
            case MotionEvent.ACTION_HOVER_ENTER:
            case MotionEvent.ACTION_HOVER_MOVE:
            case MotionEvent.ACTION_HOVER_EXIT:
                contactAreaMajor = event.getToolMajor(pointerIndex);
                contactAreaMinor = event.getToolMinor(pointerIndex);
                break;

            // Other events report contact area
            default:
                contactAreaMajor = event.getTouchMajor(pointerIndex);
                contactAreaMinor = event.getTouchMinor(pointerIndex);
                break;
        }

        // The contact area major axis is parallel to the orientation, so we simply convert
        // polar to cartesian coordinates using the orientation as theta.
        float[] contactAreaMajorCartesian = polarToCartesian(contactAreaMajor, orientation);

        // The contact area minor axis is perpendicular to the contact area major axis (and thus
        // the orientation), so rotate the orientation angle by 90 degrees.
        float[] contactAreaMinorCartesian = polarToCartesian(contactAreaMinor, (float)(orientation + (Math.PI / 2)));

        // Normalize the contact area to the stream view size
        contactAreaMajorCartesian[0] = Math.min(Math.abs(contactAreaMajorCartesian[0]), streamView.getWidth()) / streamView.getWidth();
        contactAreaMinorCartesian[0] = Math.min(Math.abs(contactAreaMinorCartesian[0]), streamView.getWidth()) / streamView.getWidth();
        contactAreaMajorCartesian[1] = Math.min(Math.abs(contactAreaMajorCartesian[1]), streamView.getHeight()) / streamView.getHeight();
        contactAreaMinorCartesian[1] = Math.min(Math.abs(contactAreaMinorCartesian[1]), streamView.getHeight()) / streamView.getHeight();

        // Convert the normalized values back into polar coordinates
        return new float[] { cartesianToR(contactAreaMajorCartesian), cartesianToR(contactAreaMinorCartesian) };
    }

    private boolean sendPenEventForPointer(View view, MotionEvent event, byte eventType, byte toolType, int pointerIndex) {
        byte penButtons = 0;
        if ((event.getButtonState() & MotionEvent.BUTTON_STYLUS_PRIMARY) != 0) {
            penButtons |= MoonBridge.LI_PEN_BUTTON_PRIMARY;
        }
        if ((event.getButtonState() & MotionEvent.BUTTON_STYLUS_SECONDARY) != 0) {
            penButtons |= MoonBridge.LI_PEN_BUTTON_SECONDARY;
        }

        byte tiltDegrees = MoonBridge.LI_TILT_UNKNOWN;
        InputDevice dev = event.getDevice();
        if (dev != null) {
            if (dev.getMotionRange(MotionEvent.AXIS_TILT, event.getSource()) != null) {
                tiltDegrees = (byte)Math.toDegrees(event.getAxisValue(MotionEvent.AXIS_TILT, pointerIndex));
            }
        }

        float[] normalizedCoords = getStreamViewRelativeNormalizedXY(view, event, pointerIndex);
        float[] normalizedContactArea = getStreamViewNormalizedContactArea(event, pointerIndex);
        return conn.sendPenEvent(eventType, toolType, penButtons,
                normalizedCoords[0], normalizedCoords[1],
                getPressureOrDistance(event, pointerIndex),
                normalizedContactArea[0], normalizedContactArea[1],
                getRotationDegrees(event, pointerIndex), tiltDegrees) != MoonBridge.LI_ERR_UNSUPPORTED;
    }

    private static byte convertToolTypeToStylusToolType(MotionEvent event, int pointerIndex) {
        switch (event.getToolType(pointerIndex)) {
            case MotionEvent.TOOL_TYPE_ERASER:
                return MoonBridge.LI_TOOL_TYPE_ERASER;
            case MotionEvent.TOOL_TYPE_STYLUS:
                return MoonBridge.LI_TOOL_TYPE_PEN;
            default:
                return MoonBridge.LI_TOOL_TYPE_UNKNOWN;
        }
    }

    private boolean trySendPenEvent(View view, MotionEvent event) {
        byte eventType = getLiTouchTypeFromEvent(event);
        if (eventType < 0) {
            return false;
        }

        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            // Move events may impact all active pointers
            boolean handledStylusEvent = false;
            for (int i = 0; i < event.getPointerCount(); i++) {
                byte toolType = convertToolTypeToStylusToolType(event, i);
                if (toolType == MoonBridge.LI_TOOL_TYPE_UNKNOWN) {
                    // Not a stylus pointer, so skip it
                    continue;
                }
                else {
                    // This pointer is a stylus, so we'll report that we handled this event
                    handledStylusEvent = true;
                }

                if (!sendPenEventForPointer(view, event, eventType, toolType, i)) {
                    // Pen events aren't supported by the host
                    return false;
                }
            }
            return handledStylusEvent;
        }
        else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            // Cancel impacts all active pointers
            return conn.sendPenEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, MoonBridge.LI_TOOL_TYPE_UNKNOWN, (byte)0,
                    0, 0, 0, 0, 0,
                    MoonBridge.LI_ROT_UNKNOWN, MoonBridge.LI_TILT_UNKNOWN) != MoonBridge.LI_ERR_UNSUPPORTED;
        }
        else {
            // Up, Down, and Hover events are specific to the action index
            byte toolType = convertToolTypeToStylusToolType(event, event.getActionIndex());
            if (toolType == MoonBridge.LI_TOOL_TYPE_UNKNOWN) {
                // Not a stylus event
                return false;
            }
            return sendPenEventForPointer(view, event, eventType, toolType, event.getActionIndex());
        }
    }

    private boolean sendTouchEventForPointer(View view, MotionEvent event, byte eventType, int pointerIndex) {
        float[] normalizedCoords = getStreamViewRelativeNormalizedXY(view, event, pointerIndex);
        float[] normalizedContactArea = getStreamViewNormalizedContactArea(event, pointerIndex);
        return conn.sendTouchEvent(eventType, event.getPointerId(pointerIndex),
                normalizedCoords[0], normalizedCoords[1],
                getPressureOrDistance(event, pointerIndex),
                normalizedContactArea[0], normalizedContactArea[1],
                getRotationDegrees(event, pointerIndex)) != MoonBridge.LI_ERR_UNSUPPORTED;
    }

    private boolean trySendTouchEvent(View view, MotionEvent event) {
        byte eventType = getLiTouchTypeFromEvent(event);
        if (eventType < 0) {
            return false;
        }

        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            // Move events may impact all active pointers
            for (int i = 0; i < event.getPointerCount(); i++) {
                if (!sendTouchEventForPointer(view, event, eventType, i)) {
                    return false;
                }
            }
            return true;
        }
        else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            // Cancel impacts all active pointers
            return conn.sendTouchEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0,
                    0, 0, 0, 0, 0,
                    MoonBridge.LI_ROT_UNKNOWN) != MoonBridge.LI_ERR_UNSUPPORTED;
        }
        else {
            // Up, Down, and Hover events are specific to the action index
            return sendTouchEventForPointer(view, event, eventType, event.getActionIndex());
        }
    }

    // Returns true if the event was consumed
    // NB: View is only present if called from a view callback
    private boolean handleMotionEvent(View view, MotionEvent event) {
        // Pass through mouse/touch/joystick input if we're not grabbing
        if (!grabbedInput) {
            return false;
        }

        if (isSteamControllerLizardInput(event)) {
            return true;
        }

        int eventSource = event.getSource();
        int deviceSources = event.getDevice() != null ? event.getDevice().getSources() : 0;
        if ((eventSource & InputDevice.SOURCE_CLASS_JOYSTICK) != 0) {
            if (controllerHandler.handleMotionEvent(event)) {
                return true;
            }
        }
        else if ((deviceSources & InputDevice.SOURCE_CLASS_JOYSTICK) != 0 && controllerHandler.tryHandleTouchpadEvent(event)) {
            return true;
        }
        else if ((eventSource & InputDevice.SOURCE_CLASS_POINTER) != 0 ||
                 (eventSource & InputDevice.SOURCE_CLASS_POSITION) != 0 ||
                 eventSource == InputDevice.SOURCE_MOUSE_RELATIVE)
        {
            // This case is for mice and non-finger touch devices
            if (eventSource == InputDevice.SOURCE_MOUSE ||
                    (eventSource & InputDevice.SOURCE_CLASS_POSITION) != 0 || // SOURCE_TOUCHPAD
                    eventSource == InputDevice.SOURCE_MOUSE_RELATIVE ||
                    (event.getPointerCount() >= 1 &&
                            (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE ||
                                    event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS ||
                                    event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER)) ||
                    eventSource == 12290) // 12290 = Samsung DeX mode desktop mouse
            {
                int buttonState = event.getButtonState();

                // The DeX touchpad on the Fold 4 sends proper right click events using BUTTON_SECONDARY,
                // but doesn't send BUTTON_PRIMARY for a regular click. Instead it sends ACTION_DOWN/UP,
                // so we need to fix that up to look like a sane input event to process it correctly.
                if (eventSource == 12290) {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        buttonState |= MotionEvent.BUTTON_PRIMARY;
                    }
                    else if (event.getAction() == MotionEvent.ACTION_UP) {
                        buttonState &= ~MotionEvent.BUTTON_PRIMARY;
                    }
                    else {
                        // We may be faking the primary button down from a previous event,
                        // so be sure to add that bit back into the button state.
                        buttonState |= (lastButtonState & MotionEvent.BUTTON_PRIMARY);
                    }
                }

                // Ignore mouse input if we're not capturing from our input source
                if (!inputCaptureProvider.isCapturingActive()) {
                    // We return true here because otherwise the events may end up causing
                    // Android to synthesize d-pad events.
                    return true;
                }

                // Some mice report the middle button only through ACTION_BUTTON_PRESS/RELEASE
                // with getActionButton() == BUTTON_TERTIARY and never set it in getButtonState().
                int action = event.getActionMasked();
                int actionButton = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                        (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) ?
                        event.getActionButton() : 0;
                buttonState = mouseMiddleButtonState.normalize(event.getDeviceId(), action, actionButton, buttonState);
                int changedButtons = buttonState ^ lastButtonState;

                // Always update the position before sending any button events. If we're
                // dealing with a stylus without hover support, our position might be
                // significantly different than before.
                if (inputCaptureProvider.eventHasRelativeMouseAxes(event)) {
                    // Send the deltas straight from the motion event
                    short deltaX = (short)inputCaptureProvider.getRelativeAxisX(event);
                    short deltaY = (short)inputCaptureProvider.getRelativeAxisY(event);

                    if (deltaX != 0 || deltaY != 0) {
                        if (prefConfig.absoluteMouseMode) {
                            // NB: view may be null, but we can unconditionally use streamView because we don't need to adjust
                            // relative axis deltas for the position of the streamView within the parent's coordinate system.
                            logPointerSourceOnce(event, "relative deltas as an absolute position");
                            conn.sendMouseMoveAsMousePosition(deltaX, deltaY, (short)streamView.getWidth(), (short)streamView.getHeight());
                        }
                        else {
                            logPointerSourceOnce(event, "relative mouse deltas");
                            conn.sendMouseMove(deltaX, deltaY);
                        }
                    }
                }
                else if ((eventSource & InputDevice.SOURCE_CLASS_POSITION) != 0) {
                    // If this input device is not associated with the view itself (like a trackpad),
                    // we'll convert the device-specific coordinates to use to send the cursor position.
                    // This really isn't ideal but it's probably better than nothing.
                    //
                    // Trackpad on newer versions of Android (Oreo and later) should be caught by the
                    // relative axes case above. If we get here, we're on an older version that doesn't
                    // support pointer capture.
                    InputDevice device = event.getDevice();
                    if (device != null) {
                        InputDevice.MotionRange xRange = device.getMotionRange(MotionEvent.AXIS_X, eventSource);
                        InputDevice.MotionRange yRange = device.getMotionRange(MotionEvent.AXIS_Y, eventSource);

                        // All touchpads coordinate planes should start at (0, 0)
                        if (xRange != null && yRange != null && xRange.getMin() == 0 && yRange.getMin() == 0) {
                            int xMax = (int)xRange.getMax();
                            int yMax = (int)yRange.getMax();

                            // Touchpads must be smaller than (65535, 65535)
                            if (xMax <= Short.MAX_VALUE && yMax <= Short.MAX_VALUE) {
                                logPointerSourceOnce(event, "touchpad coordinates as an absolute position");
                                conn.sendMousePosition((short)event.getX(), (short)event.getY(),
                                                       (short)xMax, (short)yMax);
                            }
                        }
                    }
                }
                else if (view != null && trySendPenEvent(view, event)) {
                    // If our host supports pen events, send it directly
                    return true;
                }
                else if (view != null) {
                    // Otherwise send absolute position based on the view for SOURCE_CLASS_POINTER
                    updateMousePosition(view, event);
                }

                if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
                    // Send the vertical scroll packet
                    conn.sendMouseHighResScroll((short)(event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120));
                    conn.sendMouseHighResHScroll((short)(event.getAxisValue(MotionEvent.AXIS_HSCROLL) * 120));
                }

                if ((changedButtons & MotionEvent.BUTTON_PRIMARY) != 0) {
                    if ((buttonState & MotionEvent.BUTTON_PRIMARY) != 0) {
                        conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT);
                    }
                    else {
                        conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);
                    }
                }

                // Mouse secondary or stylus primary is right click (stylus down is left click)
                if ((changedButtons & (MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_STYLUS_PRIMARY)) != 0) {
                    if ((buttonState & (MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_STYLUS_PRIMARY)) != 0) {
                        conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT);
                    }
                    else {
                        conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT);
                    }
                }

                // Mouse tertiary or stylus secondary is middle click. Compare the combined state
                // so a release of one of them while the other is held doesn't release the button.
                int middleButtonMask = MotionEvent.BUTTON_TERTIARY | MotionEvent.BUTTON_STYLUS_SECONDARY;
                boolean middlePressed = (buttonState & middleButtonMask) != 0;
                if (middlePressed != ((lastButtonState & middleButtonMask) != 0)) {
                    if (middlePressed) {
                        conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_MIDDLE);
                    }
                    else {
                        conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_MIDDLE);
                    }
                }

                if (prefConfig.mouseNavButtons) {
                    if ((changedButtons & MotionEvent.BUTTON_BACK) != 0) {
                        if ((buttonState & MotionEvent.BUTTON_BACK) != 0) {
                            conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_X1);
                        }
                        else {
                            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_X1);
                        }
                    }

                    if ((changedButtons & MotionEvent.BUTTON_FORWARD) != 0) {
                        if ((buttonState & MotionEvent.BUTTON_FORWARD) != 0) {
                            conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_X2);
                        }
                        else {
                            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_X2);
                        }
                    }
                }

                // Handle stylus presses
                if (event.getPointerCount() == 1 && event.getActionIndex() == 0) {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
                            lastAbsTouchDownTime = event.getEventTime();
                            lastAbsTouchDownX = event.getX(0);
                            lastAbsTouchDownY = event.getY(0);

                            // Stylus is left click
                            conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT);
                        } else if (event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER) {
                            lastAbsTouchDownTime = event.getEventTime();
                            lastAbsTouchDownX = event.getX(0);
                            lastAbsTouchDownY = event.getY(0);

                            // Eraser is right click
                            conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT);
                        }
                    }
                    else if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
                            lastAbsTouchUpTime = event.getEventTime();
                            lastAbsTouchUpX = event.getX(0);
                            lastAbsTouchUpY = event.getY(0);

                            // Stylus is left click
                            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);
                        } else if (event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER) {
                            lastAbsTouchUpTime = event.getEventTime();
                            lastAbsTouchUpX = event.getX(0);
                            lastAbsTouchUpY = event.getY(0);

                            // Eraser is right click
                            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT);
                        }
                    }
                }

                lastButtonState = buttonState;
            }
            // This case is for fingers
            else
            {
                if (virtualController != null &&
                        (virtualController.getControllerMode() == VirtualController.ControllerMode.MoveButtons ||
                         virtualController.getControllerMode() == VirtualController.ControllerMode.ResizeButtons)) {
                    // Ignore presses when the virtual controller is being configured
                    return true;
                }

                // If this is the parent view, we'll offset our coordinates to appear as if they
                // are relative to the StreamView like our StreamView touch events are.
                float xOffset, yOffset;
                if (view != streamView && !prefConfig.touchscreenTrackpad) {
                    xOffset = -streamView.getX();
                    yOffset = -streamView.getY();
                }
                else {
                    xOffset = 0.f;
                    yOffset = 0.f;
                }

                int actionIndex = event.getActionIndex();

                int eventX = (int)(event.getX(actionIndex) + xOffset);
                int eventY = (int)(event.getY(actionIndex) + yOffset);

                // Special handling for 3 finger gesture
                if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN &&
                        event.getPointerCount() == 3) {
                    // Three fingers down
                    threeFingerDownTime = event.getEventTime();

                    // Cancel the first and second touches to avoid
                    // erroneous events
                    for (TouchContext aTouchContext : touchContextMap) {
                        aTouchContext.cancelTouch();
                    }

                    return true;
                }

                // TODO: Re-enable native touch when have a better solution for handling
                // cancelled touches from Android gestures and 3 finger taps to activate
                // the software keyboard.
                /*if (!prefConfig.touchscreenTrackpad && trySendTouchEvent(view, event)) {
                    // If this host supports touch events and absolute touch is enabled,
                    // send it directly as a touch event.
                    return true;
                }*/

                TouchContext context = getTouchContext(actionIndex);
                if (context == null) {
                    return false;
                }

                switch (event.getActionMasked())
                {
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_DOWN:
                    for (TouchContext touchContext : touchContextMap) {
                        touchContext.setPointerCount(event.getPointerCount());
                    }
                    context.touchDownEvent(eventX, eventY, event.getEventTime(), true);
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                case MotionEvent.ACTION_UP:
                    if (event.getPointerCount() == 1 &&
                            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || (event.getFlags() & MotionEvent.FLAG_CANCELED) == 0)) {
                        // All fingers up
                        if (event.getEventTime() - threeFingerDownTime < THREE_FINGER_TAP_THRESHOLD) {
                            // This is a 3 finger tap to bring up the keyboard
                            toggleKeyboard();
                            return true;
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0) {
                        context.cancelTouch();
                    }
                    else {
                        context.touchUpEvent(eventX, eventY, event.getEventTime());
                    }

                    for (TouchContext touchContext : touchContextMap) {
                        touchContext.setPointerCount(event.getPointerCount() - 1);
                    }
                    if (actionIndex == 0 && event.getPointerCount() > 1 && !context.isCancelled()) {
                        // The original secondary touch now becomes primary
                        context.touchDownEvent(
                                (int)(event.getX(1) + xOffset),
                                (int)(event.getY(1) + yOffset),
                                event.getEventTime(), false);
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    // ACTION_MOVE is special because it always has actionIndex == 0
                    // We'll call the move handlers for all indexes manually

                    // First process the historical events
                    for (int i = 0; i < event.getHistorySize(); i++) {
                        for (TouchContext aTouchContextMap : touchContextMap) {
                            if (aTouchContextMap.getActionIndex() < event.getPointerCount())
                            {
                                aTouchContextMap.touchMoveEvent(
                                        (int)(event.getHistoricalX(aTouchContextMap.getActionIndex(), i) + xOffset),
                                        (int)(event.getHistoricalY(aTouchContextMap.getActionIndex(), i) + yOffset),
                                        event.getHistoricalEventTime(i));
                            }
                        }
                    }

                    // Now process the current values
                    for (TouchContext aTouchContextMap : touchContextMap) {
                        if (aTouchContextMap.getActionIndex() < event.getPointerCount())
                        {
                            aTouchContextMap.touchMoveEvent(
                                    (int)(event.getX(aTouchContextMap.getActionIndex()) + xOffset),
                                    (int)(event.getY(aTouchContextMap.getActionIndex()) + yOffset),
                                    event.getEventTime());
                        }
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    for (TouchContext aTouchContext : touchContextMap) {
                        aTouchContext.cancelTouch();
                        aTouchContext.setPointerCount(0);
                    }
                    break;
                default:
                    return false;
                }
            }

            // Handled a known source
            return true;
        }

        // Unknown class
        return false;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        return handleMotionEvent(null, event) || super.onGenericMotionEvent(event);

    }

    private void updateMousePosition(View touchedView, MotionEvent event) {
        // X and Y are already relative to the provided view object
        float eventX, eventY;

        // For our StreamView itself, we can use the coordinates unmodified.
        if (touchedView == streamView) {
            eventX = event.getX(0);
            eventY = event.getY(0);
        }
        else {
            // For the containing background view, we must subtract the origin
            // of the StreamView to get video-relative coordinates.
            eventX = event.getX(0) - streamView.getX();
            eventY = event.getY(0) - streamView.getY();
        }

        if (event.getPointerCount() == 1 && event.getActionIndex() == 0 &&
                (event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER ||
                event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS))
        {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_HOVER_ENTER:
                case MotionEvent.ACTION_HOVER_EXIT:
                case MotionEvent.ACTION_HOVER_MOVE:
                    if (event.getEventTime() - lastAbsTouchUpTime <= STYLUS_UP_DEAD_ZONE_DELAY &&
                            Math.sqrt(Math.pow(eventX - lastAbsTouchUpX, 2) + Math.pow(eventY - lastAbsTouchUpY, 2)) <= STYLUS_UP_DEAD_ZONE_RADIUS) {
                        // Enforce a small deadzone between touch up and hover or touch down to allow more precise double-clicking
                        return;
                    }
                    break;

                case MotionEvent.ACTION_MOVE:
                case MotionEvent.ACTION_UP:
                    if (event.getEventTime() - lastAbsTouchDownTime <= STYLUS_DOWN_DEAD_ZONE_DELAY &&
                            Math.sqrt(Math.pow(eventX - lastAbsTouchDownX, 2) + Math.pow(eventY - lastAbsTouchDownY, 2)) <= STYLUS_DOWN_DEAD_ZONE_RADIUS) {
                        // Enforce a small deadzone between touch down and move or touch up to allow more precise double-clicking
                        return;
                    }
                    break;
            }
        }

        // We may get values slightly outside our view region on ACTION_HOVER_ENTER and ACTION_HOVER_EXIT.
        // Normalize these to the view size. We can't just drop them because we won't always get an event
        // right at the boundary of the view, so dropping them would result in our cursor never really
        // reaching the sides of the screen.
        eventX = Math.min(Math.max(eventX, 0), streamView.getWidth());
        eventY = Math.min(Math.max(eventY, 0), streamView.getHeight());

        conn.sendMousePosition((short)eventX, (short)eventY, (short)streamView.getWidth(), (short)streamView.getHeight());
    }

    private void cancelMouseMiddleButtonFallback() {
        if (mouseMiddleButtonState.clearFallback()) {
            lastButtonState &= ~MotionEvent.BUTTON_TERTIARY;
            if (connected && (lastButtonState & MotionEvent.BUTTON_STYLUS_SECONDARY) == 0) {
                conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_MIDDLE);
            }
        }
    }

    @Override
    public boolean onGenericMotion(View view, MotionEvent event) {
        return handleMotionEvent(view, event);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouch(View view, MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            // Tell the OS not to buffer input events for us
            //
            // NB: This is still needed even when we call the newer requestUnbufferedDispatch()!
            view.requestUnbufferedDispatch(event);
        }

        return handleMotionEvent(view, event);
    }

    @Override
    public void stageStarting(final String stage) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (spinner != null) {
                    spinner.setMessage(getResources().getString(R.string.conn_starting) + " " + stage);
                }
            }
        });
    }

    @Override
    public void stageComplete(String stage) {
    }

    private void stopConnection() {
        if (reconnecting) {
            cancelReconnect();
        }

        if (hostRuntimeControl != null) {
            hostRuntimeControl.stop();
        }

        if (connecting || connected) {
            connecting = connected = false;
            updatePipAutoEnter();
            updateCompositorKeepalive();

            controllerHandler.stop();

            // Update GameManager state to indicate we're no longer in game
            UiHelper.notifyStreamEnded(this);

            // Stop may take a few hundred ms to do some network I/O to tell
            // the server we're going away and clean up. Let it run in a separate
            // thread to keep things smooth for the UI. Inside moonlight-common,
            // we prevent another thread from starting a connection before and
            // during the process of stopping this one.
            new Thread() {
                public void run() {
                    conn.stop();
                }
            }.start();
        }
    }

    @Override
    public void stageFailed(final String stage, final int portFlags, final int errorCode) {
        final int generation = connectionGeneration;
        if (reconnecting) {
            // A reconnect attempt failed: retry after the backoff, or give up (no port test,
            // the final dialog reports the original termination)
            runOnUiThread(() -> {
                if (generation == connectionGeneration) {
                    reconnectAttemptFailed(stage + " (error " + errorCode + ")");
                }
            });
            return;
        }

        // Vibeshine answers RTSP 503 (Service Unavailable) when the host refuses to start the
        // stream, e.g. a startup request was canceled or expired while waiting for lifecycle
        // ownership. The RTSP server answered, so a port test can't explain it and would wrongly
        // suggest a firewall problem. Stock Sunshine/GFE don't send 503 here.
        final boolean hostRefused = errorCode == 503 && "RTSP handshake".equals(stage);

        // Perform a connection test if the failure could be due to a blocked port
        // This does network I/O, so don't do it on the main thread.
        final int portTestResult = hostRefused ? MoonBridge.ML_TEST_RESULT_INCONCLUSIVE :
                MoonBridge.testClientConnectivity(ServerHelper.CONNECTION_TEST_SERVER, 443, portFlags);

        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (generation != connectionGeneration) {
                    return;
                }

                if (hostRefused) {
                    if (spinner != null) {
                        spinner.dismiss();
                        spinner = null;
                    }
                    if (!displayedFailureDialog) {
                        displayedFailureDialog = true;
                        LimeLog.severe(stage + " failed: " + errorCode + " (host could not start the stream)");
                        Dialog.displayDialog(Game.this, getResources().getString(R.string.conn_error_title),
                                getResources().getString(R.string.conn_error_rtsp_503), true);
                    }
                    return;
                }

                if (spinner != null) {
                    spinner.dismiss();
                    spinner = null;
                }

                if (!displayedFailureDialog) {
                    displayedFailureDialog = true;
                    LimeLog.severe(stage + " failed: " + errorCode);

                    // If video initialization failed and the surface is still valid, display extra information for the user
                    if (stage.contains("video") && streamView.getHolder().getSurface().isValid()) {
                        Toast.makeText(Game.this, getResources().getText(R.string.video_decoder_init_failed), Toast.LENGTH_LONG).show();
                    }

                    String dialogText = getResources().getString(R.string.conn_error_msg) + " " + stage +" (error "+errorCode+")";

                    // Vibeshine canary (7f767e0fe) rejects ANNOUNCE with RTSP 400 when the
                    // bitrate plus FEC/packet overhead exceeds the host's pacing limit.
                    // common-c only reports the status code, so this is a hint. Not on GFE.
                    if (errorCode == 400 && "RTSP handshake".equals(stage) &&
                            conn != null && !conn.isNvidiaServerSoftware()) {
                        dialogText += "\n\n" + getResources().getString(R.string.conn_error_pacing_hint);
                    }

                    if (portFlags != 0) {
                        dialogText += "\n\n" + getResources().getString(R.string.check_ports_msg) + "\n" +
                                MoonBridge.stringifyPortFlags(portFlags, "\n");
                    }

                    if (portTestResult != MoonBridge.ML_TEST_RESULT_INCONCLUSIVE && portTestResult != 0)  {
                        dialogText += "\n\n" + getResources().getString(R.string.nettest_text_blocked);
                    }

                    Dialog.displayDialog(Game.this, getResources().getString(R.string.conn_error_title), dialogText, true);
                }
            }
        });
    }

    @Override
    public void connectionTerminated(final int reportedErrorCode) {
        final int generation = connectionGeneration;

        // A -1 (control stream dropped without a termination message) can also be a game that
        // exited on the host (see NvConnection.hostHasNoRunningGame()). If the host runs no game
        // any more, end the stream like a normal game exit: no reconnect, no error dialog.
        // Asked before the reconnect decision; network I/O, so not on the main thread.
        final int errorCode;
        if (reportedErrorCode == -1 && !isFinishing() && conn.hostHasNoRunningGame()) {
            errorCode = MoonBridge.ML_ERROR_GRACEFUL_TERMINATION;
        }
        else {
            errorCode = reportedErrorCode;
        }

        // Perform a connection test if the failure could be due to a blocked port
        // This does network I/O, so don't do it on the main thread.
        final int portFlags = MoonBridge.getPortFlagsFromTerminationErrorCode(errorCode);
        final int portTestResult = MoonBridge.testClientConnectivity(ServerHelper.CONNECTION_TEST_SERVER,443, portFlags);

        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (generation != connectionGeneration) {
                    return;
                }

                if (shouldAutoReconnect(errorCode)) {
                    beginReconnect(errorCode);
                    return;
                }

                // Let the display go to sleep now
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

                // Stop processing controller input
                controllerHandler.stop();

                // Ungrab input
                setInputGrabState(false);

                if (!displayedFailureDialog) {
                    displayedFailureDialog = true;
                    LimeLog.severe("Connection terminated: " + errorCode);
                    stopConnection();

                    // Display the error dialog if it was an unexpected termination.
                    // Otherwise, just finish the activity immediately.
                    if (errorCode != MoonBridge.ML_ERROR_GRACEFUL_TERMINATION) {
                        String message;

                        if (portTestResult != MoonBridge.ML_TEST_RESULT_INCONCLUSIVE && portTestResult != 0) {
                            // If we got a blocked result, that supersedes any other error message
                            message = getResources().getString(R.string.nettest_text_blocked);
                        }
                        else {
                            switch (errorCode) {
                                case MoonBridge.ML_ERROR_NO_VIDEO_TRAFFIC:
                                    message = getResources().getString(R.string.no_video_received_error);
                                    break;

                                case MoonBridge.ML_ERROR_NO_VIDEO_FRAME:
                                    message = getResources().getString(R.string.no_frame_received_error);
                                    break;

                                case MoonBridge.ML_ERROR_UNEXPECTED_EARLY_TERMINATION:
                                case MoonBridge.ML_ERROR_PROTECTED_CONTENT:
                                    message = getResources().getString(R.string.early_termination_error);
                                    break;

                                case MoonBridge.ML_ERROR_FRAME_CONVERSION:
                                    message = getResources().getString(R.string.frame_conversion_error);
                                    break;

                                default:
                                    String errorCodeString;
                                    // We'll assume large errors are hex values
                                    if (Math.abs(errorCode) > 1000) {
                                        errorCodeString = Integer.toHexString(errorCode);
                                    }
                                    else {
                                        errorCodeString = Integer.toString(errorCode);
                                    }
                                    message = getResources().getString(R.string.conn_terminated_msg) + "\n\n" +
                                            getResources().getString(R.string.error_code_prefix) + " " + errorCodeString;
                                    if (prefConfig != null &&
                                            NetworkGrace.mayHaveGivenUp(prefConfig.networkGraceSeconds, errorCode)) {
                                        message = getResources().getString(R.string.network_grace_gave_up,
                                                prefConfig.networkGraceSeconds) + "\n\n" + message;
                                    }
                                    break;
                            }
                        }

                        if (portFlags != 0) {
                            message += "\n\n" + getResources().getString(R.string.check_ports_msg) + "\n" +
                                    MoonBridge.stringifyPortFlags(portFlags, "\n");
                        }

                        Dialog.displayDialog(Game.this, getResources().getString(R.string.conn_terminated_title),
                                message, true);
                    }
                    else {
                        finish();
                    }
                }
            }
        });
    }

    // Auto-reconnect (UI thread). Same rules, limits and wording as our Qt client
    // (qt-reconnect-deeplinks) and iOS client (ios-reconnect).

    private boolean shouldAutoReconnect(int errorCode) {
        // Only a stream that was really up (video received) reconnects, so a host that can't
        // start the stream doesn't loop. A user quit (finishing / stopped) or a host-side end
        // (not a transport failure) never reconnects.
        return prefConfig.autoReconnect && connected && !reconnecting &&
                !displayedFailureDialog && !isFinishing() &&
                decoderRenderer.hasReceivedVideo() &&
                AutoReconnect.isTransportFailure(errorCode);
    }

    private void beginReconnect(int errorCode) {
        LimeLog.warning("Connection interrupted (error " + errorCode + "); attempting to reconnect");
        beginReconnect(errorCode, false);
    }

    // forSettings: apply the new prefConfig width/height/fps (stream menu) once the old
    // connection has stopped
    private void beginReconnect(int errorCode, final boolean forSettings) {
        reconnectForSettings = forSettings;
        reconnecting = true;
        reconnectAttempt = 0;
        reconnectAttemptActive = false;
        reconnectStartMs = SystemClock.uptimeMillis();
        reconnectErrorCode = errorCode;
        connectionGeneration++;

        // Stream-only UI and state go away while there is no connection
        connected = false;
        updatePipAutoEnter();
        updateCompositorKeepalive();
        dismissGameMenu();
        setInputGrabState(false);
        for (TouchContext touchContext : touchContextMap) {
            if (touchContext != null) {
                touchContext.cancelTouch();
            }
        }
        // The new host session starts at the launch bitrate with fresh host metrics
        if (hostRuntimeControl != null) {
            hostRuntimeControl.stop();
            hostRuntimeControl = hostRuntimeControl.newSession();
        }
        hostMetricsText = null;
        hostInfoText = null;
        lastPerfText = "";
        updatePerformanceOverlayText();
        resetConnectionWarning();
        UiHelper.notifyStreamConnecting(this);

        showReconnectStatus(reconnectAttemptText(1));

        // Stop the dead connection (this also tears down its decoder), then start the first attempt
        final NvConnection deadConnection = conn;
        new Thread() {
            public void run() {
                deadConnection.stop();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        // Rumble the dead session started can't be stopped by the host any more
                        controllerHandler.connectionLost();
                        if (forSettings && reconnecting) {
                            applyNewStreamSettings();
                        }
                        startReconnectAttempt();
                    }
                });
            }
        }.start();
    }

    private void startReconnectAttempt() {
        if (!reconnecting || isFinishing()) {
            return;
        }
        if (!surfaceCreated || !streamView.getHolder().getSurface().isValid()) {
            LimeLog.warning("Reconnect: the stream surface is gone");
            reconnectGaveUp();
            return;
        }

        reconnectAttempt++;
        reconnectAttemptActive = true;
        LimeLog.info("Reconnect attempt " + reconnectAttempt + " of " + AutoReconnect.MAX_ATTEMPTS);
        showReconnectStatus(reconnectAttemptText(reconnectAttempt));

        // Always /resume, with a fresh remote input key (see NvConnection.prepareReconnect()),
        // and a fresh decoder for the new session (stats overlay included)
        conn.prepareReconnect();
        decoderRenderer = createDecoderRenderer();
        decoderRenderer.setRenderTarget(streamView.getHolder());
        conn.start(new LowLatencyAudioRenderer(Game.this, prefConfig.enableAudioFx, prefConfig.audioRenderer, prefConfig.adaptiveAudioBuffer),
                decoderRenderer, Game.this);
    }

    // The current attempt failed before the stream started; it has cleaned up after itself
    private void reconnectAttemptFailed(String reason) {
        if (!reconnecting || !reconnectAttemptActive) {
            return;
        }
        reconnectAttemptActive = false;
        connectionGeneration++;
        LimeLog.warning("Reconnect attempt " + reconnectAttempt + " failed: " + reason);

        if (!AutoReconnect.mayRetry(reconnectAttempt, SystemClock.uptimeMillis() - reconnectStartMs)) {
            reconnectGaveUp();
            return;
        }

        reconnectSecondsLeft = AutoReconnect.backoffSeconds(reconnectAttempt);
        updateReconnectCountdown();
        reconnectHandler.postDelayed(reconnectCountdownTick, 1000);
    }

    private final Runnable reconnectCountdownTick = new Runnable() {
        @Override
        public void run() {
            if (!reconnecting) {
                return;
            }
            if (--reconnectSecondsLeft > 0) {
                updateReconnectCountdown();
                reconnectHandler.postDelayed(this, 1000);
                return;
            }
            startReconnectAttempt();
        }
    };

    private void updateReconnectCountdown() {
        showReconnectStatus(getString(reconnectForSettings ? R.string.reconnect_settings_countdown :
                        R.string.reconnect_countdown, reconnectSecondsLeft,
                reconnectAttempt + 1, AutoReconnect.MAX_ATTEMPTS));
    }

    private String reconnectAttemptText(int attempt) {
        return getString(reconnectForSettings ? R.string.reconnect_settings_attempt : R.string.reconnect_attempt,
                attempt, AutoReconnect.MAX_ATTEMPTS);
    }

    // In-stream resolution / frame rate change (same items and rules as the iOS and Qt stream
    // menus): only this stream's settings change; it reconnects (/resume) with them, the game
    // keeps running. Nothing is saved.
    private void changeStreamSettings(int width, int height, int fps) {
        if (width == prefConfig.width && height == prefConfig.height && fps == prefConfig.fps) {
            return;
        }
        if (!connected || reconnecting || isFinishing() || (app != null && app.isHostControl())) {
            return;
        }
        LimeLog.info("Changing stream to " + width + "x" + height + " " + fps + " FPS (reconnecting)");
        prefConfig.width = width;
        prefConfig.height = height;
        prefConfig.fps = fps;
        beginReconnect(0, true);
    }

    // The old connection has stopped: the surface, display refresh rate, frame pacing and
    // the next start() follow the new prefConfig values. The display mode itself stays
    // (switching it can recreate the surface); only the surface frame rate is updated.
    private void applyNewStreamSettings() {
        if (!prefConfig.stretchVideo) {
            // Drop a fixed size from the old resolution (pre-M aspect ratio match)
            streamView.getHolder().setSizeFromLayout();
        }
        sizeSurfaceForStream(false);
        desiredRefreshRate = applyDisplayRefreshRateForStreamFps();
        int chosenFrameRate = chooseStreamFrameRate(desiredRefreshRate);
        conn.setStreamSettings(prefConfig.width, prefConfig.height, prefConfig.fps, chosenFrameRate,
                (int)(desiredRefreshRate * 100));
        if (surfaceCreated) {
            applySurfaceFrameRate(streamView.getHolder());
        }
    }

    // Best refresh rate of the current display resolution for prefConfig.fps (the rule of
    // prepareDisplayForRendering(), without changing the resolution). If the launch pinned the
    // display mode (preferredDisplayModeId: before S, an exact HDR mode, or another resolution;
    // preferredRefreshRate before M), the window is re-pinned to that refresh rate, otherwise
    // applySurfaceFrameRate() asks for it. Returns the refresh rate reported to frame pacing
    // and the host.
    private float applyDisplayRefreshRateForStreamFps() {
        Display display = getWindowManager().getDefaultDisplay();
        WindowManager.LayoutParams windowLayoutParams = getWindow().getAttributes();

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            float best = 0;
            float highest = 0;
            for (float refreshRate : display.getSupportedRefreshRates()) {
                highest = Math.max(highest, refreshRate);
                if (isRefreshRateGoodMatch(refreshRate) && (best == 0 || refreshRate > best)) {
                    best = refreshRate;
                }
            }
            float chosen = best != 0 ? best : (highest != 0 ? highest : display.getRefreshRate());
            if (displayModePinned) {
                windowLayoutParams.preferredRefreshRate = chosen;
                getWindow().setAttributes(windowLayoutParams);
            }
            return chosen;
        }

        // The pinned mode's resolution (the current mode may still be switching to it)
        Display.Mode baseMode = display.getMode();
        if (displayModePinned) {
            for (Display.Mode mode : display.getSupportedModes()) {
                if (mode.getModeId() == windowLayoutParams.preferredDisplayModeId) {
                    baseMode = mode;
                }
            }
        }

        Display.Mode best = null;
        Display.Mode highest = null;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() != baseMode.getPhysicalWidth() ||
                    mode.getPhysicalHeight() != baseMode.getPhysicalHeight()) {
                continue;
            }
            if (displayModePinned && pinnedModeHdrTypes != null && !modeSupportsAnyHdrType(mode, pinnedModeHdrTypes)) {
                continue;
            }
            float refreshRate = mode.getRefreshRate();
            if (highest == null || refreshRate > highest.getRefreshRate()) {
                highest = mode;
            }
            if (!isRefreshRateGoodMatch(refreshRate)) {
                continue;
            }
            if (best == null || (mayReduceRefreshRate() ? refreshRate < best.getRefreshRate() :
                    refreshRate > best.getRefreshRate())) {
                best = mode;
            }
        }
        Display.Mode chosen = best != null ? best : (highest != null ? highest : baseMode);

        if (displayModePinned && chosen.getModeId() != windowLayoutParams.preferredDisplayModeId) {
            LimeLog.info("Re-pinning display mode for the new frame rate: " + chosen.getPhysicalWidth() + "x" +
                    chosen.getPhysicalHeight() + "x" + chosen.getRefreshRate());
            windowLayoutParams.preferredDisplayModeId = chosen.getModeId();
            getWindow().setAttributes(windowLayoutParams);
        }
        return chosen.getRefreshRate();
    }

    private void reconnectSucceeded() {
        LimeLog.info("Reconnected after " + reconnectAttempt + " attempt(s)");
        reconnecting = false;
        reconnectAttemptActive = false;
        dismissReconnectStatus();
        // Warnings of the dead connection don't apply to the new one
        resetConnectionWarning();
        // The new host session knows none of our controllers yet
        controllerHandler.resendControllerArrivals();
    }

    // Ends the stream with the original termination error, as without auto-reconnect
    private void reconnectGaveUp() {
        LimeLog.warning("Giving up reconnecting after " + reconnectAttempt + " attempt(s)");
        reconnecting = false;
        reconnectAttemptActive = false;
        dismissReconnectStatus();
        UiHelper.notifyStreamEnded(this);

        if (reconnectForSettings) {
            // No termination error to report: the stream stopped for the new settings
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            controllerHandler.stop();
            setInputGrabState(false);
            if (!displayedFailureDialog) {
                displayedFailureDialog = true;
                stopConnection();
                Dialog.displayDialog(this, getString(R.string.conn_terminated_title),
                        getString(R.string.stream_settings_reconnect_failed,
                                prefConfig.width, prefConfig.height, prefConfig.fps), true);
            }
            return;
        }

        // Report the original termination through the normal path (it no longer reconnects:
        // the stream isn't connected). Its port test does network I/O, so not on this thread.
        final int errorCode = reconnectErrorCode;
        new Thread() {
            public void run() {
                connectionTerminated(errorCode);
            }
        }.start();
    }

    // The user (Back in the reconnect dialog, leaving the activity) or the activity ends the reconnect
    private void cancelReconnect() {
        LimeLog.info("Reconnect cancelled");
        reconnecting = false;
        reconnectHandler.removeCallbacks(reconnectCountdownTick);
        dismissReconnectStatus();
        connectionGeneration++;

        if (reconnectAttemptActive) {
            reconnectAttemptActive = false;
            if (!conn.cancelPendingStart()) {
                // The attempt already connected: stop it like any connection
                final NvConnection attempt = conn;
                new Thread() {
                    public void run() {
                        attempt.stop();
                    }
                }.start();
            }
        }

        UiHelper.notifyStreamEnded(this);
    }

    private void showReconnectStatus(String status) {
        String message = status + "\n\n" + getString(R.string.reconnect_cancel_hint);
        if (reconnectSpinner == null) {
            // Cancelling (Back, or controller B) finishes the activity, which ends the reconnect
            reconnectSpinner = SpinnerDialog.displayDialog(this, getString(R.string.reconnect_title), message, true);
        }
        else {
            reconnectSpinner.setMessage(message);
        }
    }

    private void dismissReconnectStatus() {
        if (reconnectSpinner != null) {
            reconnectSpinner.dismiss();
            reconnectSpinner = null;
        }
    }

    private void resetConnectionWarning() {
        // The new connection only reports changes, and its native side resets the PyroWave
        // loss state without telling us: drop both warnings left from the dead connection.
        poorConnectionWarning = false;
        pyroWaveLossWarning = null;
        updateNotificationOverlay();
        requestedNotificationOverlayVisibility = View.GONE;
        notificationOverlayView.setVisibility(View.GONE);
    }

    @Override
    public void connectionStatusUpdate(final int connectionStatus) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (prefConfig.disableWarnings) {
                    return;
                }

                if (connectionStatus == MoonBridge.CONN_STATUS_POOR) {
                    poorConnectionWarning = true;
                }
                else if (connectionStatus == MoonBridge.CONN_STATUS_OKAY) {
                    poorConnectionWarning = false;
                }
                updateNotificationOverlay();
            }
        });
    }

    @Override
    public void pyroWavePacketLossWarning(final boolean visible, final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                // Same gate as the stock connection warnings
                if (prefConfig.disableWarnings) {
                    return;
                }
                pyroWaveLossWarning = visible ? message : null;
                updateNotificationOverlay();
            }
        });
    }

    // UI thread
    private void updateNotificationOverlay() {
        if (poorConnectionWarning) {
            String text = getResources().getString((conn != null ? conn.getLaunchBitrateKbps() : prefConfig.bitrate) > 5000 ?
                    R.string.slow_connection_msg : R.string.poor_connection_msg);
            // Both apply: show both, like Qt and iOS (the loss warning never replaces the stock text)
            if (pyroWaveLossWarning != null) {
                text += "\n\n" + pyroWaveLossWarning;
            }
            notificationOverlayView.setText(text);
            requestedNotificationOverlayVisibility = View.VISIBLE;
        }
        else if (pyroWaveLossWarning != null) {
            notificationOverlayView.setText(pyroWaveLossWarning);
            requestedNotificationOverlayVisibility = View.VISIBLE;
        }
        else {
            requestedNotificationOverlayVisibility = View.GONE;
        }

        if (!isHidingOverlays) {
            notificationOverlayView.setVisibility(requestedNotificationOverlayVisibility);
        }
    }

    @Override
    public void connectionStarted() {
        final int generation = connectionGeneration;
        final boolean reconnected = reconnecting;

        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (generation != connectionGeneration) {
                    // A cancelled reconnect attempt; it is being stopped
                    return;
                }

                if (spinner != null) {
                    spinner.dismiss();
                    spinner = null;
                }

                connected = true;
                connecting = false;
                PreferenceConfiguration.setLastPcUuid(Game.this, getIntent().getStringExtra(EXTRA_PC_UUID));

                // The activity state could have changed before our runnable was scheduled
                if (isFinishing() || isDestroyed()) {
                    return;
                }

                updatePipAutoEnter();
                updateCompositorKeepalive();

                // Hide the mouse cursor now after a short delay.
                // Doing it before dismissing the spinner seems to be undone
                // when the spinner gets displayed. On Android Q, even now
                // is too early to capture. We will delay a second to allow
                // the spinner to dismiss before capturing.
                Handler h = new Handler();
                h.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        setInputGrabState(true);
                    }
                }, 500);

                // Keep the display on
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

                // Update GameManager state to indicate we're in game
                UiHelper.notifyStreamConnected(Game.this);

                // Detect Vibeshine runtime bitrate / hardware metrics in the background,
                // stepping from the bitrate the negotiated codec runs at (PyroWave or stock)
                if (hostRuntimeControl != null) {
                    hostRuntimeControl = hostRuntimeControl.withLaunchBitrate(conn.getLaunchBitrateKbps());
                    hostRuntimeControl.start();
                }

                hideSystemUi(1000);

                // Same threshold and wording as Moonlight Qt and iOS. Only for a stream that
                // really is PyroWave (never on a stock host), once per stream start.
                if (!reconnected && PreferenceConfiguration.isPyroWaveBitrateLow(prefConfig.bitrate) &&
                        (MoonBridge.getNegotiatedVideoFormat() & MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE) != 0) {
                    Toast.makeText(Game.this, getString(R.string.warning_pyrowave_low_bitrate,
                            prefConfig.bitrate / 1000), Toast.LENGTH_LONG).show();
                }

                if (reconnected) {
                    reconnectSucceeded();
                }
            }
        });

        if (reconnected) {
            // The rest was done for the first connection of this stream
            return;
        }

        if (prefConfig.steamControllerBle) {
            // connectionStarted runs on the connection's callback thread; the driver field
            // is read on the main thread in onDestroy. Start it there, and not at all once
            // the activity is going away, or a link could outlive the stream unrestored.
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    startSteamControllerDriver();
                }
            });
        }

        // Report this shortcut being used (off the main thread to prevent ANRs)
        ComputerDetails computer = new ComputerDetails();
        computer.name = pcName;
        computer.uuid = Game.this.getIntent().getStringExtra(EXTRA_PC_UUID);
        ShortcutHelper shortcutHelper = new ShortcutHelper(this);
        shortcutHelper.reportComputerShortcutUsed(computer);
        if (appName != null && !app.isHostControl()) {
            // This may be null if launched from the "Resume Session" PC context menu item.
            // Vibeshine host controls are per-session tiles, not games to offer as shortcuts.
            shortcutHelper.reportGameLaunched(computer, app);
        }

        if (app.getHostControl() == NvApp.HOST_CONTROL_REMOTE_INPUT) {
            // Vibeshine Remote Input streams a black picture; make that expected
            runOnUiThread(() -> Toast.makeText(Game.this,
                    getResources().getString(R.string.host_control_remote_input_toast),
                    Toast.LENGTH_LONG).show());
        }
    }

    @Override
    public void displayMessage(final String message) {
        if (reconnecting) {
            LimeLog.warning("Reconnect: " + message);
            return;
        }

        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(Game.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public void displayClientWarning(String code, String message) {
        String text;
        if ("virtual_display_disabled_by_client".equals(code)) {
            text = getResources().getString(R.string.client_warning_virtual_display_disabled);
        }
        else if (message != null) {
            // Unknown code: show the host's own plain-text explanation, if any. NvHTTP already
            // sanitized it and dropped text over 512 UTF-8 bytes (rule LW-1, as Qt and iOS).
            text = message;
        }
        else {
            return;
        }

        if (!text.isEmpty()) {
            displayTransientMessage(text);
        }
    }

    @Override
    public void displayTransientMessage(final String message) {
        // Shown for the first connection already
        if (!prefConfig.disableWarnings && !reconnecting) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(Game.this, message, Toast.LENGTH_LONG).show();
                }
            });
        }
    }

    @Override
    public void rumble(short controllerNumber, short lowFreqMotor, short highFreqMotor) {
        LimeLog.info(String.format((Locale)null, "Rumble on gamepad %d: %04x %04x", controllerNumber, lowFreqMotor, highFreqMotor));

        controllerHandler.handleRumble(controllerNumber, lowFreqMotor, highFreqMotor);
    }

    @Override
    public void rumbleTriggers(short controllerNumber, short leftTrigger, short rightTrigger) {
        LimeLog.info(String.format((Locale)null, "Rumble on gamepad triggers %d: %04x %04x", controllerNumber, leftTrigger, rightTrigger));

        controllerHandler.handleRumbleTriggers(controllerNumber, leftTrigger, rightTrigger);
    }

    @Override
    public void setHdrMode(boolean enabled, byte[] hdrMetadata) {
        LimeLog.info("Display HDR mode: " + (enabled ? "enabled" : "disabled"));
        decoderRenderer.setHdrMode(enabled, hdrMetadata);
    }

    @Override
    public void setMotionEventState(short controllerNumber, byte motionType, short reportRateHz) {
        controllerHandler.handleSetMotionEventState(controllerNumber, motionType, reportRateHz);
    }

    @Override
    public void setControllerLED(short controllerNumber, byte r, byte g, byte b) {
        controllerHandler.handleSetControllerLED(controllerNumber, r, g, b);
    }

    @Override
    public void steamHaptic(short controllerNumber, byte[] report) {
        controllerHandler.handleSteamHaptic(controllerNumber, report);
    }

    @Override
    public void steamSettings(short controllerNumber, byte command, byte[] triples) {
        // Not gated on "Enable Rumble": the writes carry pad modes and LED brightness as well
        // as the haptic gains, and the driver keeps the ids that matter to the link to itself.
        controllerHandler.handleSteamSettings(controllerNumber, command, triples);
    }

    @Override
    public void controllerHaptics(short controllerNumber, byte[] pcm, int frames) {
        controllerHandler.handleControllerHaptics(controllerNumber, pcm, frames);
    }

    @Override
    public void controllerSpeakerPcm(short controllerNumber, long speakerOwner, int generation, int sequence,
                                     long samplePosition, int flags, byte[] pcm, int frames) {
        controllerHandler.handleControllerSpeakerPcm(controllerNumber, speakerOwner, generation, sequence,
                samplePosition, flags, pcm, frames);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (!surfaceCreated) {
            throw new IllegalStateException("Surface changed before creation!");
        }

        if (!attemptedConnection) {
            attemptedConnection = true;

            // Update GameManager state to indicate we're "loading" while connecting
            UiHelper.notifyStreamConnecting(Game.this);

            decoderRenderer.setRenderTarget(holder);
            conn.start(new LowLatencyAudioRenderer(Game.this, prefConfig.enableAudioFx, prefConfig.audioRenderer, prefConfig.adaptiveAudioBuffer),
                    decoderRenderer, Game.this);
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceCreated = true;
        applySurfaceFrameRate(holder);

        // Disable producer throttling on the underlying surface for reduced latency
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            holder.getSurface().setProducerThrottlingEnabled(false);
        }
    }

    private void applySurfaceFrameRate(SurfaceHolder holder) {
        float desiredFrameRate;

        // Android will pick the lowest matching refresh rate for a given frame rate value, so we want
        // to report the true FPS value if refresh rate reduction is enabled. We also report the true
        // FPS value if there's no suitable matching refresh rate. In that case, Android could try to
        // select a lower refresh rate that avoids uneven pull-down (ex: 30 Hz for a 60 FPS stream on
        // a display that maxes out at 50 Hz).
        if (mayReduceRefreshRate() || desiredRefreshRate < prefConfig.fps) {
            desiredFrameRate = prefConfig.fps;
        }
        else {
            // Otherwise, we will pretend that our frame rate matches the refresh rate we picked in
            // prepareDisplayForRendering(). This will usually be the highest refresh rate that our
            // frame rate evenly divides into, which ensures the lowest possible display latency.
            desiredFrameRate = desiredRefreshRate;
        }

        // Tell the OS about our frame rate to allow it to adapt the display refresh rate appropriately
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // We want to change frame rate even if it's not seamless, since prepareDisplayForRendering()
            // will not set the display mode on S+ if it only differs by the refresh rate. It depends
            // on us to trigger the frame rate switch here.
            holder.getSurface().setFrameRate(desiredFrameRate,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ALWAYS);
        }
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            holder.getSurface().setFrameRate(desiredFrameRate,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (!surfaceCreated) {
            throw new IllegalStateException("Surface destroyed before creation!");
        }

        if (attemptedConnection) {
            // Let the decoder know immediately that the surface is gone
            decoderRenderer.prepareForStop();

            if (connected || reconnecting) {
                stopConnection();
            }
        }
    }

    @Override
    public void mouseMove(int deltaX, int deltaY) {
        conn.sendMouseMove((short) deltaX, (short) deltaY);
    }

    @Override
    public void mouseButtonEvent(int buttonId, boolean down) {
        byte buttonIndex;

        switch (buttonId)
        {
        case EvdevListener.BUTTON_LEFT:
            buttonIndex = MouseButtonPacket.BUTTON_LEFT;
            break;
        case EvdevListener.BUTTON_MIDDLE:
            buttonIndex = MouseButtonPacket.BUTTON_MIDDLE;
            break;
        case EvdevListener.BUTTON_RIGHT:
            buttonIndex = MouseButtonPacket.BUTTON_RIGHT;
            break;
        case EvdevListener.BUTTON_X1:
            buttonIndex = MouseButtonPacket.BUTTON_X1;
            break;
        case EvdevListener.BUTTON_X2:
            buttonIndex = MouseButtonPacket.BUTTON_X2;
            break;
        default:
            LimeLog.warning("Unhandled button: "+buttonId);
            return;
        }

        if (down) {
            conn.sendMouseButtonDown(buttonIndex);
        }
        else {
            conn.sendMouseButtonUp(buttonIndex);
        }
    }

    @Override
    public void mouseVScroll(byte amount) {
        conn.sendMouseScroll(amount);
    }

    @Override
    public void mouseHScroll(byte amount) {
        conn.sendMouseHScroll(amount);
    }

    @Override
    public void keyboardEvent(boolean buttonDown, short keyCode) {
        short keyMap = keyboardTranslator.translate(keyCode, -1);
        if (keyMap != 0) {
            // handleSpecialKeys() takes the Android keycode
            if (handleSpecialKeys(keyCode, buttonDown)) {
                return;
            }

            if (buttonDown) {
                conn.sendKeyboardInput(keyMap, KeyboardPacket.KEY_DOWN, getModifierState(keyCode), (byte)0);
            }
            else {
                conn.sendKeyboardInput(keyMap, KeyboardPacket.KEY_UP, getModifierState(keyCode), (byte)0);
            }
        }
    }

    @Override
    public void onSystemUiVisibilityChange(int visibility) {
        // Don't do anything if we're not connected
        if (!connected) {
            return;
        }

        // This flag is set for all devices
        if ((visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
            hideSystemUi(2000);
        }
        else if ((visibility & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0) {
            hideSystemUi(2000);
        }
    }

    @Override
    public void onPerfUpdate(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                lastPerfText = text;
                updatePerformanceOverlayText();
            }
        });
    }

    // UI thread
    private void updatePerformanceOverlayText() {
        // Vibeshine host lines (hardware metrics, then frame limiter) after the stream stats
        StringBuilder text = new StringBuilder(lastPerfText);
        for (String line : new String[] { hostMetricsText, hostInfoText }) {
            if (line != null && !line.isEmpty()) {
                if (text.length() > 0) {
                    text.append('\n');
                }
                text.append(line);
            }
        }
        performanceOverlayView.setText(text.toString());
    }

    private static String formatBitrate(Context context, int kbps) {
        return context.getString(R.string.bitrate_mbps, kbps / 1000.0);
    }

    private void showBitrateToast(String text) {
        if (bitrateToast != null) {
            bitrateToast.cancel();
        }
        bitrateToast = Toast.makeText(this, text, Toast.LENGTH_SHORT);
        bitrateToast.show();
    }

    private final HostRuntimeControl.Listener hostRuntimeListener = new HostRuntimeControl.Listener() {
        @Override
        public void onRuntimeBitrateAvailable() {
            // Nothing to do: the Back menu and shortcuts check support when used
        }

        @Override
        public void onBitrateChangeResult(final int requestedKbps, final int appliedKbps, final String error) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing()) {
                        return;
                    }
                    if (appliedKbps > 0) {
                        showBitrateToast(getString(appliedKbps < requestedKbps ?
                                R.string.bitrate_change_clamped : R.string.bitrate_changed,
                                formatBitrate(Game.this, appliedKbps)));
                    }
                    else {
                        showBitrateToast(getString(R.string.bitrate_change_failed, error));
                    }
                }
            });
        }

        @Override
        public void onHostMetricsUpdate(final String text) {
            hostMetricsText = text;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    updatePerformanceOverlayText();
                }
            });
        }

        @Override
        public void onHostInfoUpdate(final String text) {
            hostInfoText = text;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    updatePerformanceOverlayText();
                }
            });
        }
    };

    private void dismissGameMenu() {
        if (gameMenuDialog != null) {
            gameMenuDialog.dismiss();
            gameMenuDialog = null;
        }
    }

    // Same items/presets as Qt and iOS; "Toggle keyboard" is Android-only. Resolution / Frame
    // Rate are not offered in host-control sessions (Vibeshine remote joins): their reconnect
    // would send /launch again, and Remote Input has no video anyway.
    private void showGameMenu() {
        dismissGameMenu();
        final int current = hostRuntimeControl.getCurrentBitrateKbps();
        final boolean streamSettings = app == null || !app.isHostControl();
        final ArrayList<String> labels = new ArrayList<>();
        final ArrayList<Runnable> actions = new ArrayList<>();
        labels.add(getString(R.string.game_menu_bitrate_up));
        actions.add(new Runnable() {
            @Override
            public void run() {
                hostRuntimeControl.stepBitrate(true);
            }
        });
        labels.add(getString(R.string.game_menu_bitrate_down));
        actions.add(new Runnable() {
            @Override
            public void run() {
                hostRuntimeControl.stepBitrate(false);
            }
        });
        labels.add(getString(R.string.game_menu_set_bitrate));
        actions.add(new Runnable() {
            @Override
            public void run() {
                showBitratePicker();
            }
        });
        if (streamSettings) {
            labels.add(getString(R.string.game_menu_resolution));
            actions.add(new Runnable() {
                @Override
                public void run() {
                    showResolutionPicker();
                }
            });
            labels.add(getString(R.string.game_menu_frame_rate));
            actions.add(new Runnable() {
                @Override
                public void run() {
                    showFrameRatePicker();
                }
            });
        }
        labels.add(getString(R.string.game_menu_toggle_keyboard));
        actions.add(new Runnable() {
            @Override
            public void run() {
                toggleKeyboard();
            }
        });
        labels.add(getString(R.string.game_menu_disconnect));
        actions.add(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        });
        // Cancel: the dialog closes by itself
        labels.add(getString(R.string.game_menu_cancel));

        gameMenuDialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.game_menu_title, formatBitrate(this, current)))
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which < actions.size()) {
                            actions.get(which).run();
                        }
                    }
                })
                .show();
    }

    // Same presets as the iOS and Qt stream menus, plus the display's native size
    private static final int[][] RESOLUTION_PRESETS = {{1280, 720}, {1920, 1080}, {2560, 1440}, {3840, 2160}};
    // Offered up to the display's maximum refresh rate (at least 60), plus the current one
    private static final int[] FRAME_RATE_PRESETS = {30, 60, 90, 120};

    // Native panel size in landscape (largest display mode), even dimensions
    private int[] nativeDisplaySize() {
        Display display = getWindowManager().getDefaultDisplay();
        int width = 0, height = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            for (Display.Mode mode : display.getSupportedModes()) {
                if (mode.getPhysicalWidth() * mode.getPhysicalHeight() > width * height) {
                    width = mode.getPhysicalWidth();
                    height = mode.getPhysicalHeight();
                }
            }
        }
        if (width == 0 || height == 0) {
            Point size = new Point();
            display.getRealSize(size);
            width = size.x;
            height = size.y;
        }
        return new int[] {Math.max(width, height) & ~1, Math.min(width, height) & ~1};
    }

    private int maxDisplayRefreshRate() {
        Display display = getWindowManager().getDefaultDisplay();
        float max = display.getRefreshRate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            for (Display.Mode mode : display.getSupportedModes()) {
                max = Math.max(max, mode.getRefreshRate());
            }
        }
        else {
            for (float refreshRate : display.getSupportedRefreshRates()) {
                max = Math.max(max, refreshRate);
            }
        }
        return Math.round(max);
    }

    private void showResolutionPicker() {
        final ArrayList<int[]> modes = new ArrayList<>();
        for (int[] preset : RESOLUTION_PRESETS) {
            modes.add(preset);
        }
        int[] nativeSize = nativeDisplaySize();
        boolean nativeEntry = nativeSize[0] > 0 && nativeSize[1] > 0;
        for (int[] preset : RESOLUTION_PRESETS) {
            if (preset[0] == nativeSize[0] && preset[1] == nativeSize[1]) {
                nativeEntry = false;
            }
        }
        if (nativeEntry) {
            modes.add(nativeSize);
        }

        final ArrayList<String> labels = new ArrayList<>();
        for (int i = 0; i < modes.size(); i++) {
            int[] mode = modes.get(i);
            String size = mode[0] + "x" + mode[1];
            String label = nativeEntry && i == modes.size() - 1 ?
                    getString(R.string.resolution_preset_native, size) : size;
            if (mode[0] == prefConfig.width && mode[1] == prefConfig.height) {
                label = getString(R.string.stream_preset_current, label);
            }
            labels.add(label);
        }
        labels.add(getString(R.string.game_menu_cancel));

        dismissGameMenu();
        gameMenuDialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.resolution_preset_title, prefConfig.width, prefConfig.height))
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which < modes.size()) {
                            changeStreamSettings(modes.get(which)[0], modes.get(which)[1], prefConfig.fps);
                        }
                    }
                })
                .show();
    }

    private void showFrameRatePicker() {
        final int maxFps = Math.max(60, maxDisplayRefreshRate());
        final ArrayList<String> labels = new ArrayList<>();
        final ArrayList<Integer> fpsValues = new ArrayList<>();
        for (int fps : FRAME_RATE_PRESETS) {
            if (fps > maxFps && fps != prefConfig.fps) {
                continue;
            }
            labels.add(getString(fps == prefConfig.fps ? R.string.frame_rate_preset_fps_current :
                    R.string.frame_rate_preset_fps, fps));
            fpsValues.add(fps);
        }
        labels.add(getString(R.string.game_menu_cancel));

        dismissGameMenu();
        gameMenuDialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.frame_rate_preset_title, prefConfig.fps))
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which < fpsValues.size()) {
                            changeStreamSettings(prefConfig.width, prefConfig.height, fpsValues.get(which));
                        }
                    }
                })
                .show();
    }

    // Same presets as the Qt and iOS stream menus, offered up to the host's bitrate ceiling
    private static final int[] BITRATE_PRESETS_MBPS = {5, 10, 20, 30, 50, 80, 100, 150, 200, 300, 500, 800, 1000, 1500, 2000};

    private void showBitratePicker() {
        final int current = hostRuntimeControl.getCurrentBitrateKbps();
        final int maxKbps = Math.max(hostRuntimeControl.getMaxBitrateKbps(), current);
        final ArrayList<String> labels = new ArrayList<>();
        final ArrayList<Integer> kbpsValues = new ArrayList<>();
        for (int mbps : BITRATE_PRESETS_MBPS) {
            int kbps = mbps * 1000;
            if (kbps > maxKbps) {
                break;
            }
            labels.add(getString(kbps == current ? R.string.bitrate_preset_mbps_current :
                    R.string.bitrate_preset_mbps, mbps));
            kbpsValues.add(kbps);
        }
        labels.add(getString(R.string.game_menu_cancel));

        dismissGameMenu();
        gameMenuDialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.bitrate_preset_title, formatBitrate(this, current)))
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which < kbpsValues.size()) {
                            hostRuntimeControl.setBitrate(kbpsValues.get(which));
                        }
                    }
                })
                .show();
    }

    @Override
    public void onBackPressed() {
        // Only Vibeshine hosts with runtime bitrate get the in-stream menu; elsewhere Back
        // keeps its stock behaviour (disconnect).
        if (prefConfig.backOpensStreamMenu && connected && !isFinishing() &&
                hostRuntimeControl != null && hostRuntimeControl.isRuntimeBitrateSupported()) {
            showGameMenu();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onUsbPermissionPromptStarting() {
        // Disable PiP auto-enter while the USB permission prompt is on-screen. This prevents
        // us from entering PiP while the user is interacting with the OS permission dialog.
        suppressPipRefCount++;
        updatePipAutoEnter();
    }

    @Override
    public void onUsbPermissionPromptCompleted() {
        suppressPipRefCount--;
        updatePipAutoEnter();
    }

    @Override
    public boolean onKey(View view, int keyCode, KeyEvent keyEvent) {
        switch (keyEvent.getAction()) {
            case KeyEvent.ACTION_DOWN:
                return handleKeyDown(keyEvent);
            case KeyEvent.ACTION_UP:
                return handleKeyUp(keyEvent);
            case KeyEvent.ACTION_MULTIPLE:
                return handleKeyMultiple(keyEvent);
            default:
                return false;
        }
    }
}

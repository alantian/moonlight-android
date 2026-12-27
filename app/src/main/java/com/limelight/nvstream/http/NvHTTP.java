package com.limelight.nvstream.http;

import android.net.http.X509TrustManagerExtensions;
import android.os.Build;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.Stack;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import com.limelight.BuildConfig;
import com.limelight.LimeLog;
import com.limelight.nvstream.ConnectionContext;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.http.PairingManager.PairState;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.utils.DebugLogs;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Handshake;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;


public class NvHTTP {
    // Use a placeholder UID for GFE to allow Moonlight clients to quit games for each other.
    // It's also used until we've identified the host software from its serverinfo response.
    private static final String PLACEHOLDER_UNIQUE_ID = "0123456789ABCDEF";

    private final String clientUniqueId;
    private String uniqueId;
    private PairingManager pm;

    private static final int DEFAULT_HTTPS_PORT = 47984;
    public static final int DEFAULT_HTTP_PORT = 47989;
    public static final int SHORT_CONNECTION_TIMEOUT = 3000;
    public static final int LONG_CONNECTION_TIMEOUT = 5000;
    public static final int READ_TIMEOUT = 7000;
    private static final int MAX_HTTP_RESPONSE_BYTES = 16 * 1024 * 1024;
    private static final int MAX_SERVERINFO_RESPONSE_BYTES = 256 * 1024;
    private static final int MAX_XML_DEPTH = 64;

    // Print URL and content to logcat on debug builds
    private static final boolean verbose = BuildConfig.DEBUG;

    // Request/response logging: debug builds, or Settings > Debug logging (redacted by LimeLog)
    private static boolean isVerbose() {
        return verbose || DebugLogs.isEnabled();
    }

    private ComputerDetails.AddressTuple address;
    private HttpUrl baseUrlHttp;

    private int httpsPort;
    
    private OkHttpClient httpClientLongConnectTimeout;
    private OkHttpClient httpClientLongConnectNoReadTimeout;
    private OkHttpClient httpClientShortConnectTimeout;

    private X509TrustManager defaultTrustManager;
    private X509TrustManager trustManager;
    private X509KeyManager keyManager;
    private X509Certificate serverCert;
    private boolean preferHttps;

    private static class ServerInfoResponse {
        final String xml;
        final boolean overHttps;

        ServerInfoResponse(String xml, boolean overHttps) {
            this.xml = xml;
            this.overHttps = overHttps;
        }
    }

    public void setServerCert(X509Certificate serverCert) {
        this.serverCert = serverCert;
    }

    public void setPreferHttps(boolean preferHttps) {
        this.preferHttps = preferHttps;
    }

    public int getHttpsPort() {
        return httpsPort;
    }

    public void setHttpsPort(int httpsPort) {
        this.httpsPort = httpsPort;
    }

    public ComputerDetails.AddressTuple getAddress() {
        return address;
    }

    String getUniqueId() {
        return uniqueId;
    }

    X509Certificate getServerCert() {
        return serverCert;
    }

    public static boolean verifyCaCertChain(String certChainPem, final String hostAddress) {
        if (certChainPem == null || certChainPem.isEmpty() || hostAddress == null || hostAddress.isEmpty()) {
            return false;
        }

        final X509Certificate[] chain;
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            Collection<? extends Certificate> certs = cf.generateCertificates(
                    new ByteArrayInputStream(certChainPem.getBytes(StandardCharsets.UTF_8)));
            if (certs == null || certs.isEmpty()) {
                return false;
            }
            chain = new X509Certificate[certs.size()];
            int i = 0;
            for (Certificate cert : certs) {
                if (!(cert instanceof X509Certificate)) {
                    return false;
                }
                chain[i++] = (X509Certificate) cert;
            }
        } catch (CertificateException e) {
            LimeLog.warning("Failed to parse peer certificate chain for " + hostAddress + ": " + e.getMessage());
            return false;
        }

        String keyAlgo = chain[0].getPublicKey().getAlgorithm();
        String authType;
        if ("EC".equalsIgnoreCase(keyAlgo)) {
            authType = "ECDHE_ECDSA";
        }
        else if ("RSA".equalsIgnoreCase(keyAlgo)) {
            authType = "ECDHE_RSA";
        }
        else {
            authType = "GENERIC";
        }

        try {
            X509TrustManagerExtensions trustManagerExtensions = new X509TrustManagerExtensions(getDefaultTrustManager());
            trustManagerExtensions.checkServerTrusted(chain, authType, hostAddress);
        } catch (CertificateException | IllegalArgumentException e) {
            LimeLog.warning("CA trust verification failed for " + hostAddress + ": " + e.getMessage());
            return false;
        }

        SSLSession certSession = new SSLSession() {
            @Override
            public byte[] getId() { return new byte[0]; }
            @Override
            public SSLSessionContext getSessionContext() { return null; }
            @Override
            public long getCreationTime() { return 0; }
            @Override
            public long getLastAccessedTime() { return 0; }
            @Override
            public void invalidate() {}
            @Override
            public boolean isValid() { return true; }
            @Override
            public void putValue(String name, Object value) {}
            @Override
            public Object getValue(String name) { return null; }
            @Override
            public void removeValue(String name) {}
            @Override
            public String[] getValueNames() { return new String[0]; }
            @Override
            public Certificate[] getPeerCertificates() { return chain.clone(); }
            @Override
            public Certificate[] getLocalCertificates() { return null; }
            @Override
            public javax.security.cert.X509Certificate[] getPeerCertificateChain() throws SSLPeerUnverifiedException {
                throw new SSLPeerUnverifiedException("Unsupported");
            }
            @Override
            public Principal getPeerPrincipal() { return chain[0].getSubjectX500Principal(); }
            @Override
            public Principal getLocalPrincipal() { return null; }
            @Override
            public String getCipherSuite() { return ""; }
            @Override
            public String getProtocol() { return ""; }
            @Override
            public String getPeerHost() { return hostAddress; }
            @Override
            public int getPeerPort() { return -1; }
            @Override
            public int getPacketBufferSize() { return 0; }
            @Override
            public int getApplicationBufferSize() { return 0; }
        };

        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(hostAddress, certSession)) {
            LimeLog.warning("Hostname verification failed for " + hostAddress);
            return false;
        }

        return true;
    }

    private static X509TrustManager getDefaultTrustManager() {
        try {
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((KeyStore) null);

            for (TrustManager tm : tmf.getTrustManagers()) {
                if (tm instanceof X509TrustManager) {
                    return (X509TrustManager) tm;
                }
            }
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        } catch (KeyStoreException e) {
            throw new RuntimeException(e);
        }

        throw new IllegalStateException("No X509 trust manager found");
    }

    private static boolean certMatchesPinnedSpki(Certificate peerCert, X509Certificate pinnedCert) {
        if (!(peerCert instanceof X509Certificate) || pinnedCert == null) {
            return false;
        }
        if (peerCert.equals(pinnedCert)) {
            return true;
        }

        PublicKey peerKey = peerCert.getPublicKey();
        PublicKey pinnedKey = pinnedCert.getPublicKey();
        if (peerKey == null || pinnedKey == null) {
            return false;
        }

        byte[] peerSpki = peerKey.getEncoded();
        byte[] pinnedSpki = pinnedKey.getEncoded();
        if (peerSpki == null || pinnedSpki == null || !MessageDigest.isEqual(peerSpki, pinnedSpki)) {
            return false;
        }

        // Only allow SPKI fallback when the peer certificate is self-signed by that key
        X509Certificate peerX509 = (X509Certificate) peerCert;
        if (!peerX509.getSubjectX500Principal().equals(peerX509.getIssuerX500Principal())) {
            return false;
        }

        try {
            peerX509.verify(peerKey);
            return true;
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private void initializeHttpState(final LimelightCryptoProvider cryptoProvider) {
        keyManager = new X509KeyManager() {
            public String chooseClientAlias(String[] keyTypes,
                    Principal[] issuers, Socket socket) { return "Limelight-RSA"; }
            public String chooseServerAlias(String keyType, Principal[] issuers,
                    Socket socket) { return null; }
            public X509Certificate[] getCertificateChain(String alias) {
                return new X509Certificate[] {cryptoProvider.getClientCertificate()};
            }
            public String[] getClientAliases(String keyType, Principal[] issuers) { return null; }
            public PrivateKey getPrivateKey(String alias) {
                return cryptoProvider.getClientPrivateKey();
            }
            public String[] getServerAliases(String keyType, Principal[] issuers) { return null; }
        };

        defaultTrustManager = getDefaultTrustManager();
        trustManager = new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
            public void checkClientTrusted(X509Certificate[] certs, String authType) {
                throw new IllegalStateException("Should never be called");
            }
            public void checkServerTrusted(X509Certificate[] certs, String authType) throws CertificateException {
                try {
                    // Try the default trust manager first to allow pairing with certificates
                    // that chain up to a trusted root CA. This will raise CertificateException
                    // if the certificate is not trusted (expected for GFE's self-signed certs).
                    defaultTrustManager.checkServerTrusted(certs, authType);
                } catch (CertificateException e) {
                    // Check the server certificate/SPKI if we've paired to this host
                    if (certs.length == 1 && NvHTTP.this.serverCert != null) {
                        if (!certMatchesPinnedSpki(certs[0], NvHTTP.this.serverCert)) {
                            throw new CertificateException("Certificate mismatch");
                        }
                    }
                    else {
                        // The cert chain doesn't look like a self-signed cert or we don't have
                        // a certificate pinned, so re-throw the original validation error.
                        throw e;
                    }
                }
            }
        };

        HostnameVerifier hv = new HostnameVerifier() {
            public boolean verify(String hostname, SSLSession session) {
                try {
                    Certificate[] certificates = session.getPeerCertificates();
                    if (certificates.length == 1 && certMatchesPinnedSpki(certificates[0], NvHTTP.this.serverCert)) {
                        // Allow any hostname if it matches our pinned cert or SPKI
                        return true;
                    }
                } catch (SSLPeerUnverifiedException e) {
                    e.printStackTrace();
                }

                // Fall back to default HostnameVerifier for validating CA-issued certs
                return HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session);
            }
        };

        httpClientLongConnectTimeout = new OkHttpClient.Builder()
                .connectionPool(new ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                .hostnameVerifier(hv)
                .readTimeout(READ_TIMEOUT, TimeUnit.MILLISECONDS)
                .connectTimeout(LONG_CONNECTION_TIMEOUT, TimeUnit.MILLISECONDS)
                .callTimeout(LONG_CONNECTION_TIMEOUT + READ_TIMEOUT, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .proxy(Proxy.NO_PROXY)
                .fastFallback(false)
                .build();

        httpClientShortConnectTimeout = httpClientLongConnectTimeout.newBuilder()
                .connectTimeout(SHORT_CONNECTION_TIMEOUT, TimeUnit.MILLISECONDS)
                .callTimeout(SHORT_CONNECTION_TIMEOUT + READ_TIMEOUT, TimeUnit.MILLISECONDS)
                .build();

        httpClientLongConnectNoReadTimeout = httpClientLongConnectTimeout.newBuilder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .build();
    }

    public HttpUrl getHttpsUrl(boolean likelyOnline) throws IOException {
        if (httpsPort == 0) {
            // Fetch the HTTPS port if we don't have it already
            try {
                httpsPort = getHttpsPort(openHttpConnectionToString(likelyOnline ? httpClientLongConnectTimeout : httpClientShortConnectTimeout,
                        baseUrlHttp, "serverinfo"));
            } catch (XmlPullParserException e) {
                throw new IOException(e);
            }
        }

        return new HttpUrl.Builder().scheme("https").host(baseUrlHttp.host()).port(httpsPort).build();
    }
    
    public NvHTTP(ComputerDetails.AddressTuple address, int httpsPort, String uniqueId, X509Certificate serverCert, LimelightCryptoProvider cryptoProvider) throws IOException {
        this(address, httpsPort, uniqueId, serverCert, cryptoProvider, false);
    }

    public NvHTTP(ComputerDetails.AddressTuple address, int httpsPort, String uniqueId, X509Certificate serverCert, LimelightCryptoProvider cryptoProvider, boolean preferHttps) throws IOException {
        // Non-GFE hosts get our real UID once we know they are non-GFE (see getServerInfo()),
        // which allows them to perform their own per-client session management.
        this.clientUniqueId = uniqueId;
        this.uniqueId = PLACEHOLDER_UNIQUE_ID;

        this.address = address;
        this.serverCert = serverCert;
        this.preferHttps = preferHttps;

        initializeHttpState(cryptoProvider);

        this.httpsPort = httpsPort;

        try {
            // If this is an IPv4-mapped IPv6 address, OkHTTP will choke on it if it's
            // in IPv6 form, because InetAddress.getByName() will return an Inet4Address
            // for what OkHTTP thinks is an IPv6 address. Normalize it into IPv4 form
            // to avoid triggering this bug.
            String addressString = address.address;
            if (addressString.contains(":") && addressString.contains(".")) {
                InetAddress addr = InetAddress.getByName(addressString);
                if (addr instanceof Inet4Address) {
                    addressString = ((Inet4Address)addr).getHostAddress();
                }
            }

            this.baseUrlHttp = new HttpUrl.Builder()
                    .scheme("http")
                    .host(addressString)
                    .port(address.port)
                    .build();
        } catch (IllegalArgumentException e) {
            // Encapsulate IllegalArgumentException into IOException for callers to handle more easily
            throw new IOException(e);
        }

        this.pm = new PairingManager(this, cryptoProvider);
    }

    private static XmlPullParser createXmlPullParser() throws XmlPullParserException {
        XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setValidating(false);
        XmlPullParser xpp = factory.newPullParser();
        if (xpp.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            xpp.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        }
        return xpp;
    }

    static String getXmlString(Reader r, String tagname, boolean throwIfMissing) throws XmlPullParserException, IOException {
        return getXmlString(r, tagname, throwIfMissing, true);
    }

    static String getXmlString(Reader r, String tagname, boolean throwIfMissing, boolean verifyStatus) throws XmlPullParserException, IOException {
        XmlPullParser xpp = createXmlPullParser();
        Stack<String> currentTag = new Stack<>();
        boolean sawRoot = false;
        boolean rootTerminated = false;
        String result = null;
        boolean found = false;
        int capturingDepth = -1;
        StringBuilder tagText = null;

        try {
            xpp.setInput(r);
            int eventType = xpp.getEventType();

            while (eventType != XmlPullParser.END_DOCUMENT) {
                switch (eventType) {
                case (XmlPullParser.START_TAG): {
                    String name = xpp.getName();
                    if (currentTag.size() >= MAX_XML_DEPTH) {
                        throw new XmlPullParserException("Malformed XML: Maximum nesting depth exceeded");
                    }
                    if (currentTag.isEmpty()) {
                        if (sawRoot || !"root".equals(name)) {
                            throw new XmlPullParserException("Malformed XML: Unexpected root element: " + name);
                        }
                        if (verifyStatus) {
                            verifyResponseStatus(xpp);
                        }
                        sawRoot = true;
                    }
                    currentTag.push(name);
                    if (!found && capturingDepth == -1 && name.equals(tagname)) {
                        capturingDepth = currentTag.size();
                        tagText = new StringBuilder();
                    }
                    break;
                }
                case (XmlPullParser.END_TAG): {
                    if (capturingDepth == currentTag.size()) {
                        if (tagText.length() > 0) {
                            result = tagText.toString();
                            found = true;
                        }
                        capturingDepth = -1;
                        tagText = null;
                    }
                    String popped = currentTag.pop();
                    if (currentTag.isEmpty() && "root".equals(popped)) {
                        rootTerminated = true;
                    }
                    break;
                }
                case (XmlPullParser.TEXT):
                    if (capturingDepth == currentTag.size()) {
                        tagText.append(xpp.getText());
                    }
                    break;
                }
                eventType = xpp.next();
            }
        } catch (RuntimeException e) {
            throw new XmlPullParserException("Malformed XML: " + e.getMessage(), xpp, e);
        }

        if (!rootTerminated) {
            throw new XmlPullParserException("Malformed XML: Root tag was not terminated");
        }

        if (found) {
            return result;
        }

        if (throwIfMissing) {
            // We throw an XmlPullParserException here for ease of handling in all the various callers.
            // We could also throw an IOException, but some callers expect those in cases where the
            // host may not be reachable. We want to distinguish unreachable hosts vs. hosts that
            // are returning garbage XML to us, so we use XmlPullParserException instead.
            throw new XmlPullParserException("Missing mandatory field in host response: "+tagname);
        }

        return null;
    }

    static String getXmlString(String str, String tagname, boolean throwIfMissing) throws XmlPullParserException, IOException {
        return getXmlString(new StringReader(str), tagname, throwIfMissing);
    }
    
    private static void verifyResponseStatus(XmlPullParser xpp) throws HostHttpResponseException, XmlPullParserException {
        // We use Long.parseLong() because in rare cases GFE can send back a status code of
        // 0xFFFFFFFF, which will cause Integer.parseInt() to throw a NumberFormatException due
        // to exceeding Integer.MAX_VALUE. We'll get the desired error code of -1 by just casting
        // the resulting long into an int.
        String statusCodeStr = xpp.getAttributeValue(XmlPullParser.NO_NAMESPACE, "status_code");
        if (statusCodeStr == null) {
            throw new XmlPullParserException("Missing status_code attribute in root element");
        }

        int statusCode;
        try {
            statusCode = (int) Long.parseLong(statusCodeStr);
        } catch (NumberFormatException e) {
            throw new XmlPullParserException("Malformed status_code attribute: " + statusCodeStr);
        }

        if (statusCode != 200) {
            String statusMsg = xpp.getAttributeValue(XmlPullParser.NO_NAMESPACE, "status_message");
            if (statusCode == -1 && "Invalid".equals(statusMsg)) {
                // Special case handling an audio capture error which GFE doesn't
                // provide any useful status message for.
                statusCode = 418;
                statusMsg = "Missing audio capture device. Reinstall GeForce Experience.";
            }
            throw new HostHttpResponseException(statusCode, statusMsg);
        }
    }
    
    /**
     * Fetch serverinfo over verified HTTPS with a pinned certificate or CA identity.
     * Do not fall back to an unauthenticated response on HTTP 401.
     */
    public String getAuthenticatedServerInfo(boolean likelyOnline) throws IOException, XmlPullParserException {
        if (!hasHttpsIdentity()) {
            throw new IOException("No verified HTTPS identity");
        }

        OkHttpClient client = likelyOnline ? httpClientLongConnectTimeout : httpClientShortConnectTimeout;
        String serverInfo = openHttpConnectionToString(client, getHttpsUrl(likelyOnline), "serverinfo");

        // Throws if the request came back with a failure status
        getServerVersion(serverInfo);

        updateUniqueId(serverInfo);
        return serverInfo;
    }

    private void updateUniqueId(String serverInfo) {
        String state;
        try {
            state = getXmlString(serverInfo, "state", false);
        } catch (XmlPullParserException | IOException e) {
            return;
        }

        // The MJOLNIR codename was used by GFE but never by any third-party server
        if (state != null && !state.contains("MJOLNIR") && clientUniqueId != null && !clientUniqueId.isEmpty()) {
            uniqueId = clientUniqueId;
        }
        else {
            uniqueId = PLACEHOLDER_UNIQUE_ID;
        }
    }

    private ServerInfoResponse getServerInfoResponse(boolean likelyOnline) throws IOException, XmlPullParserException {
        ServerInfoResponse response = fetchServerInfo(likelyOnline);
        updateUniqueId(response.xml);
        return response;
    }

    private ServerInfoResponse fetchServerInfo(boolean likelyOnline) throws IOException, XmlPullParserException {
        String resp;

        // If we believe the PC is online, give it a little extra time to respond
        OkHttpClient client = likelyOnline ? httpClientLongConnectTimeout : httpClientShortConnectTimeout;
        
        //
        // TODO: Shield Hub uses HTTP for this and is able to get an accurate PairStatus with HTTP.
        // For some reason, we always see PairStatus is 0 over HTTP and only 1 over HTTPS. It looks
        // like there are extra request headers required to make this stuff work over HTTP.
        //

        // When we have a CA-trusted host or a pinned cert, use HTTPS to fetch serverinfo
        if (preferHttps || serverCert != null) {
            try {
                resp = openHttpConnectionToString(client, getHttpsUrl(likelyOnline), "serverinfo");

                // This will throw an exception if the request came back with a failure status.
                // We want this because it will throw us into the HTTP case if the client is unpaired.
                getServerVersion(resp);
            }
            catch (HostHttpResponseException e) {
                if (e.getErrorCode() == 401) {
                    // Client is not paired (TLS succeeded, HTTP returned 401), fallback to HTTP
                    return new ServerInfoResponse(openHttpConnectionToString(client, baseUrlHttp, "serverinfo"), false);
                }

                // If it's not an auth error, throw it
                throw e;
            }

            return new ServerInfoResponse(resp, true);
        }
        else {
            // No pinned cert and not CA-trusted, so use HTTP
            resp = openHttpConnectionToString(client, baseUrlHttp, "serverinfo");
            if (httpsPort == 0) {
                httpsPort = getHttpsPort(resp);
            }
            return new ServerInfoResponse(resp, false);
        }
    }

    public String getServerInfo(boolean likelyOnline) throws IOException, XmlPullParserException {
        return getServerInfoResponse(likelyOnline).xml;
    }

    private static final Pattern IPV4_LITERAL_PATTERN = Pattern.compile(
            "((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)");

    static String parseHostIpLiteral(String ipStr) {
        if (ipStr == null || ipStr.isEmpty() || ipStr.indexOf('%') != -1 ||
                ipStr.indexOf('[') != -1 || ipStr.indexOf(']') != -1) {
            return null;
        }

        // Validate syntax as a numeric IP literal before calling InetAddress.getByName()
        // so host-supplied strings can never trigger DNS resolution.
        String canonicalHost;
        if (ipStr.indexOf(':') != -1) {
            try {
                canonicalHost = new HttpUrl.Builder()
                        .scheme("http")
                        .host(ipStr)
                        .build()
                        .host();
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        else if (IPV4_LITERAL_PATTERN.matcher(ipStr).matches()) {
            canonicalHost = ipStr;
        }
        else {
            return null;
        }

        InetAddress addr;
        try {
            addr = InetAddress.getByName(canonicalHost);
        } catch (UnknownHostException e) {
            return null;
        }

        if (addr.isLoopbackAddress() || addr.isMulticastAddress() || addr.isAnyLocalAddress()) {
            return null;
        }

        if (addr instanceof Inet4Address) {
            byte[] v4Bytes = addr.getAddress();
            if (v4Bytes[0] == (byte) 0xFF && v4Bytes[1] == (byte) 0xFF &&
                    v4Bytes[2] == (byte) 0xFF && v4Bytes[3] == (byte) 0xFF) {
                return null;
            }
        }
        else if (!(addr instanceof Inet6Address) || ((Inet6Address) addr).getScopeId() != 0) {
            return null;
        }

        return addr.getHostAddress();
    }

    private static ComputerDetails.AddressTuple makeTuple(String address, int port) {
        if (address == null) {
            return null;
        }

        return new ComputerDetails.AddressTuple(address, port);
    }

    public ComputerDetails getComputerDetails(String serverInfo) throws IOException, XmlPullParserException {
        ComputerDetails details = new ComputerDetails();

        // Validate mandatory appversion field is present
        getServerVersion(serverInfo);

        details.name = getXmlString(serverInfo, "hostname", false);
        if (details.name == null || details.name.trim().isEmpty()) {
            details.name = "UNKNOWN";
        }

        // Legacy uniqueid is only used for migrating pre-existing hosts
        details.legacyUniqueId = getXmlString(serverInfo, "uniqueid", false);

        details.httpsPort = getHttpsPort(serverInfo);
        this.httpsPort = details.httpsPort;
        details.serverCert = this.serverCert;

        details.macAddress = getXmlString(serverInfo, "mac", false);

        // FIXME: Do we want to use the current port?
        String localIp = getXmlString(serverInfo, "LocalIP", false);
        String parsedLocalIp = parseHostIpLiteral(localIp);
        if (parsedLocalIp != null) {
            details.localAddress = makeTuple(parsedLocalIp, baseUrlHttp.port());
        }
        else if (localIp != null && !localIp.isEmpty() && !localIp.startsWith("127.")) {
            LimeLog.warning("Ignoring invalid LocalIP from serverinfo: " + localIp);
        }

        // This is missing on recent GFE versions, but it's present on Sunshine
        details.externalPort = getExternalPort(serverInfo);
        String externalIp = getXmlString(serverInfo, "ExternalIP", false);
        String parsedExternalIp = parseHostIpLiteral(externalIp);
        if (parsedExternalIp != null) {
            details.remoteAddress = makeTuple(parsedExternalIp, details.externalPort);
        }
        else if (externalIp != null && !externalIp.isEmpty()) {
            LimeLog.warning("Ignoring invalid ExternalIP from serverinfo: " + externalIp);
        }

        // Virtual display capabilities (Apollo/Vibeshine). Absent on stock Sunshine and GFE.
        details.vDisplaySupported = getServerSupportsVDisplay(serverInfo);
        if (details.vDisplaySupported) {
            details.vDisplayDriverReady = getServerVDisplayDriverReady(serverInfo);
            details.vDisplayHdrCapable = parseXmlBoolean(getXmlString(serverInfo, "VirtualDisplayHDRCapable", false));
        }

        // Vibeshine host extensions. Absent (or 0) on stock Sunshine and GFE.
        // PowerActionVersion and friends are only sent to paired clients over HTTPS.
        details.powerActionVersion = parseXmlInt(getXmlString(serverInfo, "PowerActionVersion", false));
        // Sleep* are integers on the wire (rule SL-1): only 1 counts, as in Qt and iOS
        details.sleepSupported = parseXmlInt(getXmlString(serverInfo, "SleepSupported", false)) == 1;
        details.sleepAllowed = parseXmlInt(getXmlString(serverInfo, "SleepAllowed", false)) == 1;
        details.hardwareMetricsVersion = parseXmlInt(getXmlString(serverInfo, "HardwareMetricsVersion", false));
        // Frame limiter configuration (informational only)
        details.frameLimiterSupported = parseXmlBoolean(getXmlString(serverInfo, "FrameLimiterSupported", false));
        if (details.frameLimiterSupported) {
            details.frameLimiterEnabled = parseXmlBoolean(getXmlString(serverInfo, "FrameLimiterEnabled", false));
            details.virtualDisplayFrameLimiterEnabled =
                    parseXmlBoolean(getXmlString(serverInfo, "VirtualDisplayFrameLimiterEnabled", false));
            details.frameLimiterFpsLimitMilliHz = parseXmlUnsignedInt(getXmlString(serverInfo, "FrameLimiterFpsLimitMilliHz", false));
        }
        // Vibeshine canary: the host's OS (rule HP-1). Absent on stock hosts -> unknown.
        details.hostPlatform = ComputerDetails.parseHostPlatform(getXmlString(serverInfo, "HostPlatform", false));
        // PyroWave pre-launch hint and link calibration (rules PW-1 / PW-3, as Moonlight Qt and iOS).
        // PyroWaveLinkCalibrator checks PyroWaveUdpProbeBurstVersion itself, with an explanation.
        long codecModes;
        try {
            codecModes = getServerCodecModeSupport(serverInfo);
        } catch (NumberFormatException e) {
            codecModes = 0;
        }
        details.pyroWaveAdvertised = isPyroWaveAdvertised(serverInfo, codecModes);
        details.pyroWaveCalibrationSupported = details.pyroWaveAdvertised &&
                parseXmlInt(getXmlString(serverInfo, "PyroWaveUdpProbeVersion", false)) == 1 &&
                parseXmlInt(getXmlString(serverInfo, "PyroWaveWireBudgetVersion", false)) == 1;

        details.pairState = getPairState(serverInfo);
        details.runningGameId = getCurrentGame(serverInfo);

        // The MJOLNIR codename was used by GFE but never by any third-party server
        details.nvidiaServer = getXmlString(serverInfo, "state", true).contains("MJOLNIR");

        // We could reach it so it's online
        details.state = ComputerDetails.State.ONLINE;

        return details;
    }
    
    public ComputerDetails getComputerDetails(boolean likelyOnline) throws IOException, XmlPullParserException {
        ServerInfoResponse resp = getServerInfoResponse(likelyOnline);
        ComputerDetails details = getComputerDetails(resp.xml);
        if (!resp.overHttps) {
            details.pairState = PairState.NOT_PAIRED;
        }
        return details;
    }

    // This hack is Android-specific but we do it on all platforms
    // because it doesn't really matter
    private OkHttpClient performAndroidTlsHack(OkHttpClient client) {
        // Doing this each time we create a socket is required
        // to avoid the SSLv3 fallback that causes connection failures
        try {
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(new KeyManager[] { keyManager }, new TrustManager[] { trustManager }, new SecureRandom());
            return client.newBuilder().sslSocketFactory(sc.getSocketFactory(), trustManager).build();
        } catch (NoSuchAlgorithmException | KeyManagementException e) {
            throw new RuntimeException(e);
        }
    }

    private HttpUrl.Builder createUrlBuilder(HttpUrl baseUrl, String path) {
        return baseUrl.newBuilder()
                .addPathSegment(path)
                .addQueryParameter("uniqueid", uniqueId)
                .addQueryParameter("uuid", UUID.randomUUID().toString());
    }

    // A complete URL without our unique ID, which must not end up in logs
    private static HttpUrl getLoggableUrl(HttpUrl completeUrl) {
        return completeUrl.newBuilder()
                .removeAllQueryParameters("uniqueid")
                .removeAllQueryParameters("uuid")
                .build();
    }

    private static byte[] readResponseBodyBytes(ResponseBody body, int maxBytes) throws IOException {
        long contentLength = body.contentLength();
        if (contentLength > maxBytes) {
            throw new IOException("HTTP response body too large: " + contentLength);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(
                contentLength > 0 ? (int) Math.min(contentLength, 64 * 1024) : 4096);
        byte[] buffer = new byte[8192];
        int total = 0;
        try (InputStream in = body.byteStream()) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("HTTP response body exceeded maximum size");
                }
                out.write(buffer, 0, read);
            }
        }
        return out.toByteArray();
    }

    private static String readResponseBodyString(ResponseBody body, int maxBytes) throws IOException {
        byte[] bytes = readResponseBodyBytes(body, maxBytes);
        try (ResponseBody boundedBody = ResponseBody.create(bytes, body.contentType())) {
            return boundedBody.string();
        }
    }

    // Read timeout should be enabled for any HTTP query that requires no outside action
    // on the GFE server. Examples of queries that DO require outside action are launch, resume, and quit.
    // The initial pair query does require outside action (user entering a PIN) but subsequent pairing
    // queries do not.
    private ResponseBody openHttpConnection(OkHttpClient client, HttpUrl baseUrl, String path) throws IOException {
        return openHttpConnection(client, createUrlBuilder(baseUrl, path).build(), (byte[]) null, null);
    }

    private ResponseBody openHttpConnection(OkHttpClient client, HttpUrl completeUrl, byte[] postBody, String contentType) throws IOException {
        Request.Builder requestBuilder = new Request.Builder().url(completeUrl);
        if (postBody != null) {
            MediaType mediaType = (contentType != null && !contentType.isEmpty()) ? MediaType.parse(contentType) : null;
            requestBuilder.post(RequestBody.create(postBody, mediaType));
        }
        else {
            requestBuilder.get();
        }
        Request request = requestBuilder.build();
        Response response = performAndroidTlsHack(client).newCall(request).execute();

        ResponseBody body = response.body();
        
        if (response.isSuccessful()) {
            // If a self-signed server renewed its certificate using the same keypair,
            // update serverCert so callers (such as ComputerManagerService) persist the new cert.
            if (this.serverCert != null && completeUrl.isHttps()) {
                Handshake handshake = response.handshake();
                if (handshake != null) {
                    List<Certificate> peerCerts = handshake.peerCertificates();
                    if (peerCerts.size() == 1 && peerCerts.get(0) instanceof X509Certificate) {
                        X509Certificate peerCert = (X509Certificate) peerCerts.get(0);
                        if (!peerCert.equals(this.serverCert) && certMatchesPinnedSpki(peerCert, this.serverCert)) {
                            LimeLog.info("Updating pinned server certificate after same-key renewal for " + address);
                            this.serverCert = peerCert;
                        }
                    }
                }
            }
            return body;
        }
        
        // Unsuccessful, so close the response body
        if (body != null) {
            body.close();
        }
        
        if (response.code() == 404) {
            throw new FileNotFoundException(getLoggableUrl(completeUrl).toString());
        }
        else {
            throw new HostHttpResponseException(response.code(), response.message());
        }
    }

    byte[] openHttpConnectionToByteArray(boolean useHttps, String path, String query, byte[] postBody, String contentType, long timeoutMs) throws IOException {
        HttpUrl baseUrl = useHttps ? getHttpsUrl(true) : baseUrlHttp;
        HttpUrl completeUrl;
        try {
            HttpUrl.Builder urlBuilder = baseUrl.newBuilder();
            if (path != null && !path.isEmpty()) {
                urlBuilder.encodedPath(path.startsWith("/") ? path : "/" + path);
            }
            if (query != null && !query.isEmpty()) {
                urlBuilder.encodedQuery(query);
            }
            completeUrl = urlBuilder.build();
        } catch (IllegalArgumentException e) {
            throw new IOException(e);
        }

        OkHttpClient client = (timeoutMs == 0)
                ? httpClientLongConnectNoReadTimeout
                : httpClientLongConnectTimeout.newBuilder()
                        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .callTimeout(LONG_CONNECTION_TIMEOUT + timeoutMs, TimeUnit.MILLISECONDS)
                        .build();

        boolean isServerInfo = "/serverinfo".equals(path) || "serverinfo".equals(path);
        try (ResponseBody resp = openHttpConnection(client, completeUrl, postBody, contentType)) {
            byte[] respBytes = readResponseBodyBytes(resp, isServerInfo ? MAX_SERVERINFO_RESPONSE_BYTES : MAX_HTTP_RESPONSE_BYTES);

            if (isVerbose() && !isServerInfo) {
                LimeLog.info(getLoggableUrl(completeUrl) + " -> " + new String(respBytes, StandardCharsets.UTF_8));
            }

            return respBytes;
        } catch (IOException e) {
            if (isVerbose() && !isServerInfo) {
                LimeLog.warning(getLoggableUrl(completeUrl) + " -> " + e.getMessage());
                e.printStackTrace();
            }

            throw e;
        }
    }

    private String openHttpConnectionToString(OkHttpClient client, HttpUrl baseUrl, String path) throws IOException {
        return openHttpConnectionToString(client, createUrlBuilder(baseUrl, path).build());
    }

    private String openHttpConnectionToString(OkHttpClient client, HttpUrl completeUrl) throws IOException {
        boolean isServerInfo = "/serverinfo".equals(completeUrl.encodedPath());
        try (ResponseBody resp = openHttpConnection(client, completeUrl, (byte[]) null, null)) {
            String respString = readResponseBodyString(resp, isServerInfo ? MAX_SERVERINFO_RESPONSE_BYTES : MAX_HTTP_RESPONSE_BYTES);

            if (isVerbose() && !isServerInfo) {
                LimeLog.info(getLoggableUrl(completeUrl) + " -> " + respString);
            }

            return respString;
        } catch (IOException e) {
            if (isVerbose() && !isServerInfo) {
                LimeLog.warning(getLoggableUrl(completeUrl) + " -> " + e.getMessage());
                e.printStackTrace();
            }

            throw e;
        }
    }

    public String getServerVersion(String serverInfo) throws XmlPullParserException, IOException {
        // appversion is present in all supported GFE versions
        return getXmlString(serverInfo, "appversion", true);
    }

    public boolean getServerSupportsVDisplay(String serverInfo) throws XmlPullParserException, IOException {
        String supportVdisplay = getXmlString(serverInfo, "VirtualDisplayCapable", false);
        if (supportVdisplay == null) {
            return false;
        }

        return parseXmlBoolean(supportVdisplay);
    }

    // Boost property trees emit "true"/"false"; tolerate "1"/"0" too.
    // serverinfo keys only Vibeshine sends with PyroWave enabled (paired HTTPS)
    private static final String[] PYROWAVE_SERVERINFO_KEYS = {
            "PyroWaveWireBudgetVersion", "PyroWaveHostLinkMbps",
            "PyroWaveUdpProbeVersion", "PyroWaveBandwidthProbeBytes",
    };

    /**
     * PyroWave pre-launch hint (rule PW-1, same as Moonlight Qt and iOS). SCM_PYROWAVE alone is
     * SCM_MPEG2 on stock Sunshine, so it only counts with a PyroWave* serverinfo key or with an
     * SCM bit upstream hasn't assigned (SCM_MASK_PYROWAVE_UNAMBIGUOUS). moonlight-common-c gives
     * the definitive answer after RTSP DESCRIBE.
     */
    public static boolean isPyroWaveAdvertised(String serverInfo, long codecModes) throws XmlPullParserException, IOException {
        if ((codecModes & MoonBridge.SCM_PYROWAVE) == 0) {
            return false;
        }
        if ((codecModes & MoonBridge.SCM_MASK_PYROWAVE_UNAMBIGUOUS) != 0) {
            return true;
        }
        for (String key : PYROWAVE_SERVERINFO_KEYS) {
            String value = getXmlString(serverInfo, key, false);
            if (value != null && !value.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static int parseXmlInt(String value) {
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // Unsigned 32-bit value (0 if absent or invalid), as Qt's QString::toUInt()
    private static long parseXmlUnsignedInt(String value) {
        if (value == null) {
            return 0;
        }
        try {
            long parsed = Long.parseLong(value.trim());
            return parsed >= 0 && parsed <= 0xFFFFFFFFL ? parsed : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean parseXmlBoolean(String value) {
        if (value == null) {
            return false;
        }
        value = value.trim();
        return value.equalsIgnoreCase("true") || value.equals("1");
    }

    public boolean getServerVDisplayDriverReady(String serverInfo) throws XmlPullParserException, IOException {
        String driverReady = getXmlString(serverInfo, "VirtualDisplayDriverReady", false);
        if (driverReady == null) {
            return false;
        }

        return parseXmlBoolean(driverReady);
    }

    public PairingManager.PairState getPairState() throws IOException, XmlPullParserException {
        ServerInfoResponse resp = getServerInfoResponse(true);
        PairState pairState = getPairState(resp.xml);
        return resp.overHttps ? pairState : PairState.NOT_PAIRED;
    }

    public PairingManager.PairState getPairState(String serverInfo) throws IOException, XmlPullParserException {
        String pairStatus = NvHTTP.getXmlString(serverInfo, "PairStatus", true);
        if ("1".equals(pairStatus)) {
            return PairState.PAIRED;
        }
        else if ("0".equals(pairStatus)) {
            return PairState.NOT_PAIRED;
        }
        else {
            throw new XmlPullParserException("Malformed PairStatus field: " + pairStatus);
        }
    }
    
    public long getMaxLumaPixelsH264(String serverInfo) throws XmlPullParserException, IOException {
        // MaxLumaPixelsH264 wasn't present on old GFE versions
        String str = getXmlString(serverInfo, "MaxLumaPixelsH264", false);
        if (str != null) {
            try {
                return Long.parseLong(str);
            } catch (NumberFormatException e) {
                throw new XmlPullParserException("Malformed MaxLumaPixelsH264 field: " + str);
            }
        } else {
            return 0;
        }
    }
    
    public long getMaxLumaPixelsHEVC(String serverInfo) throws XmlPullParserException, IOException {
        // MaxLumaPixelsHEVC wasn't present on old GFE versions
        String str = getXmlString(serverInfo, "MaxLumaPixelsHEVC", false);
        if (str != null) {
            try {
                return Long.parseLong(str);
            } catch (NumberFormatException e) {
                throw new XmlPullParserException("Malformed MaxLumaPixelsHEVC field: " + str);
            }
        } else {
            return 0;
        }
    }

    // Possible meaning of bits
    // Bit 0: H.264 Baseline
    // Bit 1: H.264 High
    // ----
    // Bit 8: HEVC Main
    // Bit 9: HEVC Main10
    // Bit 10: HEVC Main10 4:4:4
    // Bit 11: ???
    public long getServerCodecModeSupport(String serverInfo) throws XmlPullParserException, IOException {
        // ServerCodecModeSupport wasn't present on old GFE versions
        String str = getXmlString(serverInfo, "ServerCodecModeSupport", false);
        if (str != null) {
            try {
                return Long.parseLong(str);
            } catch (NumberFormatException e) {
                throw new XmlPullParserException("Malformed ServerCodecModeSupport field: " + str);
            }
        } else {
            return 0;
        }
    }
    
    public String getGpuType(String serverInfo) throws XmlPullParserException, IOException {
        // ServerCodecModeSupport wasn't present on old GFE versions
        return getXmlString(serverInfo, "gputype", false);
    }

    public String getGfeVersion(String serverInfo) throws XmlPullParserException, IOException {
        // ServerCodecModeSupport wasn't present on old GFE versions
        return getXmlString(serverInfo, "GfeVersion", false);
    }
    
    public boolean supports4K(String serverInfo) throws XmlPullParserException, IOException {
        // Only allow 4K on GFE 3.x. GfeVersion wasn't present on very old versions of GFE.
        String gfeVersionStr = getXmlString(serverInfo, "GfeVersion", false);
        if (gfeVersionStr == null || gfeVersionStr.startsWith("2.")) {
            return false;
        }

        return true;
    }

    public int getCurrentGame(String serverInfo) throws IOException, XmlPullParserException {
        // GFE 2.8 started keeping currentgame set to the last game played. As a result, it no longer
        // has the semantics that its name would indicate. To contain the effects of this change as much
        // as possible, we'll force the current game to zero if the server isn't in a streaming session.
        if (getXmlString(serverInfo, "state", true).endsWith("_SERVER_BUSY")) {
            String currentGameStr = getXmlString(serverInfo, "currentgame", true);
            try {
                return Integer.parseInt(currentGameStr);
            } catch (NumberFormatException e) {
                throw new XmlPullParserException("Malformed currentgame field: " + currentGameStr);
            }
        }
        else {
            return 0;
        }
    }

    public int getHttpsPort(String serverInfo) throws XmlPullParserException, IOException {
        String httpsPortStr = getXmlString(serverInfo, "HttpsPort", false);
        if (httpsPortStr == null) {
            return DEFAULT_HTTPS_PORT;
        }
        int port;
        try {
            port = Integer.parseInt(httpsPortStr);
        } catch (NumberFormatException e) {
            throw new XmlPullParserException("Malformed HttpsPort field: " + httpsPortStr);
        }
        if (port < 1 || port > 65535) {
            throw new XmlPullParserException("Malformed HttpsPort field: " + httpsPortStr);
        }
        return port;
    }

    public int getExternalPort(String serverInfo) throws XmlPullParserException, IOException {
        // This is an extension which is not present in GFE. It is present for Sunshine to be able
        // to support dynamic HTTP WAN ports without requiring the user to manually enter the port.
        String externalPortStr = getXmlString(serverInfo, "ExternalPort", false);
        if (externalPortStr == null) {
            return baseUrlHttp.port();
        }
        int port;
        try {
            port = Integer.parseInt(externalPortStr);
        } catch (NumberFormatException e) {
            throw new XmlPullParserException("Malformed ExternalPort field: " + externalPortStr);
        }
        if (port < 1 || port > 65535) {
            throw new XmlPullParserException("Malformed ExternalPort field: " + externalPortStr);
        }
        return port;
    }

    /**
     * Get an app by ID
     * @param appId The ID of the app
     * @see #getAppByName(String) for alternative.
     * @return app details, or null if no app with that ID exists
     */
    public NvApp getAppById(int appId) throws IOException, XmlPullParserException {
        LinkedList<NvApp> appList = getAppList();
        for (NvApp appFromList : appList) {
            if (appFromList.getAppId() == appId) {
                return appFromList;
            }
        }
        return null;
    }

    /**
     * Get an app by name
     * NOTE: It is perfectly valid for multiple apps to have the same name,
     * this function will only return the first one it finds.
     * Consider using getAppById instead.
     * @param appName The name of the app
     * @see #getAppById(int) for alternative.
     * @return app details, or null if no app with that name exists
     */
    public NvApp getAppByName(String appName) throws IOException, XmlPullParserException {
        LinkedList<NvApp> appList = getAppList();
        for (NvApp appFromList : appList) {
            if (appFromList.getAppName().equalsIgnoreCase(appName)) {
                return appFromList;
            }
        }
        return null;
    }

    public PairingManager getPairingManager() {
        return pm;
    }
    
    public static LinkedList<NvApp> getAppListByReader(Reader r) throws XmlPullParserException, IOException {
        XmlPullParser xpp = createXmlPullParser();
        LinkedList<NvApp> appList = new LinkedList<>();
        Stack<String> currentTag = new Stack<>();
        boolean sawRoot = false;
        boolean rootTerminated = false;
        NvApp currentApp = null;
        int appDepth = -1;
        String currentFieldName = null;
        StringBuilder currentFieldText = null;

        try {
            xpp.setInput(r);
            int eventType = xpp.getEventType();

            while (eventType != XmlPullParser.END_DOCUMENT) {
                switch (eventType) {
                case (XmlPullParser.START_TAG): {
                    String name = xpp.getName();
                    if (currentTag.size() >= MAX_XML_DEPTH) {
                        throw new XmlPullParserException("Malformed XML: Maximum nesting depth exceeded");
                    }
                    if (currentTag.isEmpty()) {
                        if (sawRoot || !"root".equals(name)) {
                            throw new XmlPullParserException("Malformed XML: Unexpected root element: " + name);
                        }
                        verifyResponseStatus(xpp);
                        sawRoot = true;
                    }
                    currentTag.push(name);
                    if ("App".equals(name)) {
                        if (currentApp != null) {
                            throw new XmlPullParserException("Malformed XML: Nested App element");
                        }
                        currentApp = new NvApp();
                        appDepth = currentTag.size();
                        appList.addLast(currentApp);
                    }
                    else if (currentApp != null && currentTag.size() == appDepth + 1 &&
                            ("AppTitle".equals(name) || "ID".equals(name) || "IsHdrSupported".equals(name) ||
                                    "UUID".equals(name) || "ArtVersion".equals(name))) {
                        currentFieldName = name;
                        currentFieldText = new StringBuilder();
                    }
                    break;
                }
                case (XmlPullParser.END_TAG): {
                    if (currentFieldText != null && currentTag.size() == appDepth + 1) {
                        String value = currentFieldText.toString();
                        if ("AppTitle".equals(currentFieldName)) {
                            if (currentFieldText.length() > 0) {
                                currentApp.setAppName(value);
                            }
                        } else if ("UUID".equals(currentFieldName)) {
                            currentApp.setUuid(value.trim());
                        } else if ("ArtVersion".equals(currentFieldName)) {
                            currentApp.setArtVersion(value.trim());
                        } else if ("ID".equals(currentFieldName)) {
                            try {
                                currentApp.setAppId(Integer.parseInt(value));
                            } catch (NumberFormatException e) {
                                throw new XmlPullParserException("Malformed app ID: " + value);
                            }
                        } else if ("IsHdrSupported".equals(currentFieldName)) {
                            if (currentFieldText.length() > 0) {
                                if ("1".equals(value)) {
                                    currentApp.setHdrSupported(true);
                                } else if ("0".equals(value)) {
                                    currentApp.setHdrSupported(false);
                                } else {
                                    throw new XmlPullParserException("Malformed IsHdrSupported value: " + value);
                                }
                            }
                        }
                        currentFieldName = null;
                        currentFieldText = null;
                    }
                    if (currentApp != null && currentTag.size() == appDepth) {
                        if (!currentApp.isInitialized()) {
                            throw new XmlPullParserException("Malformed XML: App missing ID");
                        }
                        if (currentApp.getAppName().trim().isEmpty()) {
                            throw new XmlPullParserException("Malformed XML: App missing AppTitle");
                        }
                        currentApp = null;
                        appDepth = -1;
                    }
                    String popped = currentTag.pop();
                    if (currentTag.isEmpty() && "root".equals(popped)) {
                        rootTerminated = true;
                    }
                    break;
                }
                case (XmlPullParser.TEXT):
                    if (currentFieldText != null && currentTag.size() == appDepth + 1) {
                        currentFieldText.append(xpp.getText());
                    }
                    break;
                }
                eventType = xpp.next();
            }
        } catch (RuntimeException e) {
            throw new XmlPullParserException("Malformed XML: " + e.getMessage(), xpp, e);
        }

        // Throw a malformed XML exception if we've not seen the root tag ended
        if (!rootTerminated) {
            throw new XmlPullParserException("Malformed XML: Root tag was not terminated");
        }

        return appList;
    }
    
    public String getAppListRaw() throws IOException {
        return openHttpConnectionToString(httpClientLongConnectTimeout, getHttpsUrl(true), "applist");
    }
    
    public LinkedList<NvApp> getAppList() throws HostHttpResponseException, IOException, XmlPullParserException {
        if (isVerbose()) {
            // Use the raw function so the app list is printed
            return getAppListByReader(new StringReader(getAppListRaw()));
        }
        else {
            try (final ResponseBody resp = openHttpConnection(httpClientLongConnectTimeout, getHttpsUrl(true), "applist")) {
                return getAppListByReader(new StringReader(readResponseBodyString(resp, MAX_HTTP_RESPONSE_BYTES)));
            }
        }
    }

    public void unpair() throws IOException {
        openHttpConnectionToString(httpClientLongConnectTimeout, baseUrlHttp, "unpair");
    }
    
    public InputStream getBoxArt(NvApp app) throws IOException {
        HttpUrl url = createUrlBuilder(getHttpsUrl(true), "appasset")
                .addQueryParameter("appid", Integer.toString(app.getAppId()))
                .addQueryParameter("AssetType", "2")
                .addQueryParameter("AssetIdx", "0")
                .build();
        ResponseBody resp = openHttpConnection(httpClientLongConnectTimeout, url, (byte[]) null, null);
        return resp.byteStream();
    }
    
    public int getServerMajorVersion(String serverInfo) throws XmlPullParserException, IOException {
        return getServerAppVersionQuad(serverInfo)[0];
    }
    
    public int[] getServerAppVersionQuad(String serverInfo) throws XmlPullParserException, IOException {
        String serverVersion = getServerVersion(serverInfo);
        String[] serverVersionSplit = serverVersion.split("\\.");
        if (serverVersionSplit.length != 4) {
            throw new XmlPullParserException("Malformed server version field: " + serverVersion);
        }
        int[] ret = new int[serverVersionSplit.length];
        for (int i = 0; i < ret.length; i++) {
            try {
                ret[i] = Integer.parseInt(serverVersionSplit[i]);
            } catch (NumberFormatException e) {
                throw new XmlPullParserException("Malformed server version field: " + serverVersion);
            }
        }
        return ret;
    }

    final private static char[] hexArray = "0123456789ABCDEF".toCharArray();
    private static String bytesToHex(byte[] bytes) {
        char[] hexChars = new char[bytes.length * 2];
        for ( int j = 0; j < bytes.length; j++ ) {
            int v = bytes[j] & 0xFF;
            hexChars[j * 2] = hexArray[v >>> 4];
            hexChars[j * 2 + 1] = hexArray[v & 0x0F];
        }
        return new String(hexChars);
    }
    
    // virtualDisplay and scaleFactor are Apollo/Vibeshine extensions. Only send them when the host
    // advertised VirtualDisplayCapable, and only send virtualDisplay when the user made an explicit
    // choice (an explicit virtualDisplay=0 makes Vibeshine override its own per-client policy).
    // As Moonlight Qt and iOS (rule VD-1), virtualDisplay=1 is only sent while the host's driver is
    // ready; forcing it would fail, so the host policy (its default display) applies instead.
    private static void addVirtualDisplayParameters(HttpUrl.Builder url, boolean capable, boolean ready, int mode, int scaleFactor) {
        if (!capable) {
            return;
        }
        if ((mode == StreamConfiguration.VIRTUAL_DISPLAY_ON && ready) ||
                mode == StreamConfiguration.VIRTUAL_DISPLAY_OFF) {
            url.addQueryParameter("virtualDisplay", Integer.toString(mode));
        }
        if (scaleFactor > 0 && scaleFactor != 100) {
            url.addQueryParameter("scaleFactor", Integer.toString(scaleFactor));
        }
    }

    // clientName (Apollo/Vibeshine) names this device in the host's session and virtual display
    // UI. Other hosts ignore unknown launch parameters, so it is always sent when known.
    static void addClientParameters(HttpUrl.Builder url, boolean capable, boolean ready, int mode,
                                    int scaleFactor, String clientName, boolean vrr, int psmap) {
        addVirtualDisplayParameters(url, capable, ready, mode, scaleFactor);
        if (clientName != null) {
            clientName = clientName.replaceAll("[\\p{Cntrl}]", "").trim();
            if (clientName.length() > 64) {
                clientName = clientName.substring(0, 64).trim();
            }
            if (!clientName.isEmpty()) {
                url.addQueryParameter("clientName", clientName);
            }
        }
        if (vrr) {
            url.addQueryParameter("clientVrrRequested", "1");
        }
        if (psmap != 0) {
            url.addQueryParameter("psmap", Integer.toString(psmap));
        }
    }

    static void appendCommonQuery(HttpUrl.Builder launchUrlBuilder, String extraQueryParams) {
        if (extraQueryParams != null && !extraQueryParams.isEmpty()) {
            String baseQuery = launchUrlBuilder.build().encodedQuery();
            if (baseQuery != null && !baseQuery.isEmpty()) {
                launchUrlBuilder.encodedQuery(baseQuery + (extraQueryParams.startsWith("&") ? extraQueryParams : "&" + extraQueryParams));
            }
            else {
                launchUrlBuilder.encodedQuery(extraQueryParams.startsWith("&") ? extraQueryParams.substring(1) : extraQueryParams);
            }
        }
    }

    public boolean launchApp(ConnectionContext context, String verb, int appId, boolean enableHdr) throws IOException, XmlPullParserException {
        // Using an FPS value over 60 causes SOPS to default to 720p60,
        // so force it to 0 to ensure the correct resolution is set. We
        // used to use 60 here but that locked the frame rate to 60 FPS
        // on GFE 3.20.3.
        int fps = context.isNvidiaServerSoftware && context.streamConfig.getLaunchRefreshRate() > 60 ?
                0 : context.streamConfig.getLaunchRefreshRate();

        boolean enableSops = context.streamConfig.getSops();
        if (context.isNvidiaServerSoftware) {
            // Using an unsupported resolution (not 720p, 1080p, or 4K) causes
            // GFE to force SOPS to 720p60. This is fine for < 720p resolutions like
            // 360p or 480p, but it is not ideal for 1440p and other resolutions.
            // When we detect an unsupported resolution, disable SOPS unless it's under 720p.
            // FIXME: Detect support resolutions using the serverinfo response, not a hardcoded list
            if (context.negotiatedWidth * context.negotiatedHeight > 1280 * 720 &&
                    context.negotiatedWidth * context.negotiatedHeight != 1920 * 1080 &&
                    context.negotiatedWidth * context.negotiatedHeight != 3840 * 2160) {
                LimeLog.info("Disabling SOPS due to non-standard resolution: "+context.negotiatedWidth+"x"+context.negotiatedHeight);
                enableSops = false;
            }
        }

        HttpUrl.Builder launchUrlBuilder = createUrlBuilder(getHttpsUrl(true), verb)
                .addQueryParameter("appid", Integer.toString(appId))
                .addQueryParameter("mode", context.negotiatedWidth + "x" + context.negotiatedHeight + "x" + fps)
                .addQueryParameter("additionalStates", "1")
                .addQueryParameter("sops", enableSops ? "1" : "0")
                .addQueryParameter("rikey", bytesToHex(context.riKey.getEncoded()))
                .addQueryParameter("rikeyid", Integer.toString(context.riKeyId));
        if (enableHdr) {
            launchUrlBuilder
                    .addQueryParameter("hdrMode", "1")
                    .addQueryParameter("clientHdrCapVersion", "0")
                    .addQueryParameter("clientHdrCapSupportedFlagsInUint32", "0")
                    .addQueryParameter("clientHdrCapMetaDataId", "NV_STATIC_METADATA_TYPE_1")
                    .addQueryParameter("clientHdrCapDisplayData", "0x0x0x0x0x0x0x0x0x0x0");
        }
        launchUrlBuilder
                .addQueryParameter("localAudioPlayMode", context.streamConfig.getPlayLocalAudio() ? "1" : "0")
                .addQueryParameter("surroundAudioInfo", Integer.toString(context.streamConfig.getAudioConfiguration().getSurroundAudioInfo()))
                .addQueryParameter("remoteControllersBitmap", Integer.toString(context.streamConfig.getAttachedGamepadMask()))
                .addQueryParameter("gcmap", Integer.toString(context.streamConfig.getAttachedGamepadMask()))
                .addQueryParameter("gcpersist", context.streamConfig.getPersistGamepadsAfterDisconnect() ? "1" : "0");

        addClientParameters(launchUrlBuilder, context.hostVirtualDisplayCapable, context.hostVirtualDisplayDriverReady,
                context.streamConfig.getVirtualDisplayMode(), context.streamConfig.getResolutionScaleFactor(),
                context.streamConfig.getClientName(), context.streamConfig.getClientVrrRequested(),
                context.streamConfig.getAttachedPlayStationGamepadMask());
        appendCommonQuery(launchUrlBuilder, MoonBridge.getLaunchUrlQueryParameters());

        String xmlStr = openHttpConnectionToString(httpClientLongConnectNoReadTimeout, launchUrlBuilder.build());
        if ((verb.equals("launch") && !getXmlString(xmlStr, "gamesession", true).equals("0") ||
                (verb.equals("resume") && !getXmlString(xmlStr, "resume", true).equals("0")))) {
            // sessionUrl0 will be missing for older GFE versions
            context.rtspSessionUrl = getXmlString(xmlStr, "sessionUrl0", false);

            // Vibeshine may attach a non-fatal warning to a successful launch/resume
            String[] warning = parseLaunchWarning(xmlStr);
            context.clientWarning = warning != null ? warning[0] : null;
            context.clientWarningMessage = warning != null ? warning[1] : null;
            return true;
        }
        else {
            return false;
        }
    }
    
    /**
     * Vibeshine remote-session action tiles (Disconnect Monitor/Input, Terminate): the host
     * performs the action inside /launch and replies status 410 with a human-readable
     * message instead of starting a stream. Returns that message, or null if the host
     * unexpectedly accepted it as a normal launch. Other failures are thrown.
     */
    public String performHostAction(NvApp app) throws IOException, XmlPullParserException {
        // The host requires the usual launch parameters even though no stream is created.
        // Use a throwaway input key.
        java.security.SecureRandom random = new java.security.SecureRandom();
        byte[] riKey = new byte[16];
        random.nextBytes(riKey);

        HttpUrl.Builder action = createUrlBuilder(getHttpsUrl(true), "launch")
                .addQueryParameter("appid", Integer.toString(app.getAppId()))
                .addQueryParameter("rikey", bytesToHex(riKey))
                .addQueryParameter("rikeyid", Integer.toString(random.nextInt(Integer.MAX_VALUE - 1) + 1))
                .addQueryParameter("localAudioPlayMode", "0");
        if (app.getUuid() != null) {
            action.addQueryParameter("appuuid", app.getUuid());
        }
        String xmlStr = openHttpConnectionToString(httpClientLongConnectNoReadTimeout, action.build());
        try {
            getXmlString(xmlStr, "gamesession", false);
        } catch (HostHttpResponseException e) {
            if (e.getErrorCode() == 410) {
                return e.getErrorMessage() != null ? e.getErrorMessage() : "";
            }
            throw e;
        }
        return null;
    }

    // Vibeshine asks for some actions (e.g. Terminate from a secondary client) to be
    // confirmed by launching the same tile again within 60 seconds.
    public static boolean isHostActionConfirmationPrompt(String message) {
        return message != null && message.toLowerCase(java.util.Locale.ROOT).contains("again within");
    }

    public boolean quitApp() throws IOException, XmlPullParserException {
        String xmlStr = openHttpConnectionToString(httpClientLongConnectNoReadTimeout, getHttpsUrl(true), "cancel");
        if (getXmlString(xmlStr, "cancel", true).equals("0")) {
            return false;
        }

        // Newer GFE versions will just return success even if quitting fails
        // if we're not the original requestor.
        if (getCurrentGame(getServerInfo(true)) != 0) {
            // Generate a synthetic GfeResponseException letting the caller know
            // that they can't kill someone else's stream.
            throw new HostHttpResponseException(599, "");
        }

        return true;
    }

    /**
     * Result of a paired-HTTPS request whose HTTP error statuses are handed back to the
     * caller instead of being thrown (Vibeshine's JSON/XML APIs carry details in error bodies).
     */
    public static class HttpsResponse {
        public final int code;
        public final String body;

        HttpsResponse(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private HttpsResponse requestHttps(OkHttpClient client, HttpUrl url, boolean post) throws IOException {
        Request.Builder builder = new Request.Builder().url(url);
        if (post) {
            builder.post(RequestBody.create(new byte[0], null));
        }
        else {
            builder.get();
        }

        try (Response response = performAndroidTlsHack(client).newCall(builder.build()).execute()) {
            ResponseBody body = response.body();
            String bodyString = body != null ? readResponseBodyString(body, MAX_HTTP_RESPONSE_BYTES) : "";
            if (isVerbose()) {
                LimeLog.info(url.encodedPath()+" -> "+response.code()+" "+bodyString);
            }
            return new HttpsResponse(response.code(), bodyString);
        }
    }

    /**
     * GET a paired-HTTPS API path (e.g. "api/hardware-metrics") with the usual uniqueid/uuid
     * query parameters. HTTP error statuses are returned, transport errors throw.
     */
    public HttpsResponse getHttpsApi(String pathSegments) throws IOException {
        HttpUrl url = getHttpsUrl(true).newBuilder()
                .addPathSegments(pathSegments)
                .addQueryParameter("uniqueid", uniqueId)
                .addQueryParameter("uuid", UUID.randomUUID().toString())
                .build();
        return requestHttps(httpClientLongConnectTimeout, url, false);
    }

    /**
     * Vibeshine runtime bitrate: GET /bitrate?bitrate=kbps on the paired HTTPS port while
     * we own an active session. Returns the bitrate the host applied (it clamps to its
     * configured maximum). Throws HostHttpResponseException if the host refused.
     */
    public int setRuntimeBitrate(int bitrateKbps) throws IOException, XmlPullParserException {
        String xmlStr = openHttpConnectionToString(httpClientLongConnectTimeout,
                createUrlBuilder(getHttpsUrl(true), "bitrate")
                        .addQueryParameter("bitrate", Integer.toString(bitrateKbps)).build());
        int applied = parseXmlInt(getXmlString(xmlStr, "bitrate", true));
        if (applied <= 0) {
            throw new HostHttpResponseException(500, "Host did not report the applied bitrate");
        }
        return applied;
    }

    // Rule LW-1, as Moonlight Qt's LaunchWarning: longer host text is treated as missing
    static final int LAUNCH_WARNING_MAX_MESSAGE_BYTES = 512;
    private static final int LAUNCH_WARNING_MAX_RESPONSE_CHARS = 16384;
    private static final int LAUNCH_WARNING_MAX_CODE_CHARS = 64;

    /**
     * Host text is shown as plain text in a toast: control and format characters (which could
     * reorder or hide text) are dropped, except the joiners emoji and many scripts need, and
     * whitespace is collapsed. Returns null when nothing is left or the text is over
     * LAUNCH_WARNING_MAX_MESSAGE_BYTES UTF-8 bytes.
     */
    static String sanitizeLaunchWarningMessage(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder text = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int codePoint = raw.codePointAt(i);
            i += Character.charCount(codePoint);
            int type = Character.getType(codePoint);
            if (Character.isWhitespace(codePoint) || codePoint == 0x2028 || codePoint == 0x2029) {
                text.append(' ');
            }
            else if (type == Character.CONTROL ||
                    (type == Character.FORMAT && codePoint != 0x200C && codePoint != 0x200D)) {
                continue;
            }
            else {
                text.appendCodePoint(codePoint);
            }
        }
        String result = text.toString().replaceAll(" {2,}", " ").trim();
        if (result.isEmpty() ||
                result.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > LAUNCH_WARNING_MAX_MESSAGE_BYTES) {
            return null;
        }
        return result;
    }

    /**
     * The optional clientWarning (+ clientWarningMessage) of a launch/resume response that started
     * a stream, as {code, message or null}, or null (rule LW-1, as Moonlight Qt). A warning never
     * changes launch success; oversized responses, DTDs and duplicate fields are ignored.
     */
    static String[] parseLaunchWarning(String xml) {
        if (xml == null || xml.length() > LAUNCH_WARNING_MAX_RESPONSE_CHARS || xml.contains("<!DOCTYPE")) {
            return null;
        }
        try {
            XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
            factory.setNamespaceAware(true);
            XmlPullParser xpp = factory.newPullParser();
            xpp.setInput(new StringReader(xml));

            boolean root = false, success = false, started = false;
            String code = null, message = null;
            boolean messageSeen = false;
            int eventType = xpp.getEventType();
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    int depth = xpp.getDepth();
                    String name = xpp.getName();
                    boolean noNamespace = xpp.getNamespace() == null || xpp.getNamespace().isEmpty();
                    if (depth == 1) {
                        if (root || !"root".equals(name) || !noNamespace) {
                            return null;
                        }
                        root = true;
                        success = "200".equals(xpp.getAttributeValue(XmlPullParser.NO_NAMESPACE, "status_code"));
                    }
                    else if (depth == 2 && noNamespace) {
                        if ("clientWarning".equals(name)) {
                            if (code != null) {
                                return null;
                            }
                            code = xpp.nextText().trim();
                        }
                        else if ("clientWarningMessage".equals(name)) {
                            if (messageSeen) {
                                return null;
                            }
                            messageSeen = true;
                            message = sanitizeLaunchWarningMessage(xpp.nextText());
                        }
                        else if ("gamesession".equals(name) || "resume".equals(name)) {
                            started = "1".equals(xpp.nextText().trim()) || started;
                        }
                    }
                }
                eventType = xpp.next();
            }
            // A message travels with a warning code; on its own it is not a warning
            if (!root || !success || !started || code == null || code.isEmpty() ||
                    code.length() > LAUNCH_WARNING_MAX_CODE_CHARS) {
                return null;
            }
            return new String[] {code, message};
        } catch (XmlPullParserException | IOException e) {
            return null;
        }
    }

    /** An optional serverinfo field, or null. */
    public static String getServerInfoTag(String serverInfo, String tag) throws XmlPullParserException, IOException {
        return getXmlString(serverInfo, tag, false);
    }

    /** The host name or address this client reaches the PC under. */
    public String getHostName() {
        return baseUrlHttp.host();
    }

    boolean hasHttpsIdentity() {
        return serverCert != null || preferHttps;
    }

    /**
     * Vibeshine PyroWave UDP probe (PyroWaveUdpProbeVersion=1): the verified HTTPS request, not yet
     * executed, to the already resolved address the UDP receiver uses, so that the sender and the
     * receiver agree on the address family. The call's whole duration is bounded by timeoutMs.
     */
    Call newPyroWaveUdpProbeCall(InetAddress address, String query, long timeoutMs) throws IOException {
        if (!hasHttpsIdentity()) {
            throw new IOException("A paired HTTPS host is required for PyroWave calibration");
        }
        // Keep the original hostname for CA validation, but use the same address as the UDP receiver.
        HttpUrl base = getHttpsUrl(true);
        HttpUrl.Builder probe = createUrlBuilder(base, "pyrowave-udp-probe");
        probe.encodedQuery(probe.build().encodedQuery() + "&" + query);
        Request request = new Request.Builder().url(probe.build()).get().build();
        OkHttpClient client = httpClientLongConnectTimeout.newBuilder()
                .dns(hostname -> java.util.Collections.singletonList(address))
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build();
        return performAndroidTlsHack(client).newCall(request);
    }

    public static class SleepResult {
        // True only when the host replied 202 with SleepAccepted=1. Even then sleep is
        // not confirmed, only accepted.
        public final boolean accepted;
        public final int statusCode;
        public final String message;

        SleepResult(boolean accepted, int statusCode, String message) {
            this.accepted = accepted;
            this.statusCode = statusCode;
            this.message = message;
        }
    }

    private static SleepResult parsePowerActionError(HttpsResponse resp) {
        String message = null;
        try {
            Reader r = new StringReader(resp.body);
            XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
            XmlPullParser xpp = factory.newPullParser();
            xpp.setInput(r);
            for (int ev = xpp.getEventType(); ev != XmlPullParser.END_DOCUMENT; ev = xpp.next()) {
                if (ev == XmlPullParser.START_TAG && "root".equals(xpp.getName())) {
                    message = xpp.getAttributeValue(XmlPullParser.NO_NAMESPACE, "status_message");
                    break;
                }
            }
        } catch (XmlPullParserException | IOException ignored) {
        }
        return new SleepResult(false, resp.code, message);
    }

    // Granted (PowerActionVersion=1, SleepSupported=1, SleepAllowed=1) but SleepAvailable != 1:
    // an app retained for Resume or a session still starting/tearing down blocks sleep.
    static boolean isSleepGranted(String capsBody) throws XmlPullParserException, IOException {
        return parseXmlInt(getXmlString(new StringReader(capsBody), "PowerActionVersion", false, false)) == 1 &&
                parseXmlInt(getXmlString(new StringReader(capsBody), "SleepSupported", false, false)) == 1 &&
                parseXmlInt(getXmlString(new StringReader(capsBody), "SleepAllowed", false, false)) == 1;
    }

    static boolean isSleepAvailable(String capsBody) throws XmlPullParserException, IOException {
        return parseXmlInt(getXmlString(new StringReader(capsBody), "SleepAvailable", false, false)) == 1;
    }

    // Quit and Sleep: discovery is re-read (never the sleep POST) this often while waiting
    private static final long SLEEP_AVAILABILITY_POLL_MS = 500;

    public SleepResult requestHostSleep() throws IOException, XmlPullParserException {
        return requestHostSleep(0);
    }

    /**
     * Vibeshine power action v1: fetch a fresh single-use token from GET /power-actions/v1,
     * then send exactly one empty POST /power-actions/v1/sleep?token=... (no other query
     * arguments, no body, no redirects, no automatic retries). Only call this after an
     * explicit user confirmation and only if serverinfo advertised PowerActionVersion=1,
     * SleepSupported=1 and SleepAllowed=1.
     *
     * availabilityWaitMs > 0 (Quit and Sleep, right after quitting the app): while the host
     * grants sleep but reports SleepAvailable=0, re-read discovery for up to that long. A newer
     * discovery replaces the host's previous token, so only the last one is used.
     */
    public SleepResult requestHostSleep(long availabilityWaitMs) throws IOException, XmlPullParserException {
        HttpUrl httpsUrl = getHttpsUrl(true);

        long deadline = System.nanoTime() / 1000000 + availabilityWaitMs;
        HttpsResponse caps;
        for (;;) {
            caps = requestHttps(httpClientLongConnectTimeout,
                    httpsUrl.newBuilder()
                            .addPathSegments("power-actions/v1")
                            .addQueryParameter("uniqueid", uniqueId)
                            .addQueryParameter("uuid", UUID.randomUUID().toString())
                            .build(), false);
            if (caps.code != 200 || !isSleepGranted(caps.body) || isSleepAvailable(caps.body) ||
                    System.nanoTime() / 1000000 + SLEEP_AVAILABILITY_POLL_MS > deadline) {
                break;
            }
            try {
                Thread.sleep(SLEEP_AVAILABILITY_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (caps.code == 404) {
            throw new FileNotFoundException("power-actions/v1");
        }
        if (caps.code != 200) {
            return parsePowerActionError(caps);
        }

        if (!isSleepGranted(caps.body)) {
            return new SleepResult(false, 403, null);
        }
        if (!isSleepAvailable(caps.body)) {
            return new SleepResult(false, 409, null);
        }
        String token = getXmlString(new StringReader(caps.body), "SleepToken", false, false);
        if (token == null || token.trim().isEmpty()) {
            return new SleepResult(false, 409, null);
        }

        // The host rejects any query argument besides the token, so don't add uniqueid/uuid
        OkHttpClient noRetryClient = httpClientLongConnectTimeout.newBuilder()
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
        HttpsResponse resp = requestHttps(noRetryClient,
                httpsUrl.newBuilder()
                        .addPathSegments("power-actions/v1/sleep")
                        .addQueryParameter("token", token.trim())
                        .build(), true);
        if (resp.code == 202 &&
                parseXmlBoolean(getXmlString(new StringReader(resp.body), "SleepAccepted", false, false))) {
            return new SleepResult(true, 202, null);
        }
        return parsePowerActionError(resp);
    }
}

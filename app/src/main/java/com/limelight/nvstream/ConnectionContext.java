package com.limelight.nvstream;

import com.limelight.nvstream.http.ComputerDetails;

import java.security.cert.X509Certificate;

import javax.crypto.SecretKey;

public class ConnectionContext {
    public ComputerDetails.AddressTuple serverAddress;
    public int httpsPort;
    public boolean isNvidiaServerSoftware;
    public X509Certificate serverCert;
    public boolean preferHttps;
    public StreamConfiguration streamConfig;
    public NvConnectionListener connListener;
    public SecretKey riKey;
    public int riKeyId;
    
    // This is the version quad from the appversion tag of /serverinfo
    public String serverAppVersion;
    public String serverGfeVersion;
    public int serverCodecModeSupport;

    // Virtual display capabilities from /serverinfo (Apollo/Vibeshine only)
    public boolean hostVirtualDisplayCapable;
    public boolean hostVirtualDisplayDriverReady;
    public boolean hostVirtualDisplayHdrCapable;

    // This is the sessionUrl0 tag from /resume and /launch
    public String rtspSessionUrl;

    // Non-fatal clientWarning (+ clientWarningMessage) from /launch or /resume (Vibeshine)
    public String clientWarning;
    public String clientWarningMessage;
    
    public int negotiatedWidth, negotiatedHeight;
    public boolean negotiatedHdr;

    public int negotiatedRemoteStreaming;
    public int negotiatedPacketSize;

    // PyroWave pacing hint (x-ss-video[0].pyrowaveLinkMbps): this device's wired link speed, 0 if unknown
    public int pyrowaveLinkMbps;

    public int videoCapabilities;
}

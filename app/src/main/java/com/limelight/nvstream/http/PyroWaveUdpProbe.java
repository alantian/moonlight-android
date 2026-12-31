package com.limelight.nvstream.http;

import android.os.Process;

import com.limelight.LimeLog;
import com.limelight.nvstream.jni.PyroWaveLinkPolicy;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;

/**
 * Vibeshine PyroWave UDP probe (GET /pyrowave-udp-probe), ported from Nonary Moonlight Qt
 * app/backend/pyrowaveudpprobe.* and NvHTTP::probePyroWaveUdp (GPLv3), as the iOS port does it.
 * Call only for paired hosts advertising PyroWaveUdpProbeVersion=1.
 */
public final class PyroWaveUdpProbe {
    private static final int TIMEOUT_MS = 6000;
    private static final SecureRandom random = new SecureRandom();

    private PyroWaveUdpProbe() {}

    /** A probe failure with a message for the user. */
    public static final class ProbeException extends Exception {
        public ProbeException(String message) {
            super(message);
        }
    }

    /**
     * Runs one probe: opens an ephemeral UDP receiver for the host's address family, asks the
     * paired host over verified HTTPS to send kbps for 2 s as packetSize-byte payloads, and grades
     * the received sequence numbers. With useHandshake (PyroWaveUdpHandshakeVersion=1) the
     * receiver first sends the token to the sender port announced in X-PyroWave-Udp-Port, so no
     * unsolicited inbound UDP is needed. With burstFps (PyroWaveUdpProbeBurstVersion=1) the host
     * sends the same packets as frames paced at paceKbps; only loss is meaningful then.
     * Blocking (about 2-6 s); never call on the main thread.
     */
    public static PyroWaveLinkPolicy.Result probe(NvHTTP http, InetAddress host, int kbps, int packetSize, AtomicBoolean cancelled,
                                                  boolean useHandshake, int burstFps, int paceKbps)
            throws ProbeException, IOException {
        if (!http.hasHttpsIdentity() || kbps < PyroWaveLinkPolicy.MINIMUM_KBPS || kbps > PyroWaveLinkPolicy.MAXIMUM_KBPS ||
                packetSize < 256 || packetSize > 1392 ||
                (burstFps != 0 && (burstFps < 10 || burstFps > 500 || paceKbps < kbps || paceKbps > 9999999))) {
            throw new ProbeException("Invalid or unauthenticated PyroWave UDP probe");
        }
        if (cancelled.get()) throw new ProbeException("Calibration stopped.");
        // 32 lowercase hex characters, as the host requires
        byte[] tokenBytes = new byte[16];
        random.nextBytes(tokenBytes);
        StringBuilder tokenHex = new StringBuilder();
        for (byte b : tokenBytes) {
            tokenHex.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        final String token = tokenHex.toString();
        final long expected = (long) kbps * PyroWaveLinkPolicy.DURATION_MS / (8L * (packetSize + 134));

        DatagramSocket socket;
        try {
            socket = new DatagramSocket(null);
            socket.setReuseAddress(false);
            socket.setReceiveBufferSize(8 * 1024 * 1024);
            socket.setSoTimeout(1);
            socket.bind(new InetSocketAddress(InetAddress.getByAddress(
                    new byte[host instanceof Inet6Address ? 16 : 4]), 0));
        } catch (IOException e) {
            throw new ProbeException("Could not open the PyroWave UDP receiver: " + e.getMessage());
        }
        Receiver receiver = new Receiver(socket, host, token.getBytes(StandardCharsets.US_ASCII),
                packetSize, (int) expected, useHandshake, cancelled);
        try {
            receiver.start();
            String query = "kbps=" + kbps + "&port=" + socket.getLocalPort() + "&packetsize=" + packetSize +
                    "&token=" + token + (useHandshake ? "&handshake=1" : "") +
                    (burstFps != 0 ? "&fps=" + burstFps + "&pacekbps=" + paceKbps : "");
            Call call = http.newPyroWaveUdpProbeCall(host, query, TIMEOUT_MS);
            receiver.call = call;
            if (cancelled.get()) {
                call.cancel();
            }

            String body;
            int status;
            String headerError = null;
            try (Response response = call.execute()) {
                status = response.code();
                if (useHandshake && status >= 200 && status < 300) {
                    // The host flushes these headers, then waits for the token before it sends
                    headerError = receiver.startHandshake(response.header("X-PyroWave-Udp-Port"));
                }
                body = headerError != null ? "" : readBody(response);
            } catch (IOException e) {
                if (cancelled.get()) {
                    throw new ProbeException("Calibration stopped.");
                }
                if (e instanceof InterruptedIOException) {
                    receiver.finish();
                    String message = String.format(Locale.US,
                            "PyroWave UDP test timed out after %d ms: %s. No bandwidth recommendation is available.",
                            TIMEOUT_MS, receiver.timeoutDescription());
                    LimeLog.warning(message);
                    throw new ProbeException(message);
                }
                throw e;
            }
            if (cancelled.get()) {
                throw new ProbeException("Calibration stopped.");
            }

            // Allow a bounded reordered tail; its delay is still scored against the
            // sender schedule, never forgiven as good throughput.
            if (headerError == null) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ProbeException("Calibration stopped.");
                }
            }
            receiver.finish();

            if (headerError != null) {
                throw new ProbeException(headerError);
            }
            if (status >= 400) {
                // The host explains rejected tests (for example, while a stream is active) in plain text
                String reason = body.substring(0, Math.min(body.length(), 1024)).trim();
                if (reason.isEmpty()) {
                    reason = "The host rejected the bandwidth test (HTTP " + status + ").";
                }
                LimeLog.warning("PyroWave UDP test rejected: " + status + " " + reason);
                throw new ProbeException("PyroWave UDP test: " + reason);
            }
            if (useHandshake && !receiver.handshakeStarted()) {
                throw new ProbeException("Update Vibeshine to support the PyroWave UDP handshake");
            }
            if (receiver.sendError != null) {
                throw new ProbeException(receiver.sendError);
            }

            long sent;
            double senderMs;
            long retries = 0;
            int sendError = 0;
            try {
                // Throws HostHttpResponseException with the host's reason for a status_code 500 document
                NvHTTP.getXmlString(body, "root", false);
                Long hostExpected = parseUnsigned(NvHTTP.getXmlString(body, "expected", false));
                Long hostSent = parseUnsigned(NvHTTP.getXmlString(body, "sent", false));
                Double elapsed = parseDouble(NvHTTP.getXmlString(body, "elapsedMs", false));
                if (hostExpected == null || hostExpected != expected || hostSent == null || hostSent > expected ||
                        elapsed == null) {
                    throw new ProbeException("Invalid PyroWave UDP probe result");
                }
                sent = hostSent;
                senderMs = elapsed;
                // Optional host send diagnostics; older hosts omit them
                Long hostRetries = parseUnsigned(NvHTTP.getXmlString(body, "sendRetries", false));
                if (hostRetries != null) {
                    retries = hostRetries;
                }
                String lastError = NvHTTP.getXmlString(body, "lastSendError", false);
                if (lastError != null) {
                    try {
                        sendError = Integer.parseInt(lastError.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            } catch (HostHttpResponseException e) {
                throw new ProbeException(e.getErrorMessage() != null && !e.getErrorMessage().trim().isEmpty() ?
                        e.getErrorMessage() : "PyroWave UDP probe failed");
            } catch (XmlPullParserException | NumberFormatException e) {
                throw new ProbeException("Invalid PyroWave UDP probe result");
            }

            // Burst-v1 uses this exact wire charge for its 1 ms groups. Keep the
            // final group's holes visible even when its last packet arrived.
            int burstWireBytes = packetSize + 48 + 8 + (host instanceof Inet6Address ? 40 : 20) + 38;
            int burstGroupPackets = Math.max(1, paceKbps / 8 / burstWireBytes);
            // Arrival times are read times on Android, as Moonlight Qt off Darwin: no kernel
            // timestamps, so no separate read delay either.
            return PyroWaveLinkPolicy.summarize(kbps, expected, sent, senderMs, retries, sendError,
                    false, 0, receiver.arrivals, burstFps, burstGroupPackets);
        } finally {
            receiver.finish();
            socket.close();
        }
    }

    // Prefer IPv4 for a dual-stack name, keeping literal IPv6 and IPv6-only hosts.
    // The HTTPS request is pinned to this same address so both agree on the family.
    public static InetAddress resolve(String hostname, AtomicBoolean cancelled) throws ProbeException {
        if (cancelled.get()) {
            throw new ProbeException("Calibration stopped.");
        }
        if (hostname == null || hostname.isEmpty()) {
            throw new ProbeException("The PyroWave UDP host is empty");
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(hostname);
            for (InetAddress address : addresses) {
                if (address instanceof Inet4Address) {
                    return address;
                }
            }
            if (addresses.length > 0) {
                return addresses[0];
            }
        } catch (UnknownHostException e) {
            throw new ProbeException("Could not resolve PyroWave UDP host '" + hostname + "': " + e.getMessage());
        }
        throw new ProbeException("Could not resolve PyroWave UDP host '" + hostname + "'");
    }

    // Reads the response, stopping early once a close-delimited handshake reply is complete
    private static String readBody(Response response) throws IOException {
        ResponseBody responseBody = response.body();
        if (responseBody == null) {
            return "";
        }
        BufferedSource source = responseBody.source();
        Buffer buffer = new Buffer();
        // Bounded: a valid reply is small, a rejection is plain text
        while (buffer.size() <= 64 * 1024 && source.read(buffer, 8192) != -1) {
            if (completeCloseDelimitedResponse(response, buffer.snapshot().utf8())) {
                break;
            }
        }
        return buffer.readUtf8();
    }

    /**
     * Compatibility for handshake hosts that send complete success/error XML but retain their
     * close-delimited HTTP connection. Never bypasses explicit HTTP body framing.
     */
    static boolean completeCloseDelimitedResponse(Response response, String body) {
        String connection = response.header("Connection");
        if (response.code() != 200 || response.header("Content-Length") != null ||
                response.header("Transfer-Encoding") != null || connection == null ||
                !connection.trim().equalsIgnoreCase("close") || response.header("X-PyroWave-Udp-Port") == null ||
                body.isEmpty() || body.getBytes(StandardCharsets.UTF_8).length > 4096) {
            return false;
        }
        // A strict parse of the whole bounded document rejects partial XML and trailing junk
        try {
            XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
            factory.setNamespaceAware(true);
            XmlPullParser xpp = factory.newPullParser();
            xpp.setInput(new StringReader(body));
            int depth = 0;
            boolean rootSeen = false, rootClosed = false, success = false, hostError = false;
            boolean expected = false, sent = false, elapsed = false;
            for (int event = xpp.getEventType(); event != XmlPullParser.END_DOCUMENT; event = xpp.next()) {
                if (event == XmlPullParser.START_TAG) {
                    if (rootClosed) {
                        return false;
                    }
                    if (depth == 0) {
                        if (rootSeen || !"root".equals(xpp.getName())) {
                            return false;
                        }
                        rootSeen = true;
                        String statusCode = xpp.getAttributeValue(null, "status_code");
                        String statusMessage = xpp.getAttributeValue(null, "status_message");
                        success = "200".equals(statusCode);
                        // The host can fail after announcing the port; deliver its reason too
                        hostError = "500".equals(statusCode) && statusMessage != null && !statusMessage.trim().isEmpty();
                    }
                    else if (depth == 1) {
                        expected |= "expected".equals(xpp.getName());
                        sent |= "sent".equals(xpp.getName());
                        elapsed |= "elapsedMs".equals(xpp.getName());
                    }
                    depth++;
                }
                else if (event == XmlPullParser.END_TAG) {
                    if (--depth == 0) {
                        rootClosed = true;
                    }
                }
                else if (event == XmlPullParser.TEXT && rootClosed && !xpp.isWhitespace()) {
                    return false;
                }
            }
            return rootClosed && (hostError || (success && expected && sent && elapsed));
        } catch (XmlPullParserException | IOException e) {
            return false;
        }
    }

    private static Long parseUnsigned(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        if (text.isEmpty() || text.length() > 18) {
            return null;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < '0' || text.charAt(i) > '9') {
                return null;
            }
        }
        return Long.parseLong(text);
    }

    private static Double parseDouble(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        try {
            double parsed = Double.parseDouble(value.trim());
            return Double.isInfinite(parsed) || Double.isNaN(parsed) ? null : parsed;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Owns the receiving side. A dedicated thread drains the socket, stamps each authenticated
     * packet's first arrival, repeats the handshake token every 100 ms until the first measured
     * packet, and cancels the HTTPS request when the calibration is stopped.
     */
    private static final class Receiver extends Thread {
        private final DatagramSocket socket;
        private final InetAddress host;
        private final byte[] token;
        private final int packetSize;
        private final boolean useHandshake;
        private final AtomicBoolean cancelled;
        final long[] arrivals;

        volatile Call call;
        private volatile int handshakePort;
        private volatile boolean stopping;
        volatile String sendError;
        private volatile long tokensSent;
        private volatile long authenticatedPackets;

        Receiver(DatagramSocket socket, InetAddress host, byte[] token, int packetSize, int expected,
                 boolean useHandshake, AtomicBoolean cancelled) {
            super("PyroWave UDP probe");
            this.socket = socket;
            this.host = host;
            this.token = token;
            this.packetSize = packetSize;
            this.useHandshake = useHandshake;
            this.cancelled = cancelled;
            this.arrivals = new long[expected];
            Arrays.fill(arrivals, -1);
        }

        // Validates X-PyroWave-Udp-Port; returns an error message, or null
        String startHandshake(String header) {
            String invalid = "The host did not announce a valid PyroWave UDP port; update Vibeshine to support the UDP handshake";
            if (header == null || header.isEmpty() || header.length() > 5) {
                return invalid;
            }
            for (int i = 0; i < header.length(); i++) {
                if (header.charAt(i) < '0' || header.charAt(i) > '9') {
                    return "Invalid PyroWave UDP handshake port";
                }
            }
            int port = Integer.parseInt(header);
            if (port < 1024 || port > 65535) {
                return invalid;
            }
            handshakePort = port;
            return null;
        }

        boolean handshakeStarted() {
            return handshakePort != 0;
        }

        // Joins the thread; arrivals are complete afterwards
        void finish() {
            stopping = true;
            if (isAlive() && currentThread() != this) {
                try {
                    join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        String timeoutDescription() {
            String phase = sendError != null ? sendError :
                    !useHandshake ? "Legacy probe without handshake" :
                    handshakePort == 0 ? "No valid HTTPS sender-port announcement arrived" :
                    authenticatedPackets == 0 ? "No authenticated measured UDP packets arrived after the handshake" :
                    "Measured UDP packets arrived, but the HTTPS result did not complete";
            return String.format(Locale.US,
                    "%s (host %s, receiver port %d, sender port %d, tokens sent %d, authenticated packets %d)",
                    phase, host.getHostAddress(), socket.getLocalPort(), handshakePort, tokensSent, authenticatedPackets);
        }

        @Override
        public void run() {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            } catch (RuntimeException ignored) {
            }
            final int payload = packetSize + 48;
            final byte[] buffer = new byte[2048];
            final DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            final long start = System.nanoTime();
            long lastTokenNs = 0;
            long authenticated = 0;
            boolean cancelSent = false;
            while (!stopping) {
                if (cancelled.get() && !cancelSent) {
                    Call pending = call;
                    if (pending != null) {
                        pending.cancel();
                        cancelSent = true;
                    }
                }
                int port = handshakePort;
                long now = System.nanoTime();
                if (useHandshake && port != 0 && authenticated == 0 && sendError == null && !cancelled.get() &&
                        (tokensSent == 0 || now - lastTokenNs >= 100_000_000L)) {
                    try {
                        socket.send(new DatagramPacket(token, token.length, host, port));
                        tokensSent++;
                    } catch (IOException e) {
                        sendError = "Could not send the PyroWave UDP handshake: " + e.getMessage();
                    }
                    lastTokenNs = now;
                }
                try {
                    packet.setLength(buffer.length);
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    continue;
                } catch (IOException e) {
                    if (!stopping && sendError == null) {
                        sendError = "The PyroWave UDP receiver failed: " + e.getMessage();
                    }
                    return;
                }
                final long arrivalUs = (System.nanoTime() - start) / 1000;
                if (packet.getLength() != payload || !host.equals(packet.getAddress()) ||
                        (useHandshake && (handshakePort == 0 || packet.getPort() != handshakePort)) ||
                        cancelled.get()) {
                    continue;
                }
                boolean matches = true;
                for (int i = 0; i < 32; i++) {
                    if (buffer[i] != token[i]) {
                        matches = false;
                        break;
                    }
                }
                if (!matches) {
                    continue;
                }
                authenticatedPackets = ++authenticated;
                long sequence = ((buffer[32] & 0xFFL) << 24) | ((buffer[33] & 0xFFL) << 16) |
                        ((buffer[34] & 0xFFL) << 8) | (buffer[35] & 0xFFL);
                // Unique sequence IDs only: duplicates never inflate delivery
                if (sequence < arrivals.length && arrivals[(int) sequence] < 0) {
                    arrivals[(int) sequence] = arrivalUs;
                }
            }
        }
    }
}

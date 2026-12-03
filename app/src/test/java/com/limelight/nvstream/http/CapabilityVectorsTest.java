package com.limelight.nvstream.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the shared host-capability vectors (moonlight-common-c tests/vectors/capability,
 * rules in the workspace's docs/capability-spec.md) through NvHTTP.getComputerDetails() and
 * NvApp, and compares the gating decisions with each vector's .expect file. The same vectors
 * are checked by moonlight-qt's self-test, so the clients stay on one set of rules.
 */
public class CapabilityVectorsTest {
    private static final String CLIENT = "android";

    private static File root() {
        String path = System.getProperty("moonlight.capabilityVectors");
        if (path == null) {
            fail("moonlight.capabilityVectors is not set (see app/build.gradle testOptions)");
        }
        File dir = new File(path);
        assertTrue("missing " + dir + " (is the moonlight-common-c submodule checked out?)",
                new File(dir, "MANIFEST").isFile());
        return dir;
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static List<String> manifest() throws IOException {
        List<String> entries = new ArrayList<>();
        for (String line : read(new File(root(), "MANIFEST")).split("\n")) {
            line = line.trim();
            if (!line.isEmpty() && !line.startsWith("#")) {
                entries.add(line);
            }
        }
        assertTrue("empty MANIFEST", !entries.isEmpty());
        return entries;
    }

    // key=value lines; key@android=value overrides key for this client.
    private static Map<String, String> expect(File file) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        Map<String, String> overrides = new LinkedHashMap<>();
        for (String line : read(file).split("\n")) {
            line = line.trim();
            int eq = line.indexOf('=');
            if (line.isEmpty() || line.startsWith("#") || eq < 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            int at = key.indexOf('@');
            if (at < 0) {
                values.put(key, value);
            }
            else if (key.substring(at + 1).equals(CLIENT)) {
                overrides.put(key.substring(0, at), value);
            }
        }
        values.putAll(overrides);
        return values;
    }

    private static void check(List<String> failures, String vector, Map<String, String> expect,
                              String key, String actual) {
        if (!expect.containsKey(key)) {
            failures.add(vector + ": no expectation for " + key);
        }
        else if (!expect.get(key).equals(actual)) {
            failures.add(vector + ": " + key + " expected '" + expect.get(key) + "', got '" + actual + "'");
        }
    }

    private static String flag(boolean value) {
        return value ? "1" : "0";
    }

    private static final LimelightCryptoProvider NO_CRYPTO = new LimelightCryptoProvider() {
        public X509Certificate getClientCertificate() { return null; }
        public PrivateKey getClientPrivateKey() { return null; }
        public byte[] getPemEncodedClientCertificate() { return null; }
        public String encodeBase64String(byte[] data) { return null; }
    };

    @Test
    public void serverInfoVectors() throws Exception {
        List<String> failures = new ArrayList<>();
        int vectors = 0;
        for (String entry : manifest()) {
            if (!entry.startsWith("serverinfo/")) {
                continue;
            }
            vectors++;
            String xml = read(new File(root(), entry + ".xml"));
            Map<String, String> expect = expect(new File(root(), entry + ".expect"));

            // Documentation address; getComputerDetails(String) only parses the XML.
            NvHTTP http = new NvHTTP(new ComputerDetails.AddressTuple("192.0.2.1", NvHTTP.DEFAULT_HTTP_PORT),
                    0, "0000000000000000", null, NO_CRYPTO);
            ComputerDetails details = http.getComputerDetails(xml);
            String limiter = details.frameLimiterDescription();

            check(failures, entry, expect, "paired", flag(details.pairState == PairingManager.PairState.PAIRED));
            check(failures, entry, expect, "gfe", flag(details.nvidiaServer));
            check(failures, entry, expect, "scm", Long.toString(http.getServerCodecModeSupport(xml)));
            check(failures, entry, expect, "pyrowave.advertised", flag(details.pyroWaveAdvertised));
            check(failures, entry, expect, "pyrowave.calibration", flag(details.pyroWaveCalibrationSupported));
            check(failures, entry, expect, "virtual_display.capable", flag(details.vDisplaySupported));
            check(failures, entry, expect, "virtual_display.driver_ready", flag(details.vDisplayDriverReady));
            check(failures, entry, expect, "virtual_display.hdr", flag(details.vDisplayHdrCapable));
            check(failures, entry, expect, "sleep", flag(details.canRequestHostSleep()));
            check(failures, entry, expect, "hardware_metrics", flag(details.hardwareMetricsVersion == 1));
            check(failures, entry, expect, "frame_limiter", limiter != null ? limiter : "");
            check(failures, entry, expect, "host_platform", details.hostPlatform != null ? details.hostPlatform : "");
        }
        assertTrue("no serverinfo vectors in MANIFEST", vectors > 0);
        assertEquals("capability vector mismatches:\n" + String.join("\n", failures), 0, failures.size());
    }

    @Test
    public void hostControlVectors() throws Exception {
        assertTrue("apps/host-controls missing from MANIFEST", manifest().contains("apps/host-controls"));
        Map<String, String> expect = expect(new File(root(), "apps/host-controls.expect"));
        assertTrue("no host-control vectors", !expect.isEmpty());
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, String> e : expect.entrySet()) {
            NvApp app = new NvApp();
            app.setUuid(e.getKey());
            check(failures, "apps/host-controls", expect, e.getKey(), Integer.toString(app.getHostControl()));
        }
        assertEquals("host-control mismatches:\n" + String.join("\n", failures), 0, failures.size());
    }
}

package com.limelight.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

// HostRuntimeControl.isAbrCapabilitiesBody(): only a JSON object reply is a capabilities document
public class HostRuntimeControlAbrProbeTest {
    @Test
    public void vibeshineJsonIsAccepted() {
        assertTrue(HostRuntimeControl.isAbrCapabilitiesBody(200,
                "{\"features\":[\"runtime_bitrate\"]}"));
        assertTrue(HostRuntimeControl.isAbrCapabilitiesBody(200, "\uFEFF \r\n\t{}"));
    }

    @Test
    public void stockSunshineXmlIsUnsupported() {
        // Stock Sunshine answers unknown paths with HTTP 200 and this XML body
        assertFalse(HostRuntimeControl.isAbrCapabilitiesBody(200, "<root status_code=\"404\"/>"));
        assertFalse(HostRuntimeControl.isAbrCapabilitiesBody(200,
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<root status_code=\"404\"/>"));
    }

    @Test
    public void errorsAndEmptyBodiesAreUnsupported() {
        assertFalse(HostRuntimeControl.isAbrCapabilitiesBody(404, "{\"features\":[\"runtime_bitrate\"]}"));
        assertFalse(HostRuntimeControl.isAbrCapabilitiesBody(200, ""));
        assertFalse(HostRuntimeControl.isAbrCapabilitiesBody(200, "  \n"));
        assertFalse(HostRuntimeControl.isAbrCapabilitiesBody(200, null));
        assertFalse(HostRuntimeControl.isAbrCapabilitiesBody(200, "[\"runtime_bitrate\"]"));
    }
}

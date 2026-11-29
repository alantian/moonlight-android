package com.limelight.nvstream.http;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * Launch-response warnings (rule LW-1 in the workspace's docs/capability-spec.md), with the
 * same limits as Moonlight Qt's LaunchWarning::parse.
 */
public class LaunchWarningTest {
    private static String launch(String body) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?><root status_code=\"200\">" +
                "<sessionUrl0>rtsp://192.0.2.1:48010</sessionUrl0><gamesession>1</gamesession>" +
                body + "</root>";
    }

    @Test
    public void codeAndMessage() {
        assertArrayEquals(new String[] {"virtual_display_disabled_by_client", null},
                NvHTTP.parseLaunchWarning(launch("<clientWarning>virtual_display_disabled_by_client</clientWarning>")));
        assertArrayEquals(new String[] {"host_note", "Line one line two"},
                NvHTTP.parseLaunchWarning(launch("<clientWarning>host_note</clientWarning>" +
                        "<clientWarningMessage> Line one\n\tline‮ two\u0007 </clientWarningMessage>")));
    }

    @Test
    public void noWarning() {
        assertNull(NvHTTP.parseLaunchWarning(launch("")));
        // A message on its own is not a warning
        assertNull(NvHTTP.parseLaunchWarning(launch("<clientWarningMessage>text</clientWarningMessage>")));
        // Only from a response that started a stream
        assertNull(NvHTTP.parseLaunchWarning("<root status_code=\"200\"><gamesession>0</gamesession>" +
                "<clientWarning>x</clientWarning></root>"));
        assertNull(NvHTTP.parseLaunchWarning("<root status_code=\"400\"><gamesession>1</gamesession>" +
                "<clientWarning>x</clientWarning></root>"));
    }

    @Test
    public void rejectsDuplicatesDtdAndOversizedResponses() {
        assertNull(NvHTTP.parseLaunchWarning(launch("<clientWarning>a</clientWarning><clientWarning>b</clientWarning>")));
        assertNull(NvHTTP.parseLaunchWarning(launch("<clientWarning>a</clientWarning>" +
                "<clientWarningMessage>x</clientWarningMessage><clientWarningMessage>y</clientWarningMessage>")));
        assertNull(NvHTTP.parseLaunchWarning("<!DOCTYPE root [<!ENTITY e \"x\">]>" +
                launch("<clientWarning>a</clientWarning>")));
        StringBuilder padding = new StringBuilder();
        while (padding.length() <= 16384) {
            padding.append("<pad>0123456789</pad>");
        }
        assertNull(NvHTTP.parseLaunchWarning(launch("<clientWarning>a</clientWarning>" + padding)));
    }

    @Test
    public void dropsMessagesOver512Utf8Bytes() {
        StringBuilder ascii = new StringBuilder();
        for (int i = 0; i < 512; i++) {
            ascii.append('a');
        }
        assertEquals(ascii.toString(), NvHTTP.sanitizeLaunchWarningMessage(ascii.toString()));
        assertNull(NvHTTP.sanitizeLaunchWarningMessage(ascii + "b"));
        // 171 x 3-byte characters = 513 bytes
        StringBuilder wide = new StringBuilder();
        for (int i = 0; i < 171; i++) {
            wide.append('€');
        }
        assertNull(NvHTTP.sanitizeLaunchWarningMessage(wide.toString()));
        // Joiners stay (emoji sequences), other format characters go
        assertEquals("a‍b", NvHTTP.sanitizeLaunchWarningMessage("a‍‎b"));
        assertNull(NvHTTP.sanitizeLaunchWarningMessage(" \u0000 "));
    }
}

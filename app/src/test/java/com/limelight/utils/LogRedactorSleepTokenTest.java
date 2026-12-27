package com.limelight.utils;

import org.junit.Test;

import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.Assert.*;

public class LogRedactorSleepTokenTest {
    @Test public void liveAndExportHideTokensEvenInOldOrTruncatedLogs() throws Exception {
        for (String record : new String[] {
                "<SleepToken>hidden</SleepToken>", "<SleepToken>\nhidden\n</SleepToken>",
                "<sleeptoken>hidden", "?SleepToken=hidden&operation=sleep", "<Token>hidden</Token>"
        }) {
            assertFalse(LogRedactor.redactLive(record).contains("hidden"));
            String exported = LogRedactor.redactForExport(record);
            assertFalse(exported.contains("hidden"));
            StringWriter out = new StringWriter();
            LogRedactor.redactForExport(() -> new StringReader(record), out);
            assertEquals(exported, out.toString());
        }
    }
}

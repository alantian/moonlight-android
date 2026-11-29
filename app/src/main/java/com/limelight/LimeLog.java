package com.limelight;

import com.limelight.utils.LogRedactor;

import java.io.IOException;
import java.util.logging.FileHandler;
import java.util.logging.Logger;

public class LimeLog {
    private static final Logger LOGGER = Logger.getLogger(LimeLog.class.getName());

    // Every message is redacted (session keys, pairing material, unique id,
    // tokens) before it reaches logcat or a debug log file.
    public static void info(String msg) {
        LOGGER.info(LogRedactor.redactLive(msg));
    }

    public static void warning(String msg) {
        LOGGER.warning(LogRedactor.redactLive(msg));
    }

    public static void severe(String msg) {
        LOGGER.severe(LogRedactor.redactLive(msg));
    }

    public static void setFileHandler(String fileName) throws IOException {
        LOGGER.addHandler(new FileHandler(fileName));
    }

    // Settings > Debug logging attaches its log file handler here
    public static Logger getLogger() {
        return LOGGER;
    }
}

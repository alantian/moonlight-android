package com.limelight.binding.video;

public interface CrashListener {
    void notifyCrash(Exception e);

    // The stream can't go on, for a reason the user should be told (message is for them)
    void notifyStreamFailure(String message);
}

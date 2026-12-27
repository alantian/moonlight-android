package com.limelight;

final class StreamModeFit {
    private StreamModeFit() {}

    static boolean fits(int width, int height, int streamWidth, int streamHeight) {
        return Math.max(width, height) >= Math.max(streamWidth, streamHeight) &&
                Math.min(width, height) >= Math.min(streamWidth, streamHeight);
    }
}

package com.limelight.utils;

/**
 * Picks the backing-buffer size of the stream surface. Android TV lays out views at 1080p on
 * a 4K display mode, so a layout-sized SurfaceView buffer (and the PyroWave Vulkan swapchain
 * on it) would come out below the stream's resolution.
 */
public final class SurfaceSizing {
    private SurfaceSizing() {}

    /**
     * Returns the {width, height} the surface buffer should use: the stream size fitted inside
     * the display mode's physical size (turned to the stream's orientation), never larger than
     * the stream, aspect ratio preserved. Returns null when the mode size is unknown.
     */
    public static int[] fitStreamToMode(int streamWidth, int streamHeight, int modeWidth, int modeHeight) {
        if (streamWidth <= 0 || streamHeight <= 0 || modeWidth <= 0 || modeHeight <= 0) {
            return null;
        }
        int maxWidth = modeWidth;
        int maxHeight = modeHeight;
        if ((streamWidth > streamHeight) != (maxWidth > maxHeight)) {
            maxWidth = modeHeight;
            maxHeight = modeWidth;
        }
        if (streamWidth <= maxWidth && streamHeight <= maxHeight) {
            return new int[] { streamWidth, streamHeight };
        }
        if ((long) maxWidth * streamHeight > (long) maxHeight * streamWidth) {
            int width = Math.max(1, (int) Math.round((double) maxHeight * streamWidth / streamHeight));
            return new int[] { width, maxHeight };
        }
        int height = Math.max(1, (int) Math.round((double) maxWidth * streamHeight / streamWidth));
        return new int[] { maxWidth, height };
    }
}

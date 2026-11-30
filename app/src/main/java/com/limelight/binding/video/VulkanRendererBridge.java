package com.limelight.binding.video;

import android.view.Surface;

import com.limelight.LimeLog;

/**
 * Java side of the native Vulkan video renderer (app/src/main/jni/vulkan).
 *
 * The decoder renders into {@link #getDecoderSurface()}. Native code imports each decoded
 * frame into Vulkan without a copy, converts and dithers it, and presents it on the output
 * surface at the vsync its frame pacing mode picks.
 *
 * For PyroWave streams there is no decoder surface: whole frames go to
 * {@link #submitPyrowaveFrame}, and the renderer decodes them itself.
 */
public class VulkanRendererBridge {
    private static Boolean supported;
    // PYROWAVE_PROBE_* bits, or null before the probe
    private static Integer pyrowaveSupport;

    // What nativeProbePyrowave() found (matches VulkanRenderer::PyrowaveSupport)
    private static final int PYROWAVE_PROBE_420 = 1;
    private static final int PYROWAVE_PROBE_444 = 2;
    private static final int PYROWAVE_PROBE_10BIT = 4;

    private long handle;
    private Surface decoderSurface;
    private boolean tracing;

    private VulkanRendererBridge(long handle) {
        this.handle = handle;
    }

    /**
     * Whether this device can run the renderer. Needs Android 10 for the NDK APIs it uses,
     * plus Vulkan 1.1 with AHardwareBuffer import and YCbCr sampling.
     */
    public static synchronized boolean isSupported() {
        if (supported == null) {
            boolean result = false;
            try {
                System.loadLibrary("vulkan_renderer");
                result = nativeProbe();
            } catch (UnsatisfiedLinkError e) {
                LimeLog.warning("Vulkan renderer library unavailable: " + e.getMessage());
            }
            LimeLog.info("Vulkan renderer supported: " + result);
            supported = result;
        }
        return supported;
    }

    /**
     * Probes what PyroWave the renderer can decode here, once: libpyrowave-shared.so is packaged
     * for this ABI, and the GPU can run it (Vulkan 1.1 and the extensions PyroWave needs). It
     * sets up one device and makes 8-bit 4:2:0, 8-bit 4:4:4 and 10-bit 4:2:0 decoders there,
     * which takes a moment.
     */
    private static synchronized int getPyrowaveSupport() {
        if (pyrowaveSupport == null) {
            int result = isSupported() ? nativeProbePyrowave() : 0;
            if ((result & PYROWAVE_PROBE_420) == 0) {
                result = 0;
            }
            LimeLog.info("PyroWave decoding supported: " + ((result & PYROWAVE_PROBE_420) != 0) +
                    ", 4:4:4: " + ((result & PYROWAVE_PROBE_444) != 0) +
                    ", 10-bit: " + ((result & PYROWAVE_PROBE_10BIT) != 0));
            pyrowaveSupport = result;
        }
        return pyrowaveSupport;
    }

    /**
     * Starts the probes on a background thread, so a stream that asks for PyroWave later finds
     * their results ready. Who asks before they finish waits for them.
     */
    public static void probePyrowaveInBackground() {
        Thread thread = new Thread(VulkanRendererBridge::getPyrowaveSupport, "PyroWave probe");
        thread.setDaemon(true);
        thread.start();
    }

    /** Whether the renderer can decode PyroWave (4:2:0, 8-bit) here */
    public static boolean isPyrowaveSupported() {
        return (getPyrowaveSupport() & PYROWAVE_PROBE_420) != 0;
    }

    /** Whether the renderer can also decode PyroWave 4:4:4 here (VIDEO_FORMAT_PYROWAVE_444) */
    public static boolean isPyrowave444Supported() {
        return (getPyrowaveSupport() & PYROWAVE_PROBE_444) != 0;
    }

    /**
     * Whether the renderer can also decode 10-bit PyroWave here (VIDEO_FORMAT_PYROWAVE_10BIT,
     * and _10BIT_444 with {@link #isPyrowave444Supported()}): its R16_UNORM planes can be
     * sampled and decoded into
     */
    public static boolean isPyrowave10BitSupported() {
        return (getPyrowaveSupport() & PYROWAVE_PROBE_10BIT) != 0;
    }

    /**
     * Starts a renderer on the output surface, or returns null if it can't run there.
     *
     * @param framePacing one of PreferenceConfiguration.FRAME_PACING_*
     * @param jitterBuffer one of PreferenceConfiguration.JITTER_BUFFER_*
     * @param ditherMode 0 = off, 1 = low, 2 = high
     * @param colorspace one of MoonBridge.COLORSPACE_*
     * @param pyrowave the stream is PyroWave, which the renderer decodes itself
     * @param pyrowaveCenterChroma the PyroWave host sites 4:2:0 chroma at the center (the nonary
     *                             host) rather than with the left luma sample
     * @param pyrowave444 PyroWave 4:4:4 was negotiated
     * @param pyrowaveLateFrames one of PreferenceConfiguration.PYROWAVE_LATE_FRAMES_*
     * @param pyrowaveHoldLastFrame keep the last complete PyroWave frame on screen for up to
     *                              100 ms instead of decoding frames that lost packets
     * @param traceDirectory where frame pacing traces are written when switched on with
     *                       {@code adb shell setprop debug.moonlight.pacer_trace 1}, or null
     * @param pyrowaveGpuBoost for PyroWave, keep the GPU busy between decodes so its clock stays up
     */
    public static VulkanRendererBridge create(Surface output, int streamWidth, int streamHeight, int streamFps,
                                              int framePacing, int jitterBuffer, int ditherMode, int colorspace,
                                              boolean fullRange, boolean tenBit, boolean pyrowave,
                                              boolean pyrowaveCenterChroma, boolean pyrowave444, int pyrowaveLateFrames,
                                              boolean pyrowaveHoldLastFrame, float displayRefreshHz, String traceDirectory,
                                              boolean pyrowaveGpuBoost) {
        if (!isSupported() || (pyrowave && !isPyrowaveSupported()) || (pyrowave444 && !isPyrowave444Supported()) ||
                (pyrowave && tenBit && !isPyrowave10BitSupported())) {
            return null;
        }

        long handle = nativeCreate(output, streamWidth, streamHeight, streamFps, framePacing, jitterBuffer, ditherMode,
                colorspace, fullRange, tenBit, pyrowave, pyrowaveCenterChroma, pyrowave444, pyrowaveLateFrames, pyrowaveHoldLastFrame, displayRefreshHz,
                traceDirectory, pyrowaveGpuBoost);
        if (handle == 0) {
            return null;
        }

        VulkanRendererBridge bridge = new VulkanRendererBridge(handle);
        bridge.tracing = nativeIsTracing(handle);
        if (!pyrowave) {
            bridge.decoderSurface = nativeGetDecoderSurface(handle);
            if (bridge.decoderSurface == null) {
                bridge.destroy();
                return null;
            }
        }
        return bridge;
    }

    /**
     * Decodes a PyroWave frame and queues it to be shown.
     *
     * @param hostPtsUs the host's timestamp for the frame
     * @param lastPacketUs when its last packet arrived (its enqueue time), on moonlight-common-c's
     *                     clock. Frames still arriving at their deadline are cut short from it.
     * @param packets for a partial frame, its packet map (MoonBridge.PYROWAVE_PACKET_*; see
     *                VideoDecoderRenderer.submitDecodeUnit()), or null
     * @param criticalPackets how many leading packets the host said hold the coarsest level, or 0
     * @param partialKind MoonBridge.PARTIAL_KIND_*
     * @return false if the frame couldn't be decoded
     */
    public boolean submitPyrowaveFrame(byte[] frame, int length, long hostPtsUs, long lastPacketUs,
                                       int[] packets, int criticalPackets, int partialKind) {
        return handle != 0 && nativeSubmitPyrowaveFrame(handle, frame, length, hostPtsUs, lastPacketUs,
                packets, criticalPackets, partialKind);
    }

    /** No change in the PyroWave stream's size (see takePyrowaveGeometryEvent()) */
    public static final int PYROWAVE_GEOMETRY_NONE = 0;
    /** The host streams PyroWave at a smaller size than negotiated, which is now decoded */
    public static final int PYROWAVE_GEOMETRY_RESIZED = 1;
    /** The host streams PyroWave at a size that can't be decoded (see getPyrowaveGeometryError()) */
    public static final int PYROWAVE_GEOMETRY_UNSUPPORTED = 2;

    /**
     * What the last PyroWave frames did about a stream size other than the negotiated one, which
     * a host-side resolution cap (Sunshine's max_stream_resolution) causes. Cleared by reading it.
     * Call on the thread that submits frames.
     */
    public int takePyrowaveGeometryEvent() {
        return handle != 0 ? nativeTakePyrowaveGeometryEvent(handle) : PYROWAVE_GEOMETRY_NONE;
    }

    /** Why the host's PyroWave stream size can't be decoded */
    public String getPyrowaveGeometryError() {
        return handle != 0 ? nativeGetPyrowaveGeometryError(handle) : "";
    }

    /**
     * Whether PyroWave planes to decode into couldn't be made (usually out of GPU memory, most
     * likely with 4:4:4 at a high resolution) for at least 10 frames in a row over at least a
     * second, so the picture is frozen. Stays set. Call on the thread that submits frames.
     */
    public boolean isPyrowavePlanesUnavailable() {
        return handle != 0 && nativeIsPyrowavePlanesUnavailable(handle);
    }

    /** Surface for the decoder to render into (null for PyroWave) */
    public Surface getDecoderSurface() {
        return decoderSurface;
    }

    /**
     * Records a frame's network timing in the frame pacing trace, if one is being recorded.
     * All times in microseconds; receive and enqueue times are moonlight-common-c's.
     */
    public void noteFrameReceived(long hostPtsUs, long receiveTimeUs, long enqueueTimeUs) {
        if (tracing && handle != 0) {
            nativeNoteReceived(handle, hostPtsUs, receiveTimeUs, enqueueTimeUs);
        }
    }

    public void setHdrMode(boolean enabled, byte[] hdrMetadata) {
        if (handle != 0) {
            nativeSetHdrMode(handle, enabled, hdrMetadata);
        }
    }

    /** Frames presented since the last call */
    public int takePresentedFrames() {
        return handle != 0 ? nativeTakePresentedFrames(handle) : 0;
    }

    /** One line for the performance overlay */
    public String getRendererText() {
        return handle != 0 ? nativeGetRendererText(handle) : null;
    }

    /**
     * Pacing numbers for the performance overlay: a headline and details, separated by a
     * newline. Either may be empty.
     */
    public String getPacingText() {
        return handle != 0 ? nativeGetPacingText(handle) : null;
    }

    /**
     * Stops presenting and lets go of the output surface. Must be called before the output
     * surface is destroyed.
     */
    public void stop() {
        if (handle != 0) {
            nativeStop(handle);
        }
    }

    /** Frees the renderer. The decoder must be released first. */
    public void destroy() {
        if (decoderSurface != null) {
            decoderSurface.release();
            decoderSurface = null;
        }
        if (handle != 0) {
            nativeDestroy(handle);
            handle = 0;
        }
    }

    private static native boolean nativeProbe();
    // What PyroWave decodes here, as PYROWAVE_PROBE_* bits (one device, every chroma and depth)
    private static native int nativeProbePyrowave();
    private static native long nativeCreate(Surface output, int streamWidth, int streamHeight, int streamFps,
                                            int framePacing, int jitterBuffer, int ditherMode, int colorspace,
                                            boolean fullRange, boolean tenBit, boolean pyrowave,
                                            boolean pyrowaveCenterChroma, boolean pyrowave444, int pyrowaveLateFrames,
                                            boolean pyrowaveHoldLastFrame, float displayRefreshHz, String traceDirectory,
                                            boolean pyrowaveGpuBoost);
    private static native boolean nativeSubmitPyrowaveFrame(long handle, byte[] frame, int length, long hostPtsUs,
                                                            long lastPacketUs, int[] packets,
                                                            int criticalPackets, int partialKind);
    private static native int nativeTakePyrowaveGeometryEvent(long handle);
    private static native String nativeGetPyrowaveGeometryError(long handle);
    private static native boolean nativeIsPyrowavePlanesUnavailable(long handle);
    private static native Surface nativeGetDecoderSurface(long handle);
    private static native boolean nativeIsTracing(long handle);
    private static native void nativeNoteReceived(long handle, long hostPtsUs, long receiveTimeUs, long enqueueTimeUs);
    private static native void nativeSetHdrMode(long handle, boolean enabled, byte[] hdrMetadata);
    private static native int nativeTakePresentedFrames(long handle);
    private static native String nativeGetRendererText(long handle);
    private static native String nativeGetPacingText(long handle);
    private static native void nativeStop(long handle);
    private static native void nativeDestroy(long handle);
}

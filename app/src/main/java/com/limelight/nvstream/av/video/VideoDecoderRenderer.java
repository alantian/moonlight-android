package com.limelight.nvstream.av.video;

public abstract class VideoDecoderRenderer {
    public abstract int setup(int format, int width, int height, int redrawRate);

    public abstract void start();

    public abstract void stop();

    // This is called once for each frame-start NALU. This means it will be called several times
    // for an IDR frame which contains several parameter sets and the I-frame data.
    //
    // partialKind (MoonBridge.PARTIAL_KIND_*) says whether the frame is partial, which only a
    // PyroWave frame can be: moonlight-common-c delivers it even though it lost packets, either
    // because its next frame began or at its reassembly deadline (which the Vulkan renderer sets
    // with LiSetVideoReassemblyDeadlineCallback()). It is PARTIAL_KIND_LOST either way; the
    // Vulkan renderer tells a frame cut short at its deadline from that. pyrowavePackets then
    // holds the frame's packet map: one entry per packet of decodeUnitData, in order, with its
    // length and MoonBridge.PYROWAVE_PACKET_* flags (lost packets are zero-filled; the host may
    // flag packets that start with a record). It is null otherwise. pyrowaveCriticalPackets is
    // how many leading packets the host said hold the PyroWave frame's coarsest level, or 0.
    // captureStartHostUs is the host's capture timestamp (Vibeshine capture timing, see
    // MoonBridge.isCaptureTimingEnabled()) on the picture data, or 0.
    public abstract int submitDecodeUnit(byte[] decodeUnitData, int decodeUnitLength, int decodeUnitType,
                                         int frameNumber, int frameType, char frameHostProcessingLatency,
                                         long receiveTimeUs, long enqueueTimeUs, long presentationTimeUs,
                                         long captureStartHostUs, int[] pyrowavePackets, int pyrowaveCriticalPackets, int partialKind);
    
    public abstract void cleanup();

    public abstract int getCapabilities();

    public abstract void setHdrMode(boolean enabled, byte[] hdrMetadata);
}

package com.limelight.nvstream.jni;

/**
 * The PyroWave link calibration policy shared with Moonlight Qt and iOS: grading of one UDP probe
 * and the capacity and frame-pace searches, from moonlight-pyrowave core/pyrowavelinkpolicy.h
 * (Nonary Moonlight Qt) through libpyrowave_link.so. Measuring is the caller's job
 * (com.limelight.nvstream.http.PyroWaveUdpProbe).
 */
public final class PyroWaveLinkPolicy {
    public static final int MINIMUM_KBPS;
    public static final int MAXIMUM_KBPS;
    public static final int DURATION_MS;
    private static final int RAW_COUNT;
    private static final int FIELD_COUNT;

    static {
        System.loadLibrary("pyrowave_link");
        int[] limits = nativeLimits();
        MINIMUM_KBPS = limits[0];
        MAXIMUM_KBPS = limits[1];
        DURATION_MS = limits[2];
        RAW_COUNT = limits[3];
        FIELD_COUNT = limits[4];
    }

    private PyroWaveLinkPolicy() {}

    /** One measurement for the searches. Called on the searching thread; exceptions abort the search. */
    public interface Probe {
        Result probe(int kbps) throws Exception;
        boolean cancelled();
    }

    /** PyroWaveLink::Result: one graded probe. */
    public static final class Result {
        public final int requestedKbps;
        public final long expected, sent, received;
        public final double senderMs, lossPercent, worstWindowLossPercent, delayP99Ms, delayGrowthMs;
        public final long frames, damagedFrames, excessiveLossFrames, missingTailFrames;
        public final double worstFrameLossPercent;
        public final boolean kernelArrivalTimestamps;
        public final double receiverReadDelayP99Ms;
        public final long hostSendRetries;
        public final int hostLastSendError;
        public final boolean capacityQualified, stable, paceQualified;
        public final double excessiveLossFramePercent, missingTailFramePercent;
        private final double[] fields;

        private Result(double[] v, int offset) {
            fields = new double[FIELD_COUNT];
            System.arraycopy(v, offset, fields, 0, FIELD_COUNT);
            int i = 0;
            requestedKbps = (int) fields[i++];
            expected = (long) fields[i++];
            sent = (long) fields[i++];
            received = (long) fields[i++];
            senderMs = fields[i++];
            lossPercent = fields[i++];
            worstWindowLossPercent = fields[i++];
            delayP99Ms = fields[i++];
            delayGrowthMs = fields[i++];
            frames = (long) fields[i++];
            damagedFrames = (long) fields[i++];
            excessiveLossFrames = (long) fields[i++];
            missingTailFrames = (long) fields[i++];
            worstFrameLossPercent = fields[i++];
            kernelArrivalTimestamps = fields[i++] != 0;
            receiverReadDelayP99Ms = fields[i++];
            hostSendRetries = (long) fields[i++];
            hostLastSendError = (int) fields[i++];
            capacityQualified = fields[i++] != 0;
            stable = fields[i++] != 0;
            paceQualified = fields[i++] != 0;
            excessiveLossFramePercent = fields[i++];
            missingTailFramePercent = fields[i];
        }

        public String failureReason() {
            return nativeFailureReason(fields);
        }
    }

    /** PyroWaveLink::PaceResult: paceKbps 0 means not determined. */
    public static final class PaceResult {
        public final int paceKbps;
        public final boolean qualified;
        public final Result probe;

        private PaceResult(double[] v) {
            paceKbps = (int) v[0];
            qualified = v[1] != 0;
            probe = new Result(v, 2);
        }
    }

    /**
     * Grades one probe (PyroWaveLink::summarize): arrivalsUs[seq] is the arrival time of each
     * expected sequence number, or -1 when it never arrived. burstFps 0 for a capacity probe.
     */
    public static Result summarize(int requestedKbps, long expected, long sent, double senderMs,
                                   long hostSendRetries, int hostLastSendError,
                                   boolean kernelArrivalTimestamps, double receiverReadDelayP99Ms,
                                   long[] arrivalsUs, int burstFps, int burstGroupPackets) {
        double[] raw = new double[RAW_COUNT];
        int i = 0;
        raw[i++] = requestedKbps;
        raw[i++] = expected;
        raw[i++] = sent;
        raw[i++] = 0; // received
        raw[i++] = senderMs;
        raw[i++] = 100; // lossPercent
        raw[i++] = 100; // worstWindowLossPercent
        raw[i++] = 0; // delayP99Ms
        raw[i++] = 0; // delayGrowthMs
        i += 4; // frame counts
        raw[i++] = 100; // worstFrameLossPercent
        raw[i++] = kernelArrivalTimestamps ? 1 : 0;
        raw[i++] = receiverReadDelayP99Ms;
        raw[i++] = hostSendRetries;
        raw[i] = hostLastSendError;
        return new Result(nativeSummarize(raw, arrivalsUs, burstFps, burstGroupPackets), 0);
    }

    /** PyroWaveLink::search: the confirmed capacity; check capacityQualified (or stable). */
    public static Result search(int targetKbps, int capKbps, boolean requireLowJitter, Probe probe) {
        return new Result(nativeSearch(targetKbps, capKbps, requireLowJitter, new NativeProbe(probe)), 0);
    }

    /**
     * PyroWaveCalibration::defaultWireKbps (moonlight-pyrowave core/pyrowavecalibrationpolicy.h, as
     * Moonlight Qt's automatic PyroWave bitrate): the codec author's image recommendation for this
     * format converted to the total wire budget (critical FEC, packet headers, audio and control),
     * with the built-in transport defaults. 1080p60 4:2:0 SDR: 285000. 0 for an invalid format.
     */
    public static int defaultWireKbps(int width, int height, int fps, boolean yuv444, boolean hdr) {
        return nativeDefaultWireKbps(width, height, fps, yuv444, hdr);
    }

    /** PyroWaveLink::searchPace: the fastest frame pace between floorKbps and the link. */
    public static PaceResult searchPace(int linkKbps, int floorKbps, Probe probe) {
        return new PaceResult(nativeSearchPace(linkKbps, floorKbps, new NativeProbe(probe)));
    }

    /**
     * What the native searches call (by these names; this package is kept by ProGuard). A checked
     * exception from the caller's probe is wrapped and unwrapped again by ProbeFailure.
     */
    static final class NativeProbe {
        private final Probe probe;

        NativeProbe(Probe probe) {
            this.probe = probe;
        }

        double[] probe(int kbps) {
            try {
                return probe.probe(kbps).fields;
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new ProbeFailure(e);
            }
        }

        boolean cancelled() {
            return probe.cancelled();
        }
    }

    /** Carries a checked exception from a probe through the native search. */
    public static final class ProbeFailure extends RuntimeException {
        ProbeFailure(Exception cause) {
            super(cause.getMessage(), cause);
        }
    }

    private static native int[] nativeLimits();
    private static native double[] nativeSummarize(double[] measured, long[] arrivalsUs, int burstFps, int burstGroupPackets);
    private static native String nativeFailureReason(double[] result);
    private static native double[] nativeSearch(int targetKbps, int capKbps, boolean requireLowJitter, NativeProbe probe);
    private static native double[] nativeSearchPace(int linkKbps, int floorKbps, NativeProbe probe);
    private static native int nativeDefaultWireKbps(int width, int height, int fps, boolean yuv444, boolean hdr);
}

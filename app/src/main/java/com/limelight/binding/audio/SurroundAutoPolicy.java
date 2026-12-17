package com.limelight.binding.audio;

/**
 * The rule behind the "Auto" surround sound choice, free of Android calls so it can be unit tested.
 * {@link SurroundAuto} feeds it what the device reports at stream start and in the settings preview.
 */
public final class SurroundAutoPolicy {
    private SurroundAutoPolicy() {}

    /** What Auto asks the host for: a channel count (2, 6 or 8) and whether the system spatializes it. */
    public static final class Result {
        public final int channels;
        public final boolean spatial;

        public Result(int channels, boolean spatial) {
            this.channels = channels;
            this.spatial = spatial;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Result)) {
                return false;
            }
            Result other = (Result) o;
            return channels == other.channels && spatial == other.spatial;
        }

        @Override
        public int hashCode() {
            return channels * 2 + (spatial ? 1 : 0);
        }

        @Override
        public String toString() {
            return channels + (spatial ? " channels, spatialized" : " channels");
        }
    }

    /**
     * 7.1 when the output game sound goes to accepts at least eight channels or the spatializer can render 7.1,
     * 5.1 for six channels or a 5.1-only spatializer, stereo otherwise.
     *
     * @param routeChannels most channels the game audio output accepts (0 when it does not say)
     * @param spatializes71 the system spatializer renders 7.1 PCM for game audio now
     * @param spatializes51 the system spatializer renders 5.1 PCM for game audio now
     */
    public static Result decide(int routeChannels, boolean spatializes71, boolean spatializes51) {
        if (routeChannels >= 8 || spatializes71) {
            return new Result(8, spatializes71);
        }
        if (routeChannels >= 6 || spatializes51) {
            return new Result(6, spatializes51);
        }
        return new Result(2, false);
    }

    /**
     * With "Dolby audio passthrough" on: the host only encodes AC-3/E-AC-3 for stereo and 5.1, so when Auto would
     * ask for 7.1 but the output takes Dolby at 5.1, ask for 5.1 to keep the passthrough possible.
     */
    public static Result preferDolby(Result auto, boolean dolbyAt51) {
        if (auto.channels == 8 && dolbyAt51) {
            return new Result(6, false);
        }
        return auto;
    }

    /** What the setting shows after "Auto": "7.1 · spatial audio", "5.1", "7.1" or the stereo word. */
    public static String preview(Result r, String spatialAudio, String stereo) {
        if (r.channels <= 2) {
            return stereo;
        }
        String layout = r.channels == 8 ? "7.1" : r.channels == 6 ? "5.1" : Integer.toString(r.channels);
        return r.spatial ? layout + " · " + spatialAudio : layout;
    }
}

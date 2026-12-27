package com.limelight.binding.audio;

import java.util.Arrays;

/**
 * Delos AudioCatchUp for the opt-in adaptive buffer. Track excess over the
 * current refill target, never the part meant to protect against another stall.
 * Called on the decoder thread only, before queueing each PCM packet.
 */
final class PcmCatchUp {
    private long windowMs = 2000;
    private long highSince = -1;
    private long lastCut;
    private int lowest;
    private int budget;
    private boolean cutSinceDry;

    short[] process(short[] samples, int channels, int rate, int excess, boolean dry, long now) {
        if (dry) {
            if (cutSinceDry) windowMs *= 8;
            cutSinceDry = false;
        }
        if (windowMs > 130000) return samples;
        int fade = rate * 2 / 1000;
        if (dry || excess < (budget > 0 ? fade : rate / 100)) {
            highSince = -1;
            budget = 0;
            return samples;
        }
        if (highSince == -1) {
            highSince = now;
            lowest = excess;
        }
        lowest = Math.min(lowest, excess);
        if (budget == 0) {
            if (now - highSince < windowMs) return samples;
            budget = lowest;
            lastCut = now - 80;
        }
        if (now - lastCut < 80) return samples;
        int longest = Math.min(Math.min(rate * 5 / 1000, samples.length / channels - fade),
                Math.min(budget, excess));
        if (fade < 1 || longest < fade) {
            budget = 0;
            highSince = -1;
            return samples;
        }

        // Pick the most similar overlap, using one offset for all channels.
        int span = fade * channels;
        double start = 0;
        for (int i = 0; i < span; i++) start += samples[i] * samples[i];
        int best = fade;
        double similarity = -2;
        for (int lag = fade; lag <= longest; lag += 2) {
            double both = 0, later = 0;
            for (int i = 0; i < span; i++) {
                int b = samples[lag * channels + i];
                both += samples[i] * b;
                later += b * b;
            }
            double score = Math.max(start, later) < 10000.0 * span ? 1 :
                    both / Math.sqrt(Math.max(1, start) * Math.max(1, later));
            if (score > similarity) {
                best = lag;
                similarity = score;
            }
        }
        if (similarity < 0.7 && now - lastCut < 160) return samples;

        int skip = best * channels;
        short[] out = Arrays.copyOfRange(samples, skip, samples.length);
        for (int frame = 0; frame < fade; frame++) {
            double mix = (frame + 0.5) / fade;
            for (int c = 0; c < channels; c++) {
                int i = frame * channels + c;
                out[i] = (short) (samples[i] * (1 - mix) + out[i] * mix);
            }
        }
        budget -= best;
        if (budget < fade) {
            highSince = -1;
            budget = 0;
        }
        lastCut = now;
        cutSinceDry = true;
        return out;
    }
}

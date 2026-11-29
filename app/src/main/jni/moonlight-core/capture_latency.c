// Host capture start -> display submission latency for the performance overlay, when the
// host sent Vibeshine capture timestamps (DECODE_UNIT::captureStartHostUs, only negotiated
// when LiIsCaptureTimingEnabled()) and the capture clock is mapped.
//
// Same rules as Moonlight Qt (Nonary moonlight-qt b7557cb8, CapturePresentationHistory)
// and our iOS client (Connection.m RecordCaptureLatency / getCaptureLatency):
// - each sample uses LiGetCaptureClockEstimate() at its own capture timestamp
// - history is discarded when no bound exists for a capture, the clock generation changes,
//   or two bounds disagree beyond both uncertainties plus 500 ppm drift over the capture
//   distance; samples are retired once the current generation has moved on
// - five-second window, up to 2560 samples (480 FPS)

#include "capture_latency.h"

#include <Limelight.h>

#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define CAPTURE_LATENCY_WINDOW_US 5000000
#define CAPTURE_LATENCY_CAPACITY 2560
#define CAPTURE_LATENCY_MAX_US 10000000

typedef struct {
    uint64_t atUs;
    uint32_t latencyUs;
    uint32_t uncertaintyUs;
} capture_sample_t;

static pthread_mutex_t CaptureLock = PTHREAD_MUTEX_INITIALIZER;
static capture_sample_t CaptureSamples[CAPTURE_LATENCY_CAPACITY];
static uint32_t CaptureValues[CAPTURE_LATENCY_CAPACITY];
static int CaptureSampleNext, CaptureSampleCount;
static uint64_t CaptureClockGeneration, CaptureClockLastUncertaintyUs, CaptureClockLastCaptureUs;
static int64_t CaptureClockOffsetUs;

// Caller holds CaptureLock
static void ClearCaptureLatencyHistory(void) {
    CaptureSampleNext = CaptureSampleCount = 0;
    CaptureClockGeneration = 0;
}

static int CompareUInt32(const void* a, const void* b) {
    const uint32_t x = *(const uint32_t*)a, y = *(const uint32_t*)b;
    return x < y ? -1 : x > y;
}

void CaptureLatencyReset(void) {
    pthread_mutex_lock(&CaptureLock);
    ClearCaptureLatencyHistory();
    pthread_mutex_unlock(&CaptureLock);
}

void CaptureLatencyRecord(uint64_t captureStartHostUs) {
    LI_CAPTURE_CLOCK_ESTIMATE clock;
    if (captureStartHostUs == 0) {
        return;
    }
    const bool haveClock = LiGetCaptureClockEstimate(captureStartHostUs, &clock);
    const uint64_t nowUs = LiGetMicroseconds();
    pthread_mutex_lock(&CaptureLock);
    if (!haveClock) {
        // No bound for this capture: older samples can't be compared with later ones
        ClearCaptureLatencyHistory();
        pthread_mutex_unlock(&CaptureLock);
        return;
    }
    if (CaptureClockGeneration != 0) {
        const uint64_t captureDistanceUs = captureStartHostUs < CaptureClockLastCaptureUs ?
            CaptureClockLastCaptureUs - captureStartHostUs : captureStartHostUs - CaptureClockLastCaptureUs;
        const long double offsetDeltaUs = fabsl((long double)clock.offsetUs - (long double)CaptureClockOffsetUs);
        if (clock.generation != CaptureClockGeneration ||
            offsetDeltaUs > (long double)clock.uncertaintyUs + CaptureClockLastUncertaintyUs + captureDistanceUs / 2000.0L) {
            ClearCaptureLatencyHistory();
        }
    }
    CaptureClockGeneration = clock.generation;
    CaptureClockOffsetUs = clock.offsetUs;
    CaptureClockLastUncertaintyUs = clock.uncertaintyUs;
    CaptureClockLastCaptureUs = captureStartHostUs;

    // Client time = host time + offsetUs
    const int64_t captureUs = (int64_t)captureStartHostUs + clock.offsetUs;
    if (captureUs > 0 && (uint64_t)captureUs <= nowUs && nowUs - (uint64_t)captureUs <= CAPTURE_LATENCY_MAX_US) {
        CaptureSamples[CaptureSampleNext].atUs = nowUs;
        CaptureSamples[CaptureSampleNext].latencyUs = (uint32_t)(nowUs - (uint64_t)captureUs);
        CaptureSamples[CaptureSampleNext].uncertaintyUs =
            clock.uncertaintyUs < UINT32_MAX ? (uint32_t)clock.uncertaintyUs : UINT32_MAX;
        CaptureSampleNext = (CaptureSampleNext + 1) % CAPTURE_LATENCY_CAPACITY;
        if (CaptureSampleCount < CAPTURE_LATENCY_CAPACITY) {
            CaptureSampleCount++;
        }
    }
    pthread_mutex_unlock(&CaptureLock);
}

bool CaptureLatencyGet(uint32_t* medianUs, uint32_t* p95Us, uint64_t* uncertaintyUs) {
    LI_CAPTURE_CLOCK_ESTIMATE clock;
    const bool haveClock = LiGetCaptureClockEstimate(0, &clock);
    const uint64_t nowUs = LiGetMicroseconds();
    uint64_t bound = 0;
    int count = 0;

    pthread_mutex_lock(&CaptureLock);
    // Samples from an older clock generation are retired once the current bound moved on
    if (!haveClock || clock.generation != CaptureClockGeneration) {
        ClearCaptureLatencyHistory();
    }
    for (int i = 0; i < CaptureSampleCount; i++) {
        const capture_sample_t* sample = &CaptureSamples[i];
        if (nowUs - sample->atUs <= CAPTURE_LATENCY_WINDOW_US) {
            CaptureValues[count++] = sample->latencyUs;
            if (sample->uncertaintyUs > bound) {
                bound = sample->uncertaintyUs;
            }
        }
    }
    if (count > 0) {
        qsort(CaptureValues, count, sizeof(CaptureValues[0]), CompareUInt32);
        *medianUs = CaptureValues[(count - 1) / 2];
        *p95Us = CaptureValues[(count * 95 + 99) / 100 - 1];
        *uncertaintyUs = bound;
    }
    pthread_mutex_unlock(&CaptureLock);
    return count > 0;
}

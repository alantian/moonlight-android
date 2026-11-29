#pragma once

#include <stdbool.h>
#include <stdint.h>

// Capture-to-display-submit latency history (Vibeshine capture timing). See capture_latency.c.

// Clears the history (new stream)
void CaptureLatencyReset(void);
// Records one frame handed to the display; ignores captureStartHostUs == 0
void CaptureLatencyRecord(uint64_t captureStartHostUs);
// Median / p95 over the last five seconds and the largest clock bound among those samples.
// False when no sample in the window is usable with the current capture clock generation.
bool CaptureLatencyGet(uint32_t* medianUs, uint32_t* p95Us, uint64_t* uncertaintyUs);

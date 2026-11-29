#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// New stream: the warning starts hidden
void PyroWaveLossWarningReset(void);
// Every delivered PyroWave frame: its packets, and how many FEC could not recover. active is
// false for other codecs. Returns whether the warning should show (PyroWavePacketLossWarning).
bool PyroWaveLossWarningObserve(uint64_t nowUs, bool active, uint64_t totalPackets, uint64_t lostPackets);
// "Severe packet loss detected\nReduce bitrate to prevent shimmering", as Moonlight Qt
const char* PyroWaveLossWarningMessage(void);

#ifdef __cplusplus
}
#endif

// Moonlight Qt's PyroWave packet-loss warning (Nonary), through the shared state machine in
// moonlight-pyrowave core/pyrowavepacketlosswarning.h, for callbacks.c (which is C).
#include "pyrowave_loss_warning.h"

#include "pyrowavepacketlosswarning.h"

namespace {
// Only touched from moonlight-common-c's decoder thread (and BridgeDrSetup before it starts)
PyroWavePacketLossWarning g_Warning;
}

extern "C" void PyroWaveLossWarningReset(void) {
    g_Warning = {};
}

extern "C" bool PyroWaveLossWarningObserve(uint64_t nowUs, bool active, uint64_t totalPackets, uint64_t lostPackets) {
    return g_Warning.observe(nowUs, active, totalPackets, lostPackets);
}

extern "C" const char* PyroWaveLossWarningMessage(void) {
    return PyroWavePacketLossWarning::Message;
}

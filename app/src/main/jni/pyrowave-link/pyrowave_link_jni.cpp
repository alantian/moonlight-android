// JNI wrapper around the shared PyroWave link policy (moonlight-pyrowave core/pyrowavelinkpolicy.h,
// from Nonary Moonlight Qt), for com.limelight.nvstream.jni.PyroWaveLinkPolicy. The Java side
// measures (UDP receiver, HTTPS request); grading and both searches stay in the shared header so
// Android, Qt and iOS calibrate alike.
//
// A result crosses JNI as a double[] in the order of PyroWaveLinkPolicy.Result's fields: the
// RAW_COUNT measured fields, then the derived ones filled here.
#include <jni.h>

#include "pyrowavecalibrationpolicy.h"
#include "pyrowavelinkpolicy.h"

#include <cstdint>
#include <vector>

namespace {
enum Field {
    RequestedKbps, Expected, Sent, Received, SenderMs, LossPercent, WorstWindowLossPercent,
    DelayP99Ms, DelayGrowthMs, Frames, DamagedFrames, ExcessiveLossFrames, MissingTailFrames,
    WorstFrameLossPercent, KernelArrivalTimestamps, ReceiverReadDelayP99Ms, HostSendRetries,
    HostLastSendError,
    RawCount,
    // Derived
    CapacityQualified = RawCount, Stable, PaceQualified, ExcessiveLossFramePercent,
    MissingTailFramePercent,
    FieldCount
};

// Thrown when a Java callback left an exception pending; the JNI entry returns and Java rethrows it.
struct JavaException {};

PyroWaveLink::Result fromArray(JNIEnv* env, jdoubleArray array)
{
    PyroWaveLink::Result r;
    if (array == nullptr || env->GetArrayLength(array) < RawCount) return r;
    double v[RawCount];
    env->GetDoubleArrayRegion(array, 0, RawCount, v);
    r.requestedKbps = int(v[RequestedKbps]);
    r.expected = uint32_t(v[Expected]);
    r.sent = uint32_t(v[Sent]);
    r.received = uint32_t(v[Received]);
    r.senderMs = v[SenderMs];
    r.lossPercent = v[LossPercent];
    r.worstWindowLossPercent = v[WorstWindowLossPercent];
    r.delayP99Ms = v[DelayP99Ms];
    r.delayGrowthMs = v[DelayGrowthMs];
    r.frames = uint32_t(v[Frames]);
    r.damagedFrames = uint32_t(v[DamagedFrames]);
    r.excessiveLossFrames = uint32_t(v[ExcessiveLossFrames]);
    r.missingTailFrames = uint32_t(v[MissingTailFrames]);
    r.worstFrameLossPercent = v[WorstFrameLossPercent];
    r.kernelArrivalTimestamps = v[KernelArrivalTimestamps] != 0;
    r.receiverReadDelayP99Ms = v[ReceiverReadDelayP99Ms];
    r.hostSendRetries = uint32_t(v[HostSendRetries]);
    r.hostLastSendError = int(v[HostLastSendError]);
    return r;
}

void fill(double* v, const PyroWaveLink::Result& r)
{
    v[RequestedKbps] = r.requestedKbps;
    v[Expected] = r.expected;
    v[Sent] = r.sent;
    v[Received] = r.received;
    v[SenderMs] = r.senderMs;
    v[LossPercent] = r.lossPercent;
    v[WorstWindowLossPercent] = r.worstWindowLossPercent;
    v[DelayP99Ms] = r.delayP99Ms;
    v[DelayGrowthMs] = r.delayGrowthMs;
    v[Frames] = r.frames;
    v[DamagedFrames] = r.damagedFrames;
    v[ExcessiveLossFrames] = r.excessiveLossFrames;
    v[MissingTailFrames] = r.missingTailFrames;
    v[WorstFrameLossPercent] = r.worstFrameLossPercent;
    v[KernelArrivalTimestamps] = r.kernelArrivalTimestamps ? 1 : 0;
    v[ReceiverReadDelayP99Ms] = r.receiverReadDelayP99Ms;
    v[HostSendRetries] = r.hostSendRetries;
    v[HostLastSendError] = r.hostLastSendError;
    v[CapacityQualified] = r.capacityQualified() ? 1 : 0;
    v[Stable] = r.stable() ? 1 : 0;
    v[PaceQualified] = PyroWaveLink::paceQualified(r) ? 1 : 0;
    v[ExcessiveLossFramePercent] = r.excessiveLossFramePercent();
    v[MissingTailFramePercent] = r.missingTailFramePercent();
}

// prefix extra leading values (the pace search's paceKbps and qualified flag), then the result
jdoubleArray toArray(JNIEnv* env, const PyroWaveLink::Result& r, const std::vector<double>& prefix = {})
{
    std::vector<double> v(prefix.size() + FieldCount);
    std::copy(prefix.begin(), prefix.end(), v.begin());
    fill(v.data() + prefix.size(), r);
    jdoubleArray array = env->NewDoubleArray(jsize(v.size()));
    if (array != nullptr) env->SetDoubleArrayRegion(array, 0, jsize(v.size()), v.data());
    return array;
}

// Calls PyroWaveLinkPolicy.NativeProbe: double[] probe(int kbps) and boolean cancelled()
class JavaProbe {
public:
    JavaProbe(JNIEnv* env, jobject probe) : m_Env(env), m_Probe(probe)
    {
        jclass type = env->GetObjectClass(probe);
        m_ProbeMethod = env->GetMethodID(type, "probe", "(I)[D");
        m_CancelledMethod = env->GetMethodID(type, "cancelled", "()Z");
        env->DeleteLocalRef(type);
        if (m_ProbeMethod == nullptr || m_CancelledMethod == nullptr) throw JavaException();
    }

    PyroWaveLink::Result probe(int kbps) const
    {
        auto array = jdoubleArray(m_Env->CallObjectMethod(m_Probe, m_ProbeMethod, jint(kbps)));
        if (m_Env->ExceptionCheck()) throw JavaException();
        const auto result = fromArray(m_Env, array);
        if (array != nullptr) m_Env->DeleteLocalRef(array);
        return result;
    }

    bool cancelled() const
    {
        const bool value = m_Env->CallBooleanMethod(m_Probe, m_CancelledMethod);
        if (m_Env->ExceptionCheck()) throw JavaException();
        return value;
    }

private:
    JNIEnv* m_Env;
    jobject m_Probe;
    jmethodID m_ProbeMethod = nullptr;
    jmethodID m_CancelledMethod = nullptr;
};
}

extern "C" {

JNIEXPORT jintArray JNICALL
Java_com_limelight_nvstream_jni_PyroWaveLinkPolicy_nativeLimits(JNIEnv* env, jclass)
{
    const jint limits[] = { PyroWaveLink::minimumKbps, PyroWaveLink::maximumKbps,
                            PyroWaveLink::durationMs, RawCount, FieldCount };
    jintArray array = env->NewIntArray(5);
    if (array != nullptr) env->SetIntArrayRegion(array, 0, 5, limits);
    return array;
}

JNIEXPORT jdoubleArray JNICALL
Java_com_limelight_nvstream_jni_PyroWaveLinkPolicy_nativeSummarize(JNIEnv* env, jclass,
                                                                    jdoubleArray measured, jlongArray arrivalsUs,
                                                                    jint burstFps, jint burstGroupPackets)
{
    auto result = fromArray(env, measured);
    std::vector<int64_t> arrivals(arrivalsUs ? size_t(env->GetArrayLength(arrivalsUs)) : 0);
    if (!arrivals.empty()) {
        env->GetLongArrayRegion(arrivalsUs, 0, jsize(arrivals.size()), reinterpret_cast<jlong*>(arrivals.data()));
    }
    PyroWaveLink::summarize(result, arrivals, burstFps, uint32_t(burstGroupPackets > 0 ? burstGroupPackets : 1));
    return toArray(env, result);
}

JNIEXPORT jstring JNICALL
Java_com_limelight_nvstream_jni_PyroWaveLinkPolicy_nativeFailureReason(JNIEnv* env, jclass, jdoubleArray measured)
{
    return env->NewStringUTF(fromArray(env, measured).failureReason());
}

JNIEXPORT jdoubleArray JNICALL
Java_com_limelight_nvstream_jni_PyroWaveLinkPolicy_nativeSearch(JNIEnv* env, jclass, jint targetKbps, jint capKbps,
                                                                 jboolean requireLowJitter, jobject probe)
{
    try {
        const JavaProbe java(env, probe);
        const auto result = PyroWaveLink::search(targetKbps, capKbps,
            [&](int kbps) { return java.probe(kbps); }, [&] { return java.cancelled(); },
            requireLowJitter != JNI_FALSE);
        return toArray(env, result);
    }
    catch (const JavaException&) {
        return nullptr; // The Java exception propagates to the caller
    }
}

// PyroWaveCalibration::defaultWireKbps with the built-in transport (1392-byte packets, 20% critical
// FEC, at least 2 parity shards): the author's image recommendation as a total wire budget.
JNIEXPORT jint JNICALL
Java_com_limelight_nvstream_jni_PyroWaveLinkPolicy_nativeDefaultWireKbps(JNIEnv*, jclass, jint width, jint height,
                                                                          jint fps, jboolean yuv444, jboolean hdr)
{
    if (width <= 0 || height <= 0 || fps <= 0) return 0;
    return PyroWaveCalibration::defaultWireKbps(width, height, fps, yuv444 != JNI_FALSE, hdr != JNI_FALSE);
}

JNIEXPORT jdoubleArray JNICALL
Java_com_limelight_nvstream_jni_PyroWaveLinkPolicy_nativeSearchPace(JNIEnv* env, jclass, jint linkKbps, jint floorKbps,
                                                                     jobject probe)
{
    try {
        const JavaProbe java(env, probe);
        const auto pace = PyroWaveLink::searchPace(linkKbps, floorKbps,
            [&](int kbps) { return java.probe(kbps); }, [&] { return java.cancelled(); });
        return toArray(env, pace.probe, { double(pace.paceKbps), pace.qualified ? 1.0 : 0.0 });
    }
    catch (const JavaException&) {
        return nullptr;
    }
}

}

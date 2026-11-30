#include <jni.h>
#include <android/native_window_jni.h>
#include <vector>

#include "vulkan_renderer.h"

using vkr::RendererConfig;
using vkr::VulkanRenderer;

namespace {
    VulkanRenderer* fromHandle(jlong handle) {
        return reinterpret_cast<VulkanRenderer*>(handle);
    }

    // A PyroWave packet map entry, as moonlight-core's callbacks.c builds it (matches
    // MoonBridge.PYROWAVE_PACKET_*)
    constexpr uint32_t kPyrowavePacketLost = 1u << 31;
    constexpr uint32_t kPyrowavePacketRecordStart = 1u << 30;
    constexpr uint32_t kPyrowavePacketLengthMask = kPyrowavePacketRecordStart - 1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeProbe(JNIEnv*, jclass) {
    return VulkanRenderer::probe() ? JNI_TRUE : JNI_FALSE;
}

// VulkanRendererBridge.PYROWAVE_PROBE_* bits
extern "C" JNIEXPORT jint JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeProbePyrowave(JNIEnv*, jclass) {
    const VulkanRenderer::PyrowaveSupport support = VulkanRenderer::probePyrowave();
    return (support.chroma420 ? 1 : 0) | (support.chroma444 ? 2 : 0) | (support.tenBit ? 4 : 0);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeCreate(
        JNIEnv* env, jclass, jobject outputSurface, jint streamWidth, jint streamHeight, jint streamFps,
        jint framePacing, jint jitterBuffer, jint ditherMode, jint colorspace, jboolean fullRange, jboolean tenBit,
        jboolean pyrowave, jboolean pyrowaveCenterChroma, jboolean pyrowave444, jint pyrowaveLateFrames, jboolean pyrowaveHoldLastFrame,
        jfloat displayRefreshHz,
        jstring traceDirectory, jboolean pyrowaveGpuBoost) {
    ANativeWindow* output = ANativeWindow_fromSurface(env, outputSurface);
    if (!output) {
        return 0;
    }

    RendererConfig config;
    config.streamWidth = streamWidth;
    config.streamHeight = streamHeight;
    config.streamFps = streamFps;
    config.framePacing = framePacing;
    config.jitterBuffer = jitterBuffer;
    config.ditherMode = ditherMode;
    config.colorspace = colorspace;
    config.fullRange = fullRange;
    config.tenBit = tenBit;
    config.pyrowave = pyrowave;
    config.pyrowaveCenterChroma = pyrowaveCenterChroma;
    config.pyrowave444 = pyrowave444;
    config.pyrowaveLateFrames = pyrowaveLateFrames;
    config.pyrowaveHoldLastFrame = pyrowaveHoldLastFrame;
    config.displayRefreshHz = displayRefreshHz;
    if (traceDirectory) {
        const char* chars = env->GetStringUTFChars(traceDirectory, nullptr);
        config.traceDirectory = chars;
        env->ReleaseStringUTFChars(traceDirectory, chars);
    }
    config.pyrowaveGpuBoost = pyrowaveGpuBoost;

    std::unique_ptr<VulkanRenderer> renderer = VulkanRenderer::create(output, config);

    // The renderer holds its own reference
    ANativeWindow_release(output);
    return reinterpret_cast<jlong>(renderer.release());
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeGetDecoderSurface(JNIEnv* env, jclass, jlong handle) {
    const NdkApi* ndk = loadNdkApi();
    VulkanRenderer* renderer = fromHandle(handle);
    if (!ndk || !renderer || !renderer->decoderWindow()) {
        return nullptr;
    }
    return ndk->ANativeWindow_toSurface(env, renderer->decoderWindow());
}

extern "C" JNIEXPORT void JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeSetHdrMode(
        JNIEnv* env, jclass, jlong handle, jboolean enabled, jbyteArray metadata) {
    VulkanRenderer* renderer = fromHandle(handle);
    if (!renderer) {
        return;
    }

    if (metadata) {
        jsize length = env->GetArrayLength(metadata);
        jbyte* bytes = env->GetByteArrayElements(metadata, nullptr);
        renderer->setHdrMode(enabled, reinterpret_cast<const uint8_t*>(bytes), static_cast<size_t>(length));
        env->ReleaseByteArrayElements(metadata, bytes, JNI_ABORT);
    }
    else {
        renderer->setHdrMode(enabled, nullptr, 0);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeSubmitPyrowaveFrame(
        JNIEnv* env, jclass, jlong handle, jbyteArray data, jint length, jlong hostPtsUs, jlong lastPacketUs,
        jintArray packets, jint criticalPackets, jint partialKind) {
    VulkanRenderer* renderer = fromHandle(handle);
    if (!renderer || length <= 0) {
        return JNI_FALSE;
    }

    // Copied out rather than held with critical access, since the decode can wait on the GPU. A
    // frame is at most a few MB, so the copy is cheap next to the decode.
    static thread_local std::vector<uint8_t> frame;
    frame.resize(static_cast<size_t>(length));
    env->GetByteArrayRegion(data, 0, length, reinterpret_cast<jbyte*>(frame.data()));
    if (env->ExceptionCheck()) {
        return JNI_FALSE;
    }

    // A partial frame's packet map (MoonBridge.PYROWAVE_PACKET_*): each packet's length, in
    // order, with whether it was lost and whether the host flagged it as starting with a record.
    // The parser rejects a map that doesn't tile the frame.
    static thread_local std::vector<PyroWaveFraming::Segment> segments;
    segments.clear();
    if (packets) {
        const jsize count = env->GetArrayLength(packets);
        static thread_local std::vector<jint> words;
        words.resize(static_cast<size_t>(count));
        env->GetIntArrayRegion(packets, 0, count, words.data());
        if (env->ExceptionCheck()) {
            return JNI_FALSE;
        }
        size_t offset = 0;
        for (jint word : words) {
            const uint32_t bits = static_cast<uint32_t>(word);
            const size_t packetLength = bits & kPyrowavePacketLengthMask;
            segments.push_back({offset, packetLength, (bits & kPyrowavePacketLost) != 0,
                                (bits & kPyrowavePacketRecordStart) != 0});
            offset += packetLength;
        }
    }

    return renderer->submitPyrowaveFrame(frame.data(), frame.size(), segments,
                                         criticalPackets > 0 ? static_cast<size_t>(criticalPackets) : 0,
                                         static_cast<vkr::PyrowaveDecoder::Partial>(partialKind), hostPtsUs * 1000,
                                         lastPacketUs)
           ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeTakePyrowaveGeometryEvent(JNIEnv*, jclass, jlong handle) {
    VulkanRenderer* renderer = fromHandle(handle);
    return renderer ? renderer->takePyrowaveGeometryEvent() : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeIsPyrowavePlanesUnavailable(JNIEnv*, jclass, jlong handle) {
    VulkanRenderer* renderer = fromHandle(handle);
    return renderer && renderer->pyrowavePlanesUnavailable() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeGetPyrowaveGeometryError(JNIEnv* env, jclass,
                                                                                      jlong handle) {
    VulkanRenderer* renderer = fromHandle(handle);
    return env->NewStringUTF(renderer ? renderer->pyrowaveGeometryError().c_str() : "");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeIsTracing(JNIEnv*, jclass, jlong handle) {
    VulkanRenderer* renderer = fromHandle(handle);
    return renderer && renderer->tracing() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeNoteReceived(
        JNIEnv*, jclass, jlong handle, jlong hostPtsUs, jlong receiveUs, jlong enqueueUs) {
    VulkanRenderer* renderer = fromHandle(handle);
    if (renderer) {
        renderer->noteReceived(hostPtsUs * 1000, receiveUs * 1000, enqueueUs * 1000);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeTakePresentedFrames(JNIEnv*, jclass, jlong handle) {
    VulkanRenderer* renderer = fromHandle(handle);
    return renderer ? static_cast<jint>(renderer->takePresentedFrames()) : 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeGetRendererText(JNIEnv* env, jclass, jlong handle) {
    VulkanRenderer* renderer = fromHandle(handle);
    return renderer ? env->NewStringUTF(renderer->rendererText().c_str()) : nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeGetPacingText(JNIEnv* env, jclass, jlong handle) {
    VulkanRenderer* renderer = fromHandle(handle);
    return renderer ? env->NewStringUTF(renderer->pacingText().c_str()) : nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeStop(JNIEnv*, jclass, jlong handle) {
    VulkanRenderer* renderer = fromHandle(handle);
    if (renderer) {
        renderer->stop();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_limelight_binding_video_VulkanRendererBridge_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    delete fromHandle(handle);
}

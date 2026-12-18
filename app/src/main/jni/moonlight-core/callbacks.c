#include <jni.h>

#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#include <Limelight.h>
#include <ControllerHaptics.h>
#include <ControllerSpeakerPcm.h>

#include <opus_multistream.h>
#include <android/log.h>

#include <cpu-features.h>

#include "pyrowave_loss_warning.h"
#include "capture_latency.h"

// Matches MoonBridge.PARTIAL_KIND_*
#define PARTIAL_KIND_NONE 0
#define PARTIAL_KIND_LOST 1 // Packets were lost
#define PARTIAL_KIND_CUT 2  // Cut short at its deadline (only the Vulkan renderer tells; see
                            // LiSetVideoReassemblyDeadlineCallback())

// A PyroWave packet map entry: the packet's length, and flags. Matches MoonBridge.PYROWAVE_PACKET_*.
#define PYROWAVE_PACKET_LOST 0x80000000u         // Lost; zero-filled in the frame
#define PYROWAVE_PACKET_RECORD_START 0x40000000u // The host flagged it as starting with a record
#define PYROWAVE_PACKET_LENGTH_MASK 0x3FFFFFFFu

static OpusMSDecoder* Decoder;
static OPUS_MULTISTREAM_CONFIGURATION OpusConfig;

static JavaVM *JVM;
static pthread_key_t JniEnvKey;
static pthread_once_t JniEnvKeyInitOnce = PTHREAD_ONCE_INIT;
static jclass GlobalBridgeClass;
static jmethodID BridgeDrSetupMethod;
static jmethodID BridgeDrStartMethod;
static jmethodID BridgeDrStopMethod;
static jmethodID BridgeDrCleanupMethod;
static jmethodID BridgeDrSubmitDecodeUnitMethod;
static jmethodID BridgeArInitMethod;
static jmethodID BridgeArStartMethod;
static jmethodID BridgeArStopMethod;
static jmethodID BridgeArCleanupMethod;
static jmethodID BridgeArPlaySampleMethod;
static jmethodID BridgeClStageStartingMethod;
static jmethodID BridgeClStageCompleteMethod;
static jmethodID BridgeClStageFailedMethod;
static jmethodID BridgeClConnectionStartedMethod;
static jmethodID BridgeClConnectionTerminatedMethod;
static jmethodID BridgeClRumbleMethod;
static jmethodID BridgeClConnectionStatusUpdateMethod;
static jmethodID BridgeClPyroWaveLossWarningMethod;
static jmethodID BridgeClSetHdrModeMethod;
static jmethodID BridgeClRumbleTriggersMethod;
static jmethodID BridgeClSetMotionEventStateMethod;
static jmethodID BridgeClSetControllerLEDMethod;
static jmethodID BridgeClSteamHapticMethod;
static jmethodID BridgeClSteamSettingsMethod;
static jmethodID BridgeClControllerHapticsMethod;
static jbyteArray HapticsPcmBuffer;
static jmethodID BridgeClControllerSpeakerPcmMethod;
static jbyteArray SpeakerPcmBuffer;
static jbyteArray DecodedFrameBuffer;
// Moonlight Qt's PyroWave packet-loss warning: whether this stream is PyroWave, and whether the
// warning is showing. Java only hears when it changes.
static bool PyroWaveStream;
static bool PyroWaveLossWarningVisible;
static jshortArray DecodedAudioBuffer;
static jbyteArray EncodedAudioBuffer;
static jmethodID BridgeArInitPassthroughMethod;
static jmethodID BridgeArPlayEncodedSampleMethod;
static bool AudioPassthrough;

// Large enough for any AC-3/E-AC-3 access unit from Vibeshine (<= 4096 bytes)
#define ENCODED_AUDIO_BUFFER_SIZE 8192

void DetachThread(void* context) {
    (*JVM)->DetachCurrentThread(JVM);
}

void JniEnvKeyInit(void) {
    // Create a TLS slot for the JNIEnv. We aren't in
    // a pthread during init, so we must wait until we
    // are to initialize this.
    pthread_key_create(&JniEnvKey, DetachThread);
}

JNIEnv* GetThreadEnv(void) {
    JNIEnv* env;

    // First check if this is already attached to the JVM
    if ((*JVM)->GetEnv(JVM, (void**)&env, JNI_VERSION_1_4) == JNI_OK) {
        return env;
    }

    // Create the TLS slot now that we're safely in a pthread
    pthread_once(&JniEnvKeyInitOnce, JniEnvKeyInit);

    // Try the TLS to see if we already have a JNIEnv
    env = pthread_getspecific(JniEnvKey);
    if (env)
        return env;

    // This is the thread's first JNI call, so attach now
    (*JVM)->AttachCurrentThread(JVM, &env, NULL);

    // Write our JNIEnv to TLS, so we detach before dying
    pthread_setspecific(JniEnvKey, env);

    return env;
}

void BridgeClLogMessage(const char* format, ...);

JNIEXPORT void JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_init(JNIEnv *env, jclass clazz) {
    LiSetLoggingCallback(BridgeClLogMessage);
    (*env)->GetJavaVM(env, &JVM);
    GlobalBridgeClass = (*env)->NewGlobalRef(env, (*env)->FindClass(env, "com/limelight/nvstream/jni/MoonBridge"));
    BridgeDrSetupMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeDrSetup", "(IIII)I");
    BridgeDrStartMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeDrStart", "()V");
    BridgeDrStopMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeDrStop", "()V");
    BridgeDrCleanupMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeDrCleanup", "()V");
    BridgeDrSubmitDecodeUnitMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeDrSubmitDecodeUnit", "([BIIIICJJJJ[III)I");
    BridgeArInitMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeArInit", "(III)I");
    BridgeArStartMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeArStart", "()V");
    BridgeArStopMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeArStop", "()V");
    BridgeArCleanupMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeArCleanup", "()V");
    BridgeArPlaySampleMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeArPlaySample", "([S)V");
    BridgeArInitPassthroughMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeArInitPassthrough", "(II)I");
    BridgeArPlayEncodedSampleMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeArPlayEncodedSample", "([BI)V");
    BridgeClStageStartingMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClStageStarting", "(I)V");
    BridgeClStageCompleteMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClStageComplete", "(I)V");
    BridgeClStageFailedMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClStageFailed", "(II)V");
    BridgeClConnectionStartedMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClConnectionStarted", "()V");
    BridgeClConnectionTerminatedMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClConnectionTerminated", "(I)V");
    BridgeClRumbleMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClRumble", "(SSS)V");
    BridgeClConnectionStatusUpdateMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClConnectionStatusUpdate", "(I)V");
    BridgeClPyroWaveLossWarningMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClPyroWaveLossWarning", "(ZLjava/lang/String;)V");
    BridgeClSetHdrModeMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClSetHdrMode", "(Z[B)V");
    BridgeClRumbleTriggersMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClRumbleTriggers", "(SSS)V");
    BridgeClSetMotionEventStateMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClSetMotionEventState", "(SBS)V");
    BridgeClSetControllerLEDMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClSetControllerLED", "(SBBB)V");
    BridgeClSteamHapticMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClSteamHaptic", "(S[B)V");
    BridgeClSteamSettingsMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClSteamSettings", "(SB[B)V");
    BridgeClControllerHapticsMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClControllerHaptics", "(S[BI)V");
    HapticsPcmBuffer = (jbyteArray)(*env)->NewGlobalRef(env, (*env)->NewByteArray(env, ML_HAPTICS_MAX_FRAMES * ML_HAPTICS_FRAME_BYTES));
    BridgeClControllerSpeakerPcmMethod = (*env)->GetStaticMethodID(env, clazz, "bridgeClControllerSpeakerPcm", "(SJIIJS[BI)V");
    SpeakerPcmBuffer = (jbyteArray)(*env)->NewGlobalRef(env, (*env)->NewByteArray(env, ML_SPEAKER_PCM_MAX_FRAMES * ML_SPEAKER_PCM_FRAME_BYTES));
}

int BridgeDrSetup(int videoFormat, int width, int height, int redrawRate, void* context, int drFlags) {
    JNIEnv* env = GetThreadEnv();
    int err;

    // A new stream starts a new capture-latency history
    CaptureLatencyReset();

    err = (*env)->CallStaticIntMethod(env, GlobalBridgeClass, BridgeDrSetupMethod, videoFormat, width, height, redrawRate);
    if ((*env)->ExceptionCheck(env)) {
        // This is called on a Java thread, so it's safe to return
        return -1;
    }
    else if (err != 0) {
        return err;
    }

    PyroWaveStream = (videoFormat & VIDEO_FORMAT_MASK_PYROWAVE) != 0;
    PyroWaveLossWarningVisible = false;
    PyroWaveLossWarningReset();

    // Use a 32K frame buffer that will increase if needed
    DecodedFrameBuffer = (*env)->NewGlobalRef(env, (*env)->NewByteArray(env, 32768));

    return 0;
}

void BridgeDrStart(void) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeDrStartMethod);
}

void BridgeDrStop(void) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeDrStopMethod);
}

void BridgeDrCleanup(void) {
    JNIEnv* env = GetThreadEnv();

    (*env)->DeleteGlobalRef(env, DecodedFrameBuffer);

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeDrCleanupMethod);
}

int BridgeDrSubmitDecodeUnit(PDECODE_UNIT decodeUnit) {
    JNIEnv* env = GetThreadEnv();
    int ret;

    // Increase the size of our frame data buffer if our frame won't fit
    if ((*env)->GetArrayLength(env, DecodedFrameBuffer) < decodeUnit->fullLength) {
        (*env)->DeleteGlobalRef(env, DecodedFrameBuffer);
        DecodedFrameBuffer = (*env)->NewGlobalRef(env, (*env)->NewByteArray(env, decodeUnit->fullLength));
    }

    PLENTRY currentEntry;
    int offset;

    // A partial frame's packet map (PYROWAVE_PACKET_*): one entry per packet of picture data, in
    // order, for the shared PyroWave framing parser, which skips the records that lost bytes and
    // resumes at packets the host flagged as starting with a record.
    // alantian/moonlight-common-c delivers every PyroWave frame, marking each lost packet
    // with a zero-filled BUFFER_TYPE_LOST entry (no partialFrame flag or capability).
    jintArray packetMap = NULL;
    jint* packets = NULL;
    int packetCount = 0;
    int missingCount = 0;
    // PyroWave buffers are one per packet. The host announces how many leading packets hold the
    // sequence header and the coarsest level (pyrowaveCriticalPackets, 0 if unknown); a frame
    // that lost any of them can't be decoded.
    bool criticalLost = false;
    int index = 0;
    for (currentEntry = decodeUnit->bufferList; currentEntry != NULL; currentEntry = currentEntry->next, index++) {
        if (currentEntry->bufferType == BUFFER_TYPE_LOST) {
            missingCount++;
            if (index < decodeUnit->pyrowaveCriticalPackets) {
                criticalLost = true;
            }
        }
    }

    // Severe unrecovered packet loss (Moonlight Qt / Nonary): counted over every delivered PyroWave
    // frame, including partial ones and ones dropped below, since missing detail shimmers without
    // dropping whole frames. Each PyroWave buffer is one packet.
    if (PyroWaveStream) {
        const bool visible = PyroWaveLossWarningObserve(LiGetMicroseconds(), true, (uint64_t)index,
                                                        (uint64_t)missingCount);
        if (visible != PyroWaveLossWarningVisible) {
            PyroWaveLossWarningVisible = visible;
            jstring message = (*env)->NewStringUTF(env, PyroWaveLossWarningMessage());
            (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClPyroWaveLossWarningMethod,
                                         (jboolean)visible, message);
            if (message != NULL) {
                (*env)->DeleteLocalRef(env, message);
            }
            if ((*env)->ExceptionCheck(env)) {
                // We will crash here
                (*JVM)->DetachCurrentThread(JVM);
                return DR_OK;
            }
        }
    }

    // Whether, and how, the frame is partial (MoonBridge.PARTIAL_KIND_*). This moonlight-common-c
    // doesn't say whether it delivered a frame at its reassembly deadline
    // (LiSetVideoReassemblyDeadlineCallback()) or because its next frame began: the Vulkan
    // renderer tells a frame cut short from its deadline. Either way it has gaps.
    const jint partialKind = missingCount != 0 ? PARTIAL_KIND_LOST : PARTIAL_KIND_NONE;

    // A frame that lost any of its critical packets can't be decoded (the parser would say its
    // coarsest level is incomplete), so it isn't passed on
    if (missingCount != 0 && criticalLost) {
        return DR_OK;
    }

    if (missingCount != 0) {
        packets = malloc(sizeof(*packets) * index);
        if (packets == NULL) {
            return DR_OK;
        }
    }

    currentEntry = decodeUnit->bufferList;
    offset = 0;
    while (currentEntry != NULL) {
        if (currentEntry->bufferType == BUFFER_TYPE_LOST) {
            // The entry is zero-filled, so the gap holds zeros
            (*env)->SetByteArrayRegion(env, DecodedFrameBuffer, offset, currentEntry->length, (jbyte*)currentEntry->data);
            if (packets != NULL) {
                packets[packetCount++] = (jint)(PYROWAVE_PACKET_LOST |
                                                ((unsigned int)currentEntry->length & PYROWAVE_PACKET_LENGTH_MASK));
            }
            offset += currentEntry->length;
        }
        // Submit parameter set NALUs separately from picture data. PyroWave's record-start
        // buffers are picture data too.
        else if (currentEntry->bufferType != BUFFER_TYPE_PICDATA &&
                 currentEntry->bufferType != BUFFER_TYPE_RECORD_START) {
            // Use the beginning of the buffer each time since this is a separate
            // invocation of the decoder each time.
            (*env)->SetByteArrayRegion(env, DecodedFrameBuffer, 0, currentEntry->length, (jbyte*)currentEntry->data);

            ret = (*env)->CallStaticIntMethod(env, GlobalBridgeClass, BridgeDrSubmitDecodeUnitMethod,
                                              DecodedFrameBuffer, currentEntry->length, currentEntry->bufferType,
                                              decodeUnit->frameNumber, decodeUnit->frameType, (jchar)decodeUnit->frameHostProcessingLatency,
                                              (jlong)decodeUnit->receiveTimeUs, (jlong)decodeUnit->enqueueTimeUs, (jlong)decodeUnit->presentationTimeUs,
                                              (jlong)0, NULL, 0, PARTIAL_KIND_NONE);
            if ((*env)->ExceptionCheck(env)) {
                // We will crash here
                free(packets);
                (*JVM)->DetachCurrentThread(JVM);
                return DR_OK;
            }
            else if (ret != DR_OK) {
                free(packets);
                return ret;
            }
        }
        else {
            if (packets != NULL) {
                packets[packetCount++] = (jint)((currentEntry->bufferType == BUFFER_TYPE_RECORD_START ?
                                                 PYROWAVE_PACKET_RECORD_START : 0) |
                                                ((unsigned int)currentEntry->length & PYROWAVE_PACKET_LENGTH_MASK));
            }
            (*env)->SetByteArrayRegion(env, DecodedFrameBuffer, offset, currentEntry->length, (jbyte*)currentEntry->data);
            offset += currentEntry->length;
        }

        currentEntry = currentEntry->next;
    }

    if (packets != NULL) {
        packetMap = (*env)->NewIntArray(env, packetCount);
        if (packetMap != NULL) {
            (*env)->SetIntArrayRegion(env, packetMap, 0, packetCount, packets);
        }
        free(packets);
        if (packetMap == NULL) {
            // Without its packet map the frame can't be read
            (*env)->ExceptionClear(env);
            return DR_OK;
        }
    }

    ret = (*env)->CallStaticIntMethod(env, GlobalBridgeClass, BridgeDrSubmitDecodeUnitMethod,
                                       DecodedFrameBuffer, offset, BUFFER_TYPE_PICDATA,
                                       decodeUnit->frameNumber, decodeUnit->frameType, (jchar)decodeUnit->frameHostProcessingLatency,
                                       (jlong)decodeUnit->receiveTimeUs, (jlong)decodeUnit->enqueueTimeUs, (jlong)decodeUnit->presentationTimeUs,
                                       (jlong)decodeUnit->captureStartHostUs, packetMap, (jint)decodeUnit->pyrowaveCriticalPackets, partialKind);
    if (packetMap != NULL) {
        (*env)->DeleteLocalRef(env, packetMap);
    }
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
        return DR_OK;
    }
    else {
        return ret;
    }
}

int BridgeArInit(int audioConfiguration, POPUS_MULTISTREAM_CONFIGURATION opusConfig, void* context, int flags) {
    JNIEnv* env = GetThreadEnv();
    int err;

    AudioPassthrough = LiGetNegotiatedAudioCodec() != AUDIO_CODEC_OPUS;
    if (AudioPassthrough) {
        // The host sends AC-3/E-AC-3 frames: hand them to a passthrough AudioTrack as-is
        err = (*env)->CallStaticIntMethod(env, GlobalBridgeClass, BridgeArInitPassthroughMethod,
                                          audioConfiguration, LiGetNegotiatedAudioCodec());
        if ((*env)->ExceptionCheck(env)) {
            // This is called on a Java thread, so it's safe to return
            err = -1;
        }
        if (err == 0) {
            jbyteArray localBuffer = (*env)->NewByteArray(env, ENCODED_AUDIO_BUFFER_SIZE);
            EncodedAudioBuffer = localBuffer != NULL ? (*env)->NewGlobalRef(env, localBuffer) : NULL;
            if (localBuffer != NULL) {
                (*env)->DeleteLocalRef(env, localBuffer);
            }
            if (EncodedAudioBuffer == NULL) {
                // Release the passthrough AudioTrack; no cleanup callback follows a failed init
                (*env)->ExceptionClear(env);
                (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeArCleanupMethod);
                AudioPassthrough = false;
                return -1;
            }
        }
        return err;
    }

    err = (*env)->CallStaticIntMethod(env, GlobalBridgeClass, BridgeArInitMethod, audioConfiguration, opusConfig->sampleRate, opusConfig->samplesPerFrame);
    if ((*env)->ExceptionCheck(env)) {
        // This is called on a Java thread, so it's safe to return
        err = -1;
    }
    if (err == 0) {
        memcpy(&OpusConfig, opusConfig, sizeof(*opusConfig));
        Decoder = opus_multistream_decoder_create(opusConfig->sampleRate,
                                                  opusConfig->channelCount,
                                                  opusConfig->streams,
                                                  opusConfig->coupledStreams,
                                                  opusConfig->mapping,
                                                  &err);
        if (Decoder == NULL) {
            (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeArCleanupMethod);
            return -1;
        }

        // We know ahead of time what the buffer size will be for decoded audio, so pre-allocate it
        DecodedAudioBuffer = (*env)->NewGlobalRef(env, (*env)->NewShortArray(env, opusConfig->channelCount * opusConfig->samplesPerFrame));
    }

    return err;
}

void BridgeArStart(void) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeArStartMethod);
}

void BridgeArStop(void) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeArStopMethod);
}

void BridgeArCleanup() {
    JNIEnv* env = GetThreadEnv();

    if (AudioPassthrough) {
        (*env)->DeleteGlobalRef(env, EncodedAudioBuffer);
        EncodedAudioBuffer = NULL;
        AudioPassthrough = false;
        (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeArCleanupMethod);
        return;
    }

    opus_multistream_decoder_destroy(Decoder);

    (*env)->DeleteGlobalRef(env, DecodedAudioBuffer);

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeArCleanupMethod);
}

void BridgeArDecodeAndPlaySample(char* sampleData, int sampleLength) {
    JNIEnv* env = GetThreadEnv();

    if (AudioPassthrough) {
        // A lost frame (NULL) is skipped; the sink handles the gap.
        if (sampleData == NULL || sampleLength <= 0 || sampleLength > ENCODED_AUDIO_BUFFER_SIZE) {
            return;
        }

        (*env)->SetByteArrayRegion(env, EncodedAudioBuffer, 0, sampleLength, (const jbyte*)sampleData);
        (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeArPlayEncodedSampleMethod, EncodedAudioBuffer, sampleLength);
        if ((*env)->ExceptionCheck(env)) {
            // We will crash here
            (*JVM)->DetachCurrentThread(JVM);
        }
        return;
    }

    jshort* decodedData = (*env)->GetPrimitiveArrayCritical(env, DecodedAudioBuffer, NULL);

    int decodeLen = opus_multistream_decode(Decoder,
                                            (const unsigned char*)sampleData,
                                            sampleLength,
                                            decodedData,
                                            OpusConfig.samplesPerFrame,
                                            0);
    if (decodeLen > 0) {
        // We must release the array elements before making further JNI calls
        (*env)->ReleasePrimitiveArrayCritical(env, DecodedAudioBuffer, decodedData, 0);

        (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeArPlaySampleMethod, DecodedAudioBuffer);
        if ((*env)->ExceptionCheck(env)) {
            // We will crash here
            (*JVM)->DetachCurrentThread(JVM);
        }
    }
    else {
        // We can abort here to avoid the copy back since no data was modified
        (*env)->ReleasePrimitiveArrayCritical(env, DecodedAudioBuffer, decodedData, JNI_ABORT);
    }
}

void BridgeClStageStarting(int stage) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClStageStartingMethod, stage);
}

void BridgeClStageComplete(int stage) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClStageCompleteMethod, stage);
}

void BridgeClStageFailed(int stage, int errorCode) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClStageFailedMethod, stage, errorCode);
}

void BridgeClConnectionStarted(void) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClConnectionStartedMethod);
}

void BridgeClConnectionTerminated(int errorCode) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClConnectionTerminatedMethod, errorCode);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

void BridgeClRumble(unsigned short controllerNumber, unsigned short lowFreqMotor, unsigned short highFreqMotor) {
    JNIEnv* env = GetThreadEnv();

    // The seemingly redundant short casts are required in order to convert the unsigned short to a signed short.
    // If we leave it as an unsigned short, CheckJNI will fail when the value exceeds 32767. The cast itself is
    // fine because the Java code treats the value as unsigned even though it's stored in a signed type.
    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClRumbleMethod, controllerNumber, (short)lowFreqMotor, (short)highFreqMotor);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

void BridgeClConnectionStatusUpdate(int connectionStatus) {
    JNIEnv* env = GetThreadEnv();

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClConnectionStatusUpdateMethod, connectionStatus);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
        return;
    }
}

void BridgeClSetHdrMode(bool enabled) {
    JNIEnv* env = GetThreadEnv();

    jbyteArray hdrMetadataByteArray = NULL;
    SS_HDR_METADATA hdrMetadata;

    // Check if HDR metadata was provided
    if (enabled && LiGetHdrMetadata(&hdrMetadata)) {
        hdrMetadataByteArray = (*env)->NewByteArray(env, sizeof(SS_HDR_METADATA));
        (*env)->SetByteArrayRegion(env, hdrMetadataByteArray, 0, sizeof(SS_HDR_METADATA), (jbyte*)&hdrMetadata);
    }

    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClSetHdrModeMethod, enabled, hdrMetadataByteArray);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

void BridgeClRumbleTriggers(unsigned short controllerNumber, unsigned short leftTrigger, unsigned short rightTrigger) {
    JNIEnv* env = GetThreadEnv();

    // The seemingly redundant short casts are required in order to convert the unsigned short to a signed short.
    // If we leave it as an unsigned short, CheckJNI will fail when the value exceeds 32767. The cast itself is
    // fine because the Java code treats the value as unsigned even though it's stored in a signed type.
    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClRumbleTriggersMethod, controllerNumber, (short)leftTrigger, (short)rightTrigger);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

void BridgeClSetMotionEventState(uint16_t controllerNumber, uint8_t motionType, uint16_t reportRateHz) {
    JNIEnv* env = GetThreadEnv();

    // Varargs to a Java short: pass real shorts so CheckJNI accepts values >= 0x8000.
    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClSetMotionEventStateMethod,
                                 (short)controllerNumber, motionType, (short)reportRateHz);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

void BridgeClSetControllerLED(uint16_t controllerNumber, uint8_t r, uint8_t g, uint8_t b) {
    JNIEnv* env = GetThreadEnv();

    // These jbyte casts are necessary to satisfy CheckJNI
    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClSetControllerLEDMethod, controllerNumber, (jbyte)r, (jbyte)g, (jbyte)b);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

void BridgeClSteamHaptic(uint16_t controllerNumber, uint8_t length, const uint8_t *report) {
    JNIEnv* env = GetThreadEnv();

    jbyteArray array = (*env)->NewByteArray(env, length);
    if (array == NULL) {
        if ((*env)->ExceptionCheck(env)) {
            // We will crash here
            (*JVM)->DetachCurrentThread(JVM);
        }
        return;
    }
    (*env)->SetByteArrayRegion(env, array, 0, length, (const jbyte*)report);
    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClSteamHapticMethod, (short)controllerNumber, array);
    (*env)->DeleteLocalRef(env, array);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

void BridgeClSteamSettings(uint16_t controllerNumber, uint8_t command, uint8_t count, const uint8_t *triples) {
    JNIEnv* env = GetThreadEnv();

    // Only the triples the write carries: the common-c layer bounded count already.
    jsize length = (jsize)count * 3;
    jbyteArray array = (*env)->NewByteArray(env, length);
    if (array == NULL) {
        if ((*env)->ExceptionCheck(env)) {
            // We will crash here
            (*JVM)->DetachCurrentThread(JVM);
        }
        return;
    }
    if (length != 0) {
        (*env)->SetByteArrayRegion(env, array, 0, length, (const jbyte*)triples);
    }
    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClSteamSettingsMethod, (short)controllerNumber, (jbyte)command, array);
    (*env)->DeleteLocalRef(env, array);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

// Vibepollo/Vibeshine controller haptic PCM (0x5601): 48 kHz S16LE stereo actuator frames for
// a controller that advertised LI_CCAP_HAPTICS_PCM, every few ms on the control receive thread.
// common-c bounds frames to ML_HAPTICS_MAX_FRAMES. One preallocated array serves every packet
// (only this thread uses it); Java consumes it before returning.
void BridgeClControllerHaptics(uint16_t controllerNumber, uint32_t sequence, const uint8_t* pcm, uint16_t frames) {
    (void)sequence;
    if (HapticsPcmBuffer == NULL || frames == 0 || frames > ML_HAPTICS_MAX_FRAMES) {
        return;
    }

    JNIEnv* env = GetThreadEnv();
    (*env)->SetByteArrayRegion(env, HapticsPcmBuffer, 0, (jsize)frames * ML_HAPTICS_FRAME_BYTES, (const jbyte*)pcm);
    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClControllerHapticsMethod,
                                 (short)controllerNumber, HapticsPcmBuffer, (jint)frames);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

// Vibeshine controller speaker PCM (0x5602): 48 kHz S16LE stereo speaker frames for the
// arrival that bound speakerOwner with LI_CCAP_PS_SPEAKER_PCM, on the control receive thread.
// common-c validates the header and bounds frames to ML_SPEAKER_PCM_MAX_FRAMES. Own
// preallocated array, consumed by Java before returning.
void BridgeClControllerSpeakerPcm(uint16_t controllerNumber, uint64_t speakerOwner, uint32_t generation,
                                  uint32_t sequence, uint64_t samplePosition, uint16_t flags,
                                  const uint8_t* pcm, uint16_t frames) {
    if (SpeakerPcmBuffer == NULL || frames == 0 || frames > ML_SPEAKER_PCM_MAX_FRAMES) {
        return;
    }

    JNIEnv* env = GetThreadEnv();
    (*env)->SetByteArrayRegion(env, SpeakerPcmBuffer, 0, (jsize)frames * ML_SPEAKER_PCM_FRAME_BYTES, (const jbyte*)pcm);
    (*env)->CallStaticVoidMethod(env, GlobalBridgeClass, BridgeClControllerSpeakerPcmMethod,
                                 (short)controllerNumber, (jlong)speakerOwner, (jint)generation, (jint)sequence,
                                 (jlong)samplePosition, (jshort)flags, SpeakerPcmBuffer, (jint)frames);
    if ((*env)->ExceptionCheck(env)) {
        // We will crash here
        (*JVM)->DetachCurrentThread(JVM);
    }
}

void BridgeClLogMessage(const char* format, ...) {
    va_list va;
    va_start(va, format);
    __android_log_vprint(ANDROID_LOG_INFO, "moonlight-common-c", format, va);
    va_end(va);
}

static DECODER_RENDERER_CALLBACKS BridgeVideoRendererCallbacks = {
        .setup = BridgeDrSetup,
        .start = BridgeDrStart,
        .stop = BridgeDrStop,
        .cleanup = BridgeDrCleanup,
        .submitDecodeUnit = BridgeDrSubmitDecodeUnit,
};

static AUDIO_RENDERER_CALLBACKS BridgeAudioRendererCallbacks = {
        .init = BridgeArInit,
        .start = BridgeArStart,
        .stop = BridgeArStop,
        .cleanup = BridgeArCleanup,
        .decodeAndPlaySample = BridgeArDecodeAndPlaySample,
        .capabilities = CAPABILITY_SUPPORTS_ARBITRARY_AUDIO_DURATION
};

static CONNECTION_LISTENER_CALLBACKS BridgeConnListenerCallbacks = {
        .stageStarting = BridgeClStageStarting,
        .stageComplete = BridgeClStageComplete,
        .stageFailed = BridgeClStageFailed,
        .connectionStarted = BridgeClConnectionStarted,
        .connectionTerminated = BridgeClConnectionTerminated,
        .rumble = BridgeClRumble,
        .connectionStatusUpdate = BridgeClConnectionStatusUpdate,
        .setHdrMode = BridgeClSetHdrMode,
        .rumbleTriggers = BridgeClRumbleTriggers,
        .setMotionEventState = BridgeClSetMotionEventState,
        .setControllerLED = BridgeClSetControllerLED,
};

static bool
hasFastAes() {
    if (android_getCpuCount() <= 2) {
        return false;
    }

    switch (android_getCpuFamily()) {
        case ANDROID_CPU_FAMILY_ARM:
            return !!(android_getCpuFeatures() & ANDROID_CPU_ARM_FEATURE_AES);
        case ANDROID_CPU_FAMILY_ARM64:
            return !!(android_getCpuFeatures() & ANDROID_CPU_ARM64_FEATURE_AES);
        case ANDROID_CPU_FAMILY_X86:
        case ANDROID_CPU_FAMILY_X86_64:
            return !!(android_getCpuFeatures() & ANDROID_CPU_X86_FEATURE_AES_NI);
        case ANDROID_CPU_FAMILY_MIPS:
        case ANDROID_CPU_FAMILY_MIPS64:
            return false;
        default:
            // Assume new architectures will all have crypto acceleration (RISC-V will)
            return true;
    }
}

JNIEXPORT void JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_setNetworkGracePeriodMs(JNIEnv *env, jclass clazz, jint gracePeriodMs) {
    LiSetNetworkGracePeriodMs(gracePeriodMs);
}

JNIEXPORT jint JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_startConnection(JNIEnv *env, jclass clazz,
                                                           jstring address, jstring appVersion, jstring gfeVersion,
                                                           jstring rtspSessionUrl, jint serverCodecModeSupport,
                                                           jint width, jint height, jint fps,
                                                           jint bitrate, jint packetSize, jint streamingRemotely,
                                                           jint audioConfiguration, jint supportedVideoFormats,
                                                           jint clientRefreshRateX100,
                                                           jbyteArray riAesKey, jbyteArray riAesIv,
                                                           jint videoCapabilities,
                                                           jint colorSpace, jint colorRange,
                                                           jint supportedAudioCodecs,
                                                           jboolean controllerHapticsPcm,
                                                           jint pyrowaveLinkMbps, jint pyrowavePaceMbps,
                                                           jint pyrowaveFallbackBitrate) {
    SERVER_INFORMATION serverInfo = {
            .address = (*env)->GetStringUTFChars(env, address, 0),
            .serverInfoAppVersion = (*env)->GetStringUTFChars(env, appVersion, 0),
            .serverInfoGfeVersion = gfeVersion ? (*env)->GetStringUTFChars(env, gfeVersion, 0) : NULL,
            .rtspSessionUrl = rtspSessionUrl ? (*env)->GetStringUTFChars(env, rtspSessionUrl, 0) : NULL,
            .serverCodecModeSupport = serverCodecModeSupport,
    };
    STREAM_CONFIGURATION streamConfig = {
            .width = width,
            .height = height,
            .fps = fps,
            .bitrate = bitrate,
            .packetSize = packetSize,
            .streamingRemotely = streamingRemotely,
            .audioConfiguration = audioConfiguration,
            .supportedVideoFormats = supportedVideoFormats,
            .clientRefreshRateX100 = clientRefreshRateX100,
            .encryptionFlags = ENCFLG_AUDIO,
            .colorSpace = colorSpace,
            .colorRange = colorRange,
            .supportedAudioCodecs = supportedAudioCodecs,
            // PyroWave pacing hints; moonlight-common-c only announces them for a PyroWave stream
            .pyrowaveLinkMbps = pyrowaveLinkMbps,
            .pyrowavePaceMbps = pyrowavePaceMbps,
            // Standard-codec bitrate if PyroWave is offered but not negotiated (0 = stock behaviour)
            .pyrowaveFallbackBitrate = pyrowaveFallbackBitrate
    };

    jbyte* riAesKeyBuf = (*env)->GetByteArrayElements(env, riAesKey, NULL);
    memcpy(streamConfig.remoteInputAesKey, riAesKeyBuf, sizeof(streamConfig.remoteInputAesKey));
    (*env)->ReleaseByteArrayElements(env, riAesKey, riAesKeyBuf, JNI_ABORT);

    jbyte* riAesIvBuf = (*env)->GetByteArrayElements(env, riAesIv, NULL);
    memcpy(streamConfig.remoteInputAesIv, riAesIvBuf, sizeof(streamConfig.remoteInputAesIv));
    (*env)->ReleaseByteArrayElements(env, riAesIv, riAesIvBuf, JNI_ABORT);

    BridgeVideoRendererCallbacks.capabilities = videoCapabilities;

    // Enable all encryption features if the platform has fast AES support
    if (hasFastAes()) {
        streamConfig.encryptionFlags = ENCFLG_ALL;
    }

    // The Steam Controller (2026) callbacks are passed separately in our common-c (Nonary
    // 3f9c009) so CONNECTION_LISTENER_CALLBACKS keeps its upstream layout. They only fire for
    // Vibepollo/Vibeshine host packets addressed to a controller that announced LI_CTYPE_STEAM
    // with LI_CCAP_STEAM_HAPTIC / LI_CCAP_STEAM_SETTINGS; stock hosts never send them.
    // common-c sets ML_FF_HAPTICS_PCM only when controllerHaptics is set, so register it only
    // when the Java side found a wired DualSense with 4-channel audio and the pref is on.
    // Stock Sunshine/GFE ignore the flag and never send 0x5601.
    CONNECTION_LISTENER_CALLBACKS connCallbacks = BridgeConnListenerCallbacks;
    connCallbacks.controllerHaptics = controllerHapticsPcm ? BridgeClControllerHaptics : NULL;
    // Speaker PCM (0x5602) plays on channels 1-2 of that same 4-channel endpoint, so it follows
    // the same decision (ML_FF_CONTROLLER_SPEAKER_PCM is set only when this callback is set).
    // Per controller it is gated by LI_CCAP_PS_SPEAKER_PCM on a LI_CTYPE_PS arrival.
    ConnListenerControllerSpeakerPcm speakerPcmCallback = controllerHapticsPcm ? BridgeClControllerSpeakerPcm : NULL;

    int ret = LiStartConnectionWithSteamController(&serverInfo,
                                &streamConfig,
                                &connCallbacks,
                                &BridgeVideoRendererCallbacks,
                                &BridgeAudioRendererCallbacks,
                                NULL, 0,
                                NULL, 0,
                                speakerPcmCallback,
                                BridgeClSteamHaptic,
                                BridgeClSteamSettings);

    (*env)->ReleaseStringUTFChars(env, address, serverInfo.address);
    (*env)->ReleaseStringUTFChars(env, appVersion, serverInfo.serverInfoAppVersion);
    if (gfeVersion != NULL) {
        (*env)->ReleaseStringUTFChars(env, gfeVersion, serverInfo.serverInfoGfeVersion);
    }
    if (rtspSessionUrl != NULL) {
        (*env)->ReleaseStringUTFChars(env, rtspSessionUrl, serverInfo.rtspSessionUrl);
    }

    return ret;
}
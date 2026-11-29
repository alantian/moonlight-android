LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)

# PyroWave link calibration policy (com.limelight.nvstream.jni.PyroWaveLinkPolicy): the shared
# moonlight-pyrowave core/pyrowavelinkpolicy.h grading and searches, so Android uses the same
# rules as Moonlight Qt and iOS. Header-only; pyrowave-core is linked for its exported includes.
LOCAL_MODULE := pyrowave_link
LOCAL_SRC_FILES := pyrowave_link_jni.cpp
LOCAL_STATIC_LIBRARIES := pyrowave-core
LOCAL_CPPFLAGS += -std=c++17 -Wall -fvisibility=hidden
LOCAL_CPP_FEATURES := exceptions

include $(BUILD_SHARED_LIBRARY)

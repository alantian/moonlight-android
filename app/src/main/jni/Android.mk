# The subdirectories' makefiles, listed before the shared PyroWave makefile changes my-dir
JNI_SUBDIR_MAKEFILES := $(call all-subdir-makefiles)

# libpyrowave-shared.so (the codec) and the static pyrowave-core (framing), from the shared
# PyroWave stack alantian/moonlight-pyrowave (submodule). Defines PYROWAVE_CODEC_INCLUDES.
include $(call my-dir)/moonlight-pyrowave/build/Android.mk

include $(JNI_SUBDIR_MAKEFILES)

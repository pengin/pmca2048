LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := gbcam
LOCAL_CFLAGS := -DIS_LITTLE_ENDIAN -O3 -w
# Cortex-A5 (armeabi-v7a) has VFP; softfp keeps the Android 2.3 ABI while
# emitting FPU instructions (helps float-heavy sound mixing).
ifeq ($(TARGET_ARCH_ABI),armeabi-v7a)
LOCAL_CFLAGS += -mcpu=cortex-a5 -mtune=cortex-a5 -mfpu=vfpv3-d16 -mfloat-abi=softfp
endif
LOCAL_CPPFLAGS :=
LOCAL_C_INCLUDES := $(LOCAL_PATH)
LOCAL_SRC_FILES := \
	frontend.c \
	gb/lcd.c gb/refresh.c gb/lcdc.c gb/palette.c gb/cpu.c gb/mem.c \
	gb/rtc.c gb/hw.c gb/sound.c gb/events.c gb/keytable.c gb/loader.c \
	gb/save.c gb/debug.c gb/emu.c gb/rccmds.c gb/rckeys.c gb/rcvars.c \
	gb/rcfile.c gb/exports.c gb/split.c gb/path.c gb/inflate.c \
	gb/miniz_tinfl.c \
	xz/xz_crc32.c xz/xz_crc64.c xz/xz_dec_lzma2.c xz/xz_dec_stream.c \
	xz/xz_dec_bcj.c
LOCAL_LDLIBS := -llog -landroid
include $(BUILD_SHARED_LIBRARY)

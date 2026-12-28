package com.pengin.gbcam;

/** JNI bridge to the gnuboy core (libgbcam.so). Pad bits must match frontend.c. */
public class Native {
    public static final int PAD_UP = 1;
    public static final int PAD_DOWN = 2;
    public static final int PAD_LEFT = 4;
    public static final int PAD_RIGHT = 8;
    public static final int PAD_A = 16;
    public static final int PAD_B = 32;
    public static final int PAD_SELECT = 64;
    public static final int PAD_START = 128;

    public static boolean loaded = false;
    public static String loadError = null;

    static {
        try {
            System.loadLibrary("gbcam");
            loaded = true;
        } catch (UnsatisfiedLinkError e) {
            loadError = e.toString();
            loaded = false;
        }
    }

    /** Load a ROM and reset the emulated machine. Returns 0 on success. */
    public static native int init(String romPath, String saveDir);

    /** Clear a pause request. Call before run(), under the same lock as pauseEmu(). */
    public static native void resumeEmu();

    /** Run emulation until pauseEmu() is called. Blocking; call on a thread. */
    public static native void run();

    public static native void pauseEmu();

    public static native void setPad(int mask);

    /** Copy the newest finished frame into out[] (160*144 ARGB). Returns frame count, or -1 if no new frame. */
    public static native int copyFrame(int[] out);

    /** Write battery RAM (.sav) and RTC state (.rtc) into the save dir. Call while emulation is paused/stopped. */
    public static native void save();

    /** Load a ROM from memory bytes (primary path; no native file access).
     *  Saves go to saveDir/saveName.sav and saveDir/saveName.rtc. */
    public static native int initBytes(byte[] romData, String saveDir, String saveName);

    /** Unload the ROM so another one can be loaded. Call after run() has returned for good. */
    public static native void close();

    /** Battery RAM snapshot as bytes, or null if the cart has no battery. */
    public static native byte[] getSaveData();

    /** Restore battery RAM from bytes (call after initBytes, before run). */
    public static native void setSaveData(byte[] data);

    /** Diagnostic string from the last init attempt (fopen/header/loader error). */
    public static native String lastError();

    /** Register (or clear with null) the Java AudioOutput used by pcm_submit. */
    public static native void setAudioOutput(Object output);

    /** Audio writer thread entry: block until samples available, copy into out, return count (0 = stopped). */
    public static native int pullAudio(short[] out);

    /** Wake a blocked pullAudio (shutdown). */
    public static native void stopAudioPull();

    /** Attach (or detach with null) the SurfaceView surface for native presentation. Returns 0 on success. */
    public static native int setSurface(Object surface, int width, int height);

    /** Finished frame count (for FPS counting when using native presentation). */
    public static native int getFrameCount();

    /** Cumulative emu microseconds {core, sound_mix, pcm_submit}. */
    public static native long[] profile();

    /** Audio submit/write diagnostics from the native frontend. */
    public static native String audioDiag();
}

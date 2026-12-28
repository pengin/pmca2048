/*
 * Android frontend for the gnuboy core (GBCam).
 *
 * Implements the gnuboy sys backend (video/input/sound stubs) plus JNI
 * entry points used by com.pengin.gbcam.Native. The framebuffer is an
 * indexed 160x144 buffer; copyFrame() converts it (via the palette set
 * through vid_setpal) into a Java int[] of ARGB pixels.
 *
 * Based on the gnuboy sys/nix backend conventions. gnuboy is GPLv2;
 * see GNUBOY-COPYING in this directory.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <errno.h>
#include <time.h>
#include <sys/time.h>
#include <sys/stat.h>
#include <unistd.h>
#include <pthread.h>
#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>

#include "gb/defs.h"
#include "gb/fb.h"
#include "gb/rc.h"
#include "gb/sys.h"
#include "gb/emu.h"
#include "gb/loader.h"
#include "gb/input.h"
#include "gb/exports.h"
#include "gb/rckeys.h"
#include "gb/pcm.h"
#include "gb/mem.h"
#include "gb/rtc.h"

extern void rtc_save(void);

struct fb fb;

/* rc export tables for the backends we do not compile (menu/debug UI) */
rcvar_t menu_exports[] = { RCV_END };
rcvar_t vid_exports[] = { RCV_END };
rcvar_t joy_exports[] = { RCV_END };
rcvar_t pcm_exports[] = { RCV_END };

void die(char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    exit(1);
}

/* ---------------- video: indexed 160x144 ---------------- */
static unsigned char fbbuf[160 * 144];
static unsigned char palette[256][3];
static unsigned short palette565[256];
static volatile int frame_count = 0;
static volatile int frame_ready = 0;
static pthread_mutex_t frame_lock = PTHREAD_MUTEX_INITIALIZER;

/* Native window presentation (2.0): emu thread renders directly into the
 * SurfaceView buffer (640x576 RGB565, set via JNI setSurface). Locking the
 * window blocks when buffers are exhausted, which paces emulation to the
 * display refresh without any sleep/spin. Falls back to Java copyFrame
 * when no window is set. */
static ANativeWindow *win = NULL;
static int win_presented = 0; /* last present reached the window (emu thread only) */
static pthread_mutex_t win_lock = PTHREAD_MUTEX_INITIALIZER;
static void *win_cleared_ptrs[8];
static int win_cleared_next = 0;

void vid_preinit(void) {}
void vid_close(void) { fb.enabled = 0; }
void vid_settitle(char *title) { (void)title; }

void vid_setpal(int i, int r, int g, int b)
{
    if (i < 0 || i >= 256) return;
    palette[i][0] = (unsigned char)r;
    palette[i][1] = (unsigned char)g;
    palette[i][2] = (unsigned char)b;
    palette565[i] = (unsigned short)(((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
}

void vid_init(void)
{
    memset(fbbuf, 0, sizeof(fbbuf));
    fb.ptr = fbbuf;
    fb.w = 160;
    fb.h = 144;
    fb.pelsize = 1;
    fb.pitch = 160;
    fb.indexed = 1;
    fb.yuv = 0;
    fb.delegate_scaling = 0;
    fb.enabled = 1;
    fb.dirty = 0;
    memset(&fb.cc, 0, sizeof(fb.cc));
}

void vid_begin(void) { fb.ptr = fbbuf; }

static void render_to_buffer(const ANativeWindow_Buffer *buf)
{
    /* Clear black, then blit the 4x-scaled 640x576 image centered.
     * Works for both the 640x576 buffer (offset 0) and a fullscreen
     * framebuffer-sized buffer (1:1 presentation, no SF scaling). */
    uint16_t *dst = (uint16_t *)buf->bits;
    int stride = buf->stride;
    int W = buf->width, H = buf->height;
    int x, y, dx, dy;
    static uint16_t row[640];
    if (stride < W)
        return;
    /* Clear black only the first time each physical buffer is presented.
     * Clearing the whole fullscreen buffer every frame costs ~2.6MB of
     * writes/frame; borders keep their (black) contents between posts. */
    {
        int i, found = 0;
        for (i = 0; i < 8; i++) {
            if (win_cleared_ptrs[i] == (void *)dst) { found = 1; break; }
        }
        if (!found) {
            for (y = 0; y < H; y++)
                memset(dst + y * stride, 0, W * sizeof(uint16_t));
            win_cleared_ptrs[win_cleared_next] = (void *)dst;
            win_cleared_next = (win_cleared_next + 1) & 7;
        }
    }
    {
        int ox = W > 640 ? (W - 640) / 2 : 0;
        int oy = H > 576 ? (H - 576) / 2 : 0;
        int copyW = W - ox < 640 ? W - ox : 640;
        for (y = 0; y < 144; y++) {
            for (x = 0; x < 160; x++) {
                uint16_t v = palette565[fbbuf[y * 160 + x]];
                for (dx = 0; dx < 4; dx++)
                    row[x * 4 + dx] = v;
            }
            for (dy = 0; dy < 4; dy++) {
                int ty = oy + y * 4 + dy;
                if (ty >= H)
                    break;
                memcpy(dst + ty * stride + ox, row, copyW * sizeof(uint16_t));
            }
        }
    }
}

void vid_end(void)
{
    pthread_mutex_lock(&frame_lock);
    int fc = ++frame_count;
    frame_ready = 1;
    pthread_mutex_unlock(&frame_lock);

    /* Display appears capped at ~30Hz on this device (29.8fps in every
     * variant). Present only every other emulated frame so emulation
     * (and audio production) runs at full ~60fps while the panel
     * samples every second frame. */
    if (fc & 1)
        return;

    pthread_mutex_lock(&win_lock);
    win_presented = 0;
    if (win) {
        ANativeWindow_Buffer buffer;
        if (ANativeWindow_lock(win, &buffer, 0) == 0) {
            render_to_buffer(&buffer);
            ANativeWindow_unlockAndPost(win);
            win_presented = 1;
        }
    }
    pthread_mutex_unlock(&win_lock);
}

/* emu_run() sleeps between frames only when this returns 0. */
int vid_paced(void) { return win_presented; }

/* ---------------- input: pad bitmask from Java ---------------- */
/* bit: 1=UP 2=DOWN 4=LEFT 8=RIGHT 16=A 32=B 64=SELECT 128=START */
static volatile int pad_mask = 0;
static int pad_posted = 0;

static const struct { int bit; int code; } padmap[] = {
    { 1,   K_UP },
    { 2,   K_DOWN },
    { 4,   K_LEFT },
    { 8,   K_RIGHT },
    { 16,  'd' },      /* bound to +a */
    { 32,  's' },      /* bound to +b */
    { 64,  ' ' },      /* bound to +select */
    { 128, '\r' },     /* bound to +start (enter) */
};

void ev_poll(int wait)
{
    (void)wait;
    int want = pad_mask;
    int i;
    for (i = 0; i < (int)(sizeof(padmap) / sizeof(padmap[0])); i++) {
        int bit = padmap[i].bit;
        int down = (want & bit) != 0;
        int was = (pad_posted & bit) != 0;
        if (down == was) continue;
        event_t ev;
        ev.type = down ? EV_PRESS : EV_RELEASE;
        ev.code = padmap[i].code;
        ev.dx = ev.dy = ev.x = ev.y = 0;
        ev_postevent(&ev);
        if (down) pad_posted |= bit; else pad_posted &= ~bit;
    }
}

void doevents(void)
{
    event_t ev;
    ev_poll(0);
    while (ev_getevent(&ev)) {
        if (ev.type != EV_PRESS && ev.type != EV_RELEASE) continue;
        rc_dokey(ev.code, ev.type != EV_RELEASE);
    }
}

void joy_init(void) {}
void joy_close(void) {}
void joy_poll(void) {}
void kb_init(void) {}
void kb_close(void) {}
void kb_poll(void) {}

/* ---------------- sound: gnuboy pcm (unsigned 8-bit) -> Java AudioTrack ----------------
 * gnuboy mixes into pcm.buf as unsigned 8-bit samples (mono when
 * pcm.stereo=0). When a Java AudioOutput is registered, pcm_submit()
 * converts each chunk to 16-bit and puts it into the ring buffer below.
 * Without an AudioOutput the samples are discarded. Audio never paces the
 * emulation; see pace() in gb/emu.c. */
struct pcm pcm;
static byte pcm_buf[4096];

static JNIEnv *emu_env = NULL;
static jobject audio_obj = NULL;      /* global ref to AudioOutput */
static jmethodID audio_write_mid = NULL;
static jshortArray audio_short_buf = NULL; /* global ref, reused per chunk */
static int audio_ready = 0;
static int audio_submit_calls = 0;
static int audio_write_last = -999;
static int audio_write_errors = 0;

/* Ring buffer between emu thread (pcm_submit) and the Java audio writer
 * thread (pullAudio -> AudioTrack.write). Blocking AudioTrack writes on
 * the emu thread cost ~100ms/frame on this camera, so the emu thread
 * only copies into the ring (dropping overflow);
 * the writer thread absorbs AudioTrack blocking. */
#define RING_SAMPLES 16384
static jshort ring_buf[RING_SAMPLES];
static int ring_head = 0, ring_tail = 0, ring_count = 0;
static pthread_mutex_t ring_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t ring_cond = PTHREAD_COND_INITIALIZER;
static volatile int audio_stop_pull = 0;

void pcm_init(void)
{
    pcm.buf = pcm_buf;
    pcm.pos = 0;
    pcm.stereo = 0;
    if (audio_ready) {
        pcm.hz = 48000;      /* must match AudioOutput.SAMPLE_RATE */
        pcm.stereo = 1;
        pcm.len = 1024;
    } else {
        pcm.hz = 11025;
        pcm.len = sizeof(pcm_buf);
    }
}
void pcm_close(void) { memset(&pcm, 0, sizeof(pcm)); }

int pcm_submit(void)
{
    /* Emu thread: copy into ring buffer only (never block on AudioTrack).
     * Overflow samples are dropped (audio glitch) instead of stalling
     * emulation. The return value is unused. */
    int n = pcm.pos;
    pcm.pos = 0;
    if (!audio_ready || n <= 0)
        return 0;
    if (n > 2048) n = 2048;
    pthread_mutex_lock(&ring_lock);
    int space = RING_SAMPLES - ring_count;
    int copy = n < space ? n : space;
    int i;
    for (i = 0; i < copy; i++) {
        ring_buf[ring_head] = (jshort)(((int)pcm.buf[i] - 128) << 8);
        ring_head = (ring_head + 1) % RING_SAMPLES;
    }
    ring_count += copy;
    audio_submit_calls++;
    pthread_cond_signal(&ring_cond);
    pthread_mutex_unlock(&ring_lock);
    return 0;
}
void pcm_pause(int dopause) { (void)dopause; }

/* ---------------- sys misc (adapted from sys/nix/nix.c) ---------------- */
void *sys_timer(void)
{
    struct timeval *tv = malloc(sizeof(struct timeval));
    gettimeofday(tv, NULL);
    return tv;
}

int sys_elapsed(struct timeval *prev)
{
    struct timeval tv;
    int secs, usecs;
    gettimeofday(&tv, NULL);
    secs = tv.tv_sec - prev->tv_sec;
    usecs = tv.tv_usec - prev->tv_usec;
    *prev = tv;
    if (!secs) return usecs;
    return 1000000 + usecs;
}

void sys_sleep(int us)
{
    if (us <= 0) return;
    usleep((useconds_t)us);
}

void sys_checkdir(char *path, int wr)
{
    if (access(path, X_OK | (wr ? W_OK : 0))) {
        char *copy = strdup(path);
        char *p = strrchr(copy, '/');
        if (!p) die("descended to root trying to create dirs\n");
        *p = 0;
        sys_checkdir(copy, wr);
        if (mkdir(path, 0777))
            die("cannot create %s: %s\n", path, strerror(errno));
        free(copy);
    }
}

void sys_sanitize(char *s) { (void)s; }

static char *savedir_static = NULL;
static char *rcpath_static = NULL;

void sys_initpath(char *exe)
{
    (void)exe;
    rc_setvar("rcpath", 1, &rcpath_static);
    rc_setvar("savedir", 1, &savedir_static);
}

/* ---------------- JNI ---------------- */
static int initialized = 0;
static char last_error[1024] = "";

JNIEXPORT jstring JNICALL Java_com_pengin_gbcam_Native_lastError(JNIEnv *env, jclass cls)
{
    (void)cls;
    return (*env)->NewStringUTF(env, last_error);
}

JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_setAudioOutput(JNIEnv *env, jclass cls, jobject output)
{
    (void)cls;
    if (audio_obj) {
        (*env)->DeleteGlobalRef(env, audio_obj);
        audio_obj = NULL;
    }
    if (audio_short_buf) {
        (*env)->DeleteGlobalRef(env, audio_short_buf);
        audio_short_buf = NULL;
    }
    audio_write_mid = NULL;
    audio_ready = 0;
    if (!output)
        return;
    audio_obj = (*env)->NewGlobalRef(env, output);
    jclass c = (*env)->GetObjectClass(env, output);
    audio_write_mid = (*env)->GetMethodID(env, c, "write", "([SI)I");
    jshortArray arr = (*env)->NewShortArray(env, 2048);
    if (arr)
        audio_short_buf = (jshortArray)(*env)->NewGlobalRef(env, arr);
    audio_ready = (audio_write_mid != NULL && audio_short_buf != NULL);
    if ((*env)->ExceptionCheck(env))
        (*env)->ExceptionClear(env);
}

static void setupCore(const char *dir)
{
    static int core_setup = 0;

    /* Rearm the audio ring for every session: the previous one left
     * audio_stop_pull set, which would make pullAudio() return at once. */
    pthread_mutex_lock(&ring_lock);
    ring_head = ring_tail = ring_count = 0;
    audio_stop_pull = 0;
    pthread_mutex_unlock(&ring_lock);

    if (core_setup) {
        /* rc variables and key binds are process-wide; only the backends
         * need another init. */
        vid_init();
        pcm_init();
        return;
    }
    core_setup = 1;

    savedir_static = strdup(dir);
    rcpath_static = strdup(dir);

    vid_preinit();
    init_exports();
    sys_initpath("gbcam");
    /* Zero cartridge/work RAM on load: malloc may hand back the previous
     * ROM's freed save RAM. */
    rc_command("set memfill 0");

    static char *binds[] = {
        "bind up +up", "bind down +down", "bind left +left", "bind right +right",
        "bind d +a", "bind s +b", "bind enter +start", "bind space +select",
        NULL
    };
    int i;
    for (i = 0; binds[i]; i++) rc_command(binds[i]);

    vid_init();
    joy_init();
    pcm_init();
}

JNIEXPORT jint JNICALL Java_com_pengin_gbcam_Native_init(JNIEnv *env, jclass cls,
                                                         jstring romPath, jstring saveDir)
{
    (void)cls;
    if (initialized) {
        snprintf(last_error, sizeof(last_error), "previous ROM is still loaded");
        return -4;
    }

    const char *rom = (*env)->GetStringUTFChars(env, romPath, NULL);
    const char *dir = (*env)->GetStringUTFChars(env, saveDir, NULL);
    if (!rom || !dir) return -1;

    setupCore(dir);

    /* Pre-flight diagnostic: can native code open the ROM at all, and
     * what does its header look like? Recorded into last_error. */
    {
        FILE *tf = fopen(rom, "rb");
        if (!tf) {
            snprintf(last_error, sizeof(last_error),
                     "fopen failed errno=%d (%s) path=%s", errno, strerror(errno), rom);
            (*env)->ReleaseStringUTFChars(env, romPath, rom);
            (*env)->ReleaseStringUTFChars(env, saveDir, dir);
            return -3;
        }
        unsigned char hdr[0x150];
        size_t got = fread(hdr, 1, sizeof(hdr), tf);
        fseek(tf, 0, SEEK_END);
        long sz = ftell(tf);
        fclose(tf);
        snprintf(last_error, sizeof(last_error),
                 "hdr got=%d sz=%ld cgb=%02x type=%02x romsz=%02x ramsz=%02x",
                 (int)got, sz, hdr[0x143], hdr[0x147], hdr[0x148], hdr[0x149]);
    }

    int rc = loader_init(strdup(rom));
    if (rc) {
        char detail[1024];
        snprintf(detail, sizeof(detail), "%s loader=%s",
                 last_error, loader_get_error() ? loader_get_error() : "(null)");
        snprintf(last_error, sizeof(last_error), "%s", detail);
    }
    (*env)->ReleaseStringUTFChars(env, romPath, rom);
    (*env)->ReleaseStringUTFChars(env, saveDir, dir);
    if (rc) return -2;

    emu_reset();
    initialized = 1;
    return 0;
}

/* Load a ROM supplied as a Java byte[] (no file access from native code).
 * This is the primary path: Java reads the ROM (SD or APK asset) and
 * passes the bytes in. */
JNIEXPORT jint JNICALL Java_com_pengin_gbcam_Native_initBytes(JNIEnv *env, jclass cls,
                                                              jbyteArray romData, jstring saveDir,
                                                              jstring saveName)
{
    (void)cls;
    if (initialized) {
        snprintf(last_error, sizeof(last_error), "previous ROM is still loaded");
        return -4;
    }
    if (!romData) {
        snprintf(last_error, sizeof(last_error), "romData is null");
        return -1;
    }
    const char *dir = (*env)->GetStringUTFChars(env, saveDir, NULL);
    if (!dir) return -1;
    const char *name = (*env)->GetStringUTFChars(env, saveName, NULL);
    if (!name) {
        (*env)->ReleaseStringUTFChars(env, saveDir, dir);
        return -1;
    }

    setupCore(dir);
    /* loader_init() names the save files <savedir>/<savename>.sav and .rtc */
    rc_setvar("savename", 1, (char **)&name);
    (*env)->ReleaseStringUTFChars(env, saveDir, dir);
    (*env)->ReleaseStringUTFChars(env, saveName, name);

    int len = (*env)->GetArrayLength(env, romData);
    if (len < 0x150) {
        snprintf(last_error, sizeof(last_error), "rom too small: %d bytes", len);
        return -2;
    }
    unsigned char *buf = malloc(len);
    if (!buf) {
        snprintf(last_error, sizeof(last_error), "malloc failed for %d bytes", len);
        return -2;
    }
    (*env)->GetByteArrayRegion(env, romData, 0, len, (jbyte *)buf);
    snprintf(last_error, sizeof(last_error),
             "mem rom len=%d cgb=%02x type=%02x romsz=%02x ramsz=%02x",
             len, buf[0x143], buf[0x147], buf[0x148], buf[0x149]);

    loader_set_memory_rom(buf, len);
    int rc = loader_init(strdup("game.gbc")); /* freed by loader_unload */
    if (rc) {
        char detail[1024];
        snprintf(detail, sizeof(detail), "%s loader=%s",
                 last_error, loader_get_error() ? loader_get_error() : "(null)");
        snprintf(last_error, sizeof(last_error), "%s", detail);
        return -2;
    }

    emu_reset();
    initialized = 1;
    return 0;
}

/* Unload the current ROM so that the next initBytes() can load another one.
 * Call only after run() has returned for good. */
JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_close(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    initialized = 0;
    loader_unload();
    ram.loaded = 0;
    memset(&rtc, 0, sizeof(rtc));
    pad_mask = 0;
    pad_posted = 0; /* emu_reset() clears hw.pad as well */
}

/* Battery RAM as bytes (for Java-side save/restore via SD card). */
JNIEXPORT jbyteArray JNICALL Java_com_pengin_gbcam_Native_getSaveData(JNIEnv *env, jclass cls)
{
    (void)cls;
    if (!initialized || !mbc.batt || !mbc.ramsize) return NULL;
    int len = 8192 * mbc.ramsize;
    jbyteArray a = (*env)->NewByteArray(env, len);
    if (a) (*env)->SetByteArrayRegion(env, a, 0, len, (jbyte *)ram.sbank);
    return a;
}

JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_setSaveData(JNIEnv *env, jclass cls, jbyteArray data)
{
    (void)cls;
    if (!initialized || !data || !mbc.ramsize) return;
    int len = (*env)->GetArrayLength(env, data);
    int cap = 8192 * mbc.ramsize;
    if (len > cap) len = cap;
    if (len <= 0) return;
    (*env)->GetByteArrayRegion(env, data, 0, len, (jbyte *)ram.sbank);
    ram.loaded = 1;
}

/* Cumulative microseconds in emu subsystems: {core, sound_mix, pcm_submit, sleep, lastDelay}. */
JNIEXPORT jlongArray JNICALL Java_com_pengin_gbcam_Native_profile(JNIEnv *env, jclass cls)
{
    (void)cls;
    long long core = 0, snd = 0, pcm = 0, slp = 0, last = 0;
    emu_get_profile(&core, &snd, &pcm, &slp, &last);
    jlong vals[5];
    vals[0] = (jlong)core;
    vals[1] = (jlong)snd;
    vals[2] = (jlong)pcm;
    vals[3] = (jlong)slp;
    vals[4] = (jlong)last;
    jlongArray a = (*env)->NewLongArray(env, 5);
    if (a)
        (*env)->SetLongArrayRegion(env, a, 0, 5, vals);
    return a;
}

JNIEXPORT jstring JNICALL Java_com_pengin_gbcam_Native_audioDiag(JNIEnv *env, jclass cls)
{
    (void)cls;
    char buf[256];
    snprintf(buf, sizeof(buf), "audioReady=%d hz=%d len=%d calls=%d lastWrite=%d errors=%d ring=%d",
             audio_ready, pcm.hz, pcm.len, audio_submit_calls, audio_write_last, audio_write_errors, ring_count);
    return (*env)->NewStringUTF(env, buf);
}

/* Java audio writer thread: block until samples are available, copy out. */
JNIEXPORT jint JNICALL Java_com_pengin_gbcam_Native_pullAudio(JNIEnv *env, jclass cls, jshortArray out)
{
    (void)cls;
    int cap = (*env)->GetArrayLength(env, out);
    if (cap > 2048) cap = 2048;
    static jshort tmp[2048];
    pthread_mutex_lock(&ring_lock);
    while (ring_count == 0 && !audio_stop_pull)
        pthread_cond_wait(&ring_cond, &ring_lock);
    if (ring_count == 0) {
        pthread_mutex_unlock(&ring_lock);
        return 0;
    }
    int n = ring_count < cap ? ring_count : cap;
    int i;
    for (i = 0; i < n; i++) {
        tmp[i] = ring_buf[ring_tail];
        ring_tail = (ring_tail + 1) % RING_SAMPLES;
    }
    ring_count -= n;
    pthread_mutex_unlock(&ring_lock);
    (*env)->SetShortArrayRegion(env, out, 0, n, tmp);
    return n;
}

JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_stopAudioPull(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    pthread_mutex_lock(&ring_lock);
    audio_stop_pull = 1;
    pthread_cond_broadcast(&ring_cond);
    pthread_mutex_unlock(&ring_lock);
}

JNIEXPORT jint JNICALL Java_com_pengin_gbcam_Native_setSurface(JNIEnv *env, jclass cls,
                                                                jobject surface, jint w, jint h)
{
    (void)cls;
    pthread_mutex_lock(&win_lock);
    if (win) {
        ANativeWindow_release(win);
        win = NULL;
    }
    memset(win_cleared_ptrs, 0, sizeof(win_cleared_ptrs));
    win_cleared_next = 0;
    int rc = -1;
    if (surface) {
        win = ANativeWindow_fromSurface(env, surface);
        if (win) {
            ANativeWindow_setBuffersGeometry(win, w, h, WINDOW_FORMAT_RGB_565);
            rc = 0;
        }
    }
    pthread_mutex_unlock(&win_lock);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_pengin_gbcam_Native_getFrameCount(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return (jint)frame_count;
}

JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_run(JNIEnv *env, jclass cls)
{
    (void)cls;
    if (!initialized) return;
    emu_env = env; /* emu thread env, used by pcm_submit callbacks */
    /* Does not clear the pause flag: a pauseEmu() that arrived just before
     * this call must still take effect. See resumeEmu(). */
    emu_run(); /* returns when paused */
}

JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_resumeEmu(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    emu_pause(0);
}

JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_pauseEmu(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    emu_pause(1);
}

JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_setPad(JNIEnv *env, jclass cls, jint mask)
{
    (void)env; (void)cls;
    pad_mask = mask;
}

/* Copy the latest frame into out[] (ARGB). Returns the frame count, or
 * -1 when no new frame has finished since the previous call. */
JNIEXPORT jint JNICALL Java_com_pengin_gbcam_Native_copyFrame(JNIEnv *env, jclass cls, jintArray out)
{
    (void)cls;
    pthread_mutex_lock(&frame_lock);
    if (!frame_ready) {
        pthread_mutex_unlock(&frame_lock);
        return -1;
    }
    frame_ready = 0;
    int count = frame_count;
    pthread_mutex_unlock(&frame_lock);

    int n = (*env)->GetArrayLength(env, out);
    if (n < 640 * 576) return -1;
    /* Convert while holding the lock so the render thread cannot be
     * mid-frame in vid_end's buffer at the same time. (vid_end itself
     * only flips the flag; the fb buffer is stable between frames, but
     * a new frame may start rendering right after vid_end returns.)
     * Output is 4x nearest-neighbour upscale (640x576) done here in C,
     * so the Java side can draw the bitmap 1:1 (CENTER) instead of
     * paying for software bilinear scaling to fullscreen per frame. */
    pthread_mutex_lock(&frame_lock);
    static jint pixels[640 * 576];
    int x, y, dx, dy;
    for (y = 0; y < 144; y++) {
        jint row[640];
        for (x = 0; x < 160; x++) {
            unsigned char idx = fbbuf[y * 160 + x];
            jint v = (jint)0xFF000000 |
                     ((jint)palette[idx][0] << 16) |
                     ((jint)palette[idx][1] << 8) |
                     (jint)palette[idx][2];
            for (dx = 0; dx < 4; dx++)
                row[x * 4 + dx] = v;
        }
        for (dy = 0; dy < 4; dy++)
            memcpy(&pixels[(y * 4 + dy) * 640], row, sizeof(row));
    }
    pthread_mutex_unlock(&frame_lock);
    (*env)->SetIntArrayRegion(env, out, 0, 640 * 576, pixels);
    return count;
}

JNIEXPORT void JNICALL Java_com_pengin_gbcam_Native_save(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    if (!initialized) return;
    sram_save();
    rtc_save();
}

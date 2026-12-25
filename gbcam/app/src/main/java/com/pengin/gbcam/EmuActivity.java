package com.pengin.gbcam;

import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import com.github.ma1co.openmemories.framework.DisplayManager;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;

/**
 * Runs the gnuboy core on a thread and blits frames into a Bitmap.
 *
 * Key mapping (initial guess, to be tuned by playtest):
 *   D-pad (control wheel)  : Up/Down/Left/Right
 *   Enter (wheel center)   : A
 *   Fn                     : B
 *   AEL                    : START
 *   Play                   : SELECT
 *   MENU / Delete(trash)   : save and exit (Delete = BaseActivity default)
 *
 * Threading: the emu thread calls Native.run() which blocks until paused.
 * onPause signals pause and waits until run() has returned before saving,
 * so the .sav/.rtc write never races the emulation thread.
 */
public class EmuActivity extends BaseActivity implements SurfaceHolder.Callback {

    private ScalingBitmapView imageView;
    private SurfaceView surfaceView;
    private boolean nativeSurfaceOk = false;
    private int lastFrameCount = 0;
    private int fbWidth = 1280;
    private int fbHeight = 1024;
    private TextView fpsView;
    private AudioOutput audioOutput;
    private long fpsWindowStart = 0;
    private int fpsFrames = 0;

    // Diagnostic auto-toggle was used in 0.9 to compare display scale x audio.
    // Disabled in 1.0 (fixed mode: SCALE+AUDIO); keep the overlay profile.
    private static final boolean DIAG_TOGGLE = false;
    private static final String[] DIAG_NAMES = { "SCALE+AUDIO", "1X+AUDIO", "1X+MUTE", "SCALE+MUTE" };
    private int diagMode = 0;
    private long lastProfCore = 0, lastProfSnd = 0, lastProfSub = 0, lastProfPcm = 0, lastProfSlp = 0;
    private final Runnable diagTask = new Runnable() {
        public void run() {
            diagMode = (diagMode + 1) % DIAG_NAMES.length;
            applyDiagMode();
            handler.postDelayed(this, 6000);
        }
    };

    private void applyDiagMode() {
        boolean scaled = (diagMode == 0 || diagMode == 3);
        boolean audio = (diagMode == 0 || diagMode == 1);
        imageView.setScaled(scaled);
        Native.setAudioOutput(audio ? audioOutput : null);
    }
    private Bitmap bitmap;
    private int[] pixels = new int[640 * 576];
    private Thread audioThread;
    private volatile boolean audioStop = false;
    private BufferedWriter logWriter = null;
    private Handler handler = new Handler();
    private Thread emuThread;
    private String romPath;
    // Base name of the save files, one per ROM; set by readRomBytes() on the emu thread.
    private volatile String saveName = null;
    private int padMask = 0;

    // The native core is a process-wide singleton: one session at a time.
    private static final Object CORE_LOCK = new Object();
    private final Object emuLock = new Object();
    private boolean resumeRequested = false;
    private boolean finishRequested = false;
    private boolean running = false;   // the emu thread is inside Native.run()
    private boolean coreReady = false; // ROM and save data are loaded

    private final Runnable frameTask = new Runnable() {
        public void run() {
            if (nativeSurfaceOk) {
                // Native presentation: just count frames for the FPS overlay.
                int fc = Native.getFrameCount();
                if (fc != lastFrameCount) {
                    fpsFrames += (fc - lastFrameCount);
                    lastFrameCount = fc;
                    updateFpsOverlay();
                }
            } else {
                int count = Native.copyFrame(pixels);
                if (count >= 0) {
                    bitmap.setPixels(pixels, 0, 640, 0, 0, 640, 576);
                    imageView.invalidate();
                    fpsFrames++;
                    updateFpsOverlay();
                }
            }
            handler.postDelayed(this, 16);
        }
    };

    private void updateFpsOverlay() {
        long now = System.currentTimeMillis();
        if (fpsWindowStart == 0)
            fpsWindowStart = now;
        long elapsed = now - fpsWindowStart;
        if (elapsed >= 1000) {
            long[] p = Native.profile();
            String prof = "";
            if (p != null && p.length >= 5 && fpsFrames > 0) {
                double coreMs = (p[0] - lastProfCore) / 1000.0 / fpsFrames;
                double sndMs = (p[1] - lastProfSnd) / 1000.0 / fpsFrames;
                double pcmMs = (p[2] - lastProfPcm) / 1000.0 / fpsFrames;
                double slpMs = (p[3] - lastProfSlp) / 1000.0 / fpsFrames;
                prof = String.format("\ncore %.1f snd %.1f pcm %.1f slp %.1f ms/f delay %.1fms\n%s\njavaAudio calls=%d last=%d total=%d",
                        coreMs, sndMs, pcmMs, slpMs, p[4] / 1000.0, Native.audioDiag(),
                        audioOutput != null ? audioOutput.writeCalls : -1,
                        audioOutput != null ? audioOutput.lastWrite : -999,
                        audioOutput != null ? audioOutput.totalSamples : -1);
                lastProfCore = p[0];
                lastProfSnd = p[1];
                lastProfPcm = p[2];
                lastProfSlp = p[3];
            }
            fpsView.setText("FPS " + (fpsFrames * 1000 / elapsed) + " " + DIAG_NAMES[diagMode] + prof);
            writeLog("FPS " + (fpsFrames * 1000 / elapsed) + " " + DIAG_NAMES[diagMode]
                    + prof.replace("\n", " "));
            fpsFrames = 0;
            fpsWindowStart = now;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_emu);

        romPath = getIntent().getStringExtra("path");
        imageView = (ScalingBitmapView) findViewById(R.id.imageView);
        fpsView = (TextView) findViewById(R.id.fpsView);
        fpsView.setTextSize(12);
        bitmap = Bitmap.createBitmap(640, 576, Bitmap.Config.ARGB_8888);
        imageView.setImageBitmap(bitmap);
        imageView.setScaled(false); // native already upscaled 4x; draw 1:1 CENTER
        surfaceView = (SurfaceView) findViewById(R.id.surfaceView);
        surfaceView.getHolder().addCallback(this);
        surfaceView.getHolder().setFixedSize(fbWidth, fbHeight);

        if (Native.loaded && romPath != null) {
            try {
                audioOutput = new AudioOutput(this);
                Native.setAudioOutput(audioOutput);
                // Test tones disabled: no stream type produced audible
                // output on ILCE-7R (see DESIGN.md). Methods kept for
                // future research if a working audio route is found.
                // startStreamTypeTones();
                // startTestTone(audioOutput);
            } catch (Exception e) {
                audioOutput = null; // silent fallback (pcm stub in frontend)
            }
        }

        openLog();

        if (!Native.loaded) {
            Toast.makeText(this, "libgbcam.so load failed: " + Native.loadError, Toast.LENGTH_LONG).show();
            finish();
        } else if (romPath == null) {
            Toast.makeText(this, "No ROM specified", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        holder.setFixedSize(fbWidth, fbHeight);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (!Native.loaded)
            return;
        int rc = Native.setSurface(holder.getSurface(), fbWidth, fbHeight);
        nativeSurfaceOk = (rc == 0);
        if (!nativeSurfaceOk) {
            // Fall back to the Java bitmap path.
            surfaceView.setVisibility(View.GONE);
            imageView.setVisibility(View.VISIBLE);
        }
        lastFrameCount = Native.getFrameCount();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (Native.loaded)
            Native.setSurface(null, 0, 0);
        nativeSurfaceOk = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {
            DisplayManager.DisplayInfo info = getDisplayManager().getFrameBufferInfo();
            if (info != null && info.width > 0 && info.height > 0
                    && (info.width != fbWidth || info.height != fbHeight)) {
                fbWidth = info.width;
                fbHeight = info.height;
                surfaceView.getHolder().setFixedSize(fbWidth, fbHeight);
            }
        } catch (Exception e) {
            // keep default framebuffer size
        }
        if (audioOutput != null)
            audioOutput.playTrack();
        handler.post(frameTask);
        if (DIAG_TOGGLE)
            handler.postDelayed(diagTask, 6000);
        startEmuThreadIfNeeded();
        synchronized (emuLock) {
            resumeRequested = true;
            emuLock.notifyAll();
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(frameTask);
        handler.removeCallbacks(diagTask);
        pauseEmuThread();
        if (audioOutput != null)
            audioOutput.pauseTrack();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        synchronized (emuLock) {
            finishRequested = true;
            resumeRequested = false;
            if (Native.loaded)
                Native.pauseEmu();
            emuLock.notifyAll();
        }
        if (emuThread != null) {
            try {
                emuThread.join(2000);
            } catch (InterruptedException e) {
                // ignore: thread checks finishRequested every frame/pause
            }
            emuThread = null;
        }
        audioStop = true;
        if (Native.loaded)
            Native.stopAudioPull();
        if (audioThread != null) {
            try {
                audioThread.join(2000);
            } catch (InterruptedException e) {
                // ignore
            }
            audioThread = null;
        }
        if (Native.loaded)
            Native.setAudioOutput(null);
        if (audioOutput != null) {
            audioOutput.release();
            audioOutput = null;
        }
        closeLog();
        super.onDestroy();
    }

    @Override
    public void displayChanged(DisplayManager.Display display) {
        super.displayChanged(display);
        if (imageView != null)
            imageView.update();
    }

    private void startEmuThreadIfNeeded() {
        if (emuThread != null || !Native.loaded || romPath == null)
            return;
        final String saveDir = new File(Environment.getExternalStorageDirectory(), "GBCAM/saves").getAbsolutePath();
        emuThread = new Thread(new Runnable() {
            public void run() {
                // Waits here if the previous activity's session is still ending.
                synchronized (CORE_LOCK) {
                    synchronized (emuLock) {
                        if (finishRequested)
                            return;
                    }
                    try {
                        emuMain(saveDir);
                    } finally {
                        Native.close();
                    }
                }
            }
        }, "gbcam-emu");
        emuThread.start();
    }

    /**
     * Stream-type routing probe: play 0.5s tones of different pitches on
     * different Android stream types (MODE_STATIC tracks). Which pitch is
     * audible tells us which stream (if any) the camera routes to the
     * speaker/headphone: 440Hz=SYSTEM, 660Hz=MUSIC(control), 880Hz=NOTIFICATION, 1320Hz=ALARM.
     */
    private void startStreamTypeTones() {
        final int[][] spec = {
            { android.media.AudioManager.STREAM_SYSTEM, 440 },
            { android.media.AudioManager.STREAM_MUSIC, 660 },
            { android.media.AudioManager.STREAM_NOTIFICATION, 880 },
            { android.media.AudioManager.STREAM_ALARM, 1320 },
        };
        new Thread(new Runnable() {
            public void run() {
                for (int s = 0; s < spec.length; s++) {
                    int stream = spec[s][0];
                    int freq = spec[s][1];
                    try {
                        int rate = 44100;
                        int samples = rate / 2; // 0.5s
                        short[] buf = new short[samples];
                        double phase = 0;
                        for (int i = 0; i < samples; i++) {
                            buf[i] = (short) (Math.sin(phase) * 14000);
                            phase += 2 * Math.PI * freq / rate;
                        }
                        android.media.AudioTrack t = new android.media.AudioTrack(
                                stream, rate,
                                android.media.AudioFormat.CHANNEL_CONFIGURATION_MONO,
                                android.media.AudioFormat.ENCODING_PCM_16BIT,
                                samples * 2, android.media.AudioTrack.MODE_STATIC);
                        if (t.getState() == android.media.AudioTrack.STATE_INITIALIZED) {
                            t.write(buf, 0, samples);
                            t.play();
                            Thread.sleep(800);
                        }
                        try { t.stop(); } catch (Exception e) { /* ignore */ }
                        t.release();
                    } catch (Exception e) {
                        writeLog("tone stream=" + stream + " failed: " + e);
                    }
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "gbcam-tones").start();
    }

    /** 0.5s 880Hz test tone via the same AudioTrack path as the game audio. */
    private void startTestTone(final AudioOutput ao) {
        new Thread(new Runnable() {
            public void run() {
                short[] buf = new short[AudioOutput.SAMPLE_RATE / 10 * 2]; // 0.1s stereo chunks
                double phase = 0;
                for (int chunk = 0; chunk < 5; chunk++) {
                    for (int i = 0; i < buf.length; i += 2) {
                        short v = (short) (Math.sin(phase) * 12000);
                        buf[i] = v;
                        buf[i + 1] = v;
                        phase += 2 * Math.PI * 880 / AudioOutput.SAMPLE_RATE;
                    }
                    ao.write(buf, buf.length);
                }
            }
        }, "gbcam-tone").start();
    }

    private void openLog() {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "GBCAM");
            dir.mkdirs();
            logWriter = new BufferedWriter(new FileWriter(new File(dir, "LOG.TXT"), true));
            writeLog("start rom=" + romPath + " nativeLoaded=" + Native.loaded);
            String[] probe = {
                "com.sony.scalar.media.AudioTrack",
                "com.sony.scalar.media.MediaPlayer",
                "com.sony.scalar.media.AudioManager",
                "com.sony.scalar.media.AudioRecord",
                "com.sony.scalar.hardware.DeviceBuffer",
            };
            for (int i = 0; i < probe.length; i++) {
                boolean present;
                try {
                    Class.forName(probe[i]);
                    present = true;
                } catch (Throwable t) {
                    present = false;
                }
                writeLog("classProbe " + probe[i] + "=" + present);
            }
            try {
                Class<?> amClass = Class.forName("com.sony.scalar.media.AudioManager");
                Object am = amClass.newInstance();
                Object params = amClass.getMethod("getParameters").invoke(am);
                Class<?> pClass = params.getClass();
                writeLog("sonyAudioParams: " + String.valueOf(pClass.getMethod("flatten").invoke(params)));
                try {
                    writeLog("sonySoundVolume=" + pClass.getMethod("getSoundVolume").invoke(params)
                            + " max=" + pClass.getMethod("getMaximumSoundVolume").invoke(params)
                            + " min=" + pClass.getMethod("getMinimumSoundVolume").invoke(params));
                } catch (Throwable t) {
                    writeLog("sonyVolumeProbe failed: " + t);
                }
            } catch (Throwable t) {
                Throwable cause = t.getCause();
                writeLog("sonyAudioProbe failed: " + t + " cause=" + (cause != null ? cause : "-"));
            }
        } catch (Exception e) {
            logWriter = null;
        }
    }

    private void writeLog(String s) {
        if (logWriter == null)
            return;
        try {
            logWriter.write(s);
            logWriter.newLine();
            logWriter.flush();
        } catch (Exception e) {
            // ignore: logging must never break emulation (overlay still works)
        }
    }

    private void closeLog() {
        if (logWriter != null) {
            try {
                logWriter.close();
            } catch (Exception e) {
                // ignore
            }
            logWriter = null;
        }
    }

    private void emuMain(String saveDir) {
        // ROM bytes are read in Java (SD first, then the APK asset fallback)
        // and handed to the native core in memory. Rationale: native fopen()
        // on this camera's external storage fails with ENOENT, and the app
        // private files dir has too little space for a 2MB ROM file.
        // Battery data likewise moves through Java (get/setSaveData) with
        // the SD card as durable storage; the small .rtc file still goes
        // through the internal saves dir via the native loader.
        final File internalSaveDir = new File(getFilesDir(), "saves");
        internalSaveDir.mkdirs();
        final byte[] romData;
        try {
            romData = readRomBytes();
        } catch (final Exception e) {
            handler.post(new Runnable() {
                public void run() {
                    Toast.makeText(EmuActivity.this, "ROM read failed: " + e, Toast.LENGTH_LONG).show();
                    finish();
                }
            });
            return;
        }
        restoreSaves(internalSaveDir);
        int rc = Native.initBytes(romData, internalSaveDir.getAbsolutePath(), saveName);
        byte[] sdSave = readSdSaveBytes();
        if (sdSave != null) {
            Native.setSaveData(sdSave);
        }
        // Audio writer thread: pulls sample chunks from the native ring
        // buffer and writes them to AudioTrack (blocking there is fine;
        // the emu thread must never block on audio).
        // (audioStop is not reset here: onDestroy may already have set it.)
        audioThread = new Thread(new Runnable() {
            public void run() {
                short[] buf = new short[1024];
                while (!audioStop) {
                    int n = Native.pullAudio(buf);
                    if (n <= 0)
                        break; // stopAudioPull() was called
                    if (audioOutput != null) {
                        audioOutput.write(buf, n);
                    }
                }
            }
        }, "gbcam-audio");
        audioThread.start();
        if (rc != 0) {
            final int code = rc;
            final String err = Native.lastError();
            handler.post(new Runnable() {
                public void run() {
                    Toast.makeText(EmuActivity.this, "ROM load failed (" + code + "): " + err, Toast.LENGTH_LONG).show();
                    finish();
                }
            });
            return;
        }
        synchronized (emuLock) {
            coreReady = true;
        }
        while (true) {
            synchronized (emuLock) {
                while (!resumeRequested && !finishRequested) {
                    try {
                        emuLock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (finishRequested)
                    return;
                // Clear the pause flag under the lock, so that a later
                // pauseEmu() always wins even if run() has not started yet.
                Native.resumeEmu();
                running = true;
            }
            Native.run(); // returns when paused
            synchronized (emuLock) {
                running = false;
                emuLock.notifyAll();
            }
        }
    }

    /** Pause emulation, wait until run() returned, then save battery/RTC. */
    private void pauseEmuThread() {
        if (emuThread == null)
            return;
        synchronized (emuLock) {
            resumeRequested = false;
            Native.pauseEmu();
        }
        long deadline = System.currentTimeMillis() + 2000;
        synchronized (emuLock) {
            while (running && System.currentTimeMillis() < deadline) {
                try {
                    emuLock.wait(50);
                } catch (InterruptedException e) {
                    break;
                }
            }
            if (!coreReady)
                return; // still loading (or failed to load): nothing to save
        }
        Native.save();
        // Sync saves back to SD (GBCAM/saves) so they survive app deletion/reinstall.
        // Battery RAM goes through Java memory APIs; the tiny .rtc file is copied.
        try {
            File internalSaveDir = new File(getFilesDir(), "saves");
            File extSaveDir = new File(Environment.getExternalStorageDirectory(), "GBCAM/saves");
            extSaveDir.mkdirs();
            copyIfExists(new File(internalSaveDir, saveName + ".rtc"), new File(extSaveDir, saveName + ".rtc"));
            byte[] s = Native.getSaveData();
            if (s != null && s.length > 0) {
                java.io.OutputStream out = new java.io.FileOutputStream(new File(extSaveDir, saveName + ".sav"));
                try {
                    out.write(s);
                } finally {
                    out.close();
                }
            }
        } catch (Exception e) {
            // Non-fatal: internal saves are still kept.
        }
    }

    private byte[] readRomBytes() throws Exception {
        Exception sdError = null;
        try {
            File rom = new File(romPath);
            byte[] data = readAllBytes(new java.io.FileInputStream(rom));
            // Keep the extension: "x.gb" and "x.gbc" must not share a save.
            saveName = rom.getName();
            return data;
        } catch (Exception e) {
            sdError = e;
        }
        // Fallback: ROM bundled in the APK assets (build-gbcam.sh GBCAM_ROM).
        try {
            byte[] data = readAllBytes(getAssets().open("game.gbc"));
            // Not the selected ROM, so do not touch the selected ROM's save.
            saveName = "bundled-" + headerTitle(data);
            return data;
        } catch (Exception e) {
            throw new Exception("sd: " + sdError + " | asset: " + e);
        }
    }

    /** Title from the ROM header ($134-$142), reduced to characters safe in a file name. */
    private static String headerTitle(byte[] rom) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0x134; i < 0x143 && i < rom.length; i++) {
            char c = (char) (rom[i] & 0xff);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '-')
                sb.append(c);
        }
        return sb.toString();
    }

    private byte[] readAllBytes(java.io.InputStream in) throws Exception {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private byte[] readSdSaveBytes() {
        try {
            File f = new File(new File(Environment.getExternalStorageDirectory(), "GBCAM/saves"), saveName + ".sav");
            if (!f.exists() || f.length() == 0)
                return null;
            return readAllBytes(new java.io.FileInputStream(f));
        } catch (Exception e) {
            return null;
        }
    }

    private void restoreSaves(File internalSaveDir) {
        try {
            File extSaveDir = new File(Environment.getExternalStorageDirectory(), "GBCAM/saves");
            copyIfExists(new File(extSaveDir, saveName + ".sav"), new File(internalSaveDir, saveName + ".sav"));
            copyIfExists(new File(extSaveDir, saveName + ".rtc"), new File(internalSaveDir, saveName + ".rtc"));
        } catch (Exception e) {
            // Non-fatal: start with fresh saves.
        }
    }

    private void copyIfExists(File src, File dst) throws Exception {
        if (!src.exists() || src.length() == 0)
            return;
        copyFile(src, dst);
    }

    private void copyFile(File src, File dst) throws Exception {
        java.io.InputStream in = new java.io.FileInputStream(src);
        try {
            java.io.OutputStream out = new java.io.FileOutputStream(dst);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }

    private boolean setPadBit(int bit, boolean down) {
        padMask = down ? (padMask | bit) : (padMask & ~bit);
        Native.setPad(padMask);
        return true;
    }

    // --- D-pad ---
    @Override protected boolean onUpKeyDown() { return setPadBit(Native.PAD_UP, true); }
    @Override protected boolean onUpKeyUp() { return setPadBit(Native.PAD_UP, false); }
    @Override protected boolean onDownKeyDown() { return setPadBit(Native.PAD_DOWN, true); }
    @Override protected boolean onDownKeyUp() { return setPadBit(Native.PAD_DOWN, false); }
    @Override protected boolean onLeftKeyDown() { return setPadBit(Native.PAD_LEFT, true); }
    @Override protected boolean onLeftKeyUp() { return setPadBit(Native.PAD_LEFT, false); }
    @Override protected boolean onRightKeyDown() { return setPadBit(Native.PAD_RIGHT, true); }
    @Override protected boolean onRightKeyUp() { return setPadBit(Native.PAD_RIGHT, false); }

    // --- Game Boy buttons ---
    @Override protected boolean onEnterKeyDown() { return setPadBit(Native.PAD_A, true); }
    @Override protected boolean onEnterKeyUp() { return setPadBit(Native.PAD_A, false); }
    @Override protected boolean onFnKeyDown() { return setPadBit(Native.PAD_B, true); }
    @Override protected boolean onFnKeyUp() { return setPadBit(Native.PAD_B, false); }
    @Override protected boolean onAelKeyDown() { return setPadBit(Native.PAD_START, true); }
    @Override protected boolean onAelKeyUp() { return setPadBit(Native.PAD_START, false); }
    @Override protected boolean onPlayKeyDown() { return setPadBit(Native.PAD_SELECT, true); }
    @Override protected boolean onPlayKeyUp() { return setPadBit(Native.PAD_SELECT, false); }

    // --- MENU exits (onPause saves battery/RTC) ---
    @Override protected boolean onMenuKeyDown() {
        finish();
        return true;
    }

    // --- consume camera-specific keys so they do not trigger camera actions ---
    @Override protected boolean onFocusKeyDown() { return true; }
    @Override protected boolean onFocusKeyUp() { return true; }
    @Override protected boolean onShutterKeyDown() { return true; }
    @Override protected boolean onShutterKeyUp() { return true; }
    @Override protected boolean onMovieKeyDown() { return true; }
    @Override protected boolean onMovieKeyUp() { return true; }
    @Override protected boolean onC1KeyDown() { return true; }
    @Override protected boolean onC1KeyUp() { return true; }
}

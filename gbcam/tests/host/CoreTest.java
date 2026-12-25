package com.pengin.gbcam;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs the real JNI core on a PC through several ROM sessions. See run.sh. */
public class CoreTest {
    /** Stands in for AudioOutput; only its presence matters to the core. */
    public static class FakeAudio {
        public int write(short[] buf, int len) { return len; }
    }

    static final int[] pixels = new int[640 * 576];
    static File saveDir;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok    " : "FAIL  ") + what);
        if (!ok)
            System.exit(1);
    }

    static Thread startRun() {
        Thread t = new Thread(new Runnable() {
            public void run() { Native.run(); }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    static void pause(Thread t) throws Exception {
        Native.pauseEmu();
        t.join(5000);
        check(!t.isAlive(), "run() returns after pauseEmu()");
    }

    /** One launch-to-exit cycle. Returns {save RAM at start, frame hash as 4 bytes}. */
    static byte[][] session(String name, byte[] rom, byte[] newSave) throws Exception {
        System.out.println("-- session " + name);
        Native.setAudioOutput(new FakeAudio());
        int rc = Native.initBytes(rom, saveDir.getPath(), name);
        check(rc == 0, "initBytes rc=" + rc + " " + Native.lastError());
        byte[] save = Native.getSaveData();
        if (newSave != null)
            Native.setSaveData(newSave);

        // pullAudio() must block while the ring is empty, never return 0 (#3).
        final AtomicInteger emptyPulls = new AtomicInteger();
        final AtomicInteger samples = new AtomicInteger();
        Thread audio = new Thread(new Runnable() {
            public void run() {
                short[] buf = new short[1024];
                int n;
                while ((n = Native.pullAudio(buf)) > 0)
                    samples.addAndGet(n);
                emptyPulls.incrementAndGet();
            }
        });
        audio.setDaemon(true);
        audio.start();

        Native.resumeEmu();
        Thread t = startRun();
        Thread.sleep(1500); // the title screen is static by then
        pause(t);
        Thread.sleep(200);  // let the audio thread drain the ring
        check(samples.get() > 0, "audio samples were produced");
        check(emptyPulls.get() == 0, "pullAudio() blocks on an empty ring");
        Native.stopAudioPull();
        audio.join(5000);
        check(!audio.isAlive(), "stopAudioPull() ends the audio thread");

        check(Native.copyFrame(pixels) >= 0, "a frame was rendered");
        int h = Arrays.hashCode(pixels);
        Native.save();
        Native.setAudioOutput(null);
        Native.close();
        return new byte[][] { save, { (byte) (h >> 24), (byte) (h >> 16), (byte) (h >> 8), (byte) h } };
    }

    /** The same ROM with an inverted title palette, so its frame is recognisable. */
    static byte[] invertPalette(byte[] rom) {
        // Start: ld a,%11100100 / ld [rBGP],a / ld a,%11010000 (rBGP store is 2 or 3 bytes)
        byte[] out = rom.clone();
        for (int i = 0x150; i < rom.length - 7; i++) {
            if ((rom[i] & 0xff) != 0x3e || (rom[i + 1] & 0xff) != 0xe4)
                continue;
            int op = rom[i + 2] & 0xff;
            int next = i + (op == 0xea ? 5 : 4);
            if ((op == 0xea || op == 0xe0) && (rom[i + 3] & 0xff) == 0x47
                    && (rom[next] & 0xff) == 0x3e && (rom[next + 1] & 0xff) == 0xd0) {
                out[i + 1] = 0x1b;
                return out;
            }
        }
        throw new IllegalStateException("palette setup not found in the ROM");
    }

    static boolean allEqual(byte[] a, int v) {
        for (byte b : a)
            if (b != (byte) v)
                return false;
        return true;
    }

    static void testSaveFiles(File dir) throws Exception {
        System.out.println("-- save files");
        File f = new File(dir, "x.sav");
        File bak = new File(dir, "x.sav.BAK");
        byte[] v1 = { 1, 1, 1 }, v2 = { 2, 2 };
        SaveFiles.write(f, v1);
        SaveFiles.write(f, v2);
        check(Arrays.equals(Files.readAllBytes(f.toPath()), v2) && dir.list().length == 1,
                "a save is replaced and nothing is left behind");
        check(f.renameTo(bak), "simulate power loss between the two renames");
        Files.write(new File(dir, "x.sav.TMP").toPath(), new byte[] { 9 });
        SaveFiles.recover(f);
        check(Arrays.equals(Files.readAllBytes(f.toPath()), v2) && !bak.exists(), "the old save is recovered");
        SaveFiles.write(f, v1);
        check(Arrays.equals(Files.readAllBytes(f.toPath()), v1) && dir.list().length == 1, "saving works again");
    }

    public static void main(String[] args) throws Exception {
        check(Native.loaded, "library loads " + Native.loadError);
        saveDir = new File(args[1]);
        File scratch = new File(saveDir, "files");
        check(scratch.mkdir(), "mkdir");
        testSaveFiles(scratch);
        byte[] romA = Files.readAllBytes(new File(args[0]).toPath());
        byte[] romB = invertPalette(romA);
        byte[] saveA = new byte[8192];
        Arrays.fill(saveA, (byte) 0x5a);

        // Switching ROMs (#1) and keeping their saves apart (#2).
        byte[][] a1 = session("A.gb", romA, saveA);
        byte[][] b1 = session("ゲーム B.gb", romB, null);
        byte[][] a2 = session("A.gb", romA, null);
        byte[][] b2 = session("ゲーム B.gb", romB, null);
        check(!Arrays.equals(a1[1], b1[1]), "the second ROM replaces the first");
        check(Arrays.equals(a1[1], a2[1]) && Arrays.equals(b1[1], b2[1]), "each ROM renders the same again");
        check(allEqual(a1[0], 0) && allEqual(b1[0], 0) && allEqual(b2[0], 0), "a ROM without a save starts from zeroed RAM");
        check(Arrays.equals(a2[0], saveA), "a ROM gets its own save back");
        check(new File(saveDir, "A.gb.sav").length() == 8192
                && new File(saveDir, "ゲーム B.gb.sav").length() == 8192, "one save file per ROM");

        System.out.println("-- pause and pacing");
        check(Native.initBytes(romA, saveDir.getPath(), "A.gb") == 0, "initBytes");
        check(Native.initBytes(romB, saveDir.getPath(), "B") != 0, "a second initBytes() without close() is refused");
        Native.resumeEmu();
        Native.pauseEmu();
        Thread t = startRun();
        t.join(5000);
        check(!t.isAlive(), "a pause requested before run() is honoured"); // #9
        Native.resumeEmu();
        int frames = Native.getFrameCount();
        long start = System.nanoTime();
        t = startRun();
        Thread.sleep(3000);
        pause(t);
        double fps = (Native.getFrameCount() - frames) / ((System.nanoTime() - start) / 1e9);
        check(fps > 50 && fps < 65, String.format("about 60fps without a window: %.1f", fps)); // #13
        Native.close();
        System.out.println("PASS");
        System.exit(0);
    }
}

package com.pengin.gbcam;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Append-only log on the SD card. Writes happen on a background thread, in
 * order. When the file reaches maxBytes it is renamed to *.OLD (replacing the
 * previous one), so the log never takes more than about twice maxBytes.
 * Errors are ignored: logging must never break emulation.
 */
class LogFile {
    private final File file;
    private final File oldFile;
    private final long maxBytes;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private BufferedWriter writer; // executor thread only

    LogFile(File file, long maxBytes) {
        this.file = file;
        this.oldFile = new File(file.getPath() + ".OLD");
        this.maxBytes = maxBytes;
    }

    void write(final String line) {
        if (executor.isShutdown())
            return;
        executor.execute(new Runnable() {
            public void run() {
                append(line);
            }
        });
    }

    /** Finishes the queued writes in the background, then closes the file. */
    void close() {
        if (executor.isShutdown())
            return;
        executor.execute(new Runnable() {
            public void run() {
                closeWriter();
            }
        });
        executor.shutdown();
    }

    private void append(String line) {
        try {
            if (file.length() >= maxBytes) {
                closeWriter();
                oldFile.delete();
                if (!file.renameTo(oldFile))
                    file.delete();
            }
            if (writer == null) {
                file.getParentFile().mkdirs();
                writer = new BufferedWriter(new FileWriter(file, true));
            }
            writer.write(line);
            writer.newLine();
            writer.flush();
        } catch (Exception e) {
            closeWriter();
        }
    }

    private void closeWriter() {
        if (writer == null)
            return;
        try {
            writer.close();
        } catch (Exception e) {
            // ignore
        }
        writer = null;
    }
}

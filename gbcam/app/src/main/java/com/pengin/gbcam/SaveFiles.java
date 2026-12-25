package com.pengin.gbcam;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Replaces save files without ever leaving a half-written one under the real
 * name: the camera can lose power at any moment.
 */
class SaveFiles {
    private SaveFiles() {}

    static void write(File target, byte[] data) throws IOException {
        recover(target);
        File tmp = new File(target.getPath() + ".TMP");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(data);
            out.getFD().sync();
        } finally {
            out.close();
        }
        if (tmp.renameTo(target))
            return;
        // Some file systems do not rename over an existing file. Keep the old
        // save as .BAK until the new one is in place; recover() picks it up.
        File bak = backupOf(target);
        bak.delete();
        if (target.exists() && !target.renameTo(bak))
            throw new IOException("cannot replace " + target);
        if (!tmp.renameTo(target)) {
            bak.renameTo(target);
            throw new IOException("cannot create " + target);
        }
        bak.delete();
    }

    /** Undo a replacement that was cut off halfway. Call before reading target. */
    static void recover(File target) {
        File bak = backupOf(target);
        if (!target.exists() && bak.exists())
            bak.renameTo(target);
    }

    private static File backupOf(File target) {
        return new File(target.getPath() + ".BAK");
    }
}

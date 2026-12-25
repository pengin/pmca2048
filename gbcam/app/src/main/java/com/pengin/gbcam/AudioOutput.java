package com.pengin.gbcam;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/**android.media.AudioTrack wrapper used by the native gnuboy frontend (48000Hz stereo 16bit). */
public class AudioOutput {
    public static final int SAMPLE_RATE = 48000;

    private final AudioManager audioManager;
    private int savedVolume = -1; // user's volume while ours is in effect, else -1
    private AudioTrack track;
    public int writeCalls = 0;
    public int lastWrite = -999;
    public long totalSamples = 0;

    public AudioOutput(Context context) {
        audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        int minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_CONFIGURATION_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(minBuf, 16384);
        track = new AudioTrack(AudioManager.STREAM_MUSIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_CONFIGURATION_STEREO,
                AudioFormat.ENCODING_PCM_16BIT, bufSize, AudioTrack.MODE_STREAM);
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            throw new IllegalStateException("AudioTrack not initialized");
        }
        track.setStereoVolume(1.0f, 1.0f);
        track.play();
    }

    /** Called from the native emu thread via JNI. Blocks until written (stream mode).
     *  len is the number of valid samples in buf (the array is reused/cached
     *  natively and may be longer than len). */
    public int write(short[] buf, int len) {
        writeCalls++;
        int off = 0;
        while (off < len) {
            int w = track.write(buf, off, len - off);
            lastWrite = w;
            if (w <= 0)
                break;
            off += w;
            totalSamples += w;
        }
        return off;
    }

    /** Raise the music stream volume while playing: on this camera the
     *  default stream volume may be zero (movie playback volume). */
    private void raiseVolume() {
        if (savedVolume >= 0)
            return;
        try {
            int volume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC,
                    audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
            savedVolume = volume;
        } catch (Exception e) {
            // ignore: keep the current volume
        }
    }

    private void restoreVolume() {
        if (savedVolume < 0)
            return;
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0);
        } catch (Exception e) {
            // ignore
        }
        savedVolume = -1;
    }

    /** Also gives the user's volume back until playTrack(). */
    public void pauseTrack() {
        restoreVolume();
        try {
            track.pause();
            track.flush();
        } catch (Exception e) {
            // ignore: track may already be stopped
        }
    }

    public void playTrack() {
        raiseVolume();
        try {
            track.play();
        } catch (Exception e) {
            // ignore
        }
    }

    public void release() {
        restoreVolume();
        try {
            track.stop();
        } catch (Exception e) {
            // ignore
        }
        track.release();
        track = null;
    }
}

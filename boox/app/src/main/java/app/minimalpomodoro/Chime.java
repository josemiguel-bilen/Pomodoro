package app.minimalpomodoro;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.PowerManager;
import android.util.Log;

/** Weicher Dreiklang wie am Laptop: hell nach dem Lernen, tiefer nach der Pause. */
final class Chime {
    private Chime() {}

    static void play(Context c, boolean focus) {
        PowerManager.WakeLock lock = c.getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pomodoro:chime");
        lock.acquire(6000);
        new Thread(() -> {
            AudioTrack track = null;
            try {
                short[] pcm = samples(focus);
                track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .setBufferSizeInBytes(pcm.length * 2).build();
                track.write(pcm, 0, pcm.length);
                track.play();
                Thread.sleep(2200);
                Log.i("Pomodoro", "chime played, head=" + track.getPlaybackHeadPosition());
            } catch (RuntimeException | InterruptedException e) {
                Log.w("Pomodoro", "Ton nicht abgespielt", e);   // das Fenster bleibt als Signal
            } finally {
                if (track != null) track.release();
                if (lock.isHeld()) lock.release();
            }
        }, "chime").start();
    }

    private static final int RATE = 22050;

    private static short[] samples(boolean focus) {
        double[] freqs = focus ? new double[] {880, 1174.7, 1567.98} : new double[] {523.25, 659.25, 783.99};
        short[] pcm = new short[(int) (RATE * 1.8)];
        for (int i = 0; i < pcm.length; i++) {
            double t = (double) i / RATE, v = 0;
            for (int k = 0; k < freqs.length; k++) {
                double s = t - k * 0.12;
                if (s >= 0) v += Math.sin(2 * Math.PI * freqs[k] * s) * Math.exp(-3 * s);
            }
            pcm[i] = (short) (v / freqs.length * Math.min(1, t * 200) * 28000);
        }
        return pcm;
    }
}

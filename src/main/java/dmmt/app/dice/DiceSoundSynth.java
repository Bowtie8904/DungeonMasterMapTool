package dmmt.app.dice;

import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

/**
 * Renders a {@link DiceSoundRecipe.Voice} into mono PCM, the way the browsers' Web Audio graph plays it: bursts of white
 * noise through a band-pass biquad (the Web Audio / RBJ band-pass) and sine tones with an optional exponential pitch drop, each
 * with an envelope that rises in 0.5 ms and decays exponentially. A soft clip stands in for the browsers' limiter.
 */
final class DiceSoundSynth {
    static final int SAMPLE_RATE = 44_100;
    /** Headroom: every clip is scaled by this before the soft clip, so the loudest hits stay below full scale. */
    static final double MASTER = 0.5;
    static final double ATTACK = 0.0005;
    private static final double FLOOR = 0.0001;

    private DiceSoundSynth() {
    }

    /** The samples (-1..1) of one voice, {@code seed} picks the noise. */
    static float[] render(DiceSoundRecipe.Voice voice, long seed) {
        int length = (int) Math.ceil((ATTACK + voice.length() + 0.03) * SAMPLE_RATE);
        double[] mix = new double[length];
        Random random = new Random(seed);
        for (DiceSoundRecipe.NoiseBurst burst : voice.bursts()) {
            // Band-pass biquad, constant 0 dB peak gain (Web Audio's "bandpass").
            double w0 = 2 * Math.PI * Math.min(burst.freq(), SAMPLE_RATE * 0.45) / SAMPLE_RATE;
            double alpha = Math.sin(w0) / (2 * burst.q());
            double a0 = 1 + alpha;
            double b0 = alpha / a0, b2 = -alpha / a0, a1 = -2 * Math.cos(w0) / a0, a2 = (1 - alpha) / a0;
            double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
            int start = (int) (burst.at() * SAMPLE_RATE);
            int end = Math.min(length, start + (int) ((burst.decay() + 0.02) * SAMPLE_RATE));
            for (int i = start; i < end; i++) {
                double x = random.nextDouble() * 2 - 1;
                double y = b0 * x + b2 * x2 - a1 * y1 - a2 * y2;
                x2 = x1;
                x1 = x;
                y2 = y1;
                y1 = y;
                mix[i] += y * envelope((i - start) / (double) SAMPLE_RATE, burst.gain(), burst.decay());
            }
        }
        for (DiceSoundRecipe.Tone tone : voice.tones()) {
            int start = (int) (tone.at() * SAMPLE_RATE);
            int end = Math.min(length, start + (int) ((tone.decay() + 0.02) * SAMPLE_RATE));
            double phase = 0;
            for (int i = start; i < end; i++) {
                double t = (i - start) / (double) SAMPLE_RATE;
                double freq = tone.drop() == 1 ? tone.freq()
                        : tone.freq() * Math.pow(tone.drop(), Math.min(1, t / tone.decay()));
                phase += 2 * Math.PI * freq / SAMPLE_RATE;
                mix[i] += Math.sin(phase) * envelope(t, tone.gain(), tone.decay());
            }
        }
        float[] out = new float[length];
        for (int i = 0; i < length; i++) out[i] = (float) Math.tanh(mix[i] * MASTER);
        return out;
    }

    /** Rises linearly in {@link #ATTACK} from silence to {@code peak}, then falls exponentially to silence over {@code decay}. */
    static double envelope(double t, double peak, double decay) {
        peak = Math.max(FLOOR, peak);
        if (t < ATTACK) return FLOOR + (peak - FLOOR) * t / ATTACK;
        double k = (t - ATTACK) / decay;
        return k >= 1 ? 0 : peak * Math.pow(FLOOR / peak, k);
    }

    /** A 16-bit mono WAV file of the samples. */
    static byte[] wav(float[] samples) {
        int dataBytes = samples.length * 2;
        ByteBuffer buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + dataBytes)
                .put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(dataBytes);
        for (float sample : samples) buffer.putShort((short) Math.round(Math.max(-1, Math.min(1, sample)) * 32767));
        return buffer.array();
    }
}

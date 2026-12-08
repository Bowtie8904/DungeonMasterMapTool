package dmmt.app.dice;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The recipe values mirror {@code web/src/dice3d/sound/synth.ts}. */
class DiceSoundRecipeTest {
    private static final double EPS = 1e-9;

    @Test
    void aTableHitIsADullKnockWithAThump() {
        DiceSoundRecipe.Voice voice = DiceSoundRecipe.voice("floor", 1, 10, "matte", 0.5, () -> 0.5);
        assertEquals(1300, voice.noise().freq(), EPS);
        assertEquals(1.3, voice.noise().q(), EPS);
        assertEquals(1, voice.noise().gain(), EPS);
        assertEquals(0.045 * 0.8, voice.noise().decay(), EPS, "matte is dry");
        assertEquals(1, voice.tones().size());
        assertEquals(150, voice.tones().getFirst().freq(), EPS);
        assertEquals(0.6, voice.tones().getFirst().drop(), EPS);
        assertEquals(0.3, voice.pan(), EPS);
    }

    @Test
    void dieHitsClickWithoutAThumpAndHardFinishesRing() {
        DiceSoundRecipe.Voice metal = DiceSoundRecipe.voice("die", 0.5, 4, "metal", -1, () -> 0);
        double pitch = 1.35 * 0.94;
        double loud = Math.pow(0.5, 1.4);
        assertEquals(3300 * pitch, metal.noise().freq(), 1e-6);
        assertEquals(2.2 * loud, metal.noise().gain(), EPS);
        assertEquals(3, metal.tones().size(), "metal rings with three partials and no thump");
        assertEquals(1750 * pitch, metal.tones().getFirst().freq(), 1e-6);
        assertEquals(0.32 * loud, metal.tones().getFirst().gain(), EPS);
        assertEquals(0.24 * 0.8, metal.tones().get(1).decay(), EPS);
        assertEquals(0.24, metal.length(), EPS);
        assertEquals(-0.6, metal.pan(), EPS);

        DiceSoundRecipe.Voice glass = DiceSoundRecipe.voice("wall", 1, 20, "glass", 0, () -> 0.5);
        assertEquals(1 + 3, glass.tones().size());
        assertEquals(0.28 * 0.6, glass.tones().get(1).gain(), EPS, "the ring is quieter on walls");
    }

    @Test
    void theVolumeCurveIsSquared() {
        assertEquals(0.6 * 0.6 * 0.9, DiceSoundRecipe.volumeGain(0.6), EPS);
        assertEquals(0, DiceSoundRecipe.volumeGain(-1), EPS);
        assertEquals(0.9, DiceSoundRecipe.volumeGain(2), EPS);
    }

    @Test
    void rendersAShortBoundedClipAsAWav() {
        DiceSoundRecipe.Voice voice = DiceSoundRecipe.voice("die", 1, 6, "glass", 0, () -> 0.5);
        float[] samples = DiceSoundSynth.render(voice, 7);
        assertEquals((int) Math.ceil((0.002 + voice.length() + 0.03) * DiceSoundSynth.SAMPLE_RATE), samples.length);
        double peak = 0;
        for (float sample : samples) peak = Math.max(peak, Math.abs(sample));
        assertTrue(peak > 0.05 && peak < 1, "audible and below full scale: " + peak);
        assertEquals(0, samples[samples.length - 1], 1e-3, "silent at the end");

        byte[] wav = DiceSoundSynth.wav(samples);
        ByteBuffer header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("RIFF", new String(wav, 0, 4, StandardCharsets.US_ASCII));
        assertEquals(DiceSoundSynth.SAMPLE_RATE, header.getInt(24));
        assertEquals(samples.length * 2, header.getInt(40));
        assertEquals(44 + samples.length * 2, wav.length);
    }

    @Test
    void theEnvelopeRisesFastAndDecaysToSilence() {
        assertEquals(1, DiceSoundSynth.envelope(0.002, 1, 0.05), 1e-9);
        assertEquals(Math.sqrt(1e-4), DiceSoundSynth.envelope(0.027, 1, 0.05), 1e-9);
        assertEquals(0, DiceSoundSynth.envelope(0.06, 1, 0.05), EPS);
    }
}

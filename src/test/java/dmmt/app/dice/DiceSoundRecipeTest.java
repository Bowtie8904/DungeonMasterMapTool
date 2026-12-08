package dmmt.app.dice;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The recipe values and the order of the random numbers mirror {@code web/src/dice3d/sound/synth.ts}. */
class DiceSoundRecipeTest {
    private static final double EPS = 1e-9;

    @Test
    void aTableHitIsAWarmClickWithTheDieRingingAndAWoodenThump() {
        DiceSoundRecipe.Voice voice = DiceSoundRecipe.voice("floor", 0.2, 10, 0.5, () -> 0.5);
        double loud = Math.pow(0.2, 1.4);
        assertEquals(1, voice.bursts().size(), "a soft landing does not chatter");
        DiceSoundRecipe.NoiseBurst click = voice.bursts().getFirst();
        assertEquals(1800, click.freq(), EPS);
        assertEquals(0.9, click.q(), EPS);
        assertEquals(loud, click.gain(), EPS);
        assertEquals(3 + 2, voice.tones().size(), "three die resonances and the table's body");
        DiceSoundRecipe.Tone ring = voice.tones().getFirst();
        assertEquals(2100, ring.freq(), 1e-6);
        assertEquals(0.35 * 0.55 * loud, ring.gain(), EPS);
        assertEquals(0.03, ring.decay(), EPS);
        DiceSoundRecipe.Tone thump = voice.tones().get(3);
        assertEquals(210, thump.freq(), 1e-6);
        assertEquals(0.85, thump.drop(), EPS);
        assertEquals(0.5 * loud, thump.gain(), EPS);
        assertEquals(0.3, voice.pan(), EPS);
        assertEquals(0.045, voice.length(), EPS);
    }

    @Test
    void diceKnockingTogetherBothRingWithoutAThump() {
        DiceSoundRecipe.Voice die = DiceSoundRecipe.voice("die", 0.5, 4, -1, () -> 0);
        double pitch = 1.35 * 0.94;
        assertEquals(4800 * pitch * 0.8, die.bursts().getFirst().freq(), 1e-6);
        assertEquals(6, die.tones().size(), "two dice ring, nothing thumps");
        assertEquals(2100 * pitch * 0.95, die.tones().getFirst().freq(), 1e-6);
        assertEquals(2100 * pitch * 1.06 * 0.95, die.tones().get(3).freq(), 1e-6, "the other die is a little higher");
        assertEquals(-0.6, die.pan(), EPS);
    }

    @Test
    void aHardLandingChattersOnAnEdge() {
        DiceSoundRecipe.Voice hard = DiceSoundRecipe.voice("floor", 1, 12, 0, () -> 0.25);
        assertEquals(3, hard.bursts().size(), "two quieter taps after the landing");
        assertEquals(0.012 + 0.02 * 0.25, hard.bursts().get(1).at(), EPS);
        assertTrue(hard.bursts().get(1).gain() < hard.bursts().getFirst().gain());
        assertTrue(hard.bursts().get(2).at() > hard.bursts().get(1).at());
        assertEquals(1, DiceSoundRecipe.voice("wall", 1, 12, 0, () -> 0.25).bursts().size(), "only table landings chatter");
    }

    @Test
    void theVolumeCurveIsSquared() {
        assertEquals(0.6 * 0.6 * 0.9, DiceSoundRecipe.volumeGain(0.6), EPS);
        assertEquals(0, DiceSoundRecipe.volumeGain(-1), EPS);
        assertEquals(0.9, DiceSoundRecipe.volumeGain(2), EPS);
    }

    @Test
    void rendersAShortBoundedClipAsAWav() {
        DiceSoundRecipe.Voice voice = DiceSoundRecipe.voice("floor", 1, 6, 0, () -> 0.5);
        float[] samples = DiceSoundSynth.render(voice, 7);
        assertEquals((int) Math.ceil((DiceSoundSynth.ATTACK + voice.length() + 0.03) * DiceSoundSynth.SAMPLE_RATE), samples.length);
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
        double attack = DiceSoundSynth.ATTACK;
        assertEquals(1, DiceSoundSynth.envelope(attack, 1, 0.05), 1e-9);
        assertEquals(Math.sqrt(1e-4), DiceSoundSynth.envelope(attack + 0.025, 1, 0.05), 1e-9);
        assertEquals(0, DiceSoundSynth.envelope(attack + 0.06, 1, 0.05), EPS);
    }
}

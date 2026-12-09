package dmmt.app.dice;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * The recipe of a generated dice sound, as plain data: resin dice on an oak table. Every die sounds the same whatever
 * its finish. Mirrors {@code web/src/dice3d/sound/synth.ts} (and {@code volumeGain} of {@code dice-sounds.ts}), including
 * the order of the random numbers; change both together.
 * <ul>
 *   <li>A hit is a short band of noise (the contact click), the die's own resonances (short decaying sines) and, on the
 *   table or a wall, the wood's body (a low thump and a woody tone).</li>
 *   <li>What was hit sets the character: the table a warm "tock", another die a bright click where both dice ring, a
 *   wall a hollow knock.</li>
 *   <li>Die size sets the pitch of the die: a d4 sounds higher than a d20.</li>
 *   <li>Each hit lands on a face, an edge or a corner: corners click brighter and ring more, faces thump more.</li>
 *   <li>A die landing hard rocks on an edge and taps once or twice more, quietly (edge chatter).</li>
 *   <li>Strength sets the loudness.</li>
 * </ul>
 */
public final class DiceSoundRecipe {
    /** A band of noise starting {@code at} s into the voice: centre frequency (Hz), filter Q, peak gain, decay (s). */
    public record NoiseBurst(double at, double freq, double q, double gain, double decay) {
    }

    /** A sine tone starting {@code at} s in: frequency (Hz), gain, decay (s); {@code drop} lowers the pitch (1 = none). */
    public record Tone(double at, double freq, double gain, double decay, double drop) {
    }

    public record Voice(List<NoiseBurst> bursts, List<Tone> tones, double pan) {
        /** When the last part of the voice has died away (s after its start). */
        public double length() {
            double length = 0;
            for (NoiseBurst burst : bursts) length = Math.max(length, burst.at() + burst.decay());
            for (Tone tone : tones) length = Math.max(length, tone.at() + tone.decay());
            return length;
        }
    }

    /** Pitch factor per die size: small dice sound higher. */
    public static final Map<Integer, Double> SIZE_PITCH = Map.of(2, 1.6, 4, 1.35, 6, 1.2, 8, 1.1, 10, 1.0, 12, 0.92, 20, 0.85);
    /** At most this many sounds play at once; quieter extra hits are dropped. */
    public static final int MAX_VOICES = 10;
    /** Floor hits at least this strong rock on an edge afterwards (edge chatter). */
    public static final double CHATTER_MIN = 0.3;

    private record Band(double freq, double gain, double decay, double drop) {
    }

    private record Click(double freq, double q, double gain, double decay) {
    }

    private record Kind(Click click, double ring, List<Band> body) {
    }

    /** The resonances of a resin die (Hz at pitch 1, gain, decay s). */
    private static final List<Band> MODES = List.of(
            new Band(2100, 0.35, 0.03, 1), new Band(3350, 0.25, 0.022, 1), new Band(5200, 0.14, 0.014, 1));

    private static final Map<String, Kind> KIND = Map.of(
            "floor", new Kind(new Click(1800, 0.9, 1, 0.01), 0.55,
                    List.of(new Band(210, 0.5, 0.045, 0.85), new Band(470, 0.22, 0.03, 1))),
            "die", new Kind(new Click(4800, 1.4, 1.4, 0.005), 1, List.of()),
            "wall", new Kind(new Click(1200, 0.8, 0.9, 0.014), 0.45,
                    List.of(new Band(150, 0.55, 0.06, 0.8), new Band(340, 0.25, 0.04, 1))));

    private DiceSoundRecipe() {
    }

    /** The voice of one impact; {@code rand} returns values in [0, 1) (it only varies the sound a little). */
    public static Voice voice(String kind, double strength, int sides, double x, DoubleSupplier rand) {
        boolean chatter = kind.equals("floor") && strength > CHATTER_MIN;
        return voice(kind, Math.pow(Math.max(0, strength), 1.4), sides, x, chatter, rand);
    }

    /** The voice at loudness {@code loud} (0..1); {@code chatter} adds the edge taps. */
    static Voice voice(String kind, double loud, int sides, double x, boolean chatter, DoubleSupplier rand) {
        double pitch = SIZE_PITCH.getOrDefault(sides, 1.0) * (0.94 + 0.12 * rand.getAsDouble());
        Kind k = KIND.getOrDefault(kind, KIND.get("floor"));
        double bright = rand.getAsDouble();
        List<NoiseBurst> bursts = new ArrayList<>();
        List<Tone> tones = new ArrayList<>();
        Click click = k.click();
        bursts.add(new NoiseBurst(0, click.freq() * pitch * (0.8 + 0.4 * bright), click.q(), click.gain() * loud, click.decay()));
        ring(tones, rand, pitch, 1, k.ring(), loud, bright);
        // Between two dice both ring; the other die is a slightly different size.
        if (kind.equals("die")) ring(tones, rand, pitch, 1.06 + 0.1 * rand.getAsDouble(), k.ring() * 0.8, loud, bright);
        for (Band b : k.body()) {
            tones.add(new Tone(0, b.freq() * jitter(rand, 0.04), b.gain() * loud * (1.15 - 0.3 * bright), b.decay(), b.drop()));
        }
        if (chatter) {
            int taps = 1 + (rand.getAsDouble() < 0.5 ? 1 : 0);
            double at = 0;
            for (int i = 0; i < taps; i++) {
                at += 0.012 + 0.02 * rand.getAsDouble();
                double tap = loud * (0.18 + 0.12 * rand.getAsDouble()) / (i + 1);
                bursts.add(new NoiseBurst(at, click.freq() * pitch * 1.2, click.q(), click.gain() * tap, click.decay() * 0.7));
                for (Band m : MODES) {
                    tones.add(new Tone(at, m.freq() * pitch * jitter(rand, 0.05), m.gain() * k.ring() * tap, m.decay() * 0.6, 1));
                }
            }
        }
        return new Voice(List.copyOf(bursts), List.copyOf(tones), x * 0.6);
    }

    private static void ring(List<Tone> tones, DoubleSupplier rand, double pitch, double factor, double level, double loud,
                             double bright) {
        for (Band m : MODES) {
            double freq = m.freq() * pitch * factor * jitter(rand, 0.05);
            double gain = m.gain() * level * loud * (0.6 + 0.8 * rand.getAsDouble()) * (0.7 + 0.6 * bright);
            tones.add(new Tone(0, freq, gain, m.decay() * jitter(rand, 0.2), 1));
        }
    }

    private static double jitter(DoubleSupplier rand, double amount) {
        return 1 + amount * (rand.getAsDouble() * 2 - 1);
    }

    /** The output gain of the dice volume (a squared curve, so the low end of the setting stays usable). */
    public static double volumeGain(double volume) {
        double v = Math.max(0, Math.min(1, volume));
        return v * v * 0.9;
    }
}

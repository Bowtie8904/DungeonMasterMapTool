package dmmt.app.dice;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * The recipe of a generated dice sound, as plain data: a short band of noise for the knock, ringing tones for hard
 * finishes and a low thump when a die lands on the table or hits a wall. Mirrors {@code web/src/dice3d/sound/synth.ts}
 * (and {@code volumeGain} of {@code dice-sounds.ts}); change both together.
 * <ul>
 *   <li>What was hit sets the character: the table a dull knock with a thump, another die a short bright click, a wall a
 *   hollow knock.</li>
 *   <li>Die size sets the pitch: a d4 sounds higher than a d20.</li>
 *   <li>The finish sets the ring: matte is dry, glossy has a short tick, metal rings low and long, glass pings high.</li>
 *   <li>Strength sets the loudness; a little randomness keeps repeated hits from sounding identical.</li>
 * </ul>
 */
public final class DiceSoundRecipe {
    /** A band of noise: centre frequency (Hz), filter Q, peak gain and decay time (s). */
    public record NoiseBurst(double freq, double q, double gain, double decay) {
    }

    /** A sine tone: frequency (Hz), peak gain, decay time (s); {@code drop} lowers the pitch to this factor (1 = none). */
    public record Tone(double freq, double gain, double decay, double drop) {
    }

    public record Voice(NoiseBurst noise, List<Tone> tones, double pan) {
        /** The longest any part of the voice sounds (s). */
        public double length() {
            double length = noise.decay();
            for (Tone tone : tones) length = Math.max(length, tone.decay());
            return length;
        }
    }

    /** Pitch factor per die size: small dice sound higher. */
    public static final Map<Integer, Double> SIZE_PITCH = Map.of(4, 1.35, 6, 1.2, 8, 1.1, 10, 1.0, 12, 0.92, 20, 0.85);
    /** At most this many sounds play at once; quieter extra hits are dropped. */
    public static final int MAX_VOICES = 10;

    private record Knock(NoiseBurst noise, Tone thump) {
    }

    private record Ring(double base, double[] ratios, double[] gains, double decay, double dry) {
    }

    private static final Map<String, Knock> KNOCK = Map.of(
            "floor", new Knock(new NoiseBurst(1300, 1.3, 1, 0.045), new Tone(150, 0.55, 0.035, 0.6)),
            "die", new Knock(new NoiseBurst(3300, 2.4, 2.2, 0.022), null),
            "wall", new Knock(new NoiseBurst(750, 1, 0.9, 0.065), new Tone(115, 0.6, 0.05, 0.7)));

    private static final Map<String, Ring> RING = Map.of(
            "matte", new Ring(0, new double[0], new double[0], 0, 0.8),
            "gloss", new Ring(2500, new double[]{1}, new double[]{0.22}, 0.04, 1),
            "metal", new Ring(1750, new double[]{1, 2.76, 5.4}, new double[]{0.32, 0.18, 0.09}, 0.24, 1),
            "glass", new Ring(3500, new double[]{1, 2.32, 4.25}, new double[]{0.28, 0.16, 0.07}, 0.17, 1));

    private DiceSoundRecipe() {
    }

    /** The voice of one impact; {@code rand} returns values in [0, 1) (it only varies the pitch a little). */
    public static Voice voice(String kind, double strength, int sides, String finish, double x, DoubleSupplier rand) {
        double pitch = SIZE_PITCH.getOrDefault(sides, 1.0) * (0.94 + 0.12 * rand.getAsDouble());
        Knock knock = KNOCK.getOrDefault(kind, KNOCK.get("floor"));
        Ring ring = RING.getOrDefault(finish, RING.get("matte"));
        double loud = Math.pow(Math.max(0, strength), 1.4);
        NoiseBurst noise = new NoiseBurst(knock.noise().freq() * pitch, knock.noise().q(), knock.noise().gain() * loud,
                knock.noise().decay() * ring.dry());
        List<Tone> tones = new ArrayList<>();
        if (knock.thump() != null && !kind.equals("die")) {
            Tone thump = knock.thump();
            tones.add(new Tone(thump.freq() * pitch, thump.gain() * loud, thump.decay(), thump.drop()));
        }
        // Two dice knocking ring more than a die landing on the table, so the ring is quieter on the table and walls.
        double ringLevel = kind.equals("die") ? 1 : 0.6;
        for (int i = 0; i < ring.ratios().length; i++) {
            tones.add(new Tone(ring.base() * ring.ratios()[i] * pitch, ring.gains()[i] * loud * ringLevel,
                    ring.decay() * (1 - i * 0.2), 1));
        }
        return new Voice(noise, List.copyOf(tones), x * 0.6);
    }

    /** The output gain of the dice volume (a squared curve, so the low end of the setting stays usable). */
    public static double volumeGain(double volume) {
        double v = Math.max(0, Math.min(1, volume));
        return v * v * 0.9;
    }
}

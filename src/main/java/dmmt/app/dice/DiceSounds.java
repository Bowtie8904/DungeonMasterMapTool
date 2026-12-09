package dmmt.app.dice;

import dmmt.log.Log;
import javafx.scene.media.AudioClip;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plays the dice sounds on the DM's machine: each impact of the replayed dice becomes a short generated sound. The
 * sounds have their own volume (setting {@code online.dice.volume}) and do not go through the music and ambience of the
 * audio engine.
 *
 * <p>Each kind of hit and die size (and, for table hits, with and without edge chatter) is rendered a few times with
 * different randomness ({@link DiceSoundSynth}) into small WAV files in a temporary folder and loaded as JavaFX
 * {@link AudioClip}s, which play from memory with low latency. Each hit picks one of the variants; strength sets the
 * volume, the x position the pan and a little randomness the rate. Every die sounds the same whatever its finish. The clips are prepared on a background thread the first time
 * a throw arrives; an impact before its clip is ready stays silent. {@link #play} runs on the JavaFX application thread.
 */
final class DiceSounds {
    private static final Log LOG = Log.of(DiceSounds.class);
    private static final List<String> KINDS = List.of("floor", "die", "wall");
    /** Renders per kind of hit and die size, so repeated hits do not sound identical. */
    private static final int VARIANTS = 4;
    private static final List<Integer> SIDES = List.of(2, 4, 6, 8, 10, 12, 20);

    private record Clip(AudioClip clip, double seconds) {
    }

    private final Map<String, Clip> clips = new ConcurrentHashMap<>();
    private final Random random = new Random();
    /** When the sounds playing now end (System.nanoTime), for {@link DiceSoundRecipe#MAX_VOICES}. */
    private final PriorityQueue<Long> voiceEnds = new PriorityQueue<>();
    private volatile boolean preparing;
    private volatile boolean failed;

    /** Starts rendering the clips in the background (once). */
    void prepare() {
        if (preparing || failed) return;
        preparing = true;
        Thread.ofPlatform().daemon().name("dice-sounds").start(this::renderAll);
    }

    private void renderAll() {
        try {
            Path folder = Files.createTempDirectory("dmmt-dice-sounds");
            folder.toFile().deleteOnExit();
            long seed = 1;
            Random rand = new Random(1);
            for (int sides : SIDES) for (String kind : KINDS) for (boolean chatter : new boolean[]{false, true}) {
                if (chatter && !kind.equals("floor")) continue;
                for (int variant = 0; variant < VARIANTS; variant++) {
                    // A hit at full loudness; strength and the rate jitter are applied on play.
                    DiceSoundRecipe.Voice voice = DiceSoundRecipe.voice(kind, 1, sides, 0, chatter, rand::nextDouble);
                    float[] samples = DiceSoundSynth.render(voice, seed++);
                    String key = key(kind, sides, chatter, variant);
                    Path file = folder.resolve(key.replace(':', '-') + ".wav");
                    Files.write(file, DiceSoundSynth.wav(samples));
                    file.toFile().deleteOnExit();
                    clips.put(key, new Clip(new AudioClip(file.toUri().toString()),
                            samples.length / (double) DiceSoundSynth.SAMPLE_RATE));
                }
            }
            LOG.debug("Dice sounds ready ({} clips)", clips.size());
        } catch (IOException | RuntimeException e) {
            failed = true;
            LOG.warn("Dice sounds are not available: {}", e.toString());
        }
    }

    /** Plays the impacts at {@code volume} (the setting, 0..1). */
    void play(List<DiceFeed.Impact> impacts, double volume) {
        double gain = DiceSoundRecipe.volumeGain(volume);
        if (impacts.isEmpty() || gain <= 0 || failed) return;
        prepare();
        long now = System.nanoTime();
        while (!voiceEnds.isEmpty() && voiceEnds.peek() <= now) voiceEnds.poll();
        for (DiceFeed.Impact impact : impacts) {
            if (voiceEnds.size() >= DiceSoundRecipe.MAX_VOICES) break;
            boolean chatter = impact.kind().equals("floor") && impact.strength() > DiceSoundRecipe.CHATTER_MIN;
            Clip clip = clips.get(key(impact.kind(), impact.sides(), chatter, random.nextInt(VARIANTS)));
            if (clip == null) continue;
            double loud = Math.pow(impact.strength(), 1.4);
            double rate = 0.94 + 0.12 * random.nextDouble();
            try {
                clip.clip().play(Math.min(1, loud * gain), 0, rate, Math.clamp(impact.x() * 0.6, -1, 1), 1);
            } catch (RuntimeException e) {
                LOG.debug("A dice sound did not play: {}", e.toString());
                continue;
            }
            long end = now + (long) (clip.seconds() / rate * 1e9);
            voiceEnds.add(end);
        }
    }

    private static String key(String kind, int sides, boolean chatter, int variant) {
        return kind + ":d" + sides + (chatter ? ":chatter:" : ":") + variant;
    }
}

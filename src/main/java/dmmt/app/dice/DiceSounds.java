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
 * <p>Each kind of hit, finish and die size is rendered once ({@link DiceSoundSynth}) into a small WAV file in a temporary
 * folder and loaded as a JavaFX {@link AudioClip}, which plays from memory with low latency; strength sets the volume,
 * the x position the pan and a little randomness the rate. The clips are prepared on a background thread the first time
 * a throw arrives; an impact before its clip is ready stays silent. {@link #play} runs on the JavaFX application thread.
 */
final class DiceSounds {
    private static final Log LOG = Log.of(DiceSounds.class);
    private static final List<String> KINDS = List.of("floor", "die", "wall");
    private static final List<String> FINISHES = List.of("matte", "gloss", "metal", "glass");
    private static final List<Integer> SIDES = List.of(4, 6, 8, 10, 12, 20);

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
            for (int sides : SIDES) for (String kind : KINDS) for (String finish : FINISHES) {
                // The clip of a hit at full strength and the die size's own pitch; strength and jitter are applied on play.
                DiceSoundRecipe.Voice voice = DiceSoundRecipe.voice(kind, 1, sides, finish, 0, () -> 0.5);
                float[] samples = DiceSoundSynth.render(voice, seed++);
                Path file = folder.resolve(kind + "-" + finish + "-d" + sides + ".wav");
                Files.write(file, DiceSoundSynth.wav(samples));
                file.toFile().deleteOnExit();
                clips.put(key(kind, finish, sides), new Clip(new AudioClip(file.toUri().toString()),
                        samples.length / (double) DiceSoundSynth.SAMPLE_RATE));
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
            Clip clip = clips.get(key(impact.kind(), impact.finish(), impact.sides()));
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

    private static String key(String kind, String finish, int sides) {
        return kind + ":" + finish + ":" + sides;
    }
}

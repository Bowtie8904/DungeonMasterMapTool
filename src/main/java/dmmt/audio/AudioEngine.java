package dmmt.audio;

import dmmt.log.Log;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Plays one music category and any number of looping or play-once sound effects on top of it (3.35.4).
 * <p>
 * Everything about playback lives here: the shuffled category playlist, the preloaded equal-power crossfades of
 * music transitions and effect repetitions (one shared {@link VoiceChain} mechanism),
 * the separate music/effects/master volumes, the per-channel pause and the global panic fade. The engine never
 * touches JavaFX directly - it drives {@link AudioOutput} voices and is advanced by {@link #tick(double)}, which
 * the UI calls a few times per second. That makes the whole behaviour unit-testable without sound hardware.
 */
public class AudioEngine {
    /** Perceptual volume curve: slider value ^ this exponent, so the sliders feel linear to the ear. */
    private static final double VOLUME_EXPONENT = 2.2;
    private static final double MIN_FADE_SECONDS = 0.01;
    /** Seconds before a music crossfade (or the end of a track) at which the upcoming song is preloaded. */
    static final double MUSIC_PRELOAD_LEAD_SECONDS = 10;

    private static final Log LOG = Log.of(AudioEngine.class);

    private final AudioLibraryService library;
    private final AudioOutput output;
    private final Random random;
    private final List<Runnable> listeners = new ArrayList<>();

    private double masterVolume = 0.8;
    private double musicVolume = 0.7;
    private double effectsVolume = 0.6;
    private double crossfadeSeconds = 4;
    private double effectFadeSeconds = 1.5;
    private double effectLoopCrossfadeSeconds = 0.5;
    private double panicFadeSeconds = 1;
    private boolean shuffle = true;
    private boolean musicLoop;
    private int maxEffects = 8;

    private String categoryId;
    private List<String> playlist = new ArrayList<>();
    private int playlistIndex = -1;
    /** The reshuffled order that follows the current cycle; peeked by preloading, committed on the transition. */
    private List<String> nextCycle;
    /** The music chain: playing song, preloaded upcoming song and the song blending out. {@code null} = stopped. */
    private VoiceChain music;
    /** The previous song during a manual (linear) transition. */
    private Voice fadingOut;
    /** Upcoming song whose preload failed; not retried every tick, only at the end-of-track fallback. */
    private String failedMusicPreload;
    private boolean musicPaused;
    private boolean effectsPaused;
    private boolean panic;

    private final Map<String, VoiceChain> effects = new LinkedHashMap<>();
    /** Every running effect instance in start order, including unselected, overlapping one-shots. */
    private final List<VoiceChain> effectInstances = new ArrayList<>();
    /** Voices that are fading out and get disposed once they are silent. */
    private final List<Voice> stopping = new ArrayList<>();
    /** Global fade factor of the panic mute, 1 = normal, 0 = silent. */
    private double panicGain = 1;
    private AudioRemoteBackend remote;
    private State remoteState;
    private volatile long revision;

    public long revision() {
        return revision;
    }

    /** Playback state only; there are deliberately no media handles or filesystem locations in this DTO. */
    public record State(String categoryId, String trackId, boolean musicPlaying, boolean musicPaused,
                        double positionMs, double durationMs, List<String> activeEffects, List<String> runningEffects,
                        boolean effectsPaused, boolean panic, boolean musicLoop, boolean shuffle,
                        double masterVolume, double musicVolume, double effectsVolume) {
        public State {
            activeEffects = List.copyOf(activeEffects);
            runningEffects = List.copyOf(runningEffects);
        }
    }

    public State snapshot() {
        if (remote != null) return remoteState;
        return new State(categoryId, currentTrack().map(AudioTrack::getId).orElse(null), isMusicPlaying(),
                musicPaused, positionMs(), durationMs(), activeEffects(), runningEffects(), effectsPaused,
                panic, musicLoop, shuffle, masterVolume, musicVolume, effectsVolume);
    }

    public void beginRemote(AudioRemoteBackend backend) {
        if (remote != null) throw new IllegalStateException("Audio is already remote.");
        shutdown();
        categoryId = null;
        playlist.clear();
        playlistIndex = -1;
        musicPaused = false;
        effectsPaused = false;
        panic = false;
        panicGain = 1;
        remoteState = snapshot();
        remote = Objects.requireNonNull(backend);
        fireChanged();
    }

    public void acceptRemote(State state) {
        if (remote != null) {
            remoteState = Objects.requireNonNull(state);
            fireChanged();
        }
    }

    /** True while this engine mirrors host state; settings persistence then belongs to the host. */
    public boolean isRemote() {
        return remote != null;
    }

    public void endRemote() {
        remote = null;
        remoteState = null;
        fireChanged();
    }

    private boolean remoteCommand(String action, Object... arguments) {
        if (remote == null) {
            revision++;
            return false;
        }
        LOG.info("Forwarding audio command {} {} to the host", action, describe(arguments));
        remote.command(action, arguments);
        return true;
    }

    /** Renders command arguments for logs, replacing track ids with track names. */
    private String describe(Object[] arguments) {
        return Arrays.stream(arguments)
                .map(a -> a instanceof String id && library.track(id).isPresent() ? library.trackLabel(id) : String.valueOf(a))
                .collect(Collectors.joining(", ", "[", "]"));
    }

    public AudioEngine(AudioLibraryService library, AudioOutput output) {
        this(library, output, new Random());
    }

    AudioEngine(AudioLibraryService library, AudioOutput output, Random random) {
        this.library = library;
        this.output = output;
        this.random = random;
    }

    /** A playing sound with its own fade state; the gain is relative (0 to 1) inside its channel. */
    private static final class Voice {
        private AudioOutput.Voice handle;
        private final String trackId;
        private final boolean musicChannel;
        private Path playbackFile;
        private double playbackGainDb;
        private Runnable onEnd;
        private AudioOutput.Voice replacement;
        private AudioLibraryService.PlaybackSource replacementSource;
        private double gain;
        private double targetGain = 1;
        private double fadeSeconds = 1;
        private boolean disposeWhenSilent;
        private double loopGain = 1;
        private boolean playing;

        Voice(AudioOutput.Voice handle, String trackId, AudioLibraryService.PlaybackSource source,
              boolean musicChannel, double gain) {
            this.handle = handle;
            this.trackId = trackId;
            this.musicChannel = musicChannel;
            this.playbackFile = source.file();
            this.playbackGainDb = source.bakedGainDb();
            this.gain = gain;
        }

        void fadeTo(double target, double seconds) {
            targetGain = target;
            fadeSeconds = Math.max(MIN_FADE_SECONDS, seconds);
        }

        void setOnEnd(Runnable action) {
            onEnd = action;
            AudioOutput.Voice opened = handle;
            opened.setOnEnd(() -> {
                if (handle == opened && onEnd != null) {
                    playing = false;
                    onEnd.run();
                }
            });
        }

        void dispose() {
            playing = false;
            onEnd = null;
            handle.dispose();
            if (replacement != null) {
                replacement.dispose();
                replacement = null;
            }
        }

        void play() {
            playing = true;
            handle.play();
        }

        void pause() {
            playing = false;
            handle.pause();
        }
    }

    /**
     * A playing voice that continues into a preloaded, silent second voice with an equal-power overlap. Sound effects
     * continue into another copy of themselves; music continues into the upcoming song (or itself when looping).
     */
    private static final class VoiceChain {
        private Voice current;
        private Voice prepared;
        private Voice outgoing;
        private LoopCrossfade blend;
        private boolean effectLooping = true;

        VoiceChain(Voice current) {
            this.current = current;
        }

        void resumeBlend() {
            if (blend != null) {
                blend.resume();
            }
        }

        List<Voice> voices() {
            List<Voice> voices = new ArrayList<>();
            voices.add(current);
            if (prepared != null) {
                voices.add(prepared);
            }
            if (outgoing != null) {
                voices.add(outgoing);
            }
            return voices;
        }
    }

    // ---- Settings ----

    public void setVolumes(double master, double music, double effects) {
        if (remoteCommand("volumes", master, music, effects)) return;
        this.masterVolume = clamp01(master);
        this.musicVolume = clamp01(music);
        this.effectsVolume = clamp01(effects);
        applyVolumes();
    }

    public void setMasterVolume(double value) {
        if (remoteCommand("masterVolume", value)) return;
        masterVolume = clamp01(value);
        applyVolumes();
    }

    public void setMusicVolume(double value) {
        if (remoteCommand("musicVolume", value)) return;
        musicVolume = clamp01(value);
        applyVolumes();
    }

    public void setEffectsVolume(double value) {
        if (remoteCommand("effectsVolume", value)) return;
        effectsVolume = clamp01(value);
        applyVolumes();
    }

    /**
     * Reapplies per-track gain after a library override or loudness analysis changes. Overrides take effect
     * immediately because each voice is scaled relative to the gain baked into the copy it opened.
     */
    public void refreshTrackVolumes() {
        if (remote != null) return;
        for (Voice voice : allVoices()) {
            requestReplacement(voice);
        }
        applyVolumes();
    }

    /**
     * Whether a live voice of this track still plays an older playback copy (after {@code analyzeLoudness}).
     * Such voices stay correct but cannot exceed their old copy's baked gain until the track is reopened.
     */
    public boolean needsReopen(String trackId) {
        if (remote != null) return false;
        Optional<AudioTrack> track = library.track(trackId).filter(AudioTrack::isReady);
        if (track.isEmpty()) {
            return false;
        }
        Path current = library.playbackSourceOf(track.get()).file();
        return allVoices().stream().anyMatch(voice -> voice.trackId.equals(trackId)
                && !voice.playbackFile.equals(current));
    }

    /**
     * Restarts the running music/effect voices of a track from the current playback copy at their positions,
     * so a fresh analysis can apply its newly prepared boost headroom. Other tracks are not touched.
     */
    public void reopenTrack(String trackId) {
        if (remoteCommand("reopenTrack", trackId)) return;
        if (!needsReopen(trackId)) {
            return;
        }
        allVoices().stream().filter(voice -> voice.trackId.equals(trackId)).forEach(this::requestReplacement);
        fireChanged();
    }

    private void requestReplacement(Voice voice) {
        Optional<AudioTrack> track = library.track(voice.trackId);
        if (track.isEmpty()) {
            return;
        }
        AudioLibraryService.PlaybackSource source = library.playbackSourceOf(track.get());
        if (voice.replacement != null && !source.equals(voice.replacementSource)) {
            voice.replacement.dispose();
            voice.replacement = null;
        }
        if (voice.playbackFile.equals(source.file())) {
            return;
        }
        if (voice.replacement == null) {
            voice.replacement = output.open(source.file(), false);
            voice.replacementSource = source;
            if (voice.replacement == null) {
                LOG.warn("Could not apply the new playback source for {}", library.trackLabel(voice.trackId));
                return;
            }
            voice.replacement.setVolume(0);
        }
        finishReplacement(voice);
    }

    private void finishReplacement(Voice voice) {
        if (voice.replacement == null || !voice.replacement.isReady()) {
            return;
        }
        AudioOutput.Voice old = voice.handle;
        double position = old.positionMs();
        voice.handle = voice.replacement;
        voice.playbackFile = voice.replacementSource.file();
        voice.playbackGainDb = voice.replacementSource.bakedGainDb();
        voice.replacement = null;
        voice.handle.seek(position);
        voice.handle.setVolume(voiceVolume(voice));
        voice.setOnEnd(voice.onEnd);
        old.dispose();
        if (voice.playing) {
            voice.handle.play();
        }
    }

    private List<Voice> allVoices() {
        List<Voice> voices = new ArrayList<>();
        if (music != null) {
            voices.addAll(music.voices());
        }
        if (fadingOut != null) {
            voices.add(fadingOut);
        }
        effectInstances.forEach(effect -> voices.addAll(effect.voices()));
        voices.addAll(stopping);
        return voices;
    }

    public double masterVolume() {
        if (remote != null) return remoteState.masterVolume();
        return masterVolume;
    }

    public double musicVolume() {
        if (remote != null) return remoteState.musicVolume();
        return musicVolume;
    }

    public double effectsVolume() {
        if (remote != null) return remoteState.effectsVolume();
        return effectsVolume;
    }

    public void setShuffle(boolean shuffle) {
        if (remoteCommand("shuffle", shuffle)) return;
        if (this.shuffle != shuffle) {
            nextCycle = null;
        }
        LOG.info("Music shuffle {}", shuffle ? "on" : "off");
        this.shuffle = shuffle;
    }

    public boolean isMusicLoop() {
        if (remote != null) return remoteState.musicLoop();
        return musicLoop;
    }

    public void setMusicLoop(boolean loop) {
        if (remoteCommand("musicLoop", loop)) return;
        LOG.info("Music loop {}", loop ? "on" : "off");
        musicLoop = loop;
        fireChanged();
    }

    /** Overlap of every automatic music transition: next song, single-song repeat and loop current song. */
    public void setMusicCrossfadeSeconds(double seconds) {
        if (remote != null) return;
        this.crossfadeSeconds = Math.max(0, seconds);
    }

    public void setEffectFadeSeconds(double seconds) {
        if (remote != null) return;
        this.effectFadeSeconds = Math.max(0, seconds);
    }

    public void setEffectLoopCrossfadeSeconds(double seconds) {
        if (remote != null) return;
        this.effectLoopCrossfadeSeconds = Math.max(0, seconds);
    }

    public void setPanicFadeSeconds(double seconds) {
        if (remote != null) return;
        this.panicFadeSeconds = Math.max(0, seconds);
    }

    public void setMaxEffects(int max) {
        if (remote != null) return;
        this.maxEffects = Math.max(1, max);
    }

    /** Called whenever the UI should refresh (track change, play state, effects). */
    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    private void fireChanged() {
        if (remote == null) revision++;
        listeners.forEach(Runnable::run);
    }

    // ---- Music ----

    /** Id of the playing category, or {@code null}. */
    public String categoryId() {
        if (remote != null) return remoteState.categoryId();
        return categoryId;
    }

    /**
     * Whether this category is the one that is loaded and not stopped. The engine keeps {@link #categoryId()} after
     * {@link #stopMusic()} as playlist history, so the overlay asks this instead (3.35.6).
     */
    public boolean isCategoryActive(String id) {
        if (remote != null) return id != null && id.equals(remoteState.categoryId()) && remoteState.trackId() != null;
        return id != null && id.equals(categoryId) && music != null;
    }

    public Optional<AudioTrack> currentTrack() {
        if (remote != null) return library.track(remoteState.trackId());
        return music == null ? Optional.empty() : library.track(music.current.trackId);
    }

    public String currentTrackId() {
        return remote != null ? remoteState.trackId() : music == null ? null : music.current.trackId;
    }

    public boolean isMusicPlaying() {
        if (remote != null) return remoteState.musicPlaying();
        return music != null && !musicPaused;
    }

    public boolean isMusicPaused() {
        if (remote != null) return remoteState.musicPaused();
        return musicPaused;
    }

    public double positionMs() {
        if (remote != null) return remoteState.positionMs();
        return music == null ? 0 : music.current.handle.positionMs();
    }

    public double durationMs() {
        if (remote != null) return remoteState.durationMs();
        return music == null ? 0 : durationOf(music.current);
    }

    /** Starts (or restarts) a category; {@code null} stops the music. */
    public void playCategory(String categoryId) {
        if (remoteCommand("playCategory", categoryId)) return;
        playCategory(categoryId, null);
    }

    /** Starts the track's category at this song, retaining the usual playlist order afterwards. */
    public void playTrack(String trackId) {
        if (remoteCommand("playTrack", trackId)) return;
        AudioTrack track = library.track(trackId)
                .filter(AudioTrack::isReady)
                .filter(t -> t.getKind() == AudioKind.MUSIC)
                .orElseThrow(() -> new IllegalArgumentException("Unknown music track: " + trackId));
        playCategory(track.getCategoryId(), trackId);
    }

    private void playCategory(String categoryId, String firstTrackId) {
        if (categoryId == null) {
            stopMusic();
            return;
        }
        this.categoryId = categoryId;
        playlist = new ArrayList<>(library.musicOf(categoryId).stream().map(AudioTrack::getId).toList());
        nextCycle = null;
        shuffleOrder(playlist, null);
        playlistIndex = -1;
        if (firstTrackId != null) {
            if (shuffle) {
                playlist.remove(firstTrackId);
                playlist.addFirst(firstTrackId);
            }
            playlistIndex = playlist.indexOf(firstTrackId) - 1;
        }
        musicPaused = false;
        if (playlist.isEmpty()) {
            releaseMusic(0.2);
            fireChanged();
            return;
        }
        advance(1, crossfadeSeconds);
    }

    /** Pauses or resumes active music; stopped music stays stopped. */
    public void toggleMusic() {
        if (remoteCommand("toggleMusic")) return;
        if (music == null) {
            return;
        }
        musicPaused = !musicPaused;
        LOG.info("{} music {}", musicPaused ? "Paused" : "Resumed", library.trackLabel(music.current.trackId));
        List<Voice> audible = new ArrayList<>();
        audible.add(music.current);
        if (music.outgoing != null) {
            audible.add(music.outgoing);
        }
        if (fadingOut != null) {
            audible.add(fadingOut);
        }
        if (musicPaused) {
            audible.forEach(Voice::pause);
        } else {
            music.resumeBlend();
            audible.forEach(Voice::play);
        }
        fireChanged();
    }

    public void next() {
        if (remoteCommand("next")) return;
        if (!playlist.isEmpty()) {
            LOG.info("Skipping to the next music track");
            advance(1, Math.min(crossfadeSeconds, 1.5));
        }
    }

    public void previous() {
        if (remoteCommand("previous")) return;
        if (playlist.isEmpty()) {
            return;
        }
        // Like every media player: restart the track when it is already running for a while.
        if (positionMs() > 3000) {
            advance(0, 0.3);
        } else {
            advance(-1, Math.min(crossfadeSeconds, 1.5));
        }
    }

    /** Fades the music out and forgets the playlist position. */
    public void stopMusic() {
        if (remoteCommand("stopMusic")) return;
        LOG.info("Stopping music {} (category {})", music == null ? "(none playing)" : library.trackLabel(music.current.trackId), categoryId);
        releaseMusic(Math.min(crossfadeSeconds, 2));
        playlistIndex = -1;
        musicPaused = false;
        fireChanged();
    }

    /** Fades out both sides of the music chain and drops its preloaded voice. */
    private void releaseMusic(double fadeSeconds) {
        if (music != null) {
            disposeVoice(music.prepared);
            stopVoice(music.current, fadeSeconds);
            stopVoice(music.outgoing, fadeSeconds);
        }
        music = null;
        failedMusicPreload = null;
    }

    /** A playlist position (and the order it belongs to) that has not necessarily been committed yet. */
    private record Upcoming(List<String> order, int index) {
        String trackId() {
            return order.get(index);
        }
    }

    /**
     * Where a step in {@code direction} (0 = restart, 1 = next, -1 = previous) would lead, without moving the
     * playlist: the reshuffle at the end of a cycle is prepared in {@link #nextCycle} and applied on commit.
     */
    private Upcoming peek(int direction) {
        dropDeletedTracks();
        if (playlist.isEmpty()) {
            return null;
        }
        if (direction == 0) {
            return new Upcoming(playlist, Math.max(0, playlistIndex));
        }
        if (playlistIndex < 0) {
            return new Upcoming(playlist, direction > 0 ? 0 : playlist.size() - 1);
        }
        int next = playlistIndex + direction;
        if (next >= playlist.size()) {
            if (nextCycle == null) {
                nextCycle = new ArrayList<>(playlist);
                shuffleOrder(nextCycle, playlist.get(playlistIndex));
            }
            return new Upcoming(nextCycle, 0);
        }
        return new Upcoming(playlist, next < 0 ? playlist.size() - 1 : next);
    }

    /** Forgets tracks that were deleted from the library since the category started. */
    private void dropDeletedTracks() {
        for (int i = playlist.size() - 1; i >= 0; i--) {
            if (library.track(playlist.get(i)).filter(AudioTrack::isReady).isEmpty()) {
                playlist.remove(i);
                nextCycle = null;
                if (i <= playlistIndex) {
                    playlistIndex--;
                }
            }
        }
    }

    private void commit(Upcoming upcoming) {
        if (upcoming.order() != playlist) {
            playlist = upcoming.order();
            nextCycle = null;
        }
        playlistIndex = upcoming.index();
    }

    /** Direction of the automatic transition at the end of a song. */
    private int automaticDirection() {
        return musicLoop ? 0 : 1;
    }

    private void advance(int direction, double fadeSeconds) {
        Upcoming upcoming = peek(direction);
        if (upcoming == null) {
            return;
        }
        commit(upcoming);
        startMusic(upcoming.trackId(), fadeSeconds);
    }

    /** Manual transition: the playing song fades out linearly while the new one fades in. */
    private void startMusic(String trackId, double fadeSeconds) {
        Optional<AudioTrack> track = library.track(trackId).filter(AudioTrack::isReady);
        if (track.isEmpty()) {
            return;
        }
        stopVoice(fadingOut, 0);
        fadingOut = null;
        if (music != null) {
            fadingOut = music.current;
            fadingOut.fadeTo(0, fadeSeconds);
            fadingOut.disposeWhenSilent = true;
            disposeVoice(music.prepared);
            stopVoice(music.outgoing, fadeSeconds);
        }
        failedMusicPreload = null;
        AudioLibraryService.PlaybackSource source = library.playbackSourceOf(track.get());
        AudioOutput.Voice handle = output.open(source.file(), false);
        if (handle == null) {
            LOG.error("Could not play music track {}", library.trackLabel(trackId));
            music = null;
            fireChanged();
            return;
        }
        Voice voice = new Voice(handle, trackId, source, true, fadeSeconds > 0 ? 0 : 1);
        voice.fadeTo(1, fadeSeconds);
        music = new VoiceChain(voice);
        LOG.info("Playing music track {} (category {}, fade {} s)", library.trackLabel(trackId), categoryId, fadeSeconds);
        handle.setVolume(voiceVolume(voice));
        voice.setOnEnd(() -> musicEnded(voice));
        if (!musicPaused) {
            voice.play();
        }
        fireChanged();
    }

    /**
     * Keeps the preloaded music voice in line with the song that would follow automatically, replacing it when the
     * loop toggle, shuffle or library changed that song. Preloads only within the lead time before the end unless
     * {@code now}.
     */
    private void syncPreparedMusic(boolean now) {
        Upcoming upcoming = peek(automaticDirection());
        String trackId = upcoming == null || library.track(upcoming.trackId()).isEmpty() ? null : upcoming.trackId();
        if (music.prepared != null && !music.prepared.trackId.equals(trackId)) {
            disposeVoice(music.prepared);
            music.prepared = null;
        }
        if (music.prepared != null || trackId == null) {
            return;
        }
        if (!now) {
            double duration = durationOf(music.current);
            double remaining = duration - music.current.handle.positionMs();
            if (duration <= 0 || remaining > (crossfadeSeconds + MUSIC_PRELOAD_LEAD_SECONDS) * 1000
                    || trackId.equals(failedMusicPreload)) {
                return;
            }
        }
        music.prepared = openPrepared(trackId, true);
        if (music.prepared == null) {
            if (!trackId.equals(failedMusicPreload)) {
                LOG.warn("Could not preload music track {}", library.trackLabel(trackId));
            }
            failedMusicPreload = trackId;
        } else {
            failedMusicPreload = null;
        }
    }

    private void stepMusic(double delta) {
        if (musicPaused) {
            step(music.current, delta);
            if (music.outgoing != null) {
                step(music.outgoing, delta);
            }
            return;
        }
        stepChain(music, delta);
        if (music.outgoing != null) {
            return;
        }
        syncPreparedMusic(false);
        double overlap = overlapDue(music, crossfadeSeconds);
        if (overlap > 0) {
            commit(peek(automaticDirection()));
            continueChain(music, overlap, crossfadeSeconds, this::musicEnded);
            fireChanged();
        }
    }

    /** End-of-track fallback for hard cuts, unknown durations, unready preloads or a delayed tick. */
    private void musicEnded(Voice ended) {
        if (music == null || music.current != ended || musicPaused) {
            return;
        }
        finishBlend(music);
        syncPreparedMusic(true);
        if (music.prepared == null) {
            LOG.warn("Could not continue the music after {}", library.trackLabel(ended.trackId));
            releaseMusic(0);
            fireChanged();
            return;
        }
        commit(peek(automaticDirection()));
        continueChain(music, 0, crossfadeSeconds, this::musicEnded);
        fireChanged();
    }

    /** Shuffles an order, avoiding {@code lastPlayed} as its first track so nothing repeats back to back. */
    private void shuffleOrder(List<String> order, String lastPlayed) {
        if (!shuffle || order.size() < 2) {
            return;
        }
        Collections.shuffle(order, random);
        if (lastPlayed != null && order.get(0).equals(lastPlayed)) {
            Collections.swap(order, 0, 1);
        }
    }

    // ---- Shared preloaded overlap ----

    /** Opens a silent, unstarted voice that a chain continues into. */
    private Voice openPrepared(String trackId, boolean musicChannel) {
        Optional<AudioTrack> track = library.track(trackId).filter(AudioTrack::isReady);
        if (track.isEmpty()) {
            return null;
        }
        AudioLibraryService.PlaybackSource source = library.playbackSourceOf(track.get());
        AudioOutput.Voice handle = output.open(source.file(), false);
        if (handle == null) {
            return null;
        }
        handle.setVolume(0);
        Voice voice = new Voice(handle, trackId, source, musicChannel, 1);
        voice.loopGain = 0;
        return voice;
    }

    /** Length of a voice: the stream's own duration, else the analysed library duration, else 0. */
    private double durationOf(Voice voice) {
        double duration = voice.handle.durationMs();
        if (Double.isFinite(duration) && duration > 0) {
            return duration;
        }
        return library.track(voice.trackId).map(AudioTrack::getDurationMs).orElse(0L);
    }

    /**
     * Seconds of overlap to start now, or 0: the prepared voice must be ready and the current one within its last
     * {@code overlapSeconds} (capped at half its length).
     */
    private double overlapDue(VoiceChain chain, double overlapSeconds) {
        if (chain.outgoing != null || chain.prepared == null || !chain.prepared.handle.isReady()) {
            return 0;
        }
        double duration = durationOf(chain.current);
        double remaining = duration - chain.current.handle.positionMs();
        double overlap = Math.min(overlapSeconds, duration / 2000);
        return overlap > 0 && remaining > 0 && remaining <= overlap * 1000 ? remaining / 1000 : 0;
    }

    /** Starts the prepared voice, overlapping the current one for {@code overlapSeconds} (0 = hard cut). */
    private void continueChain(VoiceChain chain, double overlapSeconds, double fadeSeconds, Consumer<Voice> onEnd) {
        Voice previous = chain.current;
        Voice current = chain.prepared;
        chain.current = current;
        chain.prepared = null;
        current.gain = previous.gain;
        current.fadeTo(1, fadeSeconds);
        if (overlapSeconds > 0) {
            chain.outgoing = previous;
            chain.blend = new LoopCrossfade(0, overlapSeconds);
        } else {
            previous.dispose();
            chain.blend = null;
            current.loopGain = 1;
        }
        current.setOnEnd(() -> onEnd.accept(current));
        current.handle.setVolume(voiceVolume(current));
        current.play();
    }

    /** Advances fades and the equal-power blend; returns whether a blend finished during this step. */
    private boolean stepChain(VoiceChain chain, double delta) {
        if (chain.outgoing != null) {
            chain.blend.advance(chain.current.handle.positionMs(), delta);
            chain.current.loopGain = chain.blend.incomingGain();
            chain.outgoing.loopGain = chain.blend.outgoingGain();
        }
        step(chain.current, delta);
        if (chain.outgoing == null) {
            return false;
        }
        step(chain.outgoing, delta);
        if (!chain.blend.finished()) {
            return false;
        }
        finishBlend(chain);
        return true;
    }

    private void finishBlend(VoiceChain chain) {
        if (chain.outgoing != null) {
            chain.outgoing.dispose();
            chain.outgoing = null;
        }
        chain.blend = null;
        chain.current.loopGain = 1;
    }

    // ---- Sound effects ----

    /** Ids of selected looping effects, in the order they were started. */
    public List<String> activeEffects() {
        if (remote != null) return remoteState.activeEffects();
        return List.copyOf(effects.keySet());
    }

    /** Track ids of all running instances, including duplicate one-shots. */
    public List<String> runningEffects() {
        if (remote != null) return remoteState.runningEffects();
        return effectInstances.stream().map(effect -> effect.current.trackId).toList();
    }

    public boolean hasRunningEffects() {
        if (remote != null) return !remoteState.runningEffects().isEmpty();
        return !effectInstances.isEmpty();
    }

    public boolean isEffectActive(String trackId) {
        if (remote != null) return remoteState.activeEffects().contains(trackId);
        return effects.containsKey(trackId);
    }

    public boolean areEffectsPaused() {
        if (remote != null) return remoteState.effectsPaused();
        return effectsPaused;
    }

    /** Starts a looping selection with a fade or triggers an unfaded one-shot; stops looping selections. */
    public void setEffectActive(String trackId, boolean active) {
        if (remoteCommand("effectActive", trackId, active)) return;
        if (trackId == null) {
            return;
        }
        if (!active) {
            VoiceChain effect = effects.get(trackId);
            if (effect != null) {
                LOG.info("Stopping sound effect {}", library.trackLabel(trackId));
                removeEffect(effect);
                stopEffect(effect, effectFadeSeconds);
            }
            fireChanged();
            return;
        }
        refreshEffectLooping();
        Optional<AudioTrack> track = library.track(trackId).filter(AudioTrack::isReady);
        if (track.isEmpty()) {
            return;
        }
        if (track.get().isLooping() && effects.containsKey(trackId)) {
            return;
        }
        if (effectInstances.size() >= maxEffects) {
            // Oldest effect makes room, so the cap can never be exceeded on low-end hardware.
            VoiceChain oldest = effectInstances.getFirst();
            removeEffect(oldest);
            stopEffect(oldest, effectFadeSeconds);
        }
        AudioLibraryService.PlaybackSource source = library.playbackSourceOf(track.get());
        AudioOutput.Voice handle = output.open(source.file(), false);
        if (handle == null) {
            LOG.warn("Could not open sound effect {}", library.trackLabel(trackId));
            return;
        }
        LOG.info("Starting sound effect {} (looping={})", library.trackLabel(trackId), track.get().isLooping());
        Voice voice = new Voice(handle, trackId, source, false, track.get().isLooping() ? 0 : 1);
        if (track.get().isLooping()) {
            voice.fadeTo(1, effectFadeSeconds);
        }
        handle.setVolume(voiceVolume(voice));
        VoiceChain effect = new VoiceChain(voice);
        effect.effectLooping = track.get().isLooping();
        effectInstances.add(effect);
        if (effect.effectLooping) {
            effects.put(trackId, effect);
        }
        prepareEffect(effect);
        voice.setOnEnd(() -> effectEnded(effect, voice));
        if (!effectsPaused) {
            voice.play();
        }
        fireChanged();
    }

    private void prepareEffect(VoiceChain effect) {
        if (effect.effectLooping) {
            effect.prepared = openPrepared(effect.current.trackId, false);
        }
    }

    private void removeEffect(VoiceChain effect) {
        effects.remove(effect.current.trackId, effect);
        effectInstances.remove(effect);
    }

    /** Applies library playback preferences without restarting active effects, including paused ones. */
    public void refreshEffectLooping() {
        if (remote != null) return;
        boolean changed = false;
        for (VoiceChain effect : effectInstances) {
            changed |= syncEffectLooping(effect);
        }
        if (changed) {
            fireChanged();
        }
    }

    private boolean syncEffectLooping(VoiceChain effect) {
        if (!effect.effectLooping
                || library.track(effect.current.trackId).map(AudioTrack::isLooping).orElse(false)) {
            return false;
        }
        effect.effectLooping = false;
        effects.remove(effect.current.trackId, effect);
        disposeVoice(effect.prepared);
        effect.prepared = null;
        finishBlend(effect);
        effect.current.gain = 1;
        effect.current.targetGain = 1;
        effect.current.handle.setVolume(voiceVolume(effect.current));
        return true;
    }

    private void effectEnded(VoiceChain effect, Voice ended) {
        if (!effectInstances.contains(effect) || effect.current != ended || effectsPaused) {
            return;
        }
        syncEffectLooping(effect);
        if (!effect.effectLooping) {
            removeEffect(effect);
            stopEffect(effect, 0);
            fireChanged();
            return;
        }
        // End events are a fallback for unknown durations or a delayed UI tick.
        finishBlend(effect);
        if (effect.prepared == null) {
            prepareEffect(effect);
        }
        if (effect.prepared == null) {
            LOG.warn("Could not repeat sound effect {}", library.trackLabel(ended.trackId));
            removeEffect(effect);
            stopEffect(effect, 0);
            fireChanged();
            return;
        }
        continueChain(effect, 0, effectFadeSeconds, voice -> effectEnded(effect, voice));
        prepareEffect(effect);
    }

    private void stepEffect(VoiceChain effect, double delta) {
        if (!effect.effectLooping) {
            step(effect.current, delta);
            return;
        }
        if (stepChain(effect, delta)) {
            prepareEffect(effect);
            return;
        }
        double overlap = overlapDue(effect, effectLoopCrossfadeSeconds);
        if (overlap > 0) {
            continueChain(effect, overlap, effectFadeSeconds, voice -> effectEnded(effect, voice));
        }
    }

    private void stopEffect(VoiceChain effect, double fadeSeconds) {
        if (effect == null) {
            return;
        }
        disposeVoice(effect.prepared);
        double duration = effectsPaused || !effect.effectLooping ? 0 : fadeSeconds;
        stopVoice(effect.current, duration);
        stopVoice(effect.outgoing, duration);
    }

    public void toggleEffect(String trackId) {
        if (remoteCommand("toggleEffect", trackId)) return;
        setEffectActive(trackId, !isEffectActive(trackId));
    }

    /** Releases all instances of a removed library track, including unselected one-shots. */
    public void stopEffectsForTrack(String trackId) {
        if (remoteCommand("stopEffectsForTrack", trackId)) return;
        for (VoiceChain effect : List.copyOf(effectInstances)) {
            if (effect.current.trackId.equals(trackId)) {
                LOG.info("Stopping removed sound effect {}", library.trackLabel(trackId));
                removeEffect(effect);
                stopEffect(effect, 0);
            }
        }
        fireChanged();
    }

    /**
     * The status bar play/pause: pauses the music and every running sound effect together, or resumes both
     * (3.35.4). Channels that are not running at all are left alone.
     */
    public void toggleAll() {
        if (remoteCommand("toggleAll")) return;
        boolean musicRunning = isMusicPlaying();
        boolean effectsRunning = hasRunningEffects() && !effectsPaused;
        if (musicRunning || effectsRunning) {
            if (musicRunning) {
                toggleMusic();
            }
            if (effectsRunning) {
                setEffectsPaused(true);
            }
            return;
        }
        if (music != null) {
            toggleMusic();
        }
        if (hasRunningEffects()) {
            setEffectsPaused(false);
        }
    }

    /** Pauses or resumes every running sound effect at once. */
    public void setEffectsPaused(boolean paused) {
        if (remoteCommand("effectsPaused", paused)) return;
        if (effectsPaused == paused) {
            return;
        }
        effectsPaused = paused;
        LOG.info("{} all sound effects", paused ? "Paused" : "Resumed");
        if (!paused) {
            effectInstances.forEach(VoiceChain::resumeBlend);
        }
        effectInstances.stream().flatMap(effect -> effect.outgoing == null
                        ? Stream.of(effect.current)
                        : Stream.of(effect.current, effect.outgoing))
                .forEach(voice -> {
            if (paused) {
                voice.pause();
            } else {
                voice.play();
            }
        });
        fireChanged();
    }

    public void stopAllEffects() {
        if (remoteCommand("stopAllEffects")) return;
        LOG.info("Stopping all sound effects ({} running)", effectInstances.size());
        effectInstances.forEach(effect -> stopEffect(effect, effectFadeSeconds));
        effectInstances.clear();
        effects.clear();
        fireChanged();
    }

    // ---- Panic / mute ----

    public boolean isPanic() {
        if (remote != null) return remoteState.panic();
        return panic;
    }

    /** Fades everything down to silence (and back) without losing the playlist position. */
    public void setPanic(boolean panic) {
        if (remoteCommand("panic", panic)) return;
        if (this.panic == panic) {
            return;
        }
        this.panic = panic;
        LOG.info("Audio panic {}", panic ? "on" : "off");
        applyVolumes();
        fireChanged();
    }

    public void togglePanic() {
        if (remoteCommand("togglePanic")) return;
        setPanic(!panic);
    }

    // ---- Ticking ----

    /**
     * Whether playback needs the fast loop cadence: running effects, or music that is about to blend, blending or
     * fading out after a manual switch. Otherwise the slower readout cadence is enough.
     */
    public boolean needsSmoothUpdates() {
        if (remote != null) return false;
        boolean effectsRunning = hasRunningEffects() && !effectsPaused;
        boolean musicBlending = music != null && !musicPaused
                && (music.prepared != null || music.outgoing != null || fadingOut != null);
        return effectsRunning || musicBlending;
    }

    /**
     * Advances all fades, preloads the upcoming song and starts the music and effect overlaps. Call a few times per
     * second; {@code deltaSeconds} is the time since the previous call.
     */
    public void tick(double deltaSeconds) {
        if (remote != null) return;
        allVoices().forEach(this::requestReplacement);
        double delta = Math.max(0, Math.min(1, deltaSeconds));
        stepPanic(delta);
        if (music != null) {
            stepMusic(delta);
        }
        if (fadingOut != null) {
            step(fadingOut, delta);
            if (fadingOut.disposeWhenSilent && fadingOut.gain <= 0.001) {
                fadingOut.dispose();
                fadingOut = null;
            }
        }
        if (!effectsPaused) {
            refreshEffectLooping();
            for (VoiceChain effect : List.copyOf(effectInstances)) {
                stepEffect(effect, delta);
            }
        }
        for (Voice voice : List.copyOf(stopping)) {
            step(voice, delta);
            if (voice.gain <= 0.001) {
                voice.dispose();
                stopping.remove(voice);
            }
        }
    }

    /** Moves the global panic factor towards its target so muting and unmuting are smooth fades, never a click. */
    private void stepPanic(double deltaSeconds) {
        double target = panic ? 0 : 1;
        if (panicGain == target) {
            return;
        }
        double stepSize = panicFadeSeconds <= 0 ? 1 : deltaSeconds / panicFadeSeconds;
        panicGain = panicGain < target
                ? Math.min(target, panicGain + stepSize)
                : Math.max(target, panicGain - stepSize);
        applyVolumes();
    }

    private void step(Voice voice, double deltaSeconds) {
        if (voice.gain != voice.targetGain) {
            double stepSize = deltaSeconds / voice.fadeSeconds;
            voice.gain = voice.gain < voice.targetGain
                    ? Math.min(voice.targetGain, voice.gain + stepSize)
                    : Math.max(voice.targetGain, voice.gain - stepSize);
        }
        voice.handle.setVolume(voiceVolume(voice));
    }

    private void stopVoice(Voice voice, double fadeSeconds) {
        if (voice == null) {
            return;
        }
        if (fadeSeconds <= 0) {
            voice.dispose();
            return;
        }
        voice.fadeTo(0, fadeSeconds);
        voice.disposeWhenSilent = true;
        stopping.add(voice);
    }

    private void disposeVoice(Voice voice) {
        if (voice != null) {
            voice.dispose();
        }
    }

    private void applyVolumes() {
        allVoices().forEach(voice -> voice.handle.setVolume(voiceVolume(voice)));
    }

    /** Output volume of a voice: its fade gain times the channel, master and panic factors on a perceptual curve. */
    private double voiceVolume(Voice voice) {
        double channel = voice.musicChannel ? musicVolume : effectsVolume;
        double trackGain = library.track(voice.trackId)
                .map(track -> track.playbackVolumeFactor(voice.playbackGainDb)).orElse(1.0);
        return clamp01(voice.gain * voice.loopGain * trackGain * curve(channel) * curve(masterVolume) * panicGain);
    }

    /** Volume of a channel as the output hears it, for tests and readouts. */
    public double effectiveVolume(double channelVolume) {
        return curve(channelVolume) * curve(masterVolume) * panicGain;
    }

    private static double curve(double value) {
        return Math.pow(clamp01(value), VOLUME_EXPONENT);
    }

    private static double clamp01(double value) {
        return Double.isNaN(value) ? 0 : Math.max(0, Math.min(1, value));
    }

    /** Stops everything and releases the output. */
    public void shutdown() {
        LOG.info("Shutting down audio engine");
        releaseMusic(0);
        stopVoice(fadingOut, 0);
        fadingOut = null;
        effectInstances.forEach(effect -> stopEffect(effect, 0));
        effectInstances.clear();
        effects.clear();
        stopping.forEach(Voice::dispose);
        stopping.clear();
        output.close();
    }
}

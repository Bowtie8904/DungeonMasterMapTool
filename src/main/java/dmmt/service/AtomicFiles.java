package dmmt.service;

import dmmt.log.Timings;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Replacing a file so that a crash never leaves it truncated: the new content is written to a temporary file in the same
 * folder, which is then moved over the target atomically. Where the file system cannot move atomically, the move falls back
 * to a plain replace.
 *
 * <p>On Windows a virus scanner or the search indexer briefly opens a freshly written file, and a move of it then fails with
 * "being used by another process" (or access denied). Every move here retries such a failure a few times with a short
 * backoff ({@link #RETRY_DELAYS_MILLIS}, about a third of a second in all) before it gives up and throws the last failure.
 */
public final class AtomicFiles {
    /** The pauses between the attempts of a move that failed because another process held a file: five attempts in all. */
    static final long[] RETRY_DELAYS_MILLIS = {20, 40, 80, 100};

    /** A file move ({@link Files#move} in production); tests substitute one that fails. */
    @FunctionalInterface
    interface Mover {
        void move(Path source, Path target, CopyOption... options) throws IOException;
    }

    /** A pause between retries ({@link Thread#sleep} in production). */
    @FunctionalInterface
    interface Pause {
        void pause(long millis) throws InterruptedException;
    }

    private static final Mover FILES = (source, target, options) -> Files.move(source, target, options);
    private static final Pause SLEEP = Thread::sleep;

    private AtomicFiles() {
    }

    /**
     * Writes {@code bytes} to {@code target}: a temporary file {@code <tempPrefix>*.tmp} beside it (the folder is created
     * first) is written and moved over the target ({@link #replace}). The temporary file never outlives the call.
     */
    public static void write(Path target, byte[] bytes, String tempPrefix) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, tempPrefix, ".tmp");
        try {
            Files.write(temporary, bytes);
            replace(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Moves {@code temporary} over {@code target} atomically; only when the file system does not support an atomic move
     * ({@link AtomicMoveNotSupportedException}) does it replace the target with a plain move. A move blocked by another
     * process is retried; any other failure is thrown.
     */
    public static void replace(Path temporary, Path target) throws IOException {
        replace(temporary, target, FILES, SLEEP);
    }

    static void replace(Path temporary, Path target, Mover mover, Pause pause) throws IOException {
        try {
            move(mover, pause, temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            move(mover, pause, temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Moves {@code temporary} to {@code target} atomically with no fallback (replacing an existing target only when
     * {@code replace}); a move blocked by another process is retried.
     */
    public static void moveAtomically(Path temporary, Path target, boolean replace) throws IOException {
        if (replace) move(FILES, SLEEP, temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        else move(FILES, SLEEP, temporary, target, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Moves {@code temporary} over {@code target} atomically, falling back to a plain replace after any failure of the atomic
     * move. When the plain move fails too, its failure is thrown with the atomic move's failure suppressed.
     */
    public static void replaceWithFallback(Path temporary, Path target) throws IOException {
        try {
            move(FILES, SLEEP, temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFailure) {
            try {
                move(FILES, SLEEP, temporary, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveFailure) {
                moveFailure.addSuppressed(atomicFailure);
                throw moveFailure;
            }
        }
    }

    private static void move(Mover mover, Pause pause, Path source, Path target, CopyOption... options) throws IOException {
        long begun = Timings.start();
        for (int attempt = 0; ; attempt++) {
            try {
                mover.move(source, target, options);
                if (attempt > 0) Timings.record("file move retried (held by another process)", begun);
                return;
            } catch (FileSystemException e) {
                if (!heldByAnotherProcess(e) || attempt >= RETRY_DELAYS_MILLIS.length) throw e;
                try {
                    pause.pause(RETRY_DELAYS_MILLIS[attempt]);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /** Whether a move failed because another process (a scanner or indexer on Windows) held one of the files. */
    static boolean heldByAnotherProcess(FileSystemException e) {
        if (e instanceof AtomicMoveNotSupportedException) return false;
        if (e instanceof AccessDeniedException) return true;
        String reason = e.getReason();
        return reason != null && reason.toLowerCase(Locale.ROOT).contains("another process");
    }
}

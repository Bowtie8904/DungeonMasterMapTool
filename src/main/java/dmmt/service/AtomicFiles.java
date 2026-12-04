package dmmt.service;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Replacing a file so that a crash never leaves it truncated: the new content is written to a temporary file in the same
 * folder, which is then moved over the target atomically. Where the file system cannot move atomically, the move falls back
 * to a plain replace.
 */
public final class AtomicFiles {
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
     * ({@link AtomicMoveNotSupportedException}) does it replace the target with a plain move. Any other failure is thrown.
     */
    public static void replace(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Moves {@code temporary} over {@code target} atomically, falling back to a plain replace after any failure of the atomic
     * move (for example a target briefly locked by a virus scanner on Windows). When the plain move fails too, its failure is
     * thrown with the atomic move's failure suppressed.
     */
    public static void replaceWithFallback(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFailure) {
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveFailure) {
                moveFailure.addSuppressed(atomicFailure);
                throw moveFailure;
            }
        }
    }
}

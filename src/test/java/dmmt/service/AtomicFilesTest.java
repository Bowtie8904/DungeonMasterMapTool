package dmmt.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AtomicFilesTest {
    @TempDir Path temp;

    private static final String LOCKED = "The process cannot access the file because it is being used by another process";

    @Test
    void writeReplacesTheTargetAndLeavesNoTemporaryFile() throws Exception {
        Path target = temp.resolve("sub").resolve("file.txt");
        AtomicFiles.write(target, "one".getBytes(StandardCharsets.UTF_8), "file-");
        AtomicFiles.write(target, "two".getBytes(StandardCharsets.UTF_8), "file-");
        assertEquals("two", Files.readString(target));
        try (var files = Files.list(target.getParent())) {
            assertEquals(List.of("file.txt"), files.map(file -> file.getFileName().toString()).toList());
        }
    }

    /** A move blocked by another process (a scanner holding the fresh file) is retried with the documented pauses. */
    @Test
    void aMoveHeldByAnotherProcessIsRetriedUntilItSucceeds() throws Exception {
        Path source = Files.writeString(temp.resolve("new.tmp"), "new");
        Path target = Files.writeString(temp.resolve("file.txt"), "old");
        List<Long> pauses = new ArrayList<>();
        int[] calls = {0};
        AtomicFiles.replace(source, target, (from, to, options) -> {
            if (++calls[0] == 1) throw new FileSystemException(from.toString(), to.toString(), LOCKED);
            if (calls[0] == 2) throw new AccessDeniedException(from.toString());
            Files.move(from, to, options);
        }, pauses::add);
        assertEquals(3, calls[0]);
        assertEquals(List.of(20L, 40L), pauses);
        assertEquals("new", Files.readString(target));
    }

    @Test
    void aPersistentLockIsThrownAfterFiveAttempts() throws Exception {
        List<Long> pauses = new ArrayList<>();
        int[] calls = {0};
        var thrown = assertThrows(FileSystemException.class, () -> AtomicFiles.replace(temp.resolve("a"), temp.resolve("b"),
                (from, to, options) -> {
                    calls[0]++;
                    throw new FileSystemException(from.toString(), to.toString(), LOCKED);
                }, pauses::add));
        assertEquals(LOCKED, thrown.getReason());
        assertEquals(5, calls[0]);
        assertEquals(List.of(20L, 40L, 80L, 100L), pauses);
    }

    @Test
    void otherFailuresAreNotRetriedAndAnUnsupportedAtomicMoveFallsBackToAPlainReplace() throws Exception {
        int[] calls = {0};
        assertThrows(NoSuchFileException.class, () -> AtomicFiles.replace(temp.resolve("a"), temp.resolve("b"),
                (from, to, options) -> {
                    calls[0]++;
                    throw new NoSuchFileException(from.toString());
                }, millis -> fail("no pause")));
        assertEquals(1, calls[0]);

        List<List<?>> moves = new ArrayList<>();
        AtomicFiles.replace(temp.resolve("a"), temp.resolve("b"), (from, to, options) -> {
            moves.add(List.of(options));
            if (List.of(options).contains(StandardCopyOption.ATOMIC_MOVE))
                throw new AtomicMoveNotSupportedException(from.toString(), to.toString(), "unsupported");
        }, millis -> fail("no pause"));
        assertEquals(List.of(List.of(StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING),
                List.of(StandardCopyOption.REPLACE_EXISTING)), moves);
    }
}

package dmmt.online.dice;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which report settles a physical throw, and that it settles exactly once. */
class ThrowBookTest {
    private final ThrowBook<String> book = new ThrowBook<>();
    private final List<List<Integer>> completions = new ArrayList<>();

    private void add(String id, String rollerSession) {
        book.add(id, "message " + id, List.of(12, 12, 6), rollerSession, 1_000, completions::add);
    }

    @Test
    void theRollersReportSettlesTheThrowAndOthersAreOnlyKept() {
        add("t1", "roller");
        assertEquals(ThrowBook.Report.STORED, book.report("t1", "other", List.of(1, 2, 3), 2_000));
        assertTrue(completions.isEmpty());
        assertEquals(ThrowBook.Report.COMPLETED, book.report("t1", "roller", List.of(12, 1, 6), 2_100));
        assertEquals(List.of(List.of(12, 1, 6)), completions);
        assertFalse(book.pending("t1"));
    }

    @Test
    void aThrowCompletesExactlyOnce() {
        add("t1", "roller");
        book.report("t1", "roller", List.of(1, 1, 1), 2_000);
        assertEquals(ThrowBook.Report.IGNORED, book.report("t1", "roller", List.of(2, 2, 2), 2_100));
        book.disconnected("roller", 2_200);
        book.expire(1_000 + ThrowBook.TIMEOUT_MS + 1);
        assertEquals(1, completions.size());
        assertEquals(ThrowBook.Report.IGNORED, book.report("unknown", "roller", List.of(1), 2_000));
    }

    @Test
    void whenTheRollerLeavesTheFirstStoredReportSettlesTheThrow() {
        add("t1", "roller");
        book.report("t1", "first", List.of(3, 4, 5), 2_000);
        book.report("t1", "second", List.of(6, 7, 1), 2_000);
        book.disconnected("someone else", 2_100);
        assertTrue(completions.isEmpty());
        book.disconnected("roller", 2_200);
        assertEquals(List.of(List.of(3, 4, 5)), completions);
    }

    @Test
    void whenTheRollerLeftBeforeAnyReportTheNextReportSettlesTheThrow() {
        add("t1", "roller");
        book.disconnected("roller", 1_500);
        assertTrue(completions.isEmpty());
        assertEquals(ThrowBook.Report.COMPLETED, book.report("t1", "other", List.of(2, 2, 2), 2_000));
        assertEquals(List.of(List.of(2, 2, 2)), completions);
    }

    @Test
    void aThrowWithoutRollerConnectionTakesTheFirstReport() {
        add("dm", null);
        assertEquals(ThrowBook.Report.COMPLETED, book.report("dm", "anyone", List.of(5, 6, 1), 2_000));
        assertEquals(ThrowBook.Report.IGNORED, book.report("dm", "roller", List.of(1, 1, 1), 2_000));
        assertEquals(List.of(List.of(5, 6, 1)), completions);
    }

    @Test
    void withoutUsableReportTheHostRollsAfterTheTimeout() {
        add("t1", "roller");
        book.report("t1", "other", List.of(1, 2, 3), 2_000);
        book.expire(1_000 + ThrowBook.TIMEOUT_MS - 1);
        assertTrue(completions.isEmpty());
        book.expire(1_000 + ThrowBook.TIMEOUT_MS);
        assertEquals(1, completions.size());
        assertNull(completions.getFirst());
    }

    @Test
    void invalidFacesAreRefused() {
        add("t1", "roller");
        assertThrows(IllegalArgumentException.class, () -> book.report("t1", "roller", List.of(1, 2), 2_000));
        assertThrows(IllegalArgumentException.class, () -> book.report("t1", "roller", List.of(1, 13, 2), 2_000));
        assertThrows(IllegalArgumentException.class, () -> book.report("t1", "roller", List.of(1, 2, 7), 2_000));
        assertThrows(IllegalArgumentException.class, () -> book.report("t1", "roller", List.of(0, 2, 3), 2_000));
        List<Integer> withNull = new ArrayList<>(List.of(1, 2));
        withNull.add(null);
        assertThrows(IllegalArgumentException.class, () -> book.report("t1", "roller", withNull, 2_000));
        assertTrue(book.pending("t1"));
        assertTrue(completions.isEmpty());
    }

    @Test
    void reconnectingClientsGetUnfinishedAndRecentlyFinishedThrows() {
        add("t1", "roller");
        add("t2", "roller");
        book.report("t1", "roller", List.of(1, 1, 1), 2_000);
        assertEquals(List.of("message t1", "message t2"), book.recent(2_000 + ThrowBook.RECENT_MS - 1));
        assertEquals(List.of("message t2"), book.recent(2_000 + ThrowBook.RECENT_MS));
        book.expire(2_000 + ThrowBook.RECENT_MS);
        assertEquals(List.of("message t2"), book.recent(2_000 + ThrowBook.RECENT_MS));
    }

    @Test
    void turningTheTableOffFinishesEveryWaitingThrowAtOnce() {
        add("t1", "roller");
        add("t2", "roller");
        add("done", "roller");
        book.report("done", "roller", List.of(1, 1, 1), 1_500);
        book.report("t2", "other", List.of(4, 5, 6), 1_600);
        book.finishAll(2_000);
        // "done" kept its own faces, "t2" took the stored report of another client, "t1" is rolled by the host (null).
        assertEquals(3, completions.size());
        assertEquals(List.of(1, 1, 1), completions.get(0));
        assertTrue(completions.contains(List.of(4, 5, 6)));
        assertTrue(completions.contains(null));
        assertFalse(book.pending("t1"));
        assertFalse(book.pending("t2"));
    }
}

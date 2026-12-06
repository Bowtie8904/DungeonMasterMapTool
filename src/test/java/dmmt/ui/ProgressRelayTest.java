package dmmt.ui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProgressRelayTest {
    @Test
    void coalescesUpdatesIntoOneQueuedDeliveryWithTheNewestValue() {
        List<Runnable> queue = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        ProgressRelay relay = new ProgressRelay(queue::add, (fraction, text) -> shown.add(fraction + " " + text));

        relay.update(0.1, "a");
        relay.update(0.2, "b");
        relay.update(0.3, "c");
        assertEquals(1, queue.size());

        queue.removeFirst().run();
        assertEquals(List.of("0.3 c"), shown);

        relay.update(0.5, "d");
        assertEquals(1, queue.size());
        queue.removeFirst().run();
        assertEquals(List.of("0.3 c", "0.5 d"), shown);
    }

    @Test
    void stepReportsTheShareDoneWhenAnItemStarts() {
        assertEquals(0.0, ProgressRelay.fraction(1, 4));
        assertEquals(0.75, ProgressRelay.fraction(4, 4));
        assertEquals(-1, ProgressRelay.fraction(1, 0));
    }
}

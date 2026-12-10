package dmmt.online;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The GM's countdown steps and deletes while hosting (the DM countdown list and its local API controls). Every change goes
 * through {@link PotionService#changeCountdowns}, which also ends the potion project a countdown tracks: reaching 0 hands out
 * the potion, deleting it abandons the project.
 *
 * <p>Guarded by the shared lock.
 */
final class CountdownService extends SessionService {
    CountdownService(ServerContext session) {
        super(session);
    }

    void step(String id, int delta) throws IOException {
        synchronized (lock) {
            List<Campaign.Countdown> next = new ArrayList<>(campaign().getCountdowns());
            int index = index(next, id);
            Campaign.Countdown stepped = next.get(index).step(delta);
            if (stepped.equals(next.get(index))) return;
            next.set(index, stepped);
            potions().changeCountdowns(next, null);
        }
    }

    void delete(String id) throws IOException {
        synchronized (lock) {
            List<Campaign.Countdown> next = new ArrayList<>(campaign().getCountdowns());
            next.remove(index(next, id));
            potions().changeCountdowns(next, null);
        }
    }

    private static int index(List<Campaign.Countdown> countdowns, String id) {
        for (int i = 0; i < countdowns.size(); i++)
            if (countdowns.get(i).id().equals(id)) return i;
        throw new IllegalArgumentException("Countdown no longer exists.");
    }
}

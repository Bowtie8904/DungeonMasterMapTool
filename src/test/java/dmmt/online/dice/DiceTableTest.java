package dmmt.online.dice;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The host's tray numbers: ticks, the throw lead, seats, where dice start, and dice designs. */
class DiceTableTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void ticksCountHostTimeAt120PerSecond() {
        assertEquals(0, DiceTable.tickAt(8));
        assertEquals(1, DiceTable.tickAt(9));
        assertEquals(120, DiceTable.tickAt(1_000));
        assertEquals(Math.floorDiv(1_765_000_123_456L * 120, 1000), DiceTable.tickAt(1_765_000_123_456L));
    }

    @Test
    void theLeadCoversTheSlowestReadyClientWithinItsBounds() {
        assertEquals(DiceTable.MIN_LEAD_MS, DiceTable.leadMs(List.of()));
        assertEquals(DiceTable.MIN_LEAD_MS, DiceTable.leadMs(List.of(10L, 20L)));
        assertEquals(160, DiceTable.leadMs(List.of(40L, 200L)));
        assertEquals(DiceTable.MAX_LEAD_MS, DiceTable.leadMs(List.of(900L)));
        assertEquals(DiceTable.MAX_LEAD_MS, DiceTable.leadMs(List.of(20L, -1L)));
    }

    @Test
    void playersSitBottomLeftRightInRosterOrder() {
        assertEquals(List.of(DiceTable.Seat.BOTTOM, DiceTable.Seat.LEFT, DiceTable.Seat.RIGHT, DiceTable.Seat.BOTTOM),
                List.of(DiceTable.playerSeat(0), DiceTable.playerSeat(1), DiceTable.playerSeat(2), DiceTable.playerSeat(3)));
    }

    @Test
    void diceStartInsideTheTableAtTheRollersEdgeFlyingInwards() {
        Random random = new Random(7);
        for (DiceTable.Seat seat : DiceTable.Seat.values()) {
            for (int count = 1; count <= DiceTable.MAX_THROW_DICE; count++) {
                List<DiceTable.DieStart> starts = DiceTable.spawn(seat, count, random);
                assertEquals(count, starts.size());
                for (DiceTable.DieStart start : starts) {
                    double x = start.p()[0], z = start.p()[2];
                    assertTrue(Math.abs(x) <= DiceTable.HALF_WIDTH - 1 && Math.abs(z) <= DiceTable.HALF_DEPTH - 1, seat + " " + count);
                    assertEquals(4, start.p()[1]);
                    double inward = switch (seat) {
                        case TOP -> start.v()[2];
                        case BOTTOM -> -start.v()[2];
                        case LEFT -> start.v()[0];
                        case RIGHT -> -start.v()[0];
                    };
                    assertTrue(inward >= 22 && inward <= 30, "speed " + inward);
                    assertTrue(start.v()[1] >= 1 && start.v()[1] <= 5);
                    double[] v = start.v(), w = start.w();
                    double flat = Math.hypot(v[0], v[2]), forward = (w[0] * v[2] - w[2] * v[0]) / flat;
                    assertTrue(forward >= DiceTable.MIN_TUMBLE - 2 * DiceTable.WOBBLE, "tumbles forward " + forward);
                    for (double value : w) assertTrue(Math.abs(value) <= DiceTable.MAX_TUMBLE + DiceTable.WOBBLE);
                    double length = 0;
                    for (double q : start.q()) length += q * q;
                    assertEquals(1, length, 1e-6);
                    for (double[] values : List.of(start.p(), start.q(), start.v(), start.w()))
                        for (double value : values) assertEquals((double) (float) value, value, "rounded to a 32-bit float");
                }
                for (int i = 0; i < starts.size(); i++)
                    for (int j = i + 1; j < starts.size(); j++) {
                        double dx = starts.get(i).p()[0] - starts.get(j).p()[0], dz = starts.get(i).p()[2] - starts.get(j).p()[2];
                        assertTrue(Math.hypot(dx, dz) >= 1.69, "dice start apart");
                    }
            }
        }
        DiceTable.DieStart bottom = DiceTable.spawn(DiceTable.Seat.BOTTOM, 1, random).getFirst();
        assertEquals((double) (float) 5.9, bottom.p()[2]);
    }

    @Test
    void coinsAreFlickedFlatHighAndFlippingEndOverEnd() {
        Random random = new Random(7);
        for (DiceTable.Seat seat : DiceTable.Seat.values()) {
            List<DiceTable.DieStart> starts = DiceTable.spawn(seat, List.of(2, 20, 2), random);
            assertEquals(3, starts.size());
            for (int i : new int[]{0, 2}) {
                DiceTable.DieStart coin = starts.get(i);
                double[] q = coin.q(), v = coin.v(), w = coin.w();
                // Flat: the coin's axis (die-space y) points straight up or down.
                double axisY = 1 - 2 * (q[0] * q[0] + q[2] * q[2]);
                assertEquals(1, Math.abs(axisY), 1e-6, "a coin starts flat");
                assertTrue(v[1] >= DiceTable.COIN_MIN_UP && v[1] <= DiceTable.COIN_MAX_UP, "tossed high");
                double forward = Math.hypot(v[0], v[2]);
                assertTrue(forward <= Math.hypot(DiceTable.COIN_MAX_SPEED, 2) + 1e-6, "slower than a die");
                // The flip turns about the horizontal axis across the flight (in the coin's plane), with little wobble.
                double across = (w[0] * v[2] - w[2] * v[0]) / forward;
                assertTrue(Math.abs(across) >= DiceTable.COIN_MIN_FLIP - 2 * DiceTable.COIN_WOBBLE, "flips end over end");
                assertTrue(Math.abs(w[1]) <= DiceTable.COIN_WOBBLE + 1e-6);
            }
            assertTrue(starts.get(1).v()[1] <= 5 + 1e-6, "a die keeps its low throw");
        }
    }

    @Test
    void designsAreValidatedAndDefaultWhenUnset() throws Exception {
        assertSame(DiceDesigns.DEFAULT, DiceDesigns.orDefault(null));
        assertEquals(new DieDesign("#d9a93a", "#3a2606", "gloss"), DiceDesigns.DEFAULT.hope());
        assertEquals(new DieDesign("#4b3279", "#eadcff", "gloss"), DiceDesigns.DEFAULT.forRole("fear"));
        assertEquals(new DieDesign("#2b3747", "#e2edfa", "matte"), DiceDesigns.DEFAULT.forRole("other"));
        assertEquals(new DieDesign("#e8e0cc", "#3a2a1a", "matte"), DiceDesigns.DM_DESIGNS.forRole("hope"));
        DiceDesigns parsed = DiceDesigns.parse(MAPPER.readTree("""
                {"hope":{"body":"#AABBCC","ink":"#000000","finish":"metal"},"fear":{"body":"#112233","ink":"#ffffff","finish":"glass"},
                 "other":{"body":"#010203","ink":"#040506","finish":"matte"}}"""));
        assertEquals(new DieDesign("#aabbcc", "#000000", "metal"), parsed.hope());
        assertEquals(parsed, MAPPER.readValue(MAPPER.writeValueAsString(parsed), DiceDesigns.class));
        // The edge colour is optional: without one it is left out of the JSON, with one it is kept (lower case).
        assertFalse(MAPPER.writeValueAsString(parsed).contains("edge"));
        DiceDesigns edged = DiceDesigns.parse(MAPPER.readTree("""
                {"hope":{"body":"#aabbcc","ink":"#000000","finish":"metal","edge":"#C0FFEE"},"fear":{"body":"#112233","ink":"#ffffff","finish":"glass"},
                 "other":{"body":"#010203","ink":"#040506","finish":"matte","edge":null}}"""));
        assertEquals(new DieDesign("#aabbcc", "#000000", "metal", "#c0ffee"), edged.hope());
        assertNull(edged.other().edge());
        assertEquals(edged, MAPPER.readValue(MAPPER.writeValueAsString(edged), DiceDesigns.class));
        for (String edge : List.of("\"red\"", "5"))
            assertThrows(IllegalArgumentException.class, () -> DieDesign.parse(MAPPER.readTree(
                    "{\"body\":\"#aabbcc\",\"ink\":\"#000000\",\"finish\":\"matte\",\"edge\":" + edge + "}")), edge);
        // Texture, pattern, strength, seed and font are optional and validated.
        DieDesign textured = DieDesign.parse(MAPPER.readTree("""
                {"body":"#aabbcc","ink":"#000000","finish":"gloss","texture":"marble","pattern":"#FFFFFF","strength":0.5,"seed":42,"font":"roadrage"}"""));
        assertEquals(new DieDesign("#aabbcc", "#000000", "gloss", null, "marble", "#ffffff", 0.5, 42, "roadrage"), textured);
        assertEquals(textured, MAPPER.readValue(MAPPER.writeValueAsString(textured), DieDesign.class));
        for (String bad : List.of("\"texture\":\"plaid\"", "\"texture\":1", "\"pattern\":\"red\"", "\"strength\":1.5",
                "\"strength\":\"1\"", "\"seed\":-1", "\"seed\":10000", "\"seed\":1.5", "\"font\":\"comic\""))
            assertThrows(IllegalArgumentException.class, () -> DieDesign.parse(MAPPER.readTree(
                    "{\"body\":\"#aabbcc\",\"ink\":\"#000000\",\"finish\":\"matte\"," + bad + "}")), bad);
        for (String invalid : List.of("null", "{}", "[]",
                "{\"hope\":{\"body\":\"#aabbcc\",\"ink\":\"#000000\",\"finish\":\"matte\"}}",
                designs("\"#abc\"", "\"#000000\"", "\"matte\""), designs("\"#aabbcg\"", "\"#000000\"", "\"matte\""),
                designs("\"#aabbcc\"", "1", "\"matte\""), designs("\"#aabbcc\"", "\"#000000\"", "\"shiny\"")))
            assertThrows(IllegalArgumentException.class, () -> DiceDesigns.parse(MAPPER.readTree(invalid)), invalid);
    }

    private static String designs(String body, String ink, String finish) {
        String die = "{\"body\":" + body + ",\"ink\":" + ink + ",\"finish\":" + finish + "}";
        return "{\"hope\":" + die + ",\"fear\":" + die + ",\"other\":" + die + "}";
    }
}

package dmmt.app.dice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiceFeedTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final double EPS = 1e-6;

    static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text.replace('\'', '"'));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static JsonNode diceThrow(String id, long startTick) {
        return json("{'type':'diceThrow','throwId':'" + id + "','seq':1,'startTick':" + startTick + ",'rollerId':'p','rollerName':'P',"
                + "'dice':[{'sides':20,'role':'other','design':{'body':'#2f6b4f','ink':'#e6f5d0','finish':'matte','edge':'#e0b04a','font':'roadrage'}},"
                + "{'sides':6,'role':'hope','design':{'body':'#d9a93a','ink':'#3a2606','finish':'metal','font':'comic'},'hidden':true}]}");
    }

    static JsonNode frames(String... frames) {
        return json("{'type':'diceFrames','frames':[" + String.join(",", frames) + "]}");
    }

    static String frame(long tick, String dice, String impacts) {
        return "{'t':" + tick + ",'d':[" + dice + "],'i':[" + impacts + "]}";
    }

    static String die(String key, double x, double y, double z, double opacity) {
        return "['" + key + "'," + x + "," + y + "," + z + ",0,0,0,1," + opacity + "]";
    }

    @Test
    void reportsTheDualityGlowWithItsAgeFromTheFirstGlowingFrame() {
        DiceFeed feed = new DiceFeed();
        feed.accept(diceThrow("a", 1000));
        String still = die("a:1", 0, 0.7, 0, 1);
        String glowing = still.substring(0, still.length() - 1) + "," + DiceFeed.GLOW_CRIT + "]";
        feed.accept(frames(frame(1000, still, ""), frame(1004, glowing, ""), frame(1008, glowing, "")));
        assertEquals(0, feed.frameAt(1002).get(0).glow(), "no glow before the throw stopped");
        DiceFeed.ShownDie lit = feed.frameAt(1010).get(0);
        assertEquals(DiceFeed.GLOW_CRIT, lit.glow());
        assertEquals(6, lit.glowAge(), 1e-9, "counted from the first glowing frame");
    }

    @Test
    void interpolatesBetweenTheFramesAroundTheRenderTick() {
        DiceFeed feed = new DiceFeed();
        feed.accept(diceThrow("a", 100));
        feed.accept(frames(frame(100, die("a:0", 0, 2, 0, 1), ""), frame(104, die("a:0", 4, 1, -2, 0.5), "")));
        List<DiceFeed.ShownDie> dice = feed.frameAt(101);
        assertEquals(1, dice.size());
        assertArrayEquals(new double[]{1, 1.75, -0.5}, dice.getFirst().pos(), EPS);
        assertEquals(0.875, dice.getFirst().opacity(), EPS);
        assertEquals(20, dice.getFirst().die().sides());
        assertEquals("#e0b04a", dice.getFirst().die().edge());
        assertEquals("roadrage", dice.getFirst().die().font());
        assertFalse(dice.getFirst().die().hidden());
    }

    @Test
    void rotationsAreNormalizedAlongTheShorterWay() {
        double s = Math.sqrt(0.5);
        double[] half = DiceFeed.nlerp(new double[]{0, 0, 0, 1}, new double[]{0, s, 0, s}, 0.5);
        assertEquals(1, Math.sqrt(half[0] * half[0] + half[1] * half[1] + half[2] * half[2] + half[3] * half[3]), EPS);
        assertEquals(Math.sin(Math.PI / 8), half[1], 1e-3);
        double[] flipped = DiceFeed.nlerp(new double[]{0, 0, 0, 1}, new double[]{0, 0, 0, -1}, 0.5);
        assertArrayEquals(new double[]{0, 0, 0, 1}, flipped, EPS);
    }

    @Test
    void holdsTheLastFrameAndDropsDiceMissingFromIt() {
        DiceFeed feed = new DiceFeed();
        feed.accept(diceThrow("a", 100));
        feed.accept(frames(frame(100, die("a:0", 0, 2, 0, 1) + "," + die("a:1", 3, 2, 0, 1), ""),
                frame(104, die("a:0", 1, 1, 0, 1), "")));
        assertEquals(2, feed.frameAt(102).size(), "a:1 is still in the frame before the render tick");
        feed.takeImpacts(150);
        List<DiceFeed.ShownDie> held = feed.frameAt(150);
        assertEquals(1, held.size(), "a:1 left the latest frame");
        assertArrayEquals(new double[]{1, 1, 0}, held.getFirst().pos(), EPS);
        assertEquals(List.of(104L), feed.frameTicks(), "older frames are dropped once their impacts were taken");
        assertTrue(feed.active(150));

        feed.accept(frames(frame(108, "", "")));
        assertTrue(feed.frameAt(110).isEmpty(), "an empty frame empties the tray");
        assertFalse(feed.active(110 + DiceFeed.THROW_ACTIVE_TICKS));
    }

    @Test
    void showsNothingBeforeTheFirstFrameAndDropsAStaleHeldFrame() {
        DiceFeed feed = new DiceFeed();
        feed.accept(diceThrow("a", 100));
        feed.accept(frames(frame(100, die("a:0", 0, 2, 0, 1), "")));
        assertTrue(feed.frameAt(99).isEmpty());
        assertTrue(feed.active(99), "a throw just arrived");
        assertEquals(1, feed.frameAt(100 + DiceFeed.STALE_TICKS - 1).size());
        assertTrue(feed.frameAt(100 + DiceFeed.STALE_TICKS + 1).isEmpty());
    }

    @Test
    void secretDiceAreMarkedHiddenAndUnknownDiceAreLeftOut() {
        DiceFeed feed = new DiceFeed();
        feed.accept(diceThrow("a", 100));
        feed.accept(frames(frame(100, die("a:1", 0, 1, 0, 1) + "," + die("b:0", 0, 1, 0, 1) + "," + die("a:7", 0, 1, 0, 1), "")));
        List<DiceFeed.ShownDie> dice = feed.frameAt(100);
        assertEquals(1, dice.size());
        assertTrue(dice.getFirst().die().hidden());
        assertEquals("metal", dice.getFirst().die().finish());
        assertEquals(null, dice.getFirst().die().edge());
        assertEquals(null, dice.getFirst().die().font(), "an unknown font is the default");
    }

    @Test
    void turningTheTableOffClearsEverything() {
        DiceFeed feed = new DiceFeed();
        feed.accept(diceThrow("a", 100));
        feed.accept(frames(frame(100, die("a:0", 0, 2, 0, 1), "")));
        feed.accept(json("{'type':'diceTable','enabled':false}"));
        assertTrue(feed.frameAt(100).isEmpty());
        assertEquals(0, feed.throwCount());
        assertFalse(feed.active(100));
    }

    @Test
    void impactsPlayOnceWhenTheirFrameIsPassedAndLateOnesAreSkipped() {
        DiceFeed feed = new DiceFeed();
        feed.accept(diceThrow("a", 100));
        assertTrue(feed.takeImpacts(99).isEmpty());
        feed.accept(frames(frame(100, die("a:0", 0, 2, 0, 1), "['floor',0.5,20,'matte',0.2],['floor',0.8,20,'matte',0.3],['die',0.4,6,'metal',-0.5]"),
                frame(104, die("a:0", 0, 1, 0, 1), "['wall',0.9,20,'matte',1]")));
        List<DiceFeed.Impact> first = feed.takeImpacts(102);
        assertEquals(2, first.size(), "the strongest floor hit of the d20 and the die hit");
        assertEquals(0.8, first.getFirst().strength(), EPS);
        assertEquals(0.3, first.getFirst().x(), EPS);
        assertTrue(feed.takeImpacts(103).isEmpty(), "played once");
        assertEquals("wall", feed.takeImpacts(104).getFirst().kind());

        feed.accept(frames(frame(108, die("a:0", 0, 1, 0, 1), "['floor',0.5,20,'matte',0]")));
        assertTrue(feed.takeImpacts(108 + DiceFeed.MAX_IMPACT_AGE_TICKS + 1).isEmpty(), "too late to be played");
        feed.accept(frames(frame(100, die("a:0", 0, 1, 0, 1), "['floor',0.5,20,'matte',0]")));
        assertTrue(feed.takeImpacts(200).isEmpty(), "a frame behind the played ones is not played");
    }
}

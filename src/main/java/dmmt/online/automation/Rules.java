package dmmt.online.automation;

/** Daggerheart rules the host computes from a character's numbers. Each has one browser counterpart, named in its javadoc. */
public final class Rules {
    private Rules() { }

    /** The character tier of a level: 1 at level 1, 2 at levels 2-4, 3 at levels 5-7, 4 from level 8 ({@code tierOf} in data.ts). */
    public static int tier(double level) {
        if (level <= 1) return 1;
        if (level <= 4) return 2;
        if (level <= 7) return 3;
        return 4;
    }
}

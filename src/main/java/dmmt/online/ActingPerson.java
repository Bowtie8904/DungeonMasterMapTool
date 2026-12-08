package dmmt.online;

/**
 * Who the current thread acts for, by name, so log lines about the change it makes (a sheet write, say) can say who made
 * it. Set for the length of a socket message or API request; unset on the DM's desktop, which acts as the DM.
 */
final class ActingPerson {
    private static final ThreadLocal<String> NAME = new ThreadLocal<>();

    private ActingPerson() {
    }

    static void set(String name) {
        if (name == null) NAME.remove();
        else NAME.set(name);
    }

    static void clear() {
        NAME.remove();
    }

    /** The name the thread acts for, or null when nothing is set (to restore it with {@link #set}). */
    static String current() {
        return NAME.get();
    }

    /** The name the thread acts for; "DM" when nothing is set (the desktop app). */
    static String name() {
        String name = NAME.get();
        return name == null ? "DM" : name;
    }
}

package dmmt.app;

/** Shows a one-line message in the DM window's status bar and writes it to the log. */
interface StatusReporter {
    /** Shows {@code text} and logs it at info level. */
    void status(String text);

    /** Shows {@code text} and logs it with {@code failure} at warning level. */
    void statusFailure(String text, Throwable failure);
}

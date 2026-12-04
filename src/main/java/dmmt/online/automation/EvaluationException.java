package dmmt.online.automation;

/**
 * A runtime evaluation failure with a stable code, mirroring {@code EvaluationError} in
 * web/src/automation-v2/evaluate.ts. The message carries the 1-based column when the failing node is known. Codes are
 * the TypeScript ones ({@code expression}, {@code reference}, {@code type}, {@code value}, {@code range},
 * {@code number}, {@code limit}, {@code arity}, {@code function}) plus {@code unsupported} for expressions outside the
 * host evaluation subset (see {@link HostSubset}).
 */
public final class EvaluationException extends RuntimeException {
    private final String code;
    private final String detail;
    private final Integer offset;

    public EvaluationException(String code, String detail) {
        this(code, detail, null);
    }

    public EvaluationException(String code, String detail, Integer offset) {
        super(offset == null ? detail : detail + " (column " + (offset + 1) + ")");
        this.code = code;
        this.detail = detail;
        this.offset = offset;
    }

    public String code() {
        return code;
    }

    public String detail() {
        return detail;
    }

    /** 0-based offset of the failing expression node, or null. */
    public Integer offset() {
        return offset;
    }

    /** The failure as a diagnostic at {@code path} (a JSON Pointer into the automation block). */
    public Diagnostic diagnostic(String path) {
        return new Diagnostic(path, code, getMessage());
    }
}

package dmmt.online.automation;

/**
 * One validation finding, mirroring {@code Diagnostic} in web/src/automation-v2/diagnostics.ts. {@code path} is an
 * RFC 6901 JSON Pointer into the catalog document; category and entry identity are filled in from the document.
 */
public record Diagnostic(String path, String code, String message, String category, String entryId, String entryName) {
    public Diagnostic(String path, String code, String message) {
        this(path, code, message, null, null, null);
    }

    /** Same line format as the TypeScript {@code CatalogValidationError} message. */
    public String describe() {
        String entry = entryId == null ? "" : " entry \"" + entryId + "\" (" + (entryName == null ? "unnamed" : entryName) + ")";
        return (category == null ? "Catalog" : category) + entry + " " + (path.isEmpty() ? "/" : path) + ": " + message;
    }
}

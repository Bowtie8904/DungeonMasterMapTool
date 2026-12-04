package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Invalid catalog input; mirrors {@code CatalogValidationError} in diagnostics.ts, including entry attribution. */
public final class CatalogValidationException extends RuntimeException {
    private static final Pattern ENTRY = Pattern.compile("^/entries/(\\d+)(?:/|$)");
    private final List<Diagnostic> diagnostics;

    public CatalogValidationException(List<Diagnostic> diagnostics) {
        this(diagnostics, null);
    }

    /** Attributes each diagnostic to the document's category and the entry its path points into. */
    public CatalogValidationException(List<Diagnostic> diagnostics, JsonNode document) {
        this(detail(diagnostics, document), true);
    }

    private CatalogValidationException(List<Diagnostic> detailed, boolean ignored) {
        super(String.join("\n", detailed.stream().map(Diagnostic::describe).toList()));
        this.diagnostics = List.copyOf(detailed);
    }

    public List<Diagnostic> diagnostics() {
        return diagnostics;
    }

    static CatalogValidationException reject(String path, String code, String message) {
        return new CatalogValidationException(List.of(new Diagnostic(path, code, message)));
    }

    private static List<Diagnostic> detail(List<Diagnostic> diagnostics, JsonNode document) {
        String category = document != null && document.isObject() && document.path("category").isTextual()
                ? document.get("category").textValue() : null;
        List<Diagnostic> detailed = new ArrayList<>();
        for (Diagnostic diagnostic : diagnostics) {
            Matcher match = ENTRY.matcher(diagnostic.path());
            JsonNode entry = null;
            if (match.find() && document != null && document.isObject() && document.path("entries").isArray()) {
                try {
                    entry = document.get("entries").get(Integer.parseInt(match.group(1)));
                } catch (NumberFormatException ignored) {
                    entry = null;
                }
            }
            boolean object = entry != null && entry.isObject();
            detailed.add(new Diagnostic(diagnostic.path(), diagnostic.code(), diagnostic.message(),
                    category != null ? category : diagnostic.category(),
                    object && entry.path("id").isTextual() ? entry.get("id").textValue() : diagnostic.entryId(),
                    object && entry.path("name").isTextual() ? entry.get("name").textValue() : diagnostic.entryName()));
        }
        return detailed;
    }
}

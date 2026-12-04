package dmmt.service;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The application's Jackson mappers. {@link #MAPPER} is the shared default-configured mapper for JSON trees and plain records;
 * it is thread-safe and must never be reconfigured. {@link #create()} builds a mapper that can read very large maps (e.g. dd2vtt
 * files with embedded base64 images). A class that needs other features (strict or pretty-printing binding) keeps its own.
 */
public final class JsonMappers {
    /** The shared mapper with Jackson's default configuration. */
    public static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonMappers() {
    }

    public static ObjectMapper create() {
        JsonFactory factory = JsonFactory.builder()
                .streamReadConstraints(StreamReadConstraints.builder()
                        .maxStringLength(Integer.MAX_VALUE)
                        .build())
                .build();
        return new ObjectMapper(factory);
    }
}

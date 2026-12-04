package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Catalog item images: the validator accepts only bundled icon paths, and a catalog image refreshes legacy rows. That the app bundles
 * exactly the icons the production catalogs reference is checked by {@link ProductionDataValidityTest}.
 */
class ItemArtworkTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void catalogImagesAreValidatedAndOldCatalogsRemainValid() throws Exception {
        ObjectNode file = (ObjectNode) MAPPER.readTree("""
                {"format":"dmmap-daggerheart","version":1,"category":"items",
                 "entries":[{"id":"test","name":"Test"}]}
                """);
        ObjectNode entry = (ObjectNode) file.path("entries").get(0);
        assertDoesNotThrow(() -> CatalogFiles.validate(file, "items"));
        entry.put("image", "");
        assertDoesNotThrow(() -> CatalogFiles.validate(file, "items"));
        for (String image : List.of("https://example.org/a.svg", "file:///a.svg", "data:image/svg+xml,x",
                "/item-icons/../a.svg", "/item-icons/missing/icon.svg")) {
            entry.put("image", image);
            assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(file, "items"), image);
        }
        entry.put("image", 123);
        assertThrows(CatalogFiles.Rejected.class, () -> CatalogFiles.validate(file, "items"));
    }

    @Test
    void imageMetadataRefreshesLegacyGearAndPreservesOverridesAndMutableState() throws Exception {
        ObjectNode file = (ObjectNode) MAPPER.readTree("""
                {"category":"items","entries":[{"id":"torch","name":"Torch","image":"/item-icons/lorc/torch.svg"}]}
                """);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Torch","type":"gear","qty":3},
                 {"name":"Torch","type":"gear","qty":1,"custom":true},
                 {"name":"Torch","type":"gear","qty":2,"image":"/item-icons/lorc/fire.svg"}]}
                """);
        CatalogSheets.refresh(sheet, List.of(file));
        assertEquals("/item-icons/lorc/torch.svg", sheet.path("inventory").get(0).path("image").asText());
        assertEquals(3, sheet.path("inventory").get(0).path("qty").asInt());
        assertFalse(sheet.path("inventory").get(1).has("image"));
        assertEquals("/item-icons/lorc/fire.svg", sheet.path("inventory").get(2).path("image").asText());
        ((ObjectNode) file.path("entries").get(0)).put("image", "/item-icons/lorc/new.svg");
        CatalogSheets.refresh(sheet, List.of(file));
        assertEquals("/item-icons/lorc/new.svg", sheet.path("inventory").get(0).path("image").asText());
        assertEquals("/item-icons/lorc/fire.svg", sheet.path("inventory").get(2).path("image").asText());
    }
}

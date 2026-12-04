package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

// Task RD3 released the Slayer mastery as v2 (the party grant is a v2 effect, MartialPreparationGrantsTest); these keep testing v1's synchronizeDowntime on the
// pre-R3 v1 catalog, which still runs v1 sources until task M.
class WarriorAutomationTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

}

package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArcanaSageRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private ObjectNode object(String json) throws Exception { return (ObjectNode) JSON.readTree(json); }

}

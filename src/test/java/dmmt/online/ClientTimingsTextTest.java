package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientTimingsTextTest {
    @Test
    void logsOneLinePerOperationAndTheSlowestSamples() throws Exception {
        var body = new ObjectMapper().readTree("""
                {"page":"map","seconds":60,
                 "ops":{"message roll":{"count":4,"total":30,"max":20},"commit: total":{"count":1,"total":2400,"max":2400}},
                 "slow":[{"name":"commit: total","ms":2400}]}""");
        String nl = System.lineSeparator();
        assertEquals("Browser timings of Test (map), last 60 s (count, avg, max, total ms):" + nl
                + "  commit: total: 1, 2400.0, 2400, 2400" + nl
                + "  message roll: 4, 7.5, 20, 30" + nl
                + "  slowest: commit: total 2400 ms", PlayerSessions.clientTimingsText("Test", body));
    }
}

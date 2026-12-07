package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SheetChangeLogTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode sheet(String json) throws Exception {
        return MAPPER.readTree(json.replace('\'', '"'));
    }

    @Test
    void wordsResourcesDamageItemsAndEffects() throws Exception {
        JsonNode before = sheet("{'name':'Aria','hp':{'slots':6,'on':0},'stress':{'slots':6,'on':1},'hope':{'slots':6,'on':3},"
                + "'gold':10,'resources':{'arrows':5},'inventory':[{'name':'Rope','qty':1},{'name':'Torch','qty':2}],"
                + "'effects':[{'name':'Vulnerable'}],'traits':[{'name':'Agility','marked':false}]}");
        JsonNode after = sheet("{'name':'Aria','hp':{'slots':6,'on':2},'stress':{'slots':6,'on':1},'hope':{'slots':6,'on':2},"
                + "'gold':15,'resources':{'arrows':4},'inventory':[{'name':'Torch','qty':1},{'name':'Potion'}],"
                + "'effects':[{'name':'Hidden'}],'traits':[{'name':'Agility','marked':true}]}");
        assertEquals(List.of("HP marked 0 -> 2 (+2)", "Hope 3 -> 2 (-1)", "gold 10 -> 15 (+5)", "resource arrows 5 -> 4 (-1)",
                "trait Agility marked", "item removed 'Rope'", "item 'Torch' 2 -> 1", "item added 'Potion'",
                "effect added 'Hidden'", "effect ended 'Vulnerable'"), SheetChangeLog.changes(before, after));
    }

    @Test
    void saysNothingWhenNothingTrackedChanged() throws Exception {
        JsonNode sheet = sheet("{'name':'Aria','hp':{'slots':6,'on':1},'notes':'a'}");
        JsonNode edited = sheet("{'name':'Aria','hp':{'slots':6,'on':1},'notes':'b'}");
        assertEquals(List.of(), SheetChangeLog.changes(sheet, edited));
    }
}

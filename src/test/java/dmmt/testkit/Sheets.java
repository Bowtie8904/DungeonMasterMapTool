package dmmt.testkit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.function.Consumer;

/**
 * Character sheets for tests. {@link #blank()} starts from an empty object, {@link #character()} from a level-1 character with
 * every list empty. The builder only adds or replaces fields, so a test states just what it depends on.
 */
public final class Sheets {
    private Sheets() {
    }

    /** An empty sheet: {@code {}}. */
    public static Builder blank() {
        return new Builder(Json.obj());
    }

    /**
     * A level-1 character named Ash: proficiency 1, 6 HP and Stress slots, no Armor slots, 2 of 6 Hope, and empty traits,
     * features, heritage, loadout, vault, weapons, inventory, resources and effects.
     */
    public static Builder character() {
        return new Builder(Json.obj("""
                {'name':'Ash','level':1,'proficiency':{'on':1},'traits':[],'hp':{'on':0,'slots':6},'stress':{'on':0,'slots':6},
                 'armorTrack':{'on':0,'slots':0},'hope':{'on':2,'slots':6},'features':[],'heritage':[],'loadout':[],'vault':[],
                 'activeWeapons':[],'carriedWeapons':[],'inventory':[],'resources':{},'effects':[]}"""));
    }

    /** A builder over a copy of {@code start}. */
    public static Builder from(JsonNode start) {
        return new Builder((ObjectNode) start.deepCopy());
    }

    /** A copy of a fixture's sheet object. */
    public static ObjectNode copy(JsonNode fixture) {
        return (ObjectNode) fixture.deepCopy();
    }

    /** A sheet named Hero at the fixture's level, with copies of those of the listed fields that {@code fixture} has. */
    public static ObjectNode hero(JsonNode fixture, String... fields) {
        ObjectNode sheet = Json.obj().put("name", "Hero").put("level", fixture.path("level").asInt());
        for (String field : fields)
            if (fixture.has(field)) sheet.set(field, fixture.path(field).deepCopy());
        return sheet;
    }

    /** A sheet named Hero at the fixture's level, with copies of all the fixture's other fields (its own name wins). */
    public static ObjectNode heroWithAllFields(JsonNode fixture) {
        ObjectNode sheet = hero(fixture);
        fixture.properties().forEach(field -> {
            if (!"level".equals(field.getKey())) sheet.set(field.getKey(), field.getValue().deepCopy());
        });
        return sheet;
    }

    /** Adds or replaces sheet fields; {@link #build()} returns the sheet itself, not a copy. */
    public static final class Builder {
        private final ObjectNode sheet;

        private Builder(ObjectNode sheet) {
            this.sheet = sheet;
        }

        public Builder name(String name) {
            sheet.put("name", name);
            return this;
        }

        public Builder level(int level) {
            sheet.put("level", level);
            return this;
        }

        public Builder put(String field, String value) {
            sheet.put(field, value);
            return this;
        }

        public Builder put(String field, int value) {
            sheet.put(field, value);
            return this;
        }

        public Builder set(String field, JsonNode value) {
            sheet.set(field, value);
            return this;
        }

        /** A marked track such as {@code hope}: {@code {"on": on, "slots": slots}}. */
        public Builder track(String track, int on, int slots) {
            sheet.putObject(track).put("on", on).put("slots", slots);
            return this;
        }

        /** A marked track with a total: {@code {"on": on, "slots": slots, "total": total}}. */
        public Builder track(String track, int on, int slots, int total) {
            sheet.putObject(track).put("on", on).put("slots", slots).put("total", total);
            return this;
        }

        /** Proficiency: {@code {"on": on}}. */
        public Builder proficiency(int on) {
            sheet.putObject("proficiency").put("on", on);
            return this;
        }

        /** Appends a feature row with an instance ID and a name. */
        public Builder feature(String instanceId, String name) {
            sheet.withArray("features").addObject().put("instanceId", instanceId).put("name", name);
            return this;
        }

        /** Appends a loadout card row with an instance ID and a name. */
        public Builder card(String instanceId, String name) {
            sheet.withArray("loadout").addObject().put("instanceId", instanceId).put("name", name);
            return this;
        }

        /** Sets {@code field} to an empty list. */
        public Builder emptyList(String field) {
            sheet.putArray(field);
            return this;
        }

        /** Runs an edit the builder has no method for. */
        public Builder with(Consumer<ObjectNode> edit) {
            edit.accept(sheet);
            return this;
        }

        public ObjectNode build() {
            return sheet;
        }
    }
}

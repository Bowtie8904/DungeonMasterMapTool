package dmmt.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * A Daggerheart environment statblock imported from the companion app. It lives in the Environments section of the
 * Encounter library and becomes the environment of a map in the hosted campaign; it is never placed as a token.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class DaggerheartEnvironment {
    private String sourceId;
    private String name;
    private int tier;
    private String category;
    private String description;
    private String impulses;
    private int difficulty;
    /** Free text as exported, with markdown links ({@code [Name](url)}) around adversary names. */
    private String potentialAdversaries;
    @Builder.Default
    private List<DaggerheartAdversary.Feature> features = new ArrayList<>();
}

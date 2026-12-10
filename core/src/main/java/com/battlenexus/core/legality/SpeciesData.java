package com.battlenexus.core.legality;

import java.util.Optional;
import java.util.Set;

/**
 * Game-data lookups the legality checker needs. The Fabric module implements this
 * on top of Cobblemon's species registry; tests use an in-memory fake.
 */
public interface SpeciesData {

    /** Data for one species form, or empty if the species/form does not exist. */
    Optional<FormData> form(String species, String form);

    /** Whether an item id exists in the item registry. */
    boolean itemExists(String itemId);

    /**
     * @param learnableMoves every move the form can know: level-up, TM, tutor, egg moves and
     *                       moves it can carry over from earlier evolutions
     * @param abilities      normal and hidden abilities
     */
    record FormData(Set<String> learnableMoves, Set<String> abilities) {
        public FormData {
            learnableMoves = Set.copyOf(learnableMoves);
            abilities = Set.copyOf(abilities);
        }
    }
}

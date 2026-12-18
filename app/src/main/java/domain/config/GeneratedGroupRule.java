package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Objects;

/**
 * One named instance of a declared group class, filled from a population during Build.
 *
 * <p>{@code id} is the group's stored identity: a group that does not reuse a Wikidata item
 * is saved under it, so renaming the group keeps its instance and anything curated against it.</p>
 */
public record GeneratedGroupRule(String id,
                                 String name,
                                 @JsonInclude(JsonInclude.Include.NON_EMPTY) String existingQid,
                                 MemberPopulation population) {
    public GeneratedGroupRule {
        id = Objects.requireNonNullElse(id, "").trim();
        name = Objects.requireNonNullElse(name, "").trim();
        existingQid = Objects.requireNonNullElse(existingQid, "").trim();
        Objects.requireNonNull(population, "Member population");
    }

    /** A new rule, with a new identity. */
    public GeneratedGroupRule(String name, String existingQid, MemberPopulation population) {
        this(DeclarationIds.create(), name, existingQid, population);
    }

    public GeneratedGroupRule withPopulation(MemberPopulation value) {
        return new GeneratedGroupRule(id, name, existingQid, value);
    }

    /** The identifier of the group instance this rule fills. */
    public String groupIdentifier() {
        return existingQid.isBlank() ? "group:" + id : existingQid;
    }

    public record MemberPopulation(String className,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) EntityBound matching) {
        public MemberPopulation {
            className = Objects.requireNonNullElse(className, "").trim();
        }

        public String description() {
            if (matching == null) return "all " + className;
            String filter = switch (matching.kind()) {
                case EXPLICIT -> "selected items";
                case RELATION -> matching.relationPid();
                default -> "no members chosen";
            };
            return className + " · " + filter + " "
                    + String.join(", ", matching.qids())
                    + (matching.includeDescendants() ? " (including subclasses)" : "");
        }
    }

    public String displayName() { return name + " · " + population.description(); }

    @Override public String toString() { return displayName(); }
}

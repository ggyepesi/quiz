package domain.config;

/** A second Wikidata relationship supplying candidates for a related-object field. */
public record AdditionalRelation(String propertyPid, RuleDirection direction, String absentPropertyPid) {
    public AdditionalRelation {
        propertyPid = propertyPid == null ? "" : propertyPid.strip();
        absentPropertyPid = absentPropertyPid == null ? "" : absentPropertyPid.strip();
        direction = direction == null ? RuleDirection.ROOT_TO_ITEM : direction;
    }
}

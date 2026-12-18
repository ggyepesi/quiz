package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.List;

/**
 * Explicitly lets one role class use a class whose admission evidence matches.
 *
 * <p>When the representation class has no admission rule of its own, the rule stores its
 * evidence: the instance-of ({@code P31}) types that make an already acquired role member
 * that class. That evidence is applied after acquisition, so a represented member never
 * starts another fetch. It is never read from the target's population, which decides what
 * to fetch, not what an item met elsewhere is.</p>
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public final class EntityRepresentationRule {
    private String roleClassName = "";
    private String roleClassId = "";
    private String representationClassName = "";
    private String representationClassId = "";
    private String importedFrom = "";
    private final List<String> evidenceQids = new ArrayList<>();

    public EntityRepresentationRule() { }

    public EntityRepresentationRule(String roleClassName, String representationClassName) {
        roleClassName(roleClassName);
        representationClassName(representationClassName);
    }

    public String roleClassName() { return clean(roleClassName); }
    public void roleClassName(String value) { roleClassName = clean(value); roleClassId = ""; }
    public String roleClassId() { return DeclarationIds.clean(roleClassId); }
    public void roleClassId(String value) { roleClassId = DeclarationIds.clean(value); }
    void roleClassReference(String id, String name) {
        roleClassId = DeclarationIds.clean(id);
        roleClassName = clean(name);
    }

    public String representationClassName() { return clean(representationClassName); }
    public void representationClassName(String value) {
        representationClassName = clean(value);
        representationClassId = "";
    }
    public String representationClassId() { return DeclarationIds.clean(representationClassId); }
    public void representationClassId(String value) {
        representationClassId = DeclarationIds.clean(value);
    }
    void representationClassReference(String id, String name) {
        representationClassId = DeclarationIds.clean(id);
        representationClassName = clean(name);
    }

    public boolean isConfigured() {
        return !roleClassName().isBlank() && !representationClassName().isBlank();
    }

    /** Instance-of types that make a role member this representation; empty when the
     * representation class's own admission rule decides. */
    public List<String> evidenceQids() { return List.copyOf(evidenceQids); }
    public void evidenceQids(List<String> values) {
        evidenceQids.clear();
        if (values != null) values.stream().filter(wikidata.WikidataIds::isQid).distinct()
                .forEach(evidenceQids::add);
    }

    public String importedFrom() { return clean(importedFrom); }
    public void importedFrom(String value) { importedFrom = clean(value); }
    public boolean isImported() { return !importedFrom().isBlank(); }

    public EntityRepresentationRule copy() {
        EntityRepresentationRule copy = new EntityRepresentationRule(
                roleClassName, representationClassName);
        copy.roleClassId = roleClassId;
        copy.representationClassId = representationClassId;
        copy.importedFrom = importedFrom;
        copy.evidenceQids(evidenceQids);
        return copy;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}

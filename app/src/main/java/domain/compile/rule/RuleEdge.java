package domain.compile.rule;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class RuleEdge {
    private String fieldName;
    private RuleNode childNode;
    private boolean collection = true;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Map<String, List<String>> startingSubjectTypes;

    public void startingSubjectTypes(Map<String, List<String>> types) {
        startingSubjectTypes = types == null ? null : new LinkedHashMap<>(types);
    }

    public boolean restrictedToStartingSubjects() {
        return startingSubjectTypes != null;
    }

    public boolean readsSubject(String qid) {
        return startingSubjectTypes == null || startingSubjectTypes.containsKey(qid);
    }

    public Set<String> startingSubjectQids() {
        return startingSubjectTypes == null ? Set.of() : Collections.unmodifiableSet(startingSubjectTypes.keySet());
    }

    public Collection<String> allowedTypesForSubject(String qid) {
        return startingSubjectTypes == null ? childNode.allowedTypeQids()
                : startingSubjectTypes.getOrDefault(qid, List.of());
    }

    public RuleEdge(String fieldName, RuleNode childNode) {
        this(fieldName, childNode, true);
    }

    public RuleEdge(String fieldName,
                    RuleNode childNode,
                    boolean collection) {

        this.fieldName = fieldName;
        this.childNode = childNode;
        this.collection = collection;
    }

    public String fieldName() {
        return fieldName;
    }

    public void fieldName(String fieldName) {
        this.fieldName = fieldName;
    }

    public RuleNode childNode() {
        return childNode;
    }

    public void childNode(RuleNode childNode) {
        this.childNode = childNode;
    }

    public boolean collection() {
        return collection;
    }

    public void collection(boolean collection) {
        this.collection = collection;
    }

    public boolean single() {
        return !collection;
    }

    /** A single outgoing property without its own ordering needs an unambiguous best-ranked claim. */
    public boolean readsUniqueStatement() {
        return single() && childNode != null
                && childNode.direction() == domain.config.RuleDirection.ROOT_TO_ITEM
                && wikidata.WikidataIds.isPid(childNode.propertyPid())
                && childNode.additionalRelation() == null && !childNode.hasRelatedRanking()
                && childNode.parentRankLimits().isEmpty();
    }

    public void single(boolean single) {
        this.collection = !single;
    }

    public String displayName() {
        String name =
                fieldName == null || fieldName.isBlank()
                        ? "<unnamed relation>"
                        : fieldName;

        return collection
                ? name + " [*]"
                : name + " [1]";
    }

    @Override
    public String toString() {
        return displayName();
    }
}

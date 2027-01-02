package domain.build;

import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.curation.ValueSource;
import domain.datasource.schema.FieldType;
import domain.provenance.WikidataStatementSource;
import domain.runtime.FieldStatus;
import domain.runtime.WikidataDynamicObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Single related objects whose best-ranked statements name several targets (#198).
 *
 * <p>Build leaves such a field empty and marks it {@link FieldStatus#ASSERTED_SEVERAL}; the
 * candidate statements stay on the owner as its retained Wikidata evidence. This is the one
 * reader of that saved state and the one writer of a reviewer's choice: an authoritative
 * reference correction, which every later Build applies and which keeps the field under
 * curation. A candidate can be chosen only when it is already a loaded instance of the
 * field's target class; choosing none is always possible.
 */
public final class RelationChoices {
    private RelationChoices() { }

    /** One candidate statement and, when loaded, the compatible instance it names. */
    public record Candidate(WikidataStatementSource statement, WikidataDynamicObject loaded) {
        public boolean choosable() { return loaded != null; }
    }

    /** One owner's field awaiting a choice among its candidate statements. */
    public record Choice(WikidataDynamicObject owner, String ownerClass, GeneratedFieldModel field,
                         List<Candidate> candidates) {
        public String targetClass() { return field.entityClassName(); }
        public String property() { return field.mapping().propertyPid(); }
    }

    /** Whether a local class declares a single related object read from one outgoing property. */
    public static boolean possible(GeneratedProjectModel model) {
        return model.classes().stream().filter(clazz -> !clazz.isImported()).flatMap(clazz -> clazz.fields().stream())
                .anyMatch(field -> field.type() == FieldType.ENTITY
                        && field.cardinality() == domain.config.FieldCardinality.SINGLE
                        && field.mapping().productionKind() == domain.config.FieldProductionKind.CHILD_OBJECTS
                        && field.mapping().direction() == domain.config.RuleDirection.ROOT_TO_ITEM
                        && wikidata.WikidataIds.isPid(field.mapping().propertyPid()));
    }

    /** The saved owners still awaiting a choice: marked several, and not already curated. */
    public static List<Choice> awaiting(GeneratedProjectModel model, Collection<WikidataDynamicObject> saved,
                                        ManualCuration curation) {
        var curated = curation == null ? List.<Correction>of() : curation.corrections().stream()
                .filter(Correction::authoritative).toList();
        var choices = new ArrayList<Choice>();
        for (var owner : saved) {
            for (var status : owner.fieldStatuses().entrySet()) {
                if (status.getValue() != FieldStatus.ASSERTED_SEVERAL) continue;
                var declared = declaredField(model, owner, status.getKey());
                if (declared == null) continue;
                if (curated.stream().anyMatch(correction -> correction.qid().equals(owner.qid())
                        && correction.field().equals(declared.field().name())
                        && (correction.type() == null || correction.type().equals(declared.ownerClass())))) continue;
                choices.add(new Choice(owner, declared.ownerClass(), declared.field(),
                        candidates(model, owner, declared.field(), saved)));
            }
        }
        return List.copyOf(choices);
    }

    /** Build's one-line account, or empty when nothing awaits a choice. */
    public static String summary(GeneratedProjectModel model, Collection<WikidataDynamicObject> objects,
                                 ManualCuration curation) {
        var awaiting = awaiting(model, objects, curation);
        if (awaiting.isEmpty()) return "";
        Map<String, Long> byField = awaiting.stream().collect(Collectors.groupingBy(
                choice -> choice.ownerClass() + "." + choice.field().name(), LinkedHashMap::new, Collectors.counting()));
        return awaiting.size() + (awaiting.size() == 1 ? " related object needs" : " related objects need")
                + " a choice in Membership review: " + byField.entrySet().stream()
                .map(entry -> entry.getKey() + " (" + entry.getValue() + ")").collect(Collectors.joining(", "));
    }

    /**
     * Save the reviewer's choice: the chosen loaded target, or no target at all. The
     * correction cites the chosen statement, or every candidate statement when none fits.
     */
    public static Correction choose(ManualCuration curation, Choice choice, Candidate chosen) throws IOException {
        if (chosen != null && !chosen.choosable()) {
            throw new IllegalArgumentException(chosen.statement().object() + " is not a loaded "
                    + choice.targetClass() + " instance, so it cannot be chosen yet.");
        }
        String owner = choice.owner().qid();
        String property = choice.property();
        Object value = null;
        String record;
        if (chosen != null) {
            var target = chosen.loaded();
            var identity = new LinkedHashMap<String, Object>();
            identity.put("id", target.qid());
            identity.put("label", target.getDisplayName());
            value = identity;
            record = chosen.statement().statementUrl();
        } else {
            record = "https://www.wikidata.org/wiki/" + owner + "#" + property;
        }
        var correction = new Correction(choice.ownerClass(), owner, choice.field().name(), value, Correction.MANUAL,
                Correction.REFERENCE, CorrectionPolicy.REPLACE,
                new ValueSource("Wikidata", owner, property, record), choice.targetClass());
        put(curation, correction);
        curation.save();
        return correction;
    }

    /** Hold a saved choice in another working copy of the same curation, so its next save keeps it. */
    public static void put(ManualCuration curation, Correction correction) {
        curation.put(correction.type(), correction.qid(), correction.field(), correction.value(), correction.origin(),
                correction.valueKind(), correction.policy(), correction.source(), correction.referenceType());
    }

    private record Declared(String ownerClass, GeneratedFieldModel field) { }

    private static Declared declaredField(GeneratedProjectModel model, WikidataDynamicObject owner, String name) {
        for (String type : owner.directClassNames()) {
            var clazz = model.findClass(type);
            if (clazz == null) continue;
            for (var field : clazz.effectiveFields(model)) {
                if (name.equals(field.name()) && field.type() == FieldType.ENTITY && field.cardinality() == domain.config.FieldCardinality.SINGLE) {
                    return new Declared(type, field);
                }
            }
        }
        return null;
    }

    private static List<Candidate> candidates(GeneratedProjectModel model, WikidataDynamicObject owner,
            GeneratedFieldModel field, Collection<WikidataDynamicObject> saved) {
        String property = field.mapping().propertyPid();
        var byTarget = new LinkedHashMap<String, WikidataStatementSource>();
        for (var statement : owner.wikidataStatementSources()) {
            if (owner.qid().equals(statement.subject()) && property.equals(statement.property())) {
                byTarget.putIfAbsent(statement.object(), statement);
            }
        }
        var candidates = new ArrayList<Candidate>();
        byTarget.forEach((target, statement) -> candidates.add(new Candidate(statement, saved.stream()
                .filter(instance -> target.equals(instance.qid()) && instance.directClassNames().stream()
                        .anyMatch(type -> model.isSameOrSubclass(type, field.entityClassName())))
                .findFirst().orElse(null))));
        return List.copyOf(candidates);
    }
}

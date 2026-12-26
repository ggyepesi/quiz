package domain.compile.transform;

import wikidata.WikidataIds;

import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.MembershipPattern;
import domain.config.VocabularySelection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds a DESCRIPTIVE vocabulary from the values actually present on the SERVED pool
 * — the distinct type tags a referenced class carries, derived from what survives, not
 * from a transient superset that drifts. A descriptive vocabulary is the target of a
 * REFERENCED class's entity property-field (e.g. {@code Nominee.type} → NomineeType,
 * {@code ForWork.genre} → WorkGenre); its members ARE the distinct field values.
 *
 * <p>Run AFTER the served pool is finalized (post reify / stamp / referent-load AND
 * post prune / field-expectations), so the vocab matches exactly the members you can
 * search: a type whose only bearer was pruned (a dropped nomination, an orphan, a
 * country nominee filtered out) must NOT linger in the vocabulary. This is the
 * value-filter-is-the-membership-set lesson applied to descriptive vocabularies.
 *
 * <p>Scope is deliberately the referenced-class field targets only, so an AUTHORED
 * constraint vocabulary (e.g. OscarCategories, the target of the reified
 * {@code Nomination.category}) is never re-derived from — and shrunk to — the served
 * subset.
 */
public final class DescriptiveVocabularyBuild {

    private DescriptiveVocabularyBuild() {}

    private record Feed(String field, VocabularySelection vocabulary) { }

    /** The declared descriptive vocabulary names whose values are re-derived on load. */
    public static Set<String> targets(GeneratedProjectModel model) {
        Set<String> names = new LinkedHashSet<>();
        feeds(model).values().forEach(fields ->
                fields.forEach(feed -> names.add(feed.vocabulary().name())));
        return names;
    }

    private static Map<String, List<Feed>> feeds(GeneratedProjectModel model) {
        Map<String, List<Feed>> feeds = new LinkedHashMap<>();
        if (model == null) return feeds;
        for (GeneratedClassModel owner : model.classes()) {
            if (owner == null || MembershipPattern.of(owner, model) != MembershipPattern.REFERENCED) continue;
            for (GeneratedFieldModel field : owner.fields()) {
                if (field == null || field.type() != FieldType.ENTITY || field.unclassedEntity()
                        || field.entityClassName().isBlank()) continue;
                String id = field.entityDeclarationId();
                String target = field.entityClassName();
                if (model.resolveClass(id, target) == null
                        && model.resolveSelection(id, target) instanceof VocabularySelection vocabulary) {
                    feeds.computeIfAbsent(owner.className(), ignored -> new ArrayList<>())
                            .add(new Feed(field.name(), vocabulary));
                }
            }
        }
        return feeds;
    }

    /** @return the number of declared vocabularies refreshed. */
    public static int apply(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> servedPool,
            GenerationLog log) {

        if (model == null || servedPool == null) return 0;
        GenerationLog sink = log == null ? GenerationLog.NOOP : log;
        var feeds = feeds(model);
        if (feeds.isEmpty()) return 0;

        Map<VocabularySelection, LinkedHashSet<String>> valuesByVocab = new LinkedHashMap<>();
        feeds.values().forEach(fields -> fields.forEach(feed ->
                valuesByVocab.computeIfAbsent(feed.vocabulary(), ignored -> new LinkedHashSet<>())));
        for (WikidataDynamicObject object : servedPool) {
            if (object == null) continue;
            for (var feed : feeds.getOrDefault(object.typeName(), List.of())) {
                collectQids(object.get(feed.field()), valuesByVocab.get(feed.vocabulary()));
            }
        }

        valuesByVocab.forEach((vocabulary, values) -> {
            vocabulary.valueQids(new ArrayList<>(values));
            sink.message("Built vocabulary '" + vocabulary.name() + "' from the served pool -> "
                    + values.size() + " distinct value(s)\n");
        });
        return valuesByVocab.size();
    }

    private static void collectQids(Object value, LinkedHashSet<String> out) {
        if (value instanceof WikidataDynamicObject w) {
            if (w.qid() != null && WikidataIds.isQid(w.qid())) {
                out.add(w.qid());
            }
        } else if (value instanceof Collection<?> c) {
            for (Object item : c) {
                collectQids(item, out);
            }
        }
    }
}

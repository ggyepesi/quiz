package domain.compile.transform;

import objectview.Viewable;
import wikidata.WikidataIds;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import domain.config.EntityRepresentations;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Applies entity-kind rules from property values already persisted in a snapshot. */
public final class SnapshotEntityKindClassifier {
    private SnapshotEntityKindClassifier() { }

    /**
     * @param newlyClassified the objects this pass actually restamped — the answer to
     *        "which ones", which the count alone could never give. A settled pool should
     *        yield none: every pass reporting the same thousands is a pass that cannot
     *        see its own previous work, and reading that as progress is how a copier
     *        losing one flag went unnoticed for as long as it did.
     */
    public record Result(
            int classified,
            int unknown,
            int withoutStoredEvidence,
            Set<String> withoutStoredEvidenceQids,
            List<WikidataDynamicObject> newlyClassified) {
        public Result(int classified, int unknown, int withoutStoredEvidence) {
            this(classified, unknown, withoutStoredEvidence, Set.of(), List.of());
        }

        public Result(int classified, int unknown, int withoutStoredEvidence,
                      Set<String> withoutStoredEvidenceQids) {
            this(classified, unknown, withoutStoredEvidence, withoutStoredEvidenceQids,
                    List.of());
        }

        public Result {
            newlyClassified = List.copyOf(
                    newlyClassified == null ? List.of() : newlyClassified);
            withoutStoredEvidenceQids = withoutStoredEvidenceQids == null
                    ? Set.of() : Set.copyOf(withoutStoredEvidenceQids);
        }
    }

    private record Producer(String ownerClass, String fieldName) { }

    public static Result apply(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> targetPool,
            Collection<WikidataDynamicObject> evidencePool,
            GenerationLog log) {
        return apply(model, targetPool, evidencePool, log, Map.of());
    }

    public static Map<String, Set<String>> candidatesByKind(GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool) {
        var admissions = EntityRepresentations.admissions(model);
        return admissions.isEmpty() ? Map.of()
                : EntityKindCandidates.compile(model, pool, admissions).qidsByKindClass();
    }

    /** Evaluate stored evidence everywhere, with remote work limited to newly eligible kinds. */
    public static Result apply(
            GeneratedProjectModel model,
            Collection<WikidataDynamicObject> targetPool,
            Collection<WikidataDynamicObject> evidencePool,
            GenerationLog log,
            Map<String, Set<String>> previousCandidatesByKind) {
        return apply(model, targetPool, evidencePool, log, previousCandidatesByKind,
                EntityRepresentations.admissions(model), true);
    }

    /** Refine already acquired role members using the evidence their representation
     * rules store. Run after acquisition so a newly represented instance cannot expand the graph. */
    public static Result applyStoredRepresentationEvidence(GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool, GenerationLog log) {
        return apply(model, pool, pool, log, Map.of(),
                EntityRepresentations.representationsAfterAcquisition(model), false);
    }

    private static Result apply(GeneratedProjectModel model, Collection<WikidataDynamicObject> targetPool,
            Collection<WikidataDynamicObject> evidencePool, GenerationLog log,
            Map<String, Set<String>> previousCandidatesByKind, List<EntityRepresentations.Admission> admissions,
            boolean includeDirectKindFields) {
        if (model == null || targetPool == null || evidencePool == null) {
            return new Result(0, 0, 0);
        }
        if (admissions.isEmpty()) return new Result(0, 0, 0);

        Map<String, List<Producer>> producers = producers(model);
        EntityKindCandidates.Plan candidatePlan =
                EntityKindCandidates.compile(model, targetPool, admissions, includeDirectKindFields);
        Set<String> kindClasses = admissions.stream()
                .map(EntityRepresentations.Admission::className)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        Map<String, Map<String, Set<String>>> evidence =
                evidence(evidencePool, producers, candidatePlan.membersByRoleClass(),
                        kindClasses);
        LinkedHashMap<String, WikidataDynamicObject> candidates = new LinkedHashMap<>();
        candidatePlan.candidateQids().forEach(qid -> {
            WikidataDynamicObject value = candidatePlan.objectsByQid().get(qid);
            if (value != null) candidates.put(qid, value);
        });
        // The copies of ONE entity — never a part of it. A part carries its owner's
        // identifier, because that is how its fields load from the owner's QID, but it
        // is a different object: a birth name is not a person. Stamped as one, it lost
        // the production site its type key names — which IS a part's identity — and
        // owned composition, no longer able to find it, produced a second part for the
        // same owner on its next pass.
        Map<String, List<WikidataDynamicObject>> copiesByQid = new LinkedHashMap<>();
        for (WikidataDynamicObject object : WikidataObjectGraph.reachable(targetPool)) {
            if (object != null && !object.isPart() && WikidataIds.isQid(object.qid())) {
                copiesByQid.computeIfAbsent(object.qid(), ignored -> new ArrayList<>())
                        .add(object);
            }
        }

        int classified = 0, unknown = 0, withoutEvidence = 0;
        List<WikidataDynamicObject> newlyClassified = new ArrayList<>();
        Set<String> withoutEvidenceQids = new LinkedHashSet<>();
        for (WikidataDynamicObject candidate : candidates.values()) {
            List<WikidataDynamicObject> copies =
                    copiesByQid.getOrDefault(candidate.qid(), List.of());
            Set<String> settledRepresentations = admissions.stream()
                    .filter(admission -> candidatePlan.eligible(candidate.qid(), admission))
                    .map(EntityRepresentations.Admission::className)
                    .filter(className -> copies.stream().anyMatch(copy ->
                            copy.directClassNames().contains(className)))
                    .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
            boolean reconciled = reconcileRepresentedRoles(
                    model, copies, settledRepresentations);
            boolean hasUnsettledKind = admissions.stream()
                    .filter(admission -> candidatePlan.eligible(candidate.qid(), admission))
                    .anyMatch(admission -> copies.stream().noneMatch(copy ->
                            copy.directClassNames().contains(admission.className())));
            // A settled kind is not an evidence miss. Asking the remote classifier
            // to prove it again can rewrite a production-site typeKey on every pass,
            // making an otherwise fixed graph look productive forever.
            if (!hasUnsettledKind) {
                if (reconciled) {
                    classified++;
                    newlyClassified.addAll(copies);
                }
                continue;
            }
            Map<String, Set<String>> byPid = evidence.get(candidate.qid());
            boolean hasEvidence = false;
            Set<String> matchedClasses = new LinkedHashSet<>();
            boolean changed = reconciled;
            for (EntityRepresentations.Admission admission : admissions) {
                if (!candidatePlan.eligible(candidate.qid(), admission)) continue;
                var rule = admission.evidence();
                Set<String> values = byPid == null ? null : byPid.get(rule.propertyPid());
                if (values == null || values.isEmpty()) continue;
                hasEvidence = true;
                if (values.stream().anyMatch(rule.evidenceQids()::contains)) {
                    for (WikidataDynamicObject copy : copies) {
                        if (!copy.directClassNames().contains(admission.className())) {
                            copy.assignClass(admission.className());
                            changed = true;
                        }
                    }
                    matchedClasses.add(admission.className());
                }
            }
            if (!matchedClasses.isEmpty()) {
                for (WikidataDynamicObject copy : copies) {
                    for (String role : EntityRepresentations.replacedRoleClasses(
                            model, matchedClasses)) {
                        if (copy.directClassNames().contains(role)) changed = true;
                        copy.removeClass(role);
                    }
                    String carrier = EntityRepresentations.classificationCarrier(
                            model, matchedClasses, copy.directClassNames());
                    if (carrier != null) {
                        if (!carrier.equals(copy.typeName())
                                || !carrier.equals(copy.typeKey())) changed = true;
                        copy.type(carrier);
                        copy.typeKey(carrier);
                    }
                }
                if (changed) {
                    classified++;
                    // The copies of this entity that the pass restamped. Every copy of
                    // one qid is the same entity, so they go in together.
                    newlyClassified.addAll(
                            copies);
                }
            } else {
                unknown++;
                if (!hasEvidence) {
                    withoutEvidence++;
                    boolean newlyEligible = admissions.stream()
                            .filter(admission -> candidatePlan.eligible(candidate.qid(), admission))
                            .map(EntityRepresentations.Admission::className)
                            .anyMatch(kind -> !settledRepresentations.contains(kind)
                                    && !previousCandidatesByKind.getOrDefault(kind, Set.of())
                                            .contains(candidate.qid()));
                    if (newlyEligible) withoutEvidenceQids.add(candidate.qid());
                }
            }
        }
        if (log != null) {
            log.message("Snapshot entity-kind classification: " + classified
                    + " newly classified, " + unknown + " unknown (" + withoutEvidence
                    + " without stored evidence); " + candidates.size() + " of "
                    + candidatePlan.allPotentialCandidates()
                    + " entity referent(s) eligible from evidence producers or "
                    + "direct evidence-kind fields.\n");
        }
        return new Result(classified, unknown, withoutEvidence, withoutEvidenceQids,
                List.copyOf(newlyClassified));
    }

    /**
     * Repair a saved carrier that already has its final representation but also
     * retained the contextual role it replaced. This must happen without asking for
     * evidence again: Remap is specifically expected to clean an existing snapshot.
     */
    private static boolean reconcileRepresentedRoles(
            GeneratedProjectModel model,
            List<WikidataDynamicObject> copies,
            Set<String> representedClasses) {
        if (representedClasses.isEmpty()) return false;
        boolean changed = false;
        Set<String> roles = EntityRepresentations.replacedRoleClasses(
                model, representedClasses);
        for (WikidataDynamicObject copy : copies) {
            for (String role : roles) {
                if (copy.directClassNames().contains(role)) changed = true;
                copy.removeClass(role);
            }
            String carrier = EntityRepresentations.preferredClass(
                    model, representedClasses, copy.directClassNames());
            if (carrier != null && (!carrier.equals(copy.typeName())
                    || !carrier.equals(copy.typeKey()))) {
                copy.type(carrier);
                copy.typeKey(carrier);
                changed = true;
            }
        }
        return changed;
    }

    private static Map<String, List<Producer>> producers(GeneratedProjectModel model) {
        Map<String, List<Producer>> out = new LinkedHashMap<>();
        for (GeneratedClassModel owner : model.classes()) {
            if (owner == null) continue;
            for (GeneratedFieldModel field : owner.fields()) {
                if (field == null || field.type() != FieldType.ENTITY) continue;
                String pid = field.mapping().propertyPid();
                if (WikidataIds.isPid(pid)) {
                    out.computeIfAbsent(pid, ignored -> new ArrayList<>())
                            .add(new Producer(owner.className(), field.name()));
                }
            }
        }
        return out;
    }

    private static Map<String, Map<String, Set<String>>> evidence(
            Collection<WikidataDynamicObject> pool,
            Map<String, List<Producer>> producers,
            Map<String, Set<String>> membersByClass,
            Set<String> kindClasses) {
        Map<String, Map<String, Set<String>>> out = new LinkedHashMap<>();
        for (WikidataDynamicObject object : WikidataObjectGraph.reachable(pool)) {
            if (object == null || !WikidataIds.isQid(object.qid())) continue;
            for (Map.Entry<String, List<Producer>> byPid : producers.entrySet()) {
                for (Producer producer : byPid.getValue()) {
                    boolean owner = object.directClassNames().contains(producer.ownerClass());
                    boolean classifiedCopy = membersByClass.getOrDefault(
                                    producer.ownerClass(), Set.of()).contains(object.qid())
                            && object.directClassNames().stream().anyMatch(kindClasses::contains);
                    if (!owner && !classifiedCopy) {
                        continue;
                    }
                    Set<String> found = new LinkedHashSet<>();
                    collect(object.get(producer.fieldName()), found);
                    if (!found.isEmpty()) {
                        out.computeIfAbsent(object.qid(), ignored -> new LinkedHashMap<>())
                                .computeIfAbsent(byPid.getKey(), ignored -> new LinkedHashSet<>())
                                .addAll(found);
                    }
                }
            }
        }
        return out;
    }

    private static void collect(Object value, Set<String> into) {
        if (value instanceof WikidataDynamicObject object) {
            if (WikidataIds.isQid(object.qid())) into.add(object.qid());
        } else if (value instanceof Collection<?> values) {
            values.forEach(item -> collect(item, into));
        }
    }

}

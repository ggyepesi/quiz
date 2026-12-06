package domain.build;

import dataset.DomainStorage;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.ImportedPopulationInputs;
import domain.config.PopulationSelection;
import domain.persistence.ProjectSaveGuard;
import domain.compile.transform.MaterializedPopulationStore;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Resolves the typed, explicitly published instance boundary of imported models. */
public final class ImportedMaterializedPopulationInputs {
    /** Track the actual typed records, including a change to links with the same QIDs. */
    static Map<String, String> fingerprints(GeneratedProjectModel model, DomainStorage storage) {
        var referenced = ImportedPopulationInputs.of(model);
        Map<String, String> signatures = new LinkedHashMap<>();
        for (var clazz : model.classes()) {
            if (!clazz.isImported()) continue;
            for (var selection : referenced.selectionsFor(model, clazz.className())) {
                if (!selection.publishesInstances(model)) continue;
                File file = storage.publishedPopulationFile(selection.importedFrom(), selection.declarationId());
                try {
                    signatures.put(file.getPath(), file.isFile() ? ProjectSaveGuard.fingerprint(file.toPath()) : "");
                } catch (java.io.IOException unreadable) {
                    throw new IllegalStateException("Cannot read published population " + file.getPath(), unreadable);
                }
            }
        }
        return signatures;
    }

    private final Map<String, List<WikidataDynamicObject>> membersByClass;
    private final Map<String, List<String>> identitiesByClass;
    private final Map<String, List<String>> verifiedSelections;

    private ImportedMaterializedPopulationInputs(
            Map<String, List<WikidataDynamicObject>> membersByClass,
            Map<String, List<String>> identitiesByClass,
            Map<String, List<String>> verifiedSelections) {
        this.membersByClass = Map.copyOf(membersByClass);
        this.identitiesByClass = Map.copyOf(identitiesByClass);
        this.verifiedSelections = Map.copyOf(verifiedSelections);
    }

    public static ImportedMaterializedPopulationInputs resolve(
            GeneratedProjectModel consumer, DomainStorage storage) throws Exception {
        if (consumer == null) return new ImportedMaterializedPopulationInputs(
                Map.of(), Map.of(), Map.of());
        DomainStorage source = storage == null ? DomainStorage.inDefaultLocation() : storage;
        ImportedPopulationInputs referenced = ImportedPopulationInputs.of(consumer);
        Map<String, List<WikidataDynamicObject>> result = new LinkedHashMap<>();
        Map<String, List<String>> identities = new LinkedHashMap<>();
        Map<String, List<String>> verified = new LinkedHashMap<>();

        for (GeneratedClassModel clazz : consumer.classes()) {
            if (clazz == null || !clazz.isImported()) continue;
            var requested = referenced.selectionsFor(consumer, clazz.className());
            List<PopulationSelection> selections = requested.stream()
                    .filter(selection -> selection.publishesInstances(consumer)).toList();
            if (selections.isEmpty()) continue;

            List<WikidataDynamicObject> combined = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            Set<String> publishedIdentities = new LinkedHashSet<>();
            requested.stream().filter(selection -> !selection.publishesInstances(consumer))
                    .flatMap(selection -> selection.instanceQids().stream())
                    .forEach(publishedIdentities::add);
            for (PopulationSelection selection : selections) {
                String ownerName = selection.importedFrom();
                File ownerFile = source.modelFileOf(ownerName);
                if (!ownerFile.isFile()) {
                    throw new IllegalStateException("Imported population " + selection.name()
                            + " is published by " + ownerName + " but its model file is missing: "
                            + ownerFile.getPath());
                }
                GeneratedProjectModel owner = new GeneratedProjectModelStore().load(ownerFile);
                GeneratedClassModel outputClass = owner.resolveClass(
                        clazz.declarationId(), clazz.className());
                if (outputClass == null) {
                    throw new IllegalStateException("Imported population " + selection.name()
                            + " names materialized class " + clazz.className()
                            + " which is not produced by " + ownerName);
                }
                domain.config.Selection byId = owner.findSelectionById(
                        selection.declarationId());
                domain.config.Selection byName = owner.findSelection(
                        selection.name());
                PopulationSelection ownerSelection = byId instanceof PopulationSelection value
                        ? value : byName instanceof PopulationSelection fallback
                                ? fallback : null;
                if (ownerSelection == null || !ownerSelection.publishesInstances(owner)
                        || !ownerSelection.className().equals(outputClass.className())) {
                    throw new IllegalStateException("Published population " + selection.name()
                            + " is no longer declared by " + owner.name());
                }
                File artifact = source.publishedPopulationFile(
                        owner.name(), ownerSelection.declarationId());
                if (!artifact.isFile()) {
                    throw new IllegalStateException("Imported population " + selection.name()
                            + " has not been published: " + artifact.getPath());
                }
                MaterializedPopulationStore.Metadata metadata =
                        MaterializedPopulationStore.publication(owner, ownerSelection, source);
                if (metadata == null
                        || !MaterializedPopulationStore.signature(outputClass)
                                .equals(metadata.transformationSignature())
                        || !source.savedSnapshotSignature(owner.name())
                                .equals(metadata.inputSnapshotSignature())
                        || ownerSelection.publishInstances() && !outputClass.materializedByTransformation()
                                && !DomainSave.signature(owner).equals(metadata.inputSnapshotSignature())) {
                    throw new IllegalStateException("Published population "
                            + selection.name() + " is stale; rebuild " + owner.name()
                            + " before building " + consumer.name());
                }
                List<WikidataDynamicObject> published =
                        MaterializedPopulationStore.loadPublished(
                                owner, ownerSelection, source);
                List<String> publishedQids = published.stream()
                        .map(object -> object == null ? "" : object.getIdentifier())
                        .map(qid -> qid == null ? "" : qid)
                        .distinct().toList();
                List<String> selectedQids = List.copyOf(ownerSelection.instanceQids());
                if (!selectedQids.equals(publishedQids)) {
                    Set<String> missing = new LinkedHashSet<>(selectedQids);
                    missing.removeAll(publishedQids);
                    Set<String> extra = new LinkedHashSet<>(publishedQids);
                    extra.removeAll(selectedQids);
                    List<String> differences = new ArrayList<>();
                    if (!missing.isEmpty()) {
                        differences.add("missing " + missing.size() + " (first: "
                                + missing.iterator().next() + ")");
                    }
                    if (!extra.isEmpty()) {
                        differences.add("extra " + extra.size() + " (first: "
                                + extra.iterator().next() + ")");
                    }
                    if (differences.isEmpty()) differences.add("the QID order differs");
                    throw new IllegalStateException("Published population "
                            + selection.name() + " does not exactly match its saved selection: "
                            + String.join(", ", differences) + "; rebuild " + owner.name());
                }
                verified.put(selection.declarationId(), selectedQids);
                publishedIdentities.addAll(selectedQids);
                for (WikidataDynamicObject object : published) {
                    String qid = object == null ? "" : object.getIdentifier();
                    if (!seen.add(qid)) continue;
                    if (!object.directClassNames().contains(clazz.className())) {
                        throw new IllegalStateException("Published " + selection.name()
                                + " contains " + qid + " without class " + clazz.className());
                    }
                    combined.add(object);
                }
            }
            result.put(clazz.className(), List.copyOf(combined));
            identities.put(clazz.className(), List.copyOf(publishedIdentities));
        }
        return new ImportedMaterializedPopulationInputs(result, identities, verified);
    }

    /** Use the publication verified for this acquisition even if a dependency was just rebuilt. */
    public void refreshRunSelections(GeneratedProjectModel runModel) {
        verifiedSelections.forEach((id, qids) -> {
            if (runModel.findSelectionById(id) instanceof PopulationSelection selection) {
                selection.instanceQids(qids);
            }
        });
    }

    public List<WikidataDynamicObject> membersFor(String className) {
        return membersByClass.getOrDefault(className == null ? "" : className.trim(), List.of());
    }

    public List<String> identitiesFor(String className) {
        return identitiesByClass.get(className == null ? "" : className.trim());
    }
}

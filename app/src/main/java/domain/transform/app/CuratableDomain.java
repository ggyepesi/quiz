package domain.transform.app;

import domain.provenance.InstanceSources;
import objectview.Viewable;
import domain.curation.Curatable;
import domain.curation.CuratedInstances;
import domain.curation.ManualCuration;
import domain.curation.Merge;
import domain.curation.Mergeable;
import domain.curation.Merges;
import domain.enrichment.TextPassageLinks;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.WikidataDynamicObject;
import domain.DelegatingDomainModel;
import domain.DomainField;
import domain.DomainModel;
import domain.transform.ui.SchemaView;
import objectview.field.FieldSchema;
import objectview.field.FieldRef;
import objectview.viewconfig.DomainGroupRoot;
import objectview.viewconfig.FieldTypeSource;

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import domain.DomainSchemas;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.persistence.ProjectSaveGuard;
import domain.config.PopulationSelection;
import domain.compile.transform.PopulationSelections;
import dataset.DomainStorage;

/**
 * A {@link DomainModel} that also carries its {@link ManualCuration} store, so the
 * workbench can offer curation. Delegates every schema/instance query to the compiled
 * domain — it only adds the {@link Curatable} capability (and forwards {@link
 * SchemaView} when the base has one).
 */
final class CuratableDomain extends DelegatingDomainModel implements Curatable,
        domain.curation.FieldRulePromoter, domain.transform.ui.PopulationSelectionStore,
        domain.transform.ui.ProjectBacking, domain.curation.CuratedInstanceSink,
        Mergeable {

    private final ManualCuration curation;
    private final List<Viewable> memberRoots;
    private final java.util.List<Viewable> curatedMemberRoots = new java.util.ArrayList<>();
    private List<DomainGroupRoot> groupRootBindings;
    private GroupReview groupReview;

    private record GroupReview(GeneratedProjectModel model, List<TemplateGroupSnapshot> groups,
                               Collection<? extends Viewable> members, List<DomainGroupRoot> authored) { }
    private final java.io.File modelFile;
    /** The project model as read when this domain opened, edited in memory since.
     *  Null when there is no model file, or it could not be read. */
    private final domain.config.GeneratedProjectModel workingModel;
    private final ProjectSaveGuard saveGuard;
    private Set<String> unsavedModelChanges = new LinkedHashSet<>();

    private record Backing(GeneratedProjectModel model, ProjectSaveGuard guard) { }

    CuratableDomain(DomainModel base, ManualCuration curation) {
        this(base, curation, base.memberRoots(), base.groupRootBindings(), null);
    }

    CuratableDomain(
            DomainModel base,
            ManualCuration curation,
            Collection<? extends Viewable> memberRoots,
            List<objectview.viewconfig.DomainGroupRoot> groupRootBindings) {
        this(base, curation, memberRoots, groupRootBindings, null);
    }

    CuratableDomain(
            DomainModel base,
            ManualCuration curation,
            Collection<? extends Viewable> memberRoots,
            List<objectview.viewconfig.DomainGroupRoot> groupRootBindings,
            java.io.File modelFile) {
        this(base, curation, memberRoots, groupRootBindings, modelFile, readBacking(modelFile));
    }

    CuratableDomain(DomainModel base, ManualCuration curation,
            Collection<? extends Viewable> memberRoots,
            List<objectview.viewconfig.DomainGroupRoot> groupRootBindings,
            java.io.File modelFile, GeneratedProjectModel model, ProjectSaveGuard guard) {
        this(base, curation, memberRoots, groupRootBindings, modelFile, new Backing(model, guard));
    }

    private CuratableDomain(DomainModel base, ManualCuration curation,
            Collection<? extends Viewable> memberRoots,
            List<objectview.viewconfig.DomainGroupRoot> groupRootBindings,
            java.io.File modelFile, Backing backing) {
        super(base);
        this.curation = curation;
        this.memberRoots = memberRoots == null ? new ArrayList<>() : new ArrayList<>(memberRoots);
        this.groupRootBindings = groupRootBindings == null
                ? List.of() : List.copyOf(groupRootBindings);
        this.modelFile = modelFile;
        this.workingModel = backing.model();
        this.saveGuard = backing.guard();
    }

    private static Backing readBacking(java.io.File modelFile) {
        if (modelFile == null) return new Backing(null, null);
        try {
            var parent = modelFile.getAbsoluteFile().getParentFile();
            String key = modelFile.getName().replaceFirst("\\.model\\.json$", "");
            var guard = ProjectSaveGuard.capture(DomainStorage.in(parent), key,
                    modelFile, snapshotBeside(modelFile));
            var model = new GeneratedProjectModelStore().load(modelFile);
            guard.check();
            return new Backing(model, guard);
        } catch (Exception unreadable) {
            return new Backing(null, null);
        }
    }

    /** A new instance view of the same live project retains its working changes. */
    void carryWorkingChanges(CuratableDomain previous) {
        unsavedModelChanges = previous.unsavedModelChanges;
    }

    @Override public ManualCuration curation() { return curation; }

    @Override public <T extends domain.DomainCapability> T capability(Class<T> type) {
        if (type == domain.transform.ui.ProjectBacking.class && modelFile == null) return null;
        return super.capability(type);
    }


    @Override public List<String> types() { return base.types(); }
    @Override public List<String> servedTypes() { return base.servedTypes(); }
    @Override public String baseType(String type) { return base.baseType(type); }
    @Override public FieldSchema fieldSchema(String type) {
        FieldSchema declaration = InstanceSources.backingSchema(base.fieldSchema(type));
        return InstanceSources.schema(fieldSchemaWithCuration(type, declaration, curation));
    }

    /** The same effective fields are needed before replay and by the opened domain. */
    static FieldSchema fieldSchemaWithCuration(
            String type, FieldSchema inherited, ManualCuration curation) {
        java.util.Map<String, objectview.field.FieldRef> combined =
                new java.util.LinkedHashMap<>();
        if (inherited != null) {
            for (objectview.field.FieldRef field : inherited.fields()) {
                combined.put(field.name(), field);
            }
        }
        for (domain.curation.FieldDeclaration declaration : curation.fieldDeclarations()) {
            if (java.util.Objects.equals(type, declaration.type())) {
                combined.put(declaration.name(), declaration.fieldRef());
            }
        }
        if (inherited != null) {
            FieldRef source = WikidataDynamicObject.acceptedSourceField();
            combined.putIfAbsent(source.name(), source);
        }
        if (inherited == null && combined.isEmpty()) return null;
        List<objectview.field.FieldRef> immutable = List.copyOf(combined.values());
        return () -> immutable;
    }
    @Override public Set<String> structuralFields(String type) {
        return DomainSchemas.structuralFields(fieldSchema(type));
    }
    @Override public FieldTypeSource fieldTypes(String type) {
        return DomainSchemas.fieldTypes(this, type);
    }
    @Override public Viewable representativeSample(String type) { return base.representativeSample(type); }
    @Override public Collection<? extends Viewable> instances() { return base.instances(); }
    @Override public Collection<? extends Viewable> mergeableInstances() { return instances(); }

    @Override public int applyMerge(Merge merge) {
        int applied = Merges.apply(instances(), List.of(merge), this::baseType);
        if (applied > 0) {
            var remaining = Collections.newSetFromMap(new IdentityHashMap<Viewable, Boolean>());
            remaining.addAll(instances());
            memberRoots.removeIf(root -> !remaining.contains(root));
            curatedMemberRoots.removeIf(root -> !remaining.contains(root));
        }
        return applied;
    }

    @Override public Collection<? extends Viewable> memberRoots() {
        List<Viewable> roots = new ArrayList<>(memberRoots);
        for (Viewable value : curatedMemberRoots) {
            if (!roots.contains(value)) roots.add(value);
        }
        return List.copyOf(roots);
    }

    @Override public domain.curation.CuratedInstances.Result materialize(
            java.util.Collection<domain.curation.CuratedInstance> instances) {
        if (instances == null || instances.isEmpty()) {
            return new domain.curation.CuratedInstances.Result(List.of(), List.of());
        }
        if (!(base.instances() instanceof java.util.List<?> raw)) {
            throw new IllegalStateException("This domain's instance pool is not mutable");
        }
        @SuppressWarnings("unchecked")
        java.util.List<domain.runtime.WikidataDynamicObject> pool =
                (java.util.List<domain.runtime.WikidataDynamicObject>) raw;
        var added = CuratedInstances.apply(pool, instances, this::baseType, this::fieldSchema);
        for (Viewable value : added.instances()) {
            if (!curatedMemberRoots.contains(value)) curatedMemberRoots.add(value);
        }
        CuratedInstances.attachSchemas(added.instances(), this::fieldSchema);
        TextPassageLinks.install(workingModel, added.instances());
        return added;
    }

    @Override public List<String> selectionNames() {
        LinkedHashSet<String> names = new LinkedHashSet<>(base.selectionNames());
        if (workingModel != null) {
            for (var selection : workingModel.selections()) {
                if (selection instanceof PopulationSelection population) names.add(population.name());
            }
        }
        names.addAll(curationSourceSelections().keySet());
        return List.copyOf(names);
    }
    @Override public List<Viewable> selectionMembers(String name) {
        if (base.selectionNames().contains(name)) return base.selectionMembers(name);
        if (workingModel != null
                && workingModel.findSelection(name) instanceof PopulationSelection population
                && population.name().equals(name)) {
            return PopulationSelections.members(workingModel, population, instances());
        }
        return curationSourceSelections().getOrDefault(name, List.of());
    }

    /** One selection per value source that curation recorded for a field: the instances
     *  holding a value from it, named after the source and the field. */
    private java.util.Map<String, List<Viewable>> curationSourceSelections() {
        java.util.Map<String, java.util.LinkedHashSet<String>> qids =
                new java.util.LinkedHashMap<>();
        for (domain.curation.Correction correction : curation.corrections()) {
            if (correction.source() == null || correction.source().kind() == null
                    || correction.source().kind().isBlank()) continue;
            qids.computeIfAbsent(sourceSelectionName(correction),
                    ignored -> new java.util.LinkedHashSet<>()).add(correction.qid());
        }
        java.util.Map<String, List<Viewable>> selections = new java.util.LinkedHashMap<>();
        qids.forEach((name, ids) -> selections.put(name, instances().stream()
                .filter(value -> ids.contains(value.getIdentifier()))
                .map(Viewable.class::cast).distinct().toList()));
        return selections;
    }

    private static String sourceSelectionName(domain.curation.Correction correction) {
        String owner = correction.type() == null || correction.type().isBlank()
                ? "*" : correction.type();
        return "Source / " + correction.source().kind() + " / " + owner + "."
                + correction.field();
    }


    @Override public java.io.File modelFile() { return modelFile; }

    @Override public ProjectSaveGuard saveGuard() { return saveGuard; }

    @Override public domain.config.GeneratedProjectModel projectModel() {
        return workingModel;
    }

    @Override public String projectName() {
        domain.config.GeneratedProjectModel model = workingModel;
        return model == null ? "" : model.name();
    }

    @Override public domain.config.GeneratedProjectModel.ProjectKind projectKind() {
        domain.config.GeneratedProjectModel model = workingModel;
        return model == null
                ? domain.config.GeneratedProjectModel.ProjectKind.DOMAIN
                : model.projectKind();
    }

    @Override public java.io.File snapshotFile() {
        if (modelFile == null) return null;
        return snapshotBeside(modelFile);
    }

    static java.io.File snapshotBeside(java.io.File modelFile) {
        String name = modelFile.getName();
        String baseName = name.endsWith(".model.json")
                ? name.substring(0, name.length() - ".model.json".length()) : name;
        return new java.io.File(modelFile.getParentFile(), baseName + ".snapshot.json");
    }

    @Override public void createPopulationSelection(
            String name, String className, java.util.List<String> qids) {
        if (workingModel == null) {
            throw new IllegalStateException("This domain has no saved model file");
        }
        if (workingModel.findClass(className) == null) {
            throw new IllegalArgumentException("The model has no class named " + className);
        }
        domain.config.PopulationSelection selection =
                new domain.config.PopulationSelection(name);
        selection.className(className);
        selection.instanceQids(qids);
        if (!selection.isConfigured()) {
            throw new IllegalArgumentException(
                    "A population selection needs a name, a class and at least one QID");
        }
        workingModel.replaceSelection(selection);
        populationChanged(selection);
    }

    @Override public List<String> unsavedModelChanges() {
        return List.copyOf(unsavedModelChanges);
    }

    @Override public void recordModelChange(String change) {
        unsavedModelChanges.add(change);
    }

    @Override public boolean forgetModelChange(String change) {
        return unsavedModelChanges.remove(change);
    }

    @Override public void populationChanged(PopulationSelection population) {
        recordModelChange("Population selection \"" + population.name() + "\": "
                + population.instanceQids().size() + " " + population.className() + " instance QIDs");
    }

    @Override public String modelWriteConflict() {
        if (workingModel == null || saveGuard == null) {
            return "This domain has no readable model file.";
        }
        try {
            saveGuard.check();
            return "";
        } catch (ProjectSaveGuard.Conflict conflict) {
            return conflict.getMessage();
        } catch (java.io.IOException unreadable) {
            return "The model file cannot be read: " + unreadable.getMessage();
        }
    }

    @Override public void modelSaved() { unsavedModelChanges.clear(); }

    @Override public void writeProjectModel() throws Exception {
        saveProject(() -> { }, () -> null);
    }

    @Override public <T> T saveProject(Runnable prepare,
            ProjectSaveGuard.Write<T> saveSnapshot) throws Exception {
        if (workingModel == null || saveGuard == null) {
            throw new IllegalStateException("This domain has no readable model file.");
        }
        T result = saveGuard.write(() -> {
            prepare.run();
            new GeneratedProjectModelStore().save(workingModel, modelFile);
            return saveSnapshot.run();
        });
        modelSaved();
        return result;
    }

    void retainGroupReview(GeneratedProjectModel model, List<TemplateGroupSnapshot> groups,
            Collection<? extends Viewable> members, List<DomainGroupRoot> authored) {
        if (model != null && groups != null && groups.stream().anyMatch(group -> !group.reviewEntries().isEmpty())) {
            groupReview = new GroupReview(model, groups, members, List.copyOf(authored));
        }
    }

    boolean refreshListMembership() {
        if (groupReview == null) return false;
        var reviewed = DomainCatalog.reviewedGroups(groupReview.model(), groupReview.groups(),
                groupReview.members(), curation);
        var configured = ConfiguredGroups.rootBindings(groupReview.model(), instances(), reviewed, null);
        groupRootBindings = ConfiguredGroups.combine(configured, groupReview.authored());
        ConfiguredGroups.replayMembershipCuration(this, curation.corrections());
        return true;
    }

    @Override public boolean exposesEntityUniverse() { return base.exposesEntityUniverse(); }
    @Override public boolean entityOrigin(String type, objectview.field.FieldPath path) {
        return base.entityOrigin(type, path);
    }
    @Override public List<? extends objectview.group.ViewableGroup<?>> groupRoots() {
        // Derived from THIS domain's bindings, not the base's: the curated domain is
        // constructed with its own group roots.
        return groupRootBindings().stream()
                .<objectview.group.ViewableGroup<?>>map(objectview.viewconfig.DomainGroupRoot::root)
                .toList();
    }
    @Override public List<objectview.viewconfig.DomainGroupRoot> groupRootBindings() {
        return groupRootBindings;
    }
    @Override public Class<? extends Viewable> universe() { return base.universe(); }

    @Override public domain.config.WikipediaCategoryRule wikipediaCategoryRule(
            String type, String field) {
        try {
            domain.config.GeneratedProjectModel model = workingModel;
            if (model == null) return null;
            domain.config.GeneratedClassModel owner = model.findClass(type);
            if (owner == null) return null;
            return owner.effectiveFields(model).stream()
                    .filter(value -> value != null && java.util.Objects.equals(field, value.name()))
                    .map(domain.config.GeneratedFieldModel::wikipediaCategoryRule)
                    .filter(java.util.Objects::nonNull).findFirst()
                    .map(domain.config.WikipediaCategoryRule::copy).orElse(null);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override public domain.curation.FieldRulePromoter.PromotionPreview previewPromotion(
            domain.curation.Correction correction) {
        return promoter().preview(correction);
    }

    @Override public domain.curation.FieldRulePromoter.PromotionPreview promote(
            domain.curation.Correction correction) throws Exception {
        domain.curation.FieldRulePromoter.PromotionPreview promoted =
                promoter().promote(correction);
        unsavedModelChanges.add("Promoted " + promoted.targetType() + "."
                + promoted.field() + " ← " + promoted.sourceProperty());
        return promoted;
    }

    @Override public domain.curation.FieldRulePromoter.PromotionPreview previewPromotion(
            domain.curation.FieldSourceRecipe recipe) {
        return promoter().preview(recipe);
    }

    @Override public domain.curation.FieldRulePromoter.PromotionPreview promote(
            domain.curation.FieldSourceRecipe recipe) throws Exception {
        domain.curation.FieldRulePromoter.PromotionPreview promoted =
                promoter().promote(recipe);
        unsavedModelChanges.add("Configured " + promoted.targetType() + "."
                + promoted.field() + " from " + promoted.sourceKind() + " "
                + promoted.sourceProperty());
        return promoted;
    }

    private ModelFieldRulePromoter promoter() {
        return new ModelFieldRulePromoter(modelFile, workingModel, this);
    }

    @Override public domain.config.EntityKindRule entityKindRule(String className) {
        if (className == null || className.isBlank()) return null;
        try {
            domain.config.GeneratedProjectModel model = workingModel;
            if (model == null) return null;
            domain.config.EntityKindRule rule =
                    domain.config.MembershipPattern.kindRule(
                            model.findClass(className), model);
            return rule == null ? null : rule.copy();
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override public domain.config.FieldSourceMapping declaredSource(
            String type, String field) {
        return promoter().declaredSource(type, field);
    }

    @Override public domain.config.FieldSourceMapping declaredFallbackSource(
            String type, String field) {
        return promoter().declaredFallbackSource(type, field);
    }

    @Override public domain.datasource.api.SourceBinding declaredBinding(
            String type, String field, domain.datasource.api.SourceBindingSlot slot) {
        return promoter().declaredBinding(type, field, slot);
    }

    @Override public java.util.List<domain.config.TextSource> textSources() {
        return promoter().textSources();
    }

    @Override public java.util.List<domain.datasource.api.SourceBinding> declaredBindings(
            String type, String field,
            domain.datasource.api.SourceBindingSlot slot) {
        return promoter().declaredBindings(type, field, slot);
    }
}

package domain.curation;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.config.ConstructInventory;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceBindingSlot;
import domain.persistence.ProjectSaveGuard;
import domain.membership.CorroboratedMembership;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Manual curation persisted to a sidecar JSON beside the snapshot
 * ({@code <name>.curation.json}), so user-entered values re-apply automatically
 * whenever the base data is regenerated. Keyed by {@code qid} + field; a second
 * value for the same field replaces the first.
 */
public final class ManualCuration implements CorrectionSource {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final File file;
    private final ProjectSaveGuard saveGuard;
    private final List<Correction> entries = new ArrayList<>();
    private final List<FieldDeclaration> fieldDeclarations = new ArrayList<>();
    private final List<Merge> merges = new ArrayList<>();
    private final List<IdentityLink> identityLinks = new ArrayList<>();
    private final List<FieldSourceRecipe> sourceRecipes = new ArrayList<>();
    private final List<CuratedInstance> instances = new ArrayList<>();
    /** Unlike a snapshot, the sidecar can be saved independently of the construct manifest. */
    private Map<String, String> classDeclarations;

    public ManualCuration(File file) {
        this(file, null);
    }

    private ManualCuration(File file, ProjectSaveGuard saveGuard) {
        this.file = file;
        this.saveGuard = saveGuard;
    }

    /** The curation sidecar for a snapshot file: {@code <name>.curation.json} beside
     *  it, loaded (empty when the file doesn't exist yet). */
    public static ManualCuration forSnapshot(File snapshot) {
        return forSnapshot(snapshot, null);
    }

    public static ManualCuration forSnapshot(File snapshot, ProjectSaveGuard saveGuard) {
        return new ManualCuration(fileForSnapshot(snapshot), saveGuard).load();
    }

    public static File fileForSnapshot(File snapshot) {
        String base = snapshot.getName()
                .replaceFirst("\\.snapshot\\.json$", "")
                .replaceFirst("\\.json$", "");
        return new File(snapshot.getParentFile(), base + ".curation.json");
    }

    public ManualCuration load() {
        entries.clear();
        fieldDeclarations.clear();
        merges.clear();
        identityLinks.clear();
        sourceRecipes.clear();
        instances.clear();
        classDeclarations = null;
        if (file != null && file.isFile()) {
            try {
                Doc doc = readDoc();
                classDeclarations = doc.classDeclarations;
                if (doc.corrections != null) {
                    for (Entry e : doc.corrections) {
                        entries.add(new Correction(
                                e.type, e.qid, e.field, e.value, e.origin, e.valueKind,
                                e.policy, e.source, e.referenceType));
                    }
                }
                if (doc.fieldDefinitions != null) {
                    for (FieldEntry e : doc.fieldDefinitions) {
                        fieldDeclarations.add(new FieldDeclaration(
                                e.type, e.name, e.kind, e.valueKind, e.typeLabel,
                                e.reference, e.collection, e.targetType, e.structural,
                                e.minor, e.inline && !e.reference,
                                e.embedded || (e.inline && e.reference),
                                e.annotatedReference));
                    }
                }
                if (doc.merges != null) {
                    for (MergeEntry e : doc.merges) {
                        merges.add(new Merge(e.type, e.primary, e.duplicate,
                                e.fieldSource == null ? java.util.Map.of() : e.fieldSource,
                                e.origin));
                    }
                }
                if (doc.identityLinks != null) {
                    for (IdentityEntry e : doc.identityLinks) {
                        identityLinks.add(new IdentityLink(
                                e.type, e.targetId, e.sourceKind, e.sourceId,
                                e.recordUrl, e.canonicalName, e.origin, e.evidence));
                    }
                }
                if (doc.sourceRecipes != null) {
                    for (SourceRecipeEntry e : doc.sourceRecipes) {
                        try {
                            sourceRecipes.add(new FieldSourceRecipe(
                                    e.type, e.field, e.provider, e.parameters));
                        } catch (RuntimeException invalidRecipe) {
                            // One hand-edited/foreign recipe must not hide the valid
                            // corrections, identities and recipes beside it.
                            System.err.println("Ignoring invalid source recipe in " + file
                                    + ": " + invalidRecipe.getMessage());
                        }
                    }
                }
                if (doc.instances != null) {
                    for (InstanceEntry entry : doc.instances) {
                        instances.add(entry.value());
                    }
                }
            } catch (IOException unreadable) {
                // Missing is handled by the isFile guard. A present but unreadable
                // sidecar must not fail silently and masquerade as "no curation".
                System.err.println("Could not read curation sidecar " + file + ": "
                        + unreadable.getMessage());
            }
        }
        return this;
    }

    /** Present every typed entry under its declaration's current name, without writing on load. */
    public boolean projectClasses(ConstructInventory current, ConstructInventory snapshotInventory) {
        Map<String, String> renames = classDeclarations == null
                ? current.renamesSince(snapshotInventory) : current.classRenamesSince(classDeclarations);
        classDeclarations = current.classDeclarationIds();
        if (renames.isEmpty()) return false;
        UnaryOperator<String> name = old -> old == null ? null : renames.getOrDefault(old, old);
        boolean changed = project(entries, value -> value.renameClasses(name));
        changed |= project(fieldDeclarations, d -> new FieldDeclaration(name.apply(d.type()), d.name(),
                d.kind(), d.valueKind(), d.typeLabel(), d.reference(), d.collection(),
                name.apply(d.targetType()), d.structural(), d.minor(), d.inline(), d.embedded(),
                d.annotatedReference()));
        changed |= project(merges, m -> new Merge(name.apply(m.type()), m.primary(), m.duplicate(),
                m.fieldSource(), m.origin()));
        changed |= project(identityLinks, link -> new IdentityLink(name.apply(link.type()), link.targetId(),
                link.sourceKind(), link.sourceId(), link.recordUrl(), link.canonicalName(), link.origin(),
                link.evidence()));
        changed |= project(sourceRecipes, recipe -> {
            SourceBindingTarget target = recipe.binding().target();
            return new FieldSourceRecipe(new SourceBinding(new SourceBindingTarget(target.scope(),
                    name.apply(target.className()), target.fieldPath(), target.slot(), target.classDeclarationId(),
                    name.apply(target.contextClassName()), target.contextFieldPath(),
                    target.contextClassDeclarationId()), recipe.recipe()));
        });
        changed |= project(instances, instance -> new CuratedInstance(name.apply(instance.type()), instance.id(),
                instance.displayName(), instance.fields().stream().map(field -> new CuratedInstance.FieldValue(
                        field.field(), field.value(), field.references().stream().map(ref ->
                                new CuratedInstance.Reference(name.apply(ref.type()), ref.id())).toList())).toList(),
                instance.source()));
        return changed;
    }

    private static <T> boolean project(List<T> values, UnaryOperator<T> projection) {
        boolean changed = false;
        for (int i = 0; i < values.size(); i++) {
            T previous = values.get(i);
            T next = projection.apply(previous);
            if (!previous.equals(next)) {
                values.set(i, next);
                changed = true;
            }
        }
        return changed;
    }

    public void save() throws IOException {
        saveWithReviewedAdmissions(List.of());
    }

    /** Save the working curation and newly accepted admissions in one replacement. */
    public void saveWithReviewedAdmissions(List<ReviewedAdmission> admissions) throws IOException {
        write(() -> {
            // These decisions are saved independently. A general curation save must
            // carry them forward, not replace them with its earlier working copy.
            Doc doc = new Doc();
            Doc saved = readDoc();
            doc.infoboxLinkDecisions = saved.infoboxLinkDecisions;
            doc.tableRowDecisions = saved.tableRowDecisions;
            doc.sourcedTableRecords = saved.sourcedTableRecords;
            doc.membershipReviewChoices = saved.membershipReviewChoices;
            doc.membershipSentenceLists = saved.membershipSentenceLists;
            doc.reviewedAdmissions = saved.reviewedAdmissions;
            recordReviewedAdmissions(doc, admissions);
            doc.membershipIdentityReviews = saved.membershipIdentityReviews;
            doc.classDeclarations = classDeclarations;
            for (Correction c : entries) doc.corrections.add(new Entry(c));
            for (FieldDeclaration field : fieldDeclarations) {
                doc.fieldDefinitions.add(new FieldEntry(field));
            }
            for (Merge m : merges) doc.merges.add(new MergeEntry(m));
            for (IdentityLink link : identityLinks) doc.identityLinks.add(new IdentityEntry(link));
            for (FieldSourceRecipe recipe : sourceRecipes) {
                doc.sourceRecipes.add(new SourceRecipeEntry(recipe));
            }
            for (CuratedInstance instance : instances) doc.instances.add(new InstanceEntry(instance));
            writeDoc(doc);
            return null;
        });
    }

    public List<InfoboxLinkDecision> infoboxLinkDecisions() throws IOException {
        var decisions = readDoc().infoboxLinkDecisions;
        return decisions == null ? List.of() : List.copyOf(decisions);
    }

    /** Save the explicit choice even if a subsequent question stops this Build. */
    public void saveInfoboxLinkDecision(InfoboxLinkDecision decision) throws IOException {
        write(() -> {
            Doc doc = readDoc();
            var decisions = doc.infoboxLinkDecisions == null ? new ArrayList<InfoboxLinkDecision>()
                    : new ArrayList<>(doc.infoboxLinkDecisions);
            decisions.removeIf(previous -> previous.site().equals(decision.site()));
            decisions.add(decision);
            doc.infoboxLinkDecisions = decisions;
            writeDoc(doc);
            return null;
        });
    }

    /** Remove one saved Build choice, so the next Build asks about that link again. */
    public boolean forgetInfoboxLinkDecision(InfoboxLinkDecision.Site site) throws IOException {
        return write(() -> {
            Doc doc = readDoc();
            if (doc.infoboxLinkDecisions == null
                    || !doc.infoboxLinkDecisions.removeIf(previous -> previous.site().equals(site))) {
                return false;
            }
            writeDoc(doc);
            return true;
        });
    }

    public record TableRecords(List<TableRecordCuration.SourcedRecord> sourced,
                               List<TableRecordCuration.Decision> decisions) { }

    public TableRecords tableRecords() throws IOException {
        var doc = readDoc();
        return new TableRecords(List.copyOf(doc.sourcedTableRecords), List.copyOf(doc.tableRowDecisions));
    }

    public void saveTableRowDecision(TableRecordCuration.Decision decision) throws IOException {
        write(() -> {
            var doc = readDoc();
            doc.tableRowDecisions.removeIf(previous -> previous.site().equals(decision.site()));
            doc.tableRowDecisions.add(decision);
            writeDoc(doc);
            return null;
        });
    }

    private Doc readDoc() throws IOException {
        return file.isFile() ? MAPPER.readValue(file, Doc.class) : new Doc();
    }

    public List<CorroboratedMembership.ReviewChoice> membershipReviewChoices() throws IOException {
        return List.copyOf(readDoc().membershipReviewChoices);
    }

    public void saveMembershipReviewChoice(CorroboratedMembership.ReviewChoice decision) throws IOException {
        write(() -> {
            Doc doc = readDoc();
            doc.membershipReviewChoices.removeIf(previous -> previous.site().equals(decision.site()));
            doc.membershipReviewChoices.add(decision);
            writeDoc(doc);
            return null;
        });
    }

    public List<CorroboratedMembership.WikipediaSentenceList> membershipSentenceLists() throws IOException {
        return List.copyOf(readDoc().membershipSentenceLists);
    }

    public void saveMembershipSentenceList(CorroboratedMembership.WikipediaSentenceList sentence) throws IOException {
        write(() -> {
            Doc doc = readDoc();
            doc.membershipSentenceLists.removeIf(previous -> previous.site().equals(sentence.site()));
            doc.membershipSentenceLists.add(sentence);
            writeDoc(doc);
            return null;
        });
    }

    public List<ReviewedAdmission> reviewedAdmissions() throws IOException {
        return List.copyOf(readDoc().reviewedAdmissions);
    }

    public void saveReviewedAdmission(ReviewedAdmission admission) throws IOException {
        saveReviewedAdmissions(List.of(admission));
    }

    /** Record a review batch while preserving unrelated curation on disk. */
    public void saveReviewedAdmissions(List<ReviewedAdmission> admissions) throws IOException {
        if (admissions.isEmpty()) return;
        write(() -> {
            Doc doc = readDoc();
            recordReviewedAdmissions(doc, admissions);
            writeDoc(doc);
            return null;
        });
    }

    /** Save approvals only if their distinct identities still fit the class's population. */
    public void saveReviewedAdmissionsWithinLimit(String declaration, int limit,
            List<ReviewedAdmission> admissions) throws IOException {
        if (admissions.isEmpty()) return;
        write(() -> {
            Doc doc = readDoc();
            recordReviewedAdmissions(doc, admissions);
            long members = doc.reviewedAdmissions.stream()
                    .filter(row -> row.member().declaration().equals(declaration))
                    .map(row -> row.member().id()).distinct().count();
            if (members > limit) {
                throw new IllegalArgumentException("The selected approvals would reserve " + members
                        + " places in a population limited to " + limit + ".");
            }
            writeDoc(doc);
            return null;
        });
    }

    private static void recordReviewedAdmissions(Doc doc, List<ReviewedAdmission> admissions) {
        for (var admission : admissions) {
            doc.reviewedAdmissions.removeIf(admission::sameDecision);
            doc.reviewedAdmissions.add(admission);
        }
    }

    /**
     * Curation entries kept under one field of the given classes: corrections (including those on
     * paths below the field), field declarations and source recipes. A correction saved without a
     * class may belong to any of them, so it counts too.
     */
    public int entriesForField(java.util.Set<String> types, String field) {
        java.util.function.Predicate<String> onField = path -> path != null
                && (path.equals(field) || path.startsWith(field + "."));
        long count = corrections().stream().filter(entry -> (entry.type() == null || types.contains(entry.type()))
                && onField.test(entry.field())).count();
        count += fieldDeclarations().stream().filter(declaration -> types.contains(declaration.type())
                && field.equals(declaration.name())).count();
        count += sourceRecipes().stream().filter(recipe -> types.contains(recipe.type())
                && onField.test(recipe.field())).count();
        return (int) count;
    }

    public List<TableMembershipReview.Decision> membershipIdentityReviews() throws IOException {
        return List.copyOf(readDoc().membershipIdentityReviews);
    }

    /** Confirm a retained membership contribution without reapplying or replacing its value. */
    public void confirmMembershipIdentity(TableMembershipReview.Decision decision) throws IOException {
        write(() -> {
            Doc doc = readDoc();
            doc.membershipIdentityReviews.removeIf(previous -> previous.site().equals(decision.site())
                    && previous.member().equals(decision.member()));
            doc.membershipIdentityReviews.add(decision);
            writeDoc(doc);
            return null;
        });
    }

    private <T> T write(ProjectSaveGuard.Write<T> action) throws IOException {
        try {
            return saveGuard == null ? action.run() : saveGuard.write(action);
        } catch (IOException | RuntimeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IOException(exception);
        }
    }

    private void writeDoc(Doc doc) throws IOException {
        var directory = file.toPath().toAbsolutePath().getParent();
        Files.createDirectories(directory);
        var temporary = Files.createTempFile(directory, file.getName(), ".tmp");
        try {
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), doc);
            DomainStorage.replaceAtomically(temporary.toFile(), file);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Set (or replace) a manually curated value for one field of one instance. */
    public void put(String qid, String field, Object value) {
        put(qid, field, value, Correction.MANUAL);
    }

    /** As {@link #put(String, String, Object)} but with an explicit provenance — e.g.
     *  {@code "dbpedia"} for an accepted enrichment (fill-only precedence, so it never
     *  overrides real base data), vs {@link Correction#MANUAL} which overrides. */
    public void put(String qid, String field, Object value, String origin) {
        remove(qid, field);
        entries.add(new Correction(qid, field, value, origin));
    }

    /** Store a correction qualified by its owning domain type and declared value shape. */
    public void put(String type, String qid, String field, Object value,
                    String origin, String valueKind) {
        put(type, qid, field, value, origin, valueKind, null, null);
    }

    /** Store a typed field directive with independent replay policy and provenance. */
    public void put(String type, String qid, String field, Object value,
                    String origin, String valueKind, CorrectionPolicy policy,
                    ValueSource source) {
        put(type, qid, field, value, origin, valueKind, policy, source, "");
    }

    /** Store a typed field directive whose reference identity includes its class. */
    public void put(String type, String qid, String field, Object value,
                    String origin, String valueKind, CorrectionPolicy policy,
                    ValueSource source, String referenceType) {
        Correction incoming = new Correction(type, qid, field, value, origin, valueKind,
                policy, source, referenceType);
        entries.removeIf(incoming::replacesExisting);
        entries.add(incoming);
    }

    public void remove(String qid, String field) {
        entries.removeIf(c -> c.qid().equals(qid) && c.field().equals(field));
    }

    public void remove(String type, String qid, String field) {
        entries.removeIf(c -> java.util.Objects.equals(c.type(), type)
                && c.qid().equals(qid) && c.field().equals(field));
    }

    /** Restore an exact entry, used to roll back a failed sidecar save. */
    public void restore(Correction correction) {
        entries.removeIf(correction::sameStoredEntry);
        entries.add(correction);
    }

    /** Record (or replace) a manual merge of {@code duplicate} into {@code primary} with
     *  the approved per-field resolution; one merge per duplicate. */
    public void putMerge(String type, String primary, String duplicate,
                         java.util.Map<String, String> fieldSource) {
        merges.removeIf(m -> java.util.Objects.equals(m.type(), type)
                && m.duplicate().equals(duplicate));
        merges.add(new Merge(type, primary, duplicate, fieldSource, Merge.MANUAL));
        inheritIdentityOnMerge(type, primary, duplicate);
    }

    /** Put back the merges and identity links a failed save of staged merges changed. */
    void restoreMerges(List<Merge> previousMerges, List<IdentityLink> previousLinks) {
        merges.clear();
        merges.addAll(previousMerges);
        identityLinks.clear();
        identityLinks.addAll(previousLinks);
    }

    /** Record the approved merge and its identity transfer together. */
    public void saveMerge(Merge merge) throws IOException {
        var previousMerges = List.copyOf(merges);
        var previousLinks = List.copyOf(identityLinks);
        putMerge(merge.type(), merge.primary(), merge.duplicate(), merge.fieldSource());
        try {
            save();
        } catch (IOException | RuntimeException failure) {
            merges.clear();
            merges.addAll(previousMerges);
            identityLinks.clear();
            identityLinks.addAll(previousLinks);
            throw failure;
        }
    }

    /** A merge carries identity, because identity lives here (in the curation), not on
     *  the instance: the survivor keeps the primary's Wikidata identity, or inherits the
     *  secondary's when the primary had none; the secondary's link is always dropped, its
     *  instance being gone. So the resolved/unresolved lists follow the merge. */
    private void inheritIdentityOnMerge(String survivorType, String survivorId, String loserId) {
        IdentityLink survivorLink = wikidataLinkFor(survivorId);
        IdentityLink loserLink = wikidataLinkFor(loserId);
        if (survivorLink == null && loserLink != null) {
            putIdentityLink(new IdentityLink(
                    survivorType, survivorId, loserLink.sourceKind(), loserLink.sourceId(),
                    loserLink.recordUrl(), loserLink.canonicalName(), loserLink.origin(),
                    loserLink.evidence()));
        }
        if (loserLink != null) {
            removeIdentityLink(loserLink.type(), loserLink.targetId(), loserLink.sourceKind());
        }
    }

    /** The approved Wikidata identity link whose target is {@code id}, or null. Matched
     *  by target id (the instance key) so a type alias never hides it. */
    private IdentityLink wikidataLinkFor(String id) {
        return identityLinks.stream()
                .filter(link -> "Wikidata".equalsIgnoreCase(link.sourceKind()))
                .filter(link -> java.util.Objects.equals(link.targetId(), id))
                .findFirst().orElse(null);
    }

    public void removeMerge(String type, String duplicate) {
        merges.removeIf(m -> java.util.Objects.equals(m.type(), type)
                && m.duplicate().equals(duplicate));
    }

    public List<Merge> merges() {
        return List.copyOf(merges);
    }

    public void putFieldDeclaration(String type, objectview.field.FieldRef field) {
        fieldDeclarations.removeIf(existing ->
                java.util.Objects.equals(existing.type(), type)
                        && existing.name().equals(field.name()));
        fieldDeclarations.add(FieldDeclaration.from(type, field));
    }

    public void removeFieldDeclaration(String type, String name) {
        fieldDeclarations.removeIf(existing ->
                java.util.Objects.equals(existing.type(), type)
                        && existing.name().equals(name));
    }

    public List<FieldDeclaration> fieldDeclarations() {
        return List.copyOf(fieldDeclarations);
    }

    public void putSourceRecipe(FieldSourceRecipe recipe) {
        if (recipe == null) return;
        removeSourceBinding(recipe.binding().target());
        sourceRecipes.add(recipe);
    }

    /** Attach or replace a source through the shared datasource contract. */
    public void putSourceBinding(SourceBinding binding) {
        if (binding != null) putSourceRecipe(new FieldSourceRecipe(binding));
    }

    public void removeSourceRecipe(String type, String field, String provider) {
        removeSourceBinding(SourceBindingTarget.fieldValue(
                type, field, SourceBindingSlot.require(provider)));
    }

    public void removeSourceBinding(SourceBindingTarget target) {
        if (target != null) {
            sourceRecipes.removeIf(recipe -> recipe.binding().target().equals(target));
        }
    }

    public FieldSourceRecipe sourceRecipe(String type, String field, String provider) {
        SourceBinding binding = sourceBinding(
                SourceBindingTarget.fieldValue(
                        type, field, SourceBindingSlot.require(provider)));
        return binding == null ? null : new FieldSourceRecipe(binding);
    }

    public SourceBinding sourceBinding(SourceBindingTarget target) {
        if (target == null) return null;
        return sourceRecipes.stream()
                .map(FieldSourceRecipe::binding)
                .filter(binding -> binding.target().equals(target))
                .findFirst().orElse(null);
    }

    public List<FieldSourceRecipe> sourceRecipes() {
        return List.copyOf(sourceRecipes);
    }

    public List<SourceBinding> sourceBindings() {
        return sourceRecipes.stream().map(FieldSourceRecipe::binding).toList();
    }

    /** Add or replace one explicitly accepted source-derived instance. */
    public void putInstance(CuratedInstance instance) {
        if (instance == null) return;
        instances.removeIf(existing -> existing.type().equals(instance.type())
                && existing.id().equals(instance.id()));
        instances.add(instance);
    }

    public void removeInstance(String type, String id) {
        instances.removeIf(existing -> java.util.Objects.equals(type, existing.type())
                && java.util.Objects.equals(id, existing.id()));
    }

    public List<CuratedInstance> instances() {
        return List.copyOf(instances);
    }

    /** Record the approved identity for one source, replacing an earlier choice. */
    public void putIdentityLink(IdentityLink link) {
        removeIdentityLink(link.type(), link.targetId(), link.sourceKind());
        identityLinks.add(link);
    }

    public void removeIdentityLink(String type, String targetId, String sourceKind) {
        identityLinks.removeIf(link -> java.util.Objects.equals(link.type(), type)
                && link.targetId().equals(targetId)
                && java.util.Objects.equals(link.sourceKind(), sourceKind));
    }

    public List<IdentityLink> identityLinks() {
        return List.copyOf(identityLinks);
    }

    @Override
    public List<Correction> corrections() {
        return List.copyOf(entries);
    }

    public File file() {
        return file;
    }

    /** The on-disk shape — a plain POJO so JSON round-tripping doesn't depend on
     *  record-serialization support in the Jackson version. */
    static final class Doc {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public Map<String, String> classDeclarations;
        public List<Entry> corrections = new ArrayList<>();
        public List<FieldEntry> fieldDefinitions = new ArrayList<>();
        public List<MergeEntry> merges = new ArrayList<>();
        public List<IdentityEntry> identityLinks = new ArrayList<>();
        public List<SourceRecipeEntry> sourceRecipes = new ArrayList<>();
        public List<InstanceEntry> instances = new ArrayList<>();
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<InfoboxLinkDecision> infoboxLinkDecisions = new ArrayList<>();
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<TableRecordCuration.Decision> tableRowDecisions = new ArrayList<>();
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<TableRecordCuration.SourcedRecord> sourcedTableRecords = new ArrayList<>();
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<CorroboratedMembership.ReviewChoice> membershipReviewChoices = new ArrayList<>();
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<CorroboratedMembership.WikipediaSentenceList> membershipSentenceLists = new ArrayList<>();
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<ReviewedAdmission> reviewedAdmissions = new ArrayList<>();
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<TableMembershipReview.Decision> membershipIdentityReviews = new ArrayList<>();
    }

    static final class Entry {
        public String type;
        public String qid;
        public String field;
        public Object value;
        public String origin;
        public String valueKind;
        public CorrectionPolicy policy;
        public ValueSource source;
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public String referenceType;

        Entry() {}

        Entry(Correction c) {
            this.type = c.type();
            this.qid = c.qid();
            this.field = c.field();
            this.value = c.value();
            this.origin = c.origin();
            this.valueKind = c.valueKind();
            this.policy = c.policy();
            this.source = c.source();
            this.referenceType = c.referenceType().isEmpty() ? null : c.referenceType();
        }
    }

    static final class FieldEntry {
        public String type;
        public String name;
        public objectview.field.FieldKind kind;
        public objectview.field.FieldKind valueKind;
        public String typeLabel;
        public boolean reference;
        public boolean collection;
        public String targetType;
        public boolean structural;
        public boolean minor;
        public boolean inline;
        public boolean embedded;
        public boolean annotatedReference;

        FieldEntry() { }

        FieldEntry(FieldDeclaration field) {
            type = field.type();
            name = field.name();
            kind = field.kind();
            valueKind = field.valueKind();
            typeLabel = field.typeLabel();
            reference = field.reference();
            collection = field.collection();
            targetType = field.targetType();
            structural = field.structural();
            minor = field.minor();
            inline = field.inline();
            embedded = field.embedded();
            annotatedReference = field.annotatedReference();
        }
    }

    static final class MergeEntry {
        public String type;
        public String primary;
        public String duplicate;
        public java.util.Map<String, String> fieldSource;
        public String origin;

        MergeEntry() {}

        MergeEntry(Merge m) {
            this.type = m.type();
            this.primary = m.primary();
            this.duplicate = m.duplicate();
            this.fieldSource = m.fieldSource();
            this.origin = m.origin();
        }
    }

    static final class IdentityEntry {
        public String type;
        public String targetId;
        public String sourceKind;
        public String sourceId;
        public String recordUrl;
        public String canonicalName;
        public String origin;
        public java.util.List<domain.datasource.evidence.ExtractedClaim> evidence;

        IdentityEntry() { }

        IdentityEntry(IdentityLink link) {
            this.type = link.type();
            this.targetId = link.targetId();
            this.sourceKind = link.sourceKind();
            this.sourceId = link.sourceId();
            this.recordUrl = link.recordUrl();
            this.canonicalName = link.canonicalName();
            this.origin = link.origin();
            this.evidence = link.evidence();
        }
    }

    static final class SourceRecipeEntry {
        public String type;
        public String field;
        public String provider;
        public java.util.Map<String, String> parameters = new java.util.LinkedHashMap<>();

        SourceRecipeEntry() { }

        SourceRecipeEntry(FieldSourceRecipe recipe) {
            type = recipe.type();
            field = recipe.field();
            provider = recipe.provider();
            parameters = recipe.parameters();
        }
    }

    static final class InstanceEntry {
        public String type;
        public String id;
        public String displayName;
        public List<CuratedInstance.FieldValue> fields = new ArrayList<>();
        public ValueSource source;

        InstanceEntry() { }

        InstanceEntry(CuratedInstance instance) {
            type = instance.type();
            id = instance.id();
            displayName = instance.displayName();
            fields = instance.fields();
            source = instance.source();
        }

        CuratedInstance value() {
            return new CuratedInstance(type, id, displayName, fields, source);
        }
    }
}

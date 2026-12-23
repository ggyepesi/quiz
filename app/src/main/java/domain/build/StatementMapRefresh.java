package domain.build;

import dataset.DomainStorage;
import domain.compile.CompiledProjectModel;
import domain.compile.transform.ModelStatementReifications;
import domain.compile.transform.ModelStatementReifications.Reification;
import domain.compile.transform.ReferencedClassMembers;
import domain.compile.transform.ReferentClassStamp;
import domain.config.ConstructInventory;
import domain.config.DomainReference;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.StatementMapFields;
import domain.curation.ManualCuration;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceExecutionPlan.Field;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import process.PhaseExplanation;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** An explicit Enrich replacement of a statement map and its derived inverse. */
public final class StatementMapRefresh {
    private StatementMapRefresh() { }

    public record Selection(Field field, Reification recipe, List<SourceBinding> wikipediaLinks) { }

    public static List<Selection> available(GeneratedProjectModel model, CompiledProjectModel compiled) {
        var links = WikipediaBuildLinks.configured(model);
        return ModelStatementReifications.derive(compiled).stream()
                .filter(recipe -> recipe.maps() != null && !recipe.load().discoverSubjects())
                .map(recipe -> {
                    var subject = recipe.maps().subject();
                    var field = new Field(subject.className(), subject.fieldName());
                    return new Selection(field, recipe,
                            links.stream().filter(binding -> targets(binding, field)).toList());
                }).toList();
    }

    private static boolean targets(SourceBinding binding, Field field) {
        return binding.target().className().equals(field.className())
                && binding.target().fieldPath().equals(field.path());
    }

    public static PhaseExplanation.PhaseExample describe(GeneratedProjectModel model,
            CompiledProjectModel compiled, Selection selection, DomainStorage storage) {
        var source = compiled.findClass(selection.recipe().load().statementType()).orElseThrow().statementSource();
        var properties = source.propertyRoles().isEmpty() ? List.of(source.propertyPid())
                : source.propertyRoles().stream().map(role -> role.propertyPid()).distinct().toList();
        var reads = new ArrayList<String>();
        reads.add("Wikidata statements " + String.join(", ", properties));
        if (!source.excludedTypeQids().isEmpty()) {
            reads.add("Wikidata instance of (P31) on the referenced values");
        }
        selection.wikipediaLinks().forEach(binding -> reads.add(
                "Configured Wikipedia row " + WikipediaDatasourceProvider.infoboxRowLinks(binding)));
        var maps = selection.recipe().maps();
        var subject = maps.subject();
        var refs = new ArrayList<PhaseExplanation.ModelReference>();
        refs.add(PhaseExplanation.ModelReference.field(subject.className(), subject.fieldName()));
        var consequences = new ArrayList<String>();
        consequences.add("Replace " + subject.className() + "." + subject.fieldName());
        if (!source.excludedTypeQids().isEmpty()) {
            consequences.add("Exclude values with Wikidata type " + String.join(", ", source.excludedTypeQids()));
        }
        if (maps.localObjectMap().isPresent()) {
            var reverse = maps.localObjectMap().orElseThrow();
            consequences.add("Rebuild " + reverse.className() + "." + reverse.fieldName() + " backlinks");
            consequences.add("Remove unreferenced members of " + reverse.className()
                    + " that have no separate admission");
            refs.add(PhaseExplanation.ModelReference.field(reverse.className(), reverse.fieldName()));
        } else {
            var target = DomainReference.ofReferencedClass(model.findClass(subject.keyClassName()));
            consequences.add(foreignBacklink(model, subject, target, storage)
                    + " reads the saved forward map when the linked project reopens");
        }
        return new PhaseExplanation.PhaseExample(PhaseExplanation.ExampleKind.PLANNED,
                subject.className() + "." + subject.fieldName(),
                List.of("All loaded " + subject.className() + " instances"), reads, consequences, refs);
    }

    private static String foreignBacklink(GeneratedProjectModel model, StatementMapFields.End subject,
            DomainReference target, DomainStorage storage) {
        String fallback = "The " + subject.keyClassName() + " backlink";
        if (storage == null || !storage.modelFile(target.domainName()).isFile()) return fallback;
        try {
            var foreign = new GeneratedProjectModelStore().load(storage.modelFile(target.domainName()));
            var owner = foreign.findClass(target.className());
            if (owner == null) return fallback;
            for (var field : owner.fields()) {
                var source = StatementMapFields.savedSubject(foreign, owner, field);
                if (source != null && source.field().name().equals(subject.fieldName())) {
                    var address = DomainReference.ofReferencedClass(source.owner());
                    if (address.domainName().equalsIgnoreCase(model.name())
                            && address.className().equals(subject.className())) {
                        return target.domainName() + "." + target.className() + "." + field.name();
                    }
                }
            }
        } catch (IOException | IllegalArgumentException unavailable) {
            return fallback;
        }
        return fallback;
    }

    record Result(int fields, Set<String> targets, Map<String, Set<String>> admitted) {
        static final Result EMPTY = new Result(0, Set.of(), Map.of());

        void pruneUnreferenced(GeneratedProjectModel model, List<WikidataDynamicObject> pool, GenerationLog log) {
            if (targets.isEmpty()) return;
            var removed = ReferencedClassMembers.retainReachable(model, pool, admitted, targets);
            if (!removed.isEmpty()) {
                log.message("Removed " + removed.size() + " referenced-only instance(s) after refreshing their links: "
                        + removed.stream().map(WikidataDynamicObject::getDisplayName)
                                .collect(Collectors.joining(", ")));
            }
        }
    }

    static Result apply(GeneratedProjectModel model, CompiledProjectModel compiled,
            List<WikidataDynamicObject> pool, List<Field> fields, DomainStorage storage,
            QueryContext context, GenerationLog log) throws Exception {
        if (fields.isEmpty()) return Result.EMPTY;
        var selections = available(model, compiled).stream().filter(entry -> fields.contains(entry.field())).toList();
        if (selections.size() != fields.size()) {
            throw new IllegalArgumentException("Only a local statement map on the subject can refresh a relationship.");
        }
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()));
        curation.projectClasses(ConstructInventory.of(model), storage.savedInventory(model.name()));

        var obsolete = Collections.newSetFromMap(new IdentityHashMap<WikidataDynamicObject, Boolean>());
        var graph = WikidataObjectGraph.reachable(pool);
        for (var selection : selections) {
            var recipe = selection.recipe();
            var maps = recipe.maps();
            var subject = maps.subject();
            String detailsClass = recipe.load().statementType();
            for (var record : graph) {
                if (record.directClassNames().contains(detailsClass)) obsolete.add(record);
                clear(model, record, subject);
                maps.localObjectMap().ifPresent(end -> clear(model, record, end));
            }
        }
        pool.removeIf(obsolete::contains);
        var recipes = selections.stream().map(Selection::recipe).toList();
        var report = ModelStatementReifications.enrichWithReport(compiled, recipes, pool,
                WikidataAccess.sparql(context, Datasource.WIKIDATA), log, WikidataAccess.api(context),
                false, null, context.cancellation());
        context.cancellation().throwIfCancelled();
        var demoted = Collections.newSetFromMap(new IdentityHashMap<WikidataDynamicObject, Boolean>());
        var reified = ModelStatementReifications.reify(compiled, recipes, pool, log, demoted, null);
        pool.removeIf(demoted::contains);
        ReferentClassStamp.apply(model, reified);
        for (var record : graph) {
            for (var recipe : recipes) record.remove(recipe.load().statementField());
        }
        ReferencedClassMembers.include(model, pool);
        log.message(report.summary());
        var bindings = selections.stream().flatMap(selection -> selection.wikipediaLinks().stream()).toList();
        if (!bindings.isEmpty()) {
            var result = WikipediaBuildLinks.apply(model, bindings, pool, curation,
                    context.with(WikipediaBuildLinks.Review.class, conflict -> WikipediaBuildLinks.Review.STOP),
                    log::message, ignored -> { }, new BuiltGroupMembership(model, log::message));
            if (result.state() != ProjectBuild.State.CURRENT) throw new IOException(result.summary());
            log.message(result.summary());
        }
        var targets = recipes.stream().flatMap(recipe -> recipe.maps().localObjectMap().stream())
                .map(StatementMapFields.End::className).collect(Collectors.toSet());
        var admitted = new LinkedHashMap<String, Set<String>>();
        if (!targets.isEmpty()) {
            var results = new GraphResults(model, storage);
            for (var graphClass : model.graphClasses()) {
                if (graphClass.graphSource() != null
                        && targets.contains(graphClass.graphSource().outputClassName())) {
                    results.restore(graphClass, log::message);
                }
            }
            results.pendingPopulationAdditions(List.of()).forEach(
                    (type, qids) -> admitted.put(type, new LinkedHashSet<>(qids)));
            for (var admission : curation.reviewedAdmissions()) {
                var declaration = model.findClassById(admission.member().declaration());
                if (declaration != null) {
                    admitted.computeIfAbsent(declaration.className(), ignored -> new LinkedHashSet<>())
                            .add(admission.member().id());
                }
            }
        }
        return new Result(selections.size(), targets, admitted);
    }

    private static void clear(GeneratedProjectModel model, WikidataDynamicObject record, StatementMapFields.End end) {
        if (record.directClassNames().stream().anyMatch(type -> model.isSameOrSubclass(type, end.className()))) {
            record.remove(end.fieldName());
        }
    }
}

package domain.build;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModel;
import domain.config.ModelSourceExecutionPlan;
import domain.curation.ManualCuration;
import domain.curation.TableRecordCuration.Action;
import domain.curation.TableRecordCuration.Decision;
import domain.datasource.Datasources;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation;
import domain.provenance.TableRowEvidence;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import work.CancellationToken;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Review uses saved table evidence and the same record links as field acquisition. */
public final class TableRowDecisions {
    private TableRowDecisions() { }

    public static void save(GeneratedProjectModel model, DomainStorage storage, ManualCuration curation,
            Decision decision) throws Exception {
        if (decision.action() == Action.REVIEW) {
            throw new IllegalArgumentException("Choose whether to accept or reject the row.");
        }
        var pool = new ArrayList<>(ProjectLoad.project(model, storage, storage.snapshotFile(model.name())).objects());
        var context = context(model, pool);
        var declarations = declarations(context);
        var existing = activeDecisions(curation);
        existing.remove(decision.site());
        replay(context, declarations, existing);
        for (var declaration : declarations) {
            for (var evidence : rows(declaration)) {
                if (!decision.matches(evidence)) continue;
                WikipediaTableReferenceFieldAcquisition.applyReview(declaration, evidence, decision, context, true);
                curation.saveTableRowDecision(decision);
                return;
            }
        }
        throw new IllegalStateException("The saved evidence has changed. Reopen table row review to see the current row.");
    }

    /** Apply saved choices to the inspection copy only. The returned records are visible roots. */
    public static List<WikidataDynamicObject> replay(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            ManualCuration curation) {
        if (pool.stream().noneMatch(WikidataDynamicObject::hasTableRowEvidence)) return List.of();
        try {
            var decisions = activeDecisions(curation);
            if (decisions.isEmpty()) return List.of();
            var context = context(model, pool);
            return replay(context, declarations(context), decisions);
        } catch (java.io.IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static Map<TableRowEvidence.Site, Decision> activeDecisions(ManualCuration curation)
            throws java.io.IOException {
        return curation.tableRecords().decisions().stream().filter(choice -> choice.action() != Action.REVIEW)
                .collect(Collectors.toMap(Decision::site, Function.identity(),
                        (first, last) -> last, java.util.LinkedHashMap::new));
    }

    private static List<WikidataDynamicObject> replay(ExternalSourceFamily.Context context,
            List<WikipediaTableReferenceFieldAcquisition.Declaration> declarations,
            Map<TableRowEvidence.Site, Decision> decisions) {
        var records = new ArrayList<WikidataDynamicObject>();
        for (var action : List.of(Action.REJECT, Action.ACCEPT)) {
            for (var declaration : declarations) {
                for (var evidence : rows(declaration)) {
                    var decision = decisions.get(evidence.site());
                    if (decision == null || decision.action() != action || !decision.matches(evidence)) continue;
                    var record = WikipediaTableReferenceFieldAcquisition.applyReview(
                            declaration, evidence, decision, context, false);
                    if (record != null) records.add(record);
                }
            }
        }
        return List.copyOf(records);
    }

    static ExternalSourceFamily.Context context(GeneratedProjectModel model, List<WikidataDynamicObject> pool) {
        return new ExternalSourceFamily.Context(model, pool, ModelSourceExecutionPlan.compileStored(model, Datasources.standard()),
                SourceRuntimeServices.empty(), GenerationLog.NOOP, new CancellationToken(), List.of());
    }

    static List<WikipediaTableReferenceFieldAcquisition.Declaration> declarations(ExternalSourceFamily.Context context) {
        return context.plan().steps(BindingScope.FIELD_VALUE).stream()
                .filter(step -> WikipediaTableReferenceFieldOperation.FAMILY.equals(step.prepared().familyId()))
                .map(step -> WikipediaTableReferenceFieldAcquisition.declaration(context, step))
                .filter(declaration -> declaration.map() != null && !declaration.spec().details().recordTables().isEmpty())
                .toList();
    }

    static List<TableRowEvidence> rows(WikipediaTableReferenceFieldAcquisition.Declaration declaration) {
        var field = declaration.field();
        var owner = declaration.map().keyClass().declarationId();
        return declaration.unread().stream()
                .flatMap(card -> card.tableRowEvidence().getOrDefault(field, List.of()).stream())
                .filter(evidence -> owner.equals(evidence.site().ownerDeclaration()))
                .distinct().toList();
    }
}

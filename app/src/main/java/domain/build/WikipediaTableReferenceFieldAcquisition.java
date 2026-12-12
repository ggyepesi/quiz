package domain.build;

import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.OwnedFieldSources;
import domain.datasource.SourceRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.schema.FieldType;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation.Spec;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation.Table;
import domain.datasource.wikipedia.WikipediaTableRows;
import domain.datasource.wikipedia.WikipediaTableRows.LinkedEntry;
import domain.enrichment.WikimediaEntityLookup;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import wikipedia.WikipediaArticleClient;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Fills reference collections on loaded instances from one shared Wikipedia table. */
record WikipediaTableReferenceFieldAcquisition(Function<Collection<String>, Query<Map<String, String>>> resolveTitles)
        implements ExternalSourceFamily {
    WikipediaTableReferenceFieldAcquisition() {
        this(new WikimediaEntityLookup()::qidsByWikipediaTitles);
    }

    @Override public String id() { return WikipediaTableReferenceFieldOperation.FAMILY; }
    @Override public String displayName() { return "Wikipedia — " + WikipediaTableReferenceFieldOperation.LABEL; }
    @Override public int summaryOrder() { return 17; }
    @Override public boolean configured(SourceExecutionPlan plan) { return plan != null && plan.acquires(id()); }
    @Override public Outcome empty() { return new Outcome(id(), 0, "0 table reference value(s)", summaryOrder()); }

    @Override public Outcome acquire(Context context) throws Exception {
        var declarations = context.plan().steps(BindingScope.FIELD_VALUE).stream()
                .filter(step -> id().equals(step.prepared().familyId()))
                .map(step -> declaration(context, step))
                .filter(declaration -> !declaration.unread().isEmpty())
                .collect(Collectors.groupingBy(declaration -> declaration.spec().table().article(),
                        LinkedHashMap::new, Collectors.toList()));
        var articles = context.services().find(WikipediaDatasourceProvider.ID, WikipediaArticleClient.Fetcher.class)
                .map(WikipediaArticleClient::new).orElseGet(WikipediaArticleClient::new);
        int filled = 0;
        List<String> failures = new ArrayList<>();
        for (var entry : declarations.entrySet()) {
            try {
                filled += acquireArticle(articles, entry.getKey(), entry.getValue(), context);
            } catch (CancellationException | InterruptedException cancelled) {
                throw cancelled;
            } catch (IOException failure) {
                context.cancellation().throwIfCancelled();
                context.log().message(failure.getMessage() + "\n");
                failures.add(failure.getMessage());
                entry.getValue().forEach(declaration -> declaration.unread().forEach(owner ->
                        owner.recordFieldAnswer(declaration.field(), false)));
            }
        }
        return new Outcome(id(), filled, filled + " table reference value(s)", summaryOrder(), failures);
    }

    private int acquireArticle(WikipediaArticleClient articles, String title, List<Declaration> declarations,
            Context context) throws Exception {
        context.cancellation().throwIfCancelled();
        var work = articles.structuredWork(title);
        var read = context.log().subqueryStarted("Read Wikipedia table from " + title, work.request());
        WikipediaArticle article;
        try {
            var result = work.execute();
            if (result.page() == null) throw new IOException("Could not read the Wikipedia article “" + title + "”"
                    + (result.failure().isBlank() ? "." : " · " + result.failure()));
            context.cancellation().throwIfCancelled();
            article = result.page().article().structuredArticle();
            read.done("Revision " + article.document().revision());
        } catch (CancellationException | InterruptedException cancelled) {
            read.cancelled("Stopped");
            throw cancelled;
        } catch (Exception failure) {
            read.failed(failure.getMessage());
            throw failure;
        }
        var rowsByTable = new LinkedHashMap<Table, List<Row>>();
        for (var declaration : declarations) {
            Table table = declaration.spec().table();
            if (!rowsByTable.containsKey(table)) rowsByTable.put(table, select(article, table));
            var spec = declaration.spec();
            if (!spec.markers().isEmpty() && rowsByTable.get(table).stream()
                    .flatMap(row -> row.entries().stream()).noneMatch(link -> spec.matches(link.text()))) {
                throw new IOException("None of the configured markers for " + declaration.field()
                        + " appear in “" + title + "” · " + table.section() + ".");
            }
        }
        var titles = rowsByTable.values().stream().flatMap(Collection::stream)
                .flatMap(row -> Stream.concat(Stream.of(row.owner()), row.entries().stream().map(LinkedEntry::title)))
                .distinct().toList();
        var qids = resolveTitles.apply(titles).execute(new QueryContext().withCancellation(context.cancellation()));
        if (qids.isEmpty()) throw new IOException("Could not identify any linked instances in “" + title + "”.");
        context.log().subquery("Match links in " + title,
                WikipediaCorrespondence.revisionUrl(article.document()),
                qids.size() + " of " + titles.size() + " article titles identified");
        int filled = 0;
        for (var declaration : declarations) {
            filled += apply(declaration, rowsByTable.get(declaration.spec().table()), qids, article, context);
        }
        return filled;
    }

    private static List<Row> select(WikipediaArticle article, Table table) throws IOException {
        var selection = WikipediaTableRows.select(article, table.section(), table.caption(), table.ownerColumn());
        var rows = new ArrayList<Row>();
        String header = table.valueColumn().replaceAll("\\s+", " ");
        boolean hasValueColumn = false;
        for (var row : selection.rows()) {
            var cells = row.cells().stream().filter(cell ->
                    cell.column().replaceAll("\\s+", " ").equalsIgnoreCase(header)).toList();
            if (cells.size() != 1) continue;
            hasValueColumn = true;
            if (!row.displayLinks().isEmpty()) rows.add(new Row(row.displayLinks().getFirst().targetTitle(),
                    WikipediaTableRows.linkedEntries(cells.getFirst())));
        }
        if (!hasValueColumn || rows.isEmpty()) throw new IOException(
                "Could not find rows with the configured instance and links columns in “"
                        + article.document().title() + "” · " + table.section() + ".");
        return rows;
    }

    private static int apply(Declaration declaration, List<Row> rows, Map<String, String> qids,
            WikipediaArticle article, Context context) {
        var candidates = new LinkedHashMap<String, WikidataDynamicObject>();
        Stream.concat(context.pool().stream(), context.dependencies().stream()).filter(value ->
                FieldSourceTargeting.applies(context.model(), value, declaration.referenceClass(), null))
                .forEach(value -> candidates.putIfAbsent(value.qid(), value));
        var pairs = new LinkedHashMap<Pair, Boolean>();
        for (var row : rows) {
            String owner = qids.get(row.owner());
            if (owner == null) continue;
            for (var entry : row.entries()) {
                String link = qids.get(entry.title());
                if (link != null && !owner.equals(link) && declaration.spec().marked(entry.text())) {
                    pairs.merge(new Pair(owner, link), declaration.spec().matches(entry.text()), Boolean::logicalOr);
                }
            }
        }
        var links = new LinkedHashMap<String, LinkedHashSet<WikidataDynamicObject>>();
        for (var relation : pairs.entrySet()) {
            Pair pair = relation.getKey();
            if (!relation.getValue()) continue;
            if (declaration.spec().reciprocal()) {
                if (!pairs.getOrDefault(new Pair(pair.link(), pair.owner()), true)) continue;
                add(links, pair.link(), candidates.get(pair.owner()));
            }
            add(links, pair.owner(), candidates.get(pair.link()));
        }
        int count = 0;
        String field = declaration.field();
        for (var owner : declaration.unread()) {
            context.cancellation().throwIfCancelled();
            owner.recordFieldAnswer(field, true);
            var values = links.get(owner.qid());
            if (values == null || values.isEmpty()) continue;
            owner.put(field, List.copyOf(values));
            var document = article.document();
            owner.recordFieldSource(field, new SourceRef(document.kind(), document.sourceId(),
                    WikipediaCorrespondence.revisionUrl(document), field,
                    declaration.spec().table().section() + " · " + declaration.spec().table().valueColumn(),
                    "linked table rows"), document);
            count += values.size();
        }
        return count;
    }

    private static void add(Map<String, LinkedHashSet<WikidataDynamicObject>> links, String owner,
            WikidataDynamicObject value) {
        if (value != null) links.computeIfAbsent(owner, ignored -> new LinkedHashSet<>()).add(value);
    }

    private static Declaration declaration(Context context, SourceExecutionPlan.Step step) {
        SourceBindingTarget target = step.target();
        var model = context.model();
        var owner = model.findClass(target.className());
        var field = OwnedFieldSources.declaredField(model, target.className(), target.fieldPath());
        var reference = field == null ? null : model.findClass(field.entityClassName());
        var spec = step.prepared().configuration(Spec.class);
        if (owner == null || reference == null || field.type() != FieldType.ENTITY
                || field.cardinality() != FieldCardinality.COLLECTION || spec.reciprocal() && reference != owner) {
            throw new IllegalArgumentException(target.className() + "." + target.fieldPath()
                    + " needs a collection of references"
                    + (spec.reciprocal() ? " to the same class to link in both directions." : "."));
        }
        var unread = context.pool().stream().filter(value -> value.get(field.name()) == null
                && FieldSourceTargeting.applies(model, value, owner, target)).toList();
        return new Declaration(field.name(), spec, reference, unread);
    }

    private record Declaration(String field, Spec spec, GeneratedClassModel referenceClass,
                               List<WikidataDynamicObject> unread) { }
    private record Row(String owner, List<LinkedEntry> entries) { }
    private record Pair(String owner, String link) { }
}

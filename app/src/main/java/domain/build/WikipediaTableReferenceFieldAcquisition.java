package domain.build;

import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.OwnedFieldSources;
import domain.config.TableReferenceMaps;
import domain.datasource.SourceRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.schema.FieldType;
import dataset.DomainStorage;
import domain.curation.ManualCuration;
import domain.curation.TableRecordCuration;
import domain.curation.TableRecordCuration.Decision;
import domain.curation.TableRecordCuration.Record;
import domain.provenance.TableRowEvidence;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaPairRecordTable;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation.Spec;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation.Table;
import domain.datasource.wikipedia.WikipediaTableRows;
import domain.datasource.wikipedia.WikipediaTableRows.LinkedEntry;
import domain.enrichment.WikimediaEntityLookup;
import domain.provenance.CitedText;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import wikipedia.WikipediaArticleClient;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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

/** Fills reference lists and maps on loaded instances from one shared Wikipedia table. */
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
        if (declarations.isEmpty()) return empty();
        var articles = context.services().find(WikipediaDatasourceProvider.ID, WikipediaArticleClient.Fetcher.class)
                .map(WikipediaArticleClient::new).orElseGet(WikipediaArticleClient::new);
        int filled = 0;
        var retainedArticles = new LinkedHashMap<ArticleVersion, WikipediaArticle>();
        var query = context.services().find(WikipediaDatasourceProvider.ID, QueryContext.class).orElse(null);
        var storage = query == null ? null : query.optional(DomainStorage.class);
        var curation = storage == null ? new ManualCuration.TableRecords(List.of(), List.of())
                : ManualCuration.forSnapshot(storage.snapshotFile(context.model().name())).tableRecords();
        List<String> failures = new ArrayList<>();
        for (var entry : declarations.entrySet()) {
            try {
                filled += acquireArticle(articles, entry.getKey(), entry.getValue(), retainedArticles, curation, context);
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

    private static WikipediaArticle readArticle(WikipediaArticleClient articles, ArticleVersion version,
            Context context) throws Exception {
        context.cancellation().throwIfCancelled();
        var work = articles.structuredWork(version.title(), version.revision());
        var read = context.log().subqueryStarted("Read Wikipedia table from " + version.title(), work.request());
        try {
            var result = work.execute();
            if (result.page() == null) throw new IOException("Could not read the Wikipedia article “" + version.title() + "”"
                    + (result.failure().isBlank() ? "." : " · " + result.failure()));
            context.cancellation().throwIfCancelled();
            var article = result.page().article().structuredArticle();
            if (!version.revision().isEmpty() && !version.revision().equals(article.document().revision())) {
                throw new IOException("Could not read revision " + version.revision() + " of “" + version.title() + "”.");
            }
            read.done("Revision " + article.document().revision());
            return article;
        } catch (CancellationException | InterruptedException cancelled) {
            read.cancelled("Stopped");
            throw cancelled;
        } catch (Exception failure) {
            read.failed(failure.getMessage());
            throw failure;
        }
    }

    private int acquireArticle(WikipediaArticleClient articles, String title, List<Declaration> declarations,
            Map<ArticleVersion, WikipediaArticle> retainedArticles, ManualCuration.TableRecords curation,
            Context context) throws Exception {
        var article = readArticle(articles, new ArticleVersion(title, ""), context);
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
        var records = new LinkedHashMap<Declaration, List<Record>>();
        for (var declaration : declarations) {
            if (declaration.map() != null) {
                records.put(declaration, acquireRecords(declaration, articles, retainedArticles, curation, context));
            }
        }
        for (var declaration : declarations) {
            filled += apply(declaration, rowsByTable.get(declaration.spec().table()), qids, article,
                    records.getOrDefault(declaration, List.of()), context);
        }
        return filled;
    }

    private static List<Row> select(WikipediaArticle article, Table table) throws IOException {
        var selection = WikipediaTableRows.select(article, table.section(), table.caption(), table.ownerColumn());
        var rows = new ArrayList<Row>();
        boolean hasValueColumn = false;
        for (var row : selection.rows()) {
            var cell = WikipediaTableRows.cell(row, table.valueColumn());
            if (cell == null) continue;
            hasValueColumn = true;
            if (!row.displayLinks().isEmpty()) rows.add(new Row(row.displayLinks().getFirst().targetTitle(),
                    WikipediaTableRows.linkedEntries(cell)));
        }
        if (!hasValueColumn || rows.isEmpty()) throw new IOException(
                "Could not find rows with the configured instance and links columns in “"
                        + article.document().title() + "” · " + table.section() + ".");
        return rows;
    }

    private List<Record> acquireRecords(Declaration declaration, WikipediaArticleClient client,
            Map<ArticleVersion, WikipediaArticle> retainedArticles, ManualCuration.TableRecords curation,
            Context context) throws Exception {
        var keys = loadedCards(context, declaration.map().keyClass());
        var values = loadedCards(context, declaration.map().linkedClass());
        var decisions = curation.decisions().stream().collect(Collectors.toMap(Decision::site, Function.identity()));
        var reviewedTables = new ArrayList<ClassifiedRows>();
        for (var spec : declaration.spec().details().recordTables()) {
            context.cancellation().throwIfCancelled();
            if (!keys.containsKey(spec.firstItem()) || !keys.containsKey(spec.secondItem())) continue;
            var version = new ArticleVersion(spec.article(), spec.revision());
            var article = retainedArticles.get(version);
            if (article == null) {
                article = readArticle(client, version, context);
                retainedArticles.put(version, article);
            }
            reviewedTables.add(readRecords(declaration, spec, article, values, decisions, context));
        }
        // The same Wikidata article can describe more than one structure, even across tables.
        var byIdentity = reviewedTables.stream().flatMap(table -> table.matches().stream())
                .collect(Collectors.groupingBy(match -> match.record().id(), LinkedHashMap::new, Collectors.toList()));
        var chosen = new LinkedHashSet<MatchedRow>();
        for (var group : byIdentity.values()) {
            var explicit = group.stream().filter(MatchedRow::explicit).toList();
            if (group.size() == 1) chosen.add(group.getFirst());
            else if (explicit.size() == 1) chosen.add(explicit.getFirst());
        }
        var records = new ArrayList<Record>();
        var reviews = new LinkedHashMap<String, List<TableRowEvidence>>();
        for (var table : reviewedTables) {
            var waiting = new ArrayList<>(table.reviews());
            var attached = table.matches().stream().filter(chosen::contains).map(MatchedRow::record).toList();
            table.matches().stream().filter(match -> !chosen.contains(match)).forEach(match ->
                    waiting.add(withReason(match.evidence(), "Multiple source rows use this record identity.")));
            records.addAll(attached);
            var retained = reviews.computeIfAbsent(table.owner(), ignored -> new ArrayList<>());
            retained.addAll(waiting);
            retained.addAll(table.decided());
            table.matches().stream().filter(match -> match.explicit() && chosen.contains(match))
                    .map(match -> match.evidence().withAppliedRecord(match.record().id())).forEach(retained::add);
            context.log().subquery("Read record table · " + table.section(), table.sourceUrl(),
                    table.count() + " rows read · " + attached.size() + " linked · " + waiting.size()
                            + " awaiting review (" + table.unresolvedEndpoints() + " with unresolved endpoints) · "
                            + table.rejected() + " rejected");
        }
        // Replace the previous evidence only after every configured table has been read successfully.
        declaration.unread().forEach(owner -> owner.tableRowEvidence(
                declaration.field(), reviews.getOrDefault(owner.qid(), List.of())));
        return withSourcedRecords(declaration, records, curation);
    }

    static List<Record> withSourcedRecords(Declaration declaration, List<Record> records,
            ManualCuration.TableRecords curation) {
        var ownerType = declaration.map().keyClass().declarationId();
        var result = new LinkedHashMap<String, Record>();
        records.forEach(record -> result.putIfAbsent(record.id(), record));
        curation.sourced().stream().filter(entry -> ownerType.equals(entry.ownerDeclaration())
                && declaration.field().equals(entry.field())).map(TableRecordCuration.SourcedRecord::record)
                .forEach(record -> result.put(record.id(), record));
        return List.copyOf(result.values());
    }

    private ClassifiedRows readRecords(Declaration declaration, WikipediaPairRecordTable spec,
            WikipediaArticle article, Map<String, WikidataDynamicObject> loaded, Map<TableRowEvidence.Site, Decision> decisions,
            Context context) throws Exception {
        var columns = new ArrayList<>(List.of(spec.firstColumn(), spec.secondColumn()));
        if (!spec.identityColumn().isBlank()) columns.add(spec.identityColumn());
        var selection = WikipediaTableRows.selectAll(article, spec.section(), spec.table(), spec.firstColumn(), columns);
        if (selection.matchingTables() == 0) {
            throw new IOException("Could not find the configured columns in “" + spec.article() + "” · " + spec.section() + ".");
        }
        var occurrences = new LinkedHashMap<String, Integer>();
        var rows = new ArrayList<RecordRow>();
        for (var row : selection.rows()) {
            int occurrence = occurrences.merge(WikipediaTableRows.rowKey(row), 1, Integer::sum);
            var first = WikipediaTableRows.cell(row, spec.firstColumn());
            var second = WikipediaTableRows.cell(row, spec.secondColumn());
            var identity = WikipediaTableRows.cell(row, spec.identityColumn());
            boolean named = identity != null && !identity.text().isBlank();
            String label = named ? identity.text().lines().findFirst().orElseThrow()
                    : cellLabel(first) + " – " + cellLabel(second);
            String fragment = named ? fragmentText(label)
                    : Stream.of(first, second).filter(java.util.Objects::nonNull).map(WikipediaTableReferenceFieldAcquisition::cellLabel)
                            .map(WikipediaTableReferenceFieldAcquisition::fragmentText).collect(Collectors.joining(","));
            String citation = rowCitation(article, spec.section(), fragment);
            String syntheticId = WikipediaTableRows.instanceId(declaration.map().keyClass().className(), spec.firstItem(),
                    declaration.field() + '\0' + spec.secondItem() + '\0' + spec.article(), row, occurrence);
            rows.add(new RecordRow(syntheticId, first, second, identity, label, citation));
        }
        var titles = rows.stream().flatMap(row -> Stream.of(row.first(), row.second(), row.identity())
                        .filter(java.util.Objects::nonNull))
                .flatMap(cell -> cell.links().stream()).map(WikipediaArticle.ArticleLink::targetTitle)
                .distinct().toList();
        var qids = titles.isEmpty() ? Map.<String, String>of()
                : resolveTitles.apply(titles).execute(new QueryContext().withCancellation(context.cancellation()));
        var owners = declaration.map().keyClass().declarationId();
        var matched = new ArrayList<MatchedRow>();
        var reviews = new ArrayList<TableRowEvidence>();
        var decided = new ArrayList<TableRowEvidence>();
        int rejected = 0;
        int unresolvedEndpoints = 0;
        for (var row : rows) {
            var first = links(row.first(), qids);
            var second = links(row.second(), qids);
            var identities = links(row.identity(), qids);
            String recordId = identities.size() == 1 ? identities.getFirst() : "";
            var evidence = new TableRowEvidence(new TableRowEvidence.Site(owners, declaration.field(), row.id()),
                    row.label(), "", row.citation(), recordId,
                    new TableRowEvidence.End(spec.firstItem(), cellLabel(row.first()), first),
                    new TableRowEvidence.End(spec.secondItem(), cellLabel(row.second()), second));
            var firstLoaded = first.stream().filter(loaded::containsKey).toList();
            var secondLoaded = second.stream().filter(loaded::containsKey).toList();
            boolean unresolved = firstLoaded.size() != 1 || secondLoaded.size() != 1;
            var previous = decisions.get(evidence.site());
            if (previous != null && previous.matches(evidence)) {
                if (previous.action() == TableRecordCuration.Action.REJECT) {
                    rejected++;
                    decided.add(evidence);
                } else if (previous.action() == TableRecordCuration.Action.ACCEPT
                        && loaded.containsKey(previous.firstValue()) && loaded.containsKey(previous.secondValue())) {
                    matched.add(new MatchedRow(evidence, reviewedRecord(evidence, previous), true));
                } else {
                    if (unresolved || previous.action() == TableRecordCuration.Action.ACCEPT) unresolvedEndpoints++;
                    reviews.add(withReason(evidence, previous.action() == TableRecordCuration.Action.REVIEW
                            ? previous.note() : "A previously accepted endpoint card is unavailable."));
                }
                continue;
            }
            if (unresolved) {
                unresolvedEndpoints++;
                reviews.add(withReason(evidence, "The table does not identify one loaded card at each endpoint."));
            } else if (identities.size() > 1 || row.identity() != null
                    && !row.identity().links().isEmpty() && identities.isEmpty()) {
                reviews.add(withReason(evidence, "The crossing’s Wikidata identity did not resolve uniquely."));
            } else {
                matched.add(new MatchedRow(evidence, record(spec, row, recordId.isEmpty() ? row.id() : recordId,
                        firstLoaded.getFirst(), secondLoaded.getFirst()), false));
            }
        }
        return new ClassifiedRows(spec.firstItem(), spec.section(), WikipediaCorrespondence.revisionUrl(article.document()),
                rows.size(), rejected, unresolvedEndpoints, matched, reviews, decided);
    }

    private static TableRowEvidence withReason(TableRowEvidence row, String reason) {
        return new TableRowEvidence(row.site(), row.caption(), reason, row.sourceUrl(), row.recordId(), row.first(), row.second());
    }

    static Record reviewedRecord(TableRowEvidence row, Decision decision) {
        String id = decision.useRecordId() ? row.recordId() : row.site().rowId();
        return new Record(id, row.first().ownerId(), decision.firstValue(),
                row.second().ownerId(), decision.secondValue(), row.caption(),
                List.of(new CitedText(row.caption(), "Wikipedia", row.sourceUrl(), "")));
    }

    private static Record record(WikipediaPairRecordTable spec, RecordRow row, String id, String first, String second) {
        return new Record(id, spec.firstItem(), first, spec.secondItem(), second, row.label(),
                List.of(new CitedText(row.label(), "Wikipedia · " + spec.section(), row.citation(), "")));
    }

    private static List<String> links(WikipediaTableRows.SelectedCell cell, Map<String, String> qids) {
        if (cell == null) return List.of();
        return cell.links().stream().map(link -> qids.get(link.targetTitle()))
                .filter(wikidata.WikidataIds::isQid).distinct().toList();
    }

    private static String cellLabel(WikipediaTableRows.SelectedCell cell) {
        if (cell == null || cell.text().isBlank()) return "(missing endpoint)";
        return cell.links().size() == 1 ? cell.links().getFirst().text().strip() : cell.text();
    }

    private static String fragmentText(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("-", "%2D");
    }

    private static String rowCitation(WikipediaArticle article, String section, String fragment) {
        var headings = section.split(">");
        return WikipediaCorrespondence.revisionUrl(article.document()) + "#"
                + URLEncoder.encode(headings[headings.length - 1].strip().replace(' ', '_'), StandardCharsets.UTF_8)
                + (fragment.isEmpty() ? "" : ":~:text=" + fragment);
    }

    private record ArticleVersion(String title, String revision) { }
    private record RecordRow(String id,
                             WikipediaTableRows.SelectedCell first, WikipediaTableRows.SelectedCell second,
                             WikipediaTableRows.SelectedCell identity, String label, String citation) { }

    private record ClassifiedRows(String owner, String section, String sourceUrl, int count, int rejected,
                                  int unresolvedEndpoints, List<MatchedRow> matches, List<TableRowEvidence> reviews,
                                  List<TableRowEvidence> decided) { }
    private record MatchedRow(TableRowEvidence evidence, Record record, boolean explicit) { }

    private static int apply(Declaration declaration, List<Row> rows, Map<String, String> qids,
            WikipediaArticle article, List<Record> records, Context context) {
        var candidates = loadedCards(context, declaration.referenceClass());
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
        var map = declaration.map();
        int count = 0;
        String field = declaration.field();
        for (var owner : declaration.unread()) {
            context.cancellation().throwIfCancelled();
            owner.recordFieldAnswer(field, true);
            var values = links.get(owner.qid());
            if (values == null || values.isEmpty()) {
                if (map != null) owner.remove(field);
                continue;
            }
            if (map == null) {
                owner.put(field, List.copyOf(values));
            } else {
                var entries = new LinkedHashMap<WikidataDynamicObject, WikidataDynamicObject>();
                for (var key : values) {
                    entries.put(key, inlineValue(map.detailsClass(), key.getDisplayName()));
                }
                owner.put(field, entries);
            }
            var document = article.document();
            owner.recordFieldSource(field, new SourceRef(document.kind(), document.sourceId(),
                    WikipediaCorrespondence.revisionUrl(document), field,
                    declaration.spec().table().section() + " · " + declaration.spec().table().valueColumn(),
                    "linked table rows"), document);
            count += values.size();
        }
        if (map != null) populateSharedRecords(declaration, records, context);
        return count;
    }

    /** Rebuilds the authored record links on the actual map entries, including saved maps. */
    static void populateSharedRecords(Declaration declaration, List<Record> configured, Context context) {
        var shape = declaration.map();
        var entries = mapEntries(declaration);
        entries.values().forEach(details -> details.forEach(value -> value.remove(shape.records())));
        if (configured.isEmpty()) return;
        var keys = loadedCards(context, shape.keyClass());
        var values = loadedCards(context, shape.linkedClass());
        var existing = new LinkedHashMap<String, WikidataDynamicObject>();
        for (var card : context.pool()) {
            if (shape.recordClass().className().equals(card.typeKey())) existing.put(card.getIdentifier(), card);
        }
        for (var row : configured) {
            context.cancellation().throwIfCancelled();
            var first = keys.get(row.firstItem());
            var second = keys.get(row.secondItem());
            var firstValue = values.get(row.firstValue());
            var secondValue = values.get(row.secondValue());
            var details = forPair(entries, row.firstItem(), row.secondItem());
            if (first == null || second == null || firstValue == null || secondValue == null || details.isEmpty()) {
                context.log().message(declaration.field() + " · record " + row.label()
                        + " needs a matching table link and both loaded values ("
                        + row.firstValue() + ", " + row.secondValue() + ").\n");
                continue;
            }
            var record = existing.get(row.id());
            if (record == null) {
                record = new WikidataDynamicObject(row.id(), row.label());
                record.type(shape.recordClass().className());
                existing.put(row.id(), record);
                context.pool().add(record);
            }
            fillRecord(shape, row, record, first, firstValue, second, secondValue);
            changeLinks(shape, details, null, record);
        }
    }

    /** Apply just the reviewed row, preserving the other shared records and the neighbour links. */
    static WikidataDynamicObject applyReview(Declaration declaration, TableRowEvidence evidence,
            Decision decision, Context context, boolean strict) {
        var shape = declaration.map();
        String firstId = evidence.first().ownerId();
        String secondId = evidence.second().ownerId();
        var entries = mapEntries(declaration);
        var details = forPair(entries, firstId, secondId);
        String oldId = evidence.appliedRecordId();
        if (decision.action() == TableRecordCuration.Action.REJECT) {
            if (oldId != null) {
                changeLinks(shape, details, oldId, null);
                removeOrphan(context, shape, oldId);
            }
            return null;
        }
        var keys = loadedCards(context, shape.keyClass());
        var values = loadedCards(context, shape.linkedClass());
        var firstValue = values.get(decision.firstValue());
        var secondValue = values.get(decision.secondValue());
        var first = keys.get(firstId);
        var second = keys.get(secondId);
        if (!entries.containsKey(new Pair(firstId, secondId)) || !entries.containsKey(new Pair(secondId, firstId))
                || first == null || second == null || firstValue == null || secondValue == null) {
            if (strict) throw new IllegalStateException("Both neighbour entries and both selected endpoint cards must be loaded.");
            return null;
        }
        var row = reviewedRecord(evidence, decision);
        var record = findRecord(context, shape, row.id());
        if (record != null && !row.id().equals(oldId)) {
            if (strict) throw new IllegalStateException("That record is already in use. Clear the Wikidata record choice to use this row’s own identity.");
            return null;
        }
        if (record == null) {
            record = new WikidataDynamicObject(row.id(), row.label());
            record.type(shape.recordClass().className());
            context.pool().add(record);
        }
        fillRecord(shape, row, record, first, firstValue, second, secondValue);
        changeLinks(shape, details, oldId, record);
        if (!row.id().equals(oldId)) removeOrphan(context, shape, oldId);
        return record;
    }

    private static WikidataDynamicObject findRecord(Context context, TableReferenceMaps.Shape shape, String id) {
        if (id == null) return null;
        return context.pool().stream().filter(card -> id.equals(card.getIdentifier())
                && shape.recordClass().className().equals(card.typeKey())).findFirst().orElse(null);
    }

    private static void removeOrphan(Context context, TableReferenceMaps.Shape shape, String id) {
        var record = findRecord(context, shape, id);
        if (record == null) return;
        var otherRoots = context.pool().stream().filter(card -> card != record).toList();
        if (domain.runtime.WikidataObjectGraph.reachable(otherRoots).stream().noneMatch(card -> card == record)) {
            context.pool().removeIf(card -> card == record);
        }
    }

    private static Map<Pair, List<WikidataDynamicObject>> mapEntries(Declaration declaration) {
        var entries = new LinkedHashMap<Pair, List<WikidataDynamicObject>>();
        for (var owner : declaration.unread()) {
            if (!(owner.get(declaration.field()) instanceof Map<?, ?> map)) continue;
            for (var entry : map.entrySet()) {
                if (entry.getKey() instanceof WikidataDynamicObject key
                        && entry.getValue() instanceof WikidataDynamicObject details) {
                    entries.computeIfAbsent(new Pair(owner.getIdentifier(), key.getIdentifier()), ignored -> new ArrayList<>())
                            .add(details);
                }
            }
        }
        return entries;
    }

    private static List<WikidataDynamicObject> forPair(Map<Pair, List<WikidataDynamicObject>> entries,
            String first, String second) {
        return Stream.concat(entries.getOrDefault(new Pair(first, second), List.of()).stream(),
                entries.getOrDefault(new Pair(second, first), List.of()).stream()).toList();
    }

    private static void changeLinks(TableReferenceMaps.Shape shape, List<WikidataDynamicObject> details,
            String removeId, WikidataDynamicObject record) {
        for (var value : details) {
            var links = new ArrayList<>();
            if (value.get(shape.records()) instanceof Collection<?> current) {
                current.stream().filter(link -> !(link instanceof WikidataDynamicObject card)
                        || !java.util.Objects.equals(card.getIdentifier(), removeId) && card != record).forEach(links::add);
            }
            if (record != null) links.add(record);
            if (links.isEmpty()) value.remove(shape.records());
            else value.put(shape.records(), List.copyOf(links));
        }
    }

    private static void fillRecord(TableReferenceMaps.Shape shape, Record row, WikidataDynamicObject record,
            WikidataDynamicObject first, WikidataDynamicObject firstValue,
            WikidataDynamicObject second, WikidataDynamicObject secondValue) {
        record.name(row.label());
        record.put(shape.endpoints(), List.of(endpoint(shape, first, firstValue), endpoint(shape, second, secondValue)));
        record.put(shape.evidence(), List.of(row.label()));
        record.citedText(shape.evidence(), row.citations());
    }

    private static WikidataDynamicObject endpoint(TableReferenceMaps.Shape shape,
            WikidataDynamicObject item, WikidataDynamicObject linkedValue) {
        var endpoint = inlineValue(shape.endpointClass(), linkedValue.getDisplayName());
        endpoint.put(shape.endpointItem(), item);
        endpoint.put(shape.endpointValue(), linkedValue);
        return endpoint;
    }

    static Map<String, WikidataDynamicObject> loadedCards(Context context, GeneratedClassModel type) {
        var cards = new LinkedHashMap<String, WikidataDynamicObject>();
        Stream.concat(context.pool().stream(), context.dependencies().stream())
                .filter(object -> !object.isValueObject() && !object.isPart()
                        && FieldSourceTargeting.applies(context.model(), object, type, null))
                .filter(object -> object.getIdentifier() != null && !object.getIdentifier().isBlank())
                .forEach(object -> cards.merge(object.getIdentifier(), object,
                        (first, next) -> !first.typeName().equals(type.className())
                                && next.typeName().equals(type.className()) ? next : first));
        return cards;
    }

    private static WikidataDynamicObject inlineValue(GeneratedClassModel type, String label) {
        var value = new WikidataDynamicObject(null, label);
        value.type(type.className());
        value.valueObject(true);
        return value;
    }

    private static void add(Map<String, LinkedHashSet<WikidataDynamicObject>> links, String owner,
            WikidataDynamicObject value) {
        if (value != null) links.computeIfAbsent(owner, ignored -> new LinkedHashSet<>()).add(value);
    }

    static Declaration declaration(Context context, SourceExecutionPlan.Step step) {
        SourceBindingTarget target = step.target();
        var model = context.model();
        var owner = model.findClass(target.className());
        var field = OwnedFieldSources.declaredField(model, target.className(), target.fieldPath());
        var spec = step.prepared().configuration(Spec.class);
        if (owner == null || field == null) {
            throw new IllegalArgumentException("Unknown table reference field " + target.description());
        }
        var map = field.cardinality() == FieldCardinality.MAP
                ? TableReferenceMaps.require(model, owner, field, spec.details(), spec.reciprocal()) : null;
        var reference = map == null ? model.findClass(field.entityClassName()) : map.keyClass();
        if (map == null && (reference == null || field.type() != FieldType.ENTITY
                || field.cardinality() != FieldCardinality.COLLECTION || spec.reciprocal() && reference != owner)) {
            throw new IllegalArgumentException(target.className() + "." + target.fieldPath()
                    + " needs a collection of references"
                    + (spec.reciprocal() ? " to the same class to link in both directions." : "."));
        }
        var unread = context.pool().stream().filter(value -> (map != null || value.get(field.name()) == null)
                && FieldSourceTargeting.applies(model, value, owner, target)).toList();
        return new Declaration(field.name(), spec, reference, map, unread);
    }

    record Declaration(String field, Spec spec, GeneratedClassModel referenceClass,
                       TableReferenceMaps.Shape map, List<WikidataDynamicObject> unread) { }
    private record Row(String owner, List<LinkedEntry> entries) { }
    private record Pair(String owner, String link) { }
}

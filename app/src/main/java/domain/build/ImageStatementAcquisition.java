package domain.build;

import domain.config.OwnedClassSemantics;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.commons.CommonsFileStatements;
import domain.datasource.commons.ImageStatementSources;
import domain.datasource.commons.ImageStatementSources.Spec;
import domain.datasource.commons.ImageStatementSources.Value;
import domain.datasource.SourceRef;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.provenance.CitedText;
import domain.provenance.WikidataStatementSource;
import domain.runtime.WikidataDynamicObject;
import objectview.media.MediaValue;
import wikidata.MonolingualTextCodec;
import wikidata.WikidataIds;
import wikidata.WikidataLanguageDefaults;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.ApiStatement;
import wikidata.api.WikidataApiClient.PartialStatements;
import wikidata.explore.CommonsMedia;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static domain.datasource.commons.ImageStatementSources.DEPICTS;
import static domain.datasource.commons.ImageStatementSources.INSCRIPTION;

/** Reads the file and the matching Wikidata item once per run, even when both fields are selected. */
final class ImageStatementAcquisition implements ExternalSourceFamily {
    @Override public String id() { return ImageStatementSources.FAMILY; }
    @Override public String displayName() { return "Wikidata and Commons image statements"; }
    @Override public int summaryOrder() { return 6; }
    @Override public boolean configured(SourceExecutionPlan plan) { return plan != null && plan.acquires(id()); }
    @Override public Outcome empty() { return new Outcome(id(), 0, "0 sourced image values", summaryOrder()); }

    @Override public Outcome acquire(Context context) throws Exception {
        List<Request> requests = requests(context);
        if (requests.isEmpty()) return empty();
        var api = context.services().require(WikidataDatasourceProvider.ID, WikidataApiClient.class);
        var commons = context.services().find(ImageStatementSources.ID, CommonsFileStatements.class)
                .orElseGet(CommonsFileStatements::new);

        var files = new LinkedHashSet<String>();
        var subjects = new LinkedHashSet<String>();
        var itemProperties = new LinkedHashSet<String>();
        var imageProperties = new LinkedHashSet<String>();
        var properties = new LinkedHashSet<String>();
        for (var request : requests) {
            if (request.files().isEmpty()) continue;
            files.addAll(request.files());
            if (WikidataIds.isQid(request.owner())) subjects.add(request.owner());
            itemProperties.add(request.spec().itemProperty());
            imageProperties.add(request.spec().imageProperty());
            properties.add(request.spec().value().property());
        }
        // Inscription may be attached to a Commons Depicts statement about a specific part.
        var commonsProperties = new LinkedHashSet<>(properties);
        if (properties.contains(INSCRIPTION)) commonsProperties.add(DEPICTS);

        var fileStatements = commons.load(files, commonsProperties, context.log(), context.cancellation());
        var links = read(api, subjects, itemProperties, context);
        var items = new LinkedHashSet<String>();
        for (var request : requests) {
            if (!request.files().isEmpty()) items.addAll(itemIds(request, links));
        }
        var detailProperties = new LinkedHashSet<>(imageProperties);
        detailProperties.addAll(properties);
        var descriptions = read(api, items, detailProperties, context);

        var unavailable = new LinkedHashSet<String>();
        var candidateValues = new LinkedHashMap<Request, List<Candidate>>();
        var depictions = new LinkedHashSet<String>();
        var unavailableSubjects = Set.copyOf(links.unavailableQids());
        var unavailableItems = Set.copyOf(descriptions.unavailableQids());
        for (var request : requests) {
            context.cancellation().throwIfCancelled();
            if (request.files().isEmpty()) {
                candidateValues.put(request, List.of());
                continue;
            }
            var itemIds = itemIds(request, links);
            if (!fileStatements.keySet().containsAll(request.files()) || unavailableSubjects.contains(request.owner())
                    || itemIds.stream().anyMatch(unavailableItems::contains)) {
                unavailable.addAll(request.files());
                request.part().recordFieldAnswer(request.field(), false);
                continue;
            }
            var candidates = new ArrayList<Candidate>();
            for (String file : request.files()) {
                commonsCandidates(file, fileStatements.get(file), request.spec().value(), candidates);
                for (String item : itemIds) {
                    wikidataCandidates(request.spec(), file, item, descriptions, candidates);
                }
            }
            candidateValues.put(request, candidates);
            if (request.spec().value() == Value.DEPICTED_OBJECTS) {
                candidates.stream().map(Candidate::value).forEach(depictions::add);
            }
        }

        WikidataApiClient.PartialEntities labels = depictions.isEmpty()
                ? new WikidataApiClient.PartialEntities(Map.of(), 0)
                : api.getEntityLabelsPartial(List.copyOf(depictions),
                        Set.of(WikidataLanguageDefaults.CODE, "mul"), context.log().batchSink());
        var unavailableLabels = Set.copyOf(labels.unavailableQids());
        var matched = new LinkedHashSet<String>();
        int count = 0;
        for (var entry : candidateValues.entrySet()) {
            context.cancellation().throwIfCancelled();
            var request = entry.getKey();
            boolean depicts = request.spec().value() == Value.DEPICTED_OBJECTS;
            if (depicts && entry.getValue().stream().map(Candidate::value).anyMatch(unavailableLabels::contains)) {
                unavailable.addAll(request.files());
                request.part().recordFieldAnswer(request.field(), false);
                continue;
            }

            var citations = new LinkedHashSet<CitedText>();
            for (var candidate : entry.getValue()) {
                String text = depicts ? label(labels, candidate.value()) : candidate.value();
                if (text.isBlank()) continue;
                String source = request.files().size() == 1
                        ? candidate.source() : candidate.source() + " · " + candidate.file();
                citations.add(new CitedText(text, source, candidate.url(), depicts ? "" : text));
                matched.add(candidate.file());
            }
            var values = citations.stream().map(CitedText::value).distinct().toList();
            var part = request.part();
            if (values.isEmpty()) part.remove(request.field());
            else part.put(request.field(), values);
            part.citedText(request.field(), List.copyOf(citations));
            if (!request.files().isEmpty()) {
                String file = request.files().getFirst();
                part.recordFieldSource(request.field(), new SourceRef("Wikimedia Commons", file,
                        CommonsMedia.filePageUrl(file), request.spec().value().property()));
            }
            part.recordFieldAnswer(request.field(), true);
            count += values.size();
        }
        String coverage = count + " sourced values for " + matched.size() + " of " + files.size() + " saved images";
        if (!unavailable.isEmpty()) {
            return new Outcome(id(), count, coverage, summaryOrder(), List.of(
                    "Could not finish reading image statements for " + String.join(", ", unavailable)
                            + ". Previous values were kept for the affected fields."));
        }
        return new Outcome(id(), count, coverage, summaryOrder());
    }

    private static String label(WikidataApiClient.PartialEntities labels, String qid) {
        var item = labels.entities().get(qid);
        return item == null || item.label().equals(qid) ? "" : item.label();
    }

    private static List<Request> requests(Context context) {
        var result = new ArrayList<Request>();
        for (var step : context.plan().steps(BindingScope.FIELD_VALUE)) {
            var spec = step.prepared().configuration(Spec.class);
            if (spec == null) continue;
            var target = step.target();
            var partClass = context.model().findClass(target.className());
            for (var part : context.pool()) {
                context.cancellation().throwIfCancelled();
                if (FieldSourceTargeting.applies(context.model(), part, partClass, target)
                        && part.get(OwnedClassSemantics.OWNER_FIELD) instanceof WikidataDynamicObject owner) {
                    result.add(new Request(part, target.fieldPath(), spec, owner.qid(), files(owner.get(spec.imageField()))));
                }
            }
        }
        return result;
    }

    private static PartialStatements read(WikidataApiClient api, Collection<String> qids,
            Collection<String> pids, Context context) throws Exception {
        if (qids.isEmpty()) return new PartialStatements(Map.of(), 0, List.of());
        return api.getStatementsByPropertyPartial(List.copyOf(qids), List.copyOf(pids), context.log().batchSink(),
                WikidataApiClient.StatementBatchCommitter.NONE, WikidataApiClient.StatementDetail.RANKED);
    }

    private static List<String> itemIds(Request request, PartialStatements links) {
        return statements(links, request.owner(), request.spec().itemProperty()).stream()
                .map(ApiStatement::value).filter(WikidataIds::isQid).distinct().toList();
    }

    private static List<ApiStatement> statements(PartialStatements read, String qid, String property) {
        return qid == null ? List.of() : read.statements().getOrDefault(property, Map.of()).getOrDefault(qid, List.of());
    }

    private static void commonsCandidates(String file, Map<String, List<ApiStatement>> claims, Value value,
            List<Candidate> out) {
        for (var statement : claims.getOrDefault(value.property(), List.of())) {
            add(out, file, value, statement.value(), statement.id(), false);
        }
        if (value == Value.INSCRIPTIONS) {
            for (var depiction : claims.getOrDefault(DEPICTS, List.of())) {
                for (String inscription : depiction.qualifier(INSCRIPTION)) {
                    add(out, file, value, inscription, depiction.id(), false);
                }
            }
        }
    }

    private static void wikidataCandidates(Spec spec, String file, String item, PartialStatements descriptions,
            List<Candidate> out) {
        var images = statements(descriptions, item, spec.imageProperty());
        var matching = images.stream().filter(image -> file.equals(fileName(image.value()))).toList();
        if (matching.isEmpty()) return;

        Value value = spec.value();
        if (value == Value.INSCRIPTIONS) {
            for (var image : matching) {
                for (String inscription : image.qualifier(INSCRIPTION)) {
                    add(out, file, value, inscription, image.id(), true);
                }
            }
        }
        // A shared item can describe more than one live image, including a reverse.
        // Its unqualified statements cannot be assigned to either side in that case.
        boolean competingImage = images.stream().anyMatch(image -> !image.value().isBlank()
                && !file.equals(fileName(image.value())) && image.qualifier("P582").isEmpty());
        if (!competingImage) {
            for (var statement : statements(descriptions, item, value.property())) {
                add(out, file, value, statement.value(), statement.id(), true);
            }
        }
    }

    private static void add(List<Candidate> out, String file, Value kind, String value,
            String statement, boolean wikidata) {
        if (statement.isBlank()) return;
        String text = kind == Value.DEPICTED_OBJECTS ? value : MonolingualTextCodec.text(value);
        if (text == null || text.isBlank() || "[novalue]".equals(text) || "[somevalue]".equals(text)
                || kind == Value.DEPICTED_OBJECTS && !WikidataIds.isQid(text)) return;
        out.add(new Candidate(file, text, wikidata ? "Wikidata statement" : "Commons statement",
                wikidata ? WikidataStatementSource.statementUrl(statement) : CommonsFileStatements.statementUrl(statement)));
    }

    private static List<String> files(Object value) {
        if (value == null) return List.of();
        Collection<?> images = value instanceof Collection<?> collection ? collection : List.of(value);
        return images.stream().filter(MediaValue.class::isInstance).map(MediaValue.class::cast)
                .map(MediaValue::mediaUrl).map(CommonsMedia::commonsFileName)
                .filter(name -> !name.isBlank()).distinct().toList();
    }

    private static String fileName(String value) { return value.replace('_', ' ').strip(); }

    private record Request(WikidataDynamicObject part, String field, Spec spec, String owner, List<String> files) { }
    private record Candidate(String file, String value, String source, String url) { }
}

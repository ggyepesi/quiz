package domain.build;

import domain.compile.transform.ModelInverts;
import domain.compile.transform.StatementMapValues;
import domain.config.Canonicalizer;
import domain.config.ClassKind;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.StatementFieldSemantics;
import domain.config.StatementMapFields;
import domain.config.StatementRelationships;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.schema.FieldType;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.enrichment.WikipediaLinkedReferenceResolver.Link;
import domain.enrichment.WikipediaLinkedReferenceResolver.Match;
import domain.runtime.WikidataDynamicObject;
import domain.provenance.QualifierSources;
import objectview.Viewable;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Projects the infobox's existing link resolution onto a configured statement and its two inverses. */
record InfoboxStatementLinks(GeneratedClassModel statement, StatementRelationships.Ends ends,
                             String qualifier, String qualifierProperty, String defaultValue,
                             Map<String, String> headings, StatementMapFields maps, boolean itemLabels) {
    record Qualified(Viewable target, String qualifierId) { }

    static InfoboxStatementLinks of(GeneratedProjectModel model, GeneratedFieldModel field, SourceBinding binding) {
        String qualifier = binding.recipe().parameter(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_FIELD);
        String id = binding.recipe().parameter(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_VALUE);
        String headingSettings = binding.recipe().parameter(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_HEADINGS);
        boolean fallback = WikipediaDatasourceProvider.fillsMissingInfoboxStatement(binding);
        boolean preferred = WikipediaDatasourceProvider.prefersInfoboxStatementMap(binding);
        boolean qualifies = !qualifier.isBlank() || !id.isBlank() || !headingSettings.isBlank();
        if (!fallback && !qualifies && !preferred) return null;
        var target = model.findClass(field.entityClassName());
        var production = field.mapping().productionKind();
        if (target == null || !target.reifiesStatements()
                || production != FieldProductionKind.INVERT && production != FieldProductionKind.STATEMENT_SUBJECT_MAP) {
            throw new IllegalArgumentException("The infobox relationship needs a statement list or a statement subject map.");
        }
        var maps = production == FieldProductionKind.STATEMENT_SUBJECT_MAP ? StatementMapFields.resolve(model, target) : null;
        if (preferred && (maps == null || maps.localObjectMap().isEmpty() || fallback
                || !WikipediaDatasourceProvider.authoritativeInfoboxOwnerQid(binding).isBlank()
                || Boolean.parseBoolean(binding.recipe().parameter(WikipediaDatasourceProvider.APPLY_INFOBOX_LINKS_DURING_BUILD))
                || WikipediaDatasourceProvider.infoboxOwnersForReview(binding).stream().anyMatch(qid -> !WikidataIds.isQid(qid)))) {
            throw new IllegalArgumentException("Preferring the infobox requires a local statement map and valid review "
                    + "owner QIDs. Choose one infobox replacement mode.");
        }
        var ends = maps == null ? StatementRelationships.ends(model, target) : null;
        if (ends != null && !ends.subject().statementField().name().equals(field.mapping().inverseField())) {
            throw new IllegalArgumentException("Use an inverse of the statement subject.");
        }
        if (fallback) {
            var object = maps == null ? ends.object().type() : model.findClass(maps.subject().keyClassName());
            if (qualifies || !WikipediaDatasourceProvider.authoritativeInfoboxOwnerQid(binding).isBlank()
                    || object == null || object.isReferenced() || object.classKind() != ClassKind.SOURCE) {
                throw new IllegalArgumentException("A missing relationship can be filled from a row that "
                        + "links to a local source class, without an owner replacement or a qualifier assignment.");
            }
            return new InfoboxStatementLinks(target, ends, "", "", "", Map.of(), maps, false);
        }
        if (!qualifies) return new InfoboxStatementLinks(target, ends, "", "", "", Map.of(), maps, false);
        var qualifierCardinality = maps == null ? FieldCardinality.SINGLE : FieldCardinality.COLLECTION;
        var qualifierField = target.fields().stream().filter(value -> value.name().equals(qualifier)
                && value.cardinality() == qualifierCardinality
                && (value.type() == FieldType.ENTITY && value.unclassedEntity()
                    || StatementFieldSemantics.readsQualifierItemLabels(target, value))).findFirst().orElse(null);
        if ((!id.isBlank() || !preferred) && !WikidataIds.isQid(id)
                || !preferred && WikipediaDatasourceProvider.infoboxOwnerScope(binding).isBlank()
                || qualifierField == null) {
            throw new IllegalArgumentException("An infobox qualifier needs an item-valued qualifier or its label as text, "
                    + "a value item, and one owner whose links the row replaces.");
        }
        var headings = new LinkedHashMap<String, String>();
        for (String line : headingSettings.split("[;\\r\\n]+")) {
            if (line.isBlank()) continue;
            int equals = line.lastIndexOf('=');
            String heading = equals < 0 ? "" : line.substring(0, equals).strip().toLowerCase(Locale.ROOT);
            String value = equals < 0 ? "" : line.substring(equals + 1).strip();
            if (heading.isEmpty() || !WikidataIds.isQid(value) || headings.putIfAbsent(heading, value) != null) {
                throw new IllegalArgumentException("Give each infobox heading one Wikidata item as heading=QID.");
            }
        }
        return new InfoboxStatementLinks(target, ends, qualifier, qualifierField.mapping().qualifierPid(),
                id, Map.copyOf(headings), maps, qualifierField.mapping().qualifierItemLabel());
    }

    GeneratedClassModel objectClass(GeneratedProjectModel model) {
        return maps == null ? ends.object().type() : model.findClass(maps.subject().keyClassName());
    }

    record RowMatches(List<Match> matches, String unresolvedText) { }

    private static final Pattern PARENTHETICAL_ANNOTATION = Pattern.compile("\\([^()]*\\)");
    private static final Pattern CITATION = Pattern.compile("\\[(?:[\\p{L}]+\\s+)?\\d+\\]|\\[[a-z]\\]");
    // A standalone footnoted catch-all points outside the explicitly named entries.
    private static final Pattern FOOTNOTED_CATCH_ALL = Pattern.compile(
            "(?m)^\\h*[Oo]ther\\h+[a-z]+s\\h*\\[note\\h+\\d+\\]\\h*$");
    private static final Pattern ROW_JOINERS = Pattern.compile("(?iu)\\b(?:and|or)\\b");

    /** Every name outside links, configured headings and annotations must resolve before replacement. */
    RowMatches matchRow(String text, List<WikipediaArticle.ArticleLink> links,
                        List<Match> linked, List<Object> current) {
        var matches = new ArrayList<>(linked);
        var remaining = new StringBuilder(text);
        // Keep the text offsets for each occurrence so its qualifier still comes from the original row.
        links.forEach(link -> mask(remaining, link.start(), link.end()));
        maskOccurrences(remaining, PARENTHETICAL_ANNOTATION);
        headings.keySet().forEach(heading -> maskOccurrences(remaining, literal(heading)));
        var names = current.stream().filter(Viewable.class::isInstance).map(Viewable.class::cast)
                .filter(value -> !value.getDisplayName().isBlank())
                .collect(Collectors.groupingBy(value -> value.getDisplayName().toLowerCase(Locale.ROOT)));
        var longestFirst = Comparator.<String>comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder());
        for (String name : names.keySet().stream().sorted(longestFirst).toList()) {
            if (names.get(name).size() != 1) continue;
            var target = names.get(name).getFirst();
            var occurrences = Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + Pattern.quote(name)
                    + "(?![\\p{L}\\p{N}])").matcher(remaining.toString());
            while (occurrences.find()) {
                int start = occurrences.start();
                int end = occurrences.end();
                matches.add(new Match(target, new Link(text.substring(start, end), "", start, end)));
                mask(remaining, start, end);
            }
        }
        maskOccurrences(remaining, FOOTNOTED_CATCH_ALL);
        maskOccurrences(remaining, CITATION);
        maskOccurrences(remaining, ROW_JOINERS);
        String unaccounted = remaining.toString().strip().replaceAll("\\s+", " ");
        String unresolvedText = unaccounted.codePoints().anyMatch(Character::isLetter) ? unaccounted : "";
        matches.sort(Comparator.comparingInt(match -> match.link().start()));
        return new RowMatches(List.copyOf(matches), unresolvedText);
    }

    private static Pattern literal(String text) {
        return Pattern.compile(Pattern.quote(text), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static void maskOccurrences(StringBuilder remaining, Pattern pattern) {
        var occurrences = pattern.matcher(remaining.toString());
        while (occurrences.find()) mask(remaining, occurrences.start(), occurrences.end());
    }

    private static void mask(StringBuilder remaining, int start, int end) {
        for (int index = Math.max(0, start); index < Math.min(end, remaining.length()); index++) {
            if (remaining.charAt(index) != '\n') remaining.setCharAt(index, ' ');
        }
    }

    List<Qualified> qualify(String text, List<Match> matches) {
        var markers = headings.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                heading -> literal(heading.getKey()),
                Map.Entry::getValue));
        var result = new ArrayList<Qualified>();
        for (var match : matches) {
            String value = defaultValue;
            int closest = -1;
            for (var marker : markers.entrySet()) {
                var heading = marker.getKey().matcher(text).region(0, match.link().start());
                while (heading.find()) {
                    if (heading.start() <= closest) continue;
                    closest = heading.start();
                    value = marker.getValue();
                }
            }
            var qualified = new Qualified(match.candidate(), value);
            if (!result.contains(qualified)) result.add(qualified);
        }
        return List.copyOf(result);
    }

    List<Object> objects(Collection<?> relationships) {
        if (maps != null) return new ArrayList<>(relationships);
        return relationships.stream().filter(WikidataDynamicObject.class::isInstance)
                .map(WikidataDynamicObject.class::cast)
                .map(value -> value.get(ends.object().statementField().name()))
                .filter(java.util.Objects::nonNull).toList();
    }

    void replace(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            WikidataDynamicObject owner, List<Object> previous, List<Qualified> objects,
            Map<String, String> labels, String row, String article) {
        if (maps != null) {
            replaceMap(pool, owner, objects, labels, row, article);
            return;
        }
        String subject = ends.subject().statementField().name();
        String object = ends.object().statementField().name();
        var records = new ArrayList<WikidataDynamicObject>();
        for (var link : objects) {
            var value = link.target();
            var fields = new LinkedHashMap<String, Viewable>();
            fields.put(subject, owner);
            fields.put(object, value);
            if (!qualifier.isBlank()) {
                fields.put(qualifier, qualifierValue(link, labels));
            }
            String id = Canonicalizer.identifier(statement.classKind(), statement.canonical(), fields::get,
                    "", owner.getIdentifier() + "$" + value.getIdentifier());
            var record = new WikidataDynamicObject(id,
                    Canonicalizer.displayName(statement.canonical(), fields::get, value.getDisplayName()));
            record.type(statement.className());
            fields.forEach(record::put);
            attachEvidence(record, link, source(row, article));
            records.add(record);
        }
        Set<Object> removed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        removed.addAll(previous);
        pool.removeIf(removed::contains);
        pool.addAll(records);
        ModelInverts.refreshFrom(model, pool, Set.of(new SourceExecutionPlan.Field(statement.className(), subject),
                new SourceExecutionPlan.Field(statement.className(), object)));
    }

    private void replaceMap(List<WikidataDynamicObject> pool, WikidataDynamicObject owner,
                            List<Qualified> links, Map<String, String> labels, String row, String article) {
        if (owner.get(maps.subject().fieldName()) instanceof Map<?, ?> existing) {
            var retained = links.stream().map(Qualified::target).collect(Collectors.toSet());
            var removed = existing.entrySet().stream().filter(entry -> !retained.contains(entry.getKey()))
                    .map(entry -> (WikidataDynamicObject) entry.getValue()).toList();
            StatementMapValues.unlink(pool, removed);
            pool.removeIf(removed::contains);
        }
        var evidence = source(row, article);
        for (var link : links) {
            var value = (WikidataDynamicObject) link.target();
            var current = owner.get(maps.subject().fieldName());
            var existing = current instanceof Map<?, ?> entries ? entries.get(value) : null;
            WikidataDynamicObject details;
            if (existing instanceof WikidataDynamicObject record) {
                details = record;
            } else {
                details = new WikidataDynamicObject(owner.getIdentifier() + "$" + value.getIdentifier(),
                        value.getDisplayName());
                details.type(statement.className());
                pool.add(details);
                StatementMapValues.put(maps, owner, value, details);
            }
            if (!qualifier.isBlank() && !link.qualifierId().isBlank()) {
                var qualifiers = new LinkedHashSet<>();
                if (details.get(qualifier) instanceof Collection<?> values) qualifiers.addAll(values);
                qualifiers.add(qualifierValue(link, labels));
                details.put(qualifier, new ArrayList<>(qualifiers));
            }
            attachEvidence(details, link, evidence);
            if (itemLabels) QualifierSources.projectItemLabels(details, qualifier, qualifierProperty);
        }
    }

    private void attachEvidence(WikidataDynamicObject record, Qualified link, PopulationSource source) {
        record.addPopulationSources(List.of(source));
        if (!qualifierProperty.isBlank() && !link.qualifierId().isBlank()) {
            record.addQualifierSources(List.of(new QualifierSources.Assertion(
                    qualifierProperty, link.qualifierId(), source.id())));
        }
    }

    private static WikidataDynamicObject qualifierValue(Qualified link, Map<String, String> labels) {
        return new WikidataDynamicObject(link.qualifierId(), labels.getOrDefault(link.qualifierId(), link.qualifierId()));
    }

    private static PopulationSource source(String row, String article) {
        return new PopulationSource("Wikipedia", article + "#" + row, "Wikipedia infobox — " + row, article);
    }
}

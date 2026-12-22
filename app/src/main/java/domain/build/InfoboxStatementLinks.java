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
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.enrichment.WikipediaLinkedReferenceResolver.Match;
import domain.runtime.WikidataDynamicObject;
import domain.provenance.QualifierSources;
import objectview.Viewable;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
        boolean qualifies = !qualifier.isBlank() || !id.isBlank() || !headingSettings.isBlank();
        if (!fallback && !qualifies) return null;
        var target = model.findClass(field.entityClassName());
        var production = field.mapping().productionKind();
        if (target == null || !target.reifiesStatements()
                || production != FieldProductionKind.INVERT && production != FieldProductionKind.STATEMENT_SUBJECT_MAP) {
            throw new IllegalArgumentException("The infobox relationship needs a statement list or a statement subject map.");
        }
        var maps = production == FieldProductionKind.STATEMENT_SUBJECT_MAP ? StatementMapFields.resolve(model, target) : null;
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
        var qualifierCardinality = maps == null ? FieldCardinality.SINGLE : FieldCardinality.COLLECTION;
        var qualifierField = target.fields().stream().filter(value -> value.name().equals(qualifier)
                && value.cardinality() == qualifierCardinality
                && (value.type() == FieldType.ENTITY && value.unclassedEntity()
                    || StatementFieldSemantics.readsQualifierItemLabels(target, value))).findFirst().orElse(null);
        if (!WikidataIds.isQid(id) || WikipediaDatasourceProvider.infoboxOwnerScope(binding).isBlank()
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

    List<Qualified> qualify(String text, List<Match> matches) {
        var markers = headings.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                heading -> java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(heading.getKey()),
                        java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE),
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
            if (!qualifier.isBlank()) {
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

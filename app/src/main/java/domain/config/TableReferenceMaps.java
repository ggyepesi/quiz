package domain.config;

import domain.datasource.schema.FieldType;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation.Details;

import java.util.ArrayList;
import java.util.List;

/** Resolves the destinations for shared records attached to links from a reference table. */
public final class TableReferenceMaps {
    private TableReferenceMaps() { }

    public record Shape(GeneratedClassModel keyClass, GeneratedClassModel detailsClass,
                        GeneratedClassModel recordClass, GeneratedClassModel endpointClass,
                        GeneratedClassModel linkedClass, String records, String endpoints,
                        String endpointItem, String endpointValue, String evidence) { }

    public static Shape require(GeneratedProjectModel project, GeneratedClassModel owner,
            GeneratedFieldModel field, Details details, boolean reciprocal) {
        if (field.type() != FieldType.ENTITY || field.cardinality() != FieldCardinality.MAP || details == null) {
            throw new IllegalArgumentException("Choose a typed map and configure the linked record fields.");
        }
        var keys = project.findClass(field.mapKeyClassName());
        var values = localSourceTarget(project, field);
        if (keys == null || values == null) {
            throw new IllegalArgumentException("Choose a key class and a local source class to hold the map details.");
        }
        if (owner == null || !keys.className().equals(owner.className())) {
            throw new IllegalArgumentException(reciprocal
                    ? "Use the owning class as the key class to link in both directions."
                    : "Use the owning class as the key class for both endpoints of a linked record.");
        }
        var item = details.endpointItem().split("\\.", -1);
        var value = details.endpointValue().split("\\.", -1);
        var evidence = details.recordSource().split("\\.", -1);
        if (item.length != 3 || value.length != 3 || evidence.length != 2
                || !item[0].equals(value[0]) || !item[0].equals(evidence[0])
                || !item[1].equals(value[1]) || item[2].equals(value[2])) {
            throw new IllegalArgumentException("Choose two distinct fields on the same endpoint and evidence on their shared record.");
        }
        var record = listTarget(project, declaredField(project, values, item[0]));
        var endpoint = listTarget(project, declaredField(project, record, item[1]));
        var itemClass = referenceTarget(project, declaredField(project, endpoint, item[2]));
        var linkedClass = referenceTarget(project, declaredField(project, endpoint, value[2]));
        if (record == null || !record.standaloneInstances() || endpoint == null
                || itemClass != keys || linkedClass == null) {
            throw new IllegalArgumentException("Choose a list of shared records with a list of endpoints. Each endpoint needs an item of the key class and one linked value.");
        }
        if (!textWithSources(declaredField(project, record, evidence[1]))) {
            throw new IllegalArgumentException("Choose a text list displayed With sources for the evidence.");
        }
        return new Shape(keys, values, record, endpoint, linkedClass, item[0], item[1], item[2], value[2], evidence[1]);
    }

    /** Shows only paths that can act as a destination of the requested kind. */
    public static List<String> outputPaths(GeneratedProjectModel project, GeneratedClassModel details, String parameter) {
        if (details == null) return List.of();
        var paths = new ArrayList<String>();
        for (var list : details.effectiveFields(project)) {
            var record = listTarget(project, list);
            if (record == null || !record.standaloneInstances()) continue;
            for (var field : record.effectiveFields(project)) {
                String path = list.name() + "." + field.name();
                if (parameter.equals(WikipediaTableReferenceFieldOperation.RECORD_SOURCE)) {
                    if (textWithSources(field)) paths.add(path);
                    continue;
                }
                var endpoint = listTarget(project, field);
                if (endpoint == null) continue;
                for (var endField : endpoint.effectiveFields(project)) {
                    if (referenceTarget(project, endField) != null) paths.add(path + "." + endField.name());
                }
            }
        }
        return List.copyOf(paths);
    }

    private static GeneratedFieldModel declaredField(GeneratedProjectModel project,
            GeneratedClassModel owner, String name) {
        return owner == null ? null : OwnedFieldSources.declaredField(project, owner.className(), name);
    }

    private static boolean textWithSources(GeneratedFieldModel field) {
        return field != null && FieldRenderMode.supportsTextSources(field.definition())
                && field.renderMode() == FieldRenderMode.WITH_SOURCES;
    }

    private static GeneratedClassModel listTarget(GeneratedProjectModel project, GeneratedFieldModel field) {
        return field != null && field.cardinality() == FieldCardinality.COLLECTION
                ? localSourceTarget(project, field) : null;
    }

    private static GeneratedClassModel referenceTarget(GeneratedProjectModel project, GeneratedFieldModel field) {
        return field != null && field.type() == FieldType.ENTITY && field.cardinality() == FieldCardinality.SINGLE
                ? project.resolveClass(field.entityDeclarationId(), field.entityClassName()) : null;
    }

    private static GeneratedClassModel localSourceTarget(GeneratedProjectModel project, GeneratedFieldModel field) {
        if (field.type() != FieldType.ENTITY) return null;
        var target = project.resolveClass(field.entityDeclarationId(), field.entityClassName());
        return target != null && !target.isImported() && target.classKind() == ClassKind.SOURCE ? target : null;
    }
}

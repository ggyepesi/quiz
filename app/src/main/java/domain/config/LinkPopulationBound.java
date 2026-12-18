package domain.config;

import domain.datasource.schema.FieldType;
import wikidata.WikidataIds;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Allowed QIDs for a cross-domain link, identified by the owning model's selection ID. */
public record LinkPopulationBound(String selectionId, String selectionName) {
    public LinkPopulationBound {
        selectionId = DeclarationIds.clean(selectionId);
        selectionName = DeclarationIds.clean(selectionName);
    }

    /** Read-only projection of a publication on a referenced class. */
    public record Publication(LinkPopulationBound bound, Set<String> qids) {
        public Publication {
            qids = Set.copyOf(qids);
        }

        static Publication of(PopulationSelection selection) {
            var bound = new LinkPopulationBound(selection.declarationId(), selection.name());
            return new Publication(bound, selection.instanceQids().stream()
                    .filter(WikidataIds::isQid).collect(Collectors.toSet()));
        }
    }

    public Publication resolve(GeneratedClassModel target) {
        if (target == null || selectionId.isBlank()) return null;
        return target.linkPublications().stream()
                .filter(published -> selectionId.equals(published.bound().selectionId()))
                .findFirst().orElse(null);
    }

    public static boolean supports(FieldDefinition field) {
        return field.type() == FieldType.ENTITY
                && DomainReference.of(field.entityClassName()).isPresent();
    }

    public static boolean configured(GeneratedProjectModel project) {
        return sites(project).findAny().isPresent();
    }

    /** Build readiness is independent of whether the project has anything saved locally. */
    public static List<String> unavailable(GeneratedProjectModel project) {
        return sites(project).flatMap(site -> {
            var field = site.field();
            var bound = field.linkPopulationBound();
            var target = DomainReference.of(field.entityClassName()).orElse(null);
            if (target == null || !supports(field.definition())) {
                return Stream.of(site.path() + " needs a class from another domain for its published population.");
            }
            var published = bound.resolve(project.findClass(field.entityClassName()));
            if (published != null && !published.qids().isEmpty()) return Stream.empty();
            String name = published == null ? bound.selectionName() : published.bound().selectionName();
            return Stream.of(site.path() + " needs the published population “" + name + "” from "
                    + target.domainName() + ". It is "
                    + (published == null ? "missing or for a different class." : "empty.")
                    + " Run and save Build in " + target.domainName() + " first.");
        }).toList();
    }

    private static Stream<Site> sites(GeneratedProjectModel project) {
        return project.classes().stream().filter(type -> !type.isReferenced())
                .flatMap(type -> sites(type.className(), type.fields()));
    }

    private static Stream<Site> sites(String owner, List<GeneratedFieldModel> fields) {
        return fields.stream().filter(java.util.Objects::nonNull).flatMap(field -> {
            String path = owner + "." + field.name();
            var here = field.linkPopulationBound() == null ? Stream.<Site>empty() : Stream.of(new Site(path, field));
            return Stream.concat(here, sites(path, field.fields()));
        });
    }

    private record Site(String path, GeneratedFieldModel field) { }
}

package domain.compile;

import domain.config.*;
import domain.datasource.wikidata.CatalogueReferenceFallback;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/**
 * Immutable runtime snapshot of {@link FieldSourceMapping}.
 */
public record CompiledFieldSource(
        String sourceQid,
        String sourceLabel,
        String propertyPid,
        String propertyLabel,
        AdditionalRelation additionalRelation,
        String qualifierPid,
        String qualifierLabel,
        QualifierDateMode qualifierDateMode,
        boolean qualifierItemLabel,
        wikidata.QualifierCondition qualifierCondition,
        String subjectField,
        String matchValueField,
        String matchRoleField,
        String inverseField,
        List<String> unionSourcePaths,
        FieldSourceMapping.UnionMemberFilter unionMemberFilter,
        MissingQualifierPolicy missingQualifierPolicy,
        domain.config.RoleKind roleKind,
        RuleDirection direction,
        boolean requireLabel,
        String labelLanguage,
        String valueLanguage,
        boolean requireSitelink,
        CatalogueReferenceFallback catalogueReferenceFallback,
        int limit,
        String rankBy,
        boolean rankDescending,
        FieldProductionKind productionKind,
        Set<String> allowedQids,
        Set<String> excludedQids,
        Set<String> additionalTypeQids,
        Set<String> allowedTypeQids,
        boolean includeRelatedSubclasses,
        List<RelatedRankCriterion> relatedRanking,
        List<ParentRankLimit> parentRankLimits,
        String additionalRankedCandidates,
        Map<String, FieldSourceMapping.StartingSubject> startingSubjects,
        Set<String> excludedTypeQids,
        FieldSourceType sourceType) {

    public CompiledFieldSource {
        sourceQid = clean(sourceQid);
        sourceLabel = clean(sourceLabel);
        propertyPid = clean(propertyPid);
        propertyLabel = clean(propertyLabel);
        qualifierPid = clean(qualifierPid);
        qualifierLabel = clean(qualifierLabel);
        qualifierDateMode = qualifierDateMode == null
                ? QualifierDateMode.YEAR : qualifierDateMode;
        subjectField = clean(subjectField);
        matchValueField = clean(matchValueField);
        matchRoleField = clean(matchRoleField);
        inverseField = clean(inverseField);
        unionSourcePaths = unionSourcePaths == null
                ? List.of()
                : unionSourcePaths.stream().map(CompiledFieldSource::clean)
                        .filter(value -> !value.isBlank()).distinct().toList();
        roleKind = roleKind == null
                ? domain.config.RoleKind.REFERENCE
                : roleKind;
        direction = direction == null ? RuleDirection.ITEM_TO_ROOT : direction;
        labelLanguage = clean(labelLanguage);
        if (labelLanguage.isBlank()) {
            labelLanguage = wikidata.WikidataLanguageDefaults.CODE;
        }
        valueLanguage = clean(valueLanguage);
        limit = Math.max(1, limit);
        rankBy = clean(rankBy);
        productionKind = productionKind == null
                ? FieldProductionKind.AUTO
                : productionKind;
        allowedQids = immutable(allowedQids);
        excludedQids = immutable(excludedQids);
        additionalTypeQids = immutable(additionalTypeQids);
        allowedTypeQids = immutable(allowedTypeQids);
        relatedRanking = relatedRanking == null ? List.of() : List.copyOf(relatedRanking);
        parentRankLimits = parentRankLimits == null ? List.of() : List.copyOf(parentRankLimits);
        additionalRankedCandidates = clean(additionalRankedCandidates);
        startingSubjects = startingSubjects == null ? null
                : Collections.unmodifiableMap(new LinkedHashMap<>(startingSubjects));
        excludedTypeQids = immutable(excludedTypeQids);
        sourceType = sourceType == null ? FieldSourceType.SPARQL : sourceType;
    }

    public boolean qualifier() {
        return qualifierPid.matches("(?i)P\\d+");
    }

    public String displayProperty() {
        return wikidata.LabelledId.display(propertyLabel, propertyPid);
    }

    public String displayQualifier() {
        return wikidata.LabelledId.display(qualifierLabel, qualifierPid);
    }

    public static CompiledFieldSource from(FieldSourceMapping mapping) {
        FieldSourceMapping source =
                mapping == null ? new FieldSourceMapping() : mapping;
        return new CompiledFieldSource(
                source.sourceQid(),
                source.sourceLabel(),
                source.propertyPid(),
                source.propertyLabel(),
                source.additionalRelation(),
                source.qualifierPid(),
                source.qualifierLabel(),
                source.qualifierDateMode(),
                source.qualifierItemLabel(),
                source.qualifierCondition(),
                source.subjectField(),
                source.matchValueField(),
                source.matchRoleField(),
                source.inverseField(),
                source.unionSourcePaths(),
                source.unionMemberFilter(),
                source.missingQualifierPolicy(),
                source.roleKind(),
                source.direction(),
                source.requireLabel(),
                source.labelLanguage(),
                source.valueLanguage(),
                source.requireSitelink(),
                source.catalogueReferenceFallback(),
                source.limit(),
                source.rankBy(),
                source.rankDescending(),
                source.productionKind(),
                source.allowedQids(),
                source.excludedQids(),
                source.additionalTypeQids(),
                source.allowedTypeQids(),
                source.includeRelatedSubclasses(),
                source.relatedRanking(),
                source.parentRankLimits(),
                source.additionalRankedCandidates(),
                source.startingSubjects(),
                source.excludedTypeQids(),
                source.sourceType());
    }

    private static Set<String> immutable(Set<String> values) {
        // Preserve insertion order (the editable model uses LinkedHashSet): the QID
        // sets become VALUES clauses, so their order must stay stable for
        // deterministic queries and for parity with the editable-model derivation.
        return values == null
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(values));
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}

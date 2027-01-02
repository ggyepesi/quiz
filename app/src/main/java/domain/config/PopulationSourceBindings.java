package domain.config;

import domain.datasource.api.SourceRecipe;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * The crossing between a class's authored population and the provider/operation binding
 * the datasource catalogue exposes.
 *
 * <p>The authored form is one value — {@link GeneratedClassModel#membership()} — so this
 * projects rather than reconciles. It used to translate three fields, and translating
 * back tore a list apart as first-and-rest: {@code assign} put the first QID in {@code
 * sourceQid} and the others in {@code additionalTypeQids}, a shape the value it came
 * from did not have. It also had to REFUSE a binding asking for subclass closure,
 * because the three fields could not persist one. A bound carries it.
 */
final class PopulationSourceBindings {

    private PopulationSourceBindings() { }

    /**
     * Whether this class declares the Wikidata relation query that a subclass
     * property/value condition can narrow.
     *
     * <p>This deliberately asks for the class's own catalogue binding. A referenced,
     * acquired, imported, locally classified or merely schema-bearing base does not
     * supply a relation query into which the subclass condition can be composed.</p>
     */
    static boolean hasNarrowableWikidataPopulation(GeneratedClassModel clazz) {
        if (clazz == null || clazz.isImported() || clazz.classKind() != ClassKind.SOURCE) {
            return false;
        }
        SourceRecipe declared = clazz.declaredPopulationSource();
        if (ConfiguredLookup.namesLookup(declared)) return true;
        SourceRecipe recipe = fromLegacy(clazz);
        return recipe != null
                && WikidataDatasourceProvider.ID.equals(recipe.providerId())
                && WikidataDatasourceProvider.STATEMENT_MEMBERSHIP.equals(
                        recipe.operationId());
    }

    static SourceRecipe effective(GeneratedClassModel clazz) {
        return effective(clazz, null);
    }

    static SourceRecipe effective(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        // A method binding owns the population. Read it before the class triple so a
        // triple written later cannot take over while the editor still reports the method.
        SourceRecipe declared = clazz == null ? null : clazz.declaredPopulationSource();
        if (ownsPopulation(declared)) {
            return declared;
        }
        SourceRecipe own = fromLegacy(clazz);
        if (own != null) return own;
        if (project != null && MembershipPattern.of(clazz, project).classifiedLocally()) {
            return null;
        }
        return project == null ? declared : fromLegacy(clazz, project);
    }

    static void assign(GeneratedClassModel clazz, SourceRecipe binding) {
        if (clazz == null) return;
        if (binding == null) {
            clearMembership(clazz);
            clazz.seedQids().clear();
            clazz.declaredPopulationSource(null);
            return;
        }
        if (clazz.ownedClass() || clazz.reifiesStatements()) {
            throw new IllegalStateException(
                    "Owned and statement classes cannot declare an independent population");
        }
        if (ownsPopulation(binding)) {
            clearReplacedMembership(clazz, binding);
            clazz.seedQids().clear();
            clazz.declaredPopulationSource(binding);
            return;
        }
        if (WikidataDatasourceProvider.SEED_LIST.equals(binding.operationId())) {
            clearMembership(clazz);
            clazz.seedQids().clear();
            for (String qid : binding.parameter("ids").split("[,\\s|]+")) {
                addQid(clazz.seedQids(), qid);
            }
            if (clazz.seedQids().isEmpty()) {
                throw new IllegalArgumentException("A seed-list binding requires QIDs");
            }
        } else if (WikidataDatasourceProvider.STATEMENT_MEMBERSHIP.equals(
                binding.operationId())) {
            String pid = clean(binding.parameter("property")).toUpperCase();
            List<String> values = new ArrayList<>();
            for (String qid : binding.parameter("values").split("[,\\s|]+")) {
                addQid(values, qid);
            }
            wikidata.QualifierCondition condition = wikidata.QualifierCondition.of(
                    clean(binding.parameter("conditionProperty")).toUpperCase(),
                    parseQids(binding.parameter("conditionValues")),
                    Boolean.parseBoolean(binding.parameter("conditionAbsent")));
            if (!WikidataIds.isPid(pid)
                    || (values.isEmpty() && condition == null)
                    || (condition != null && !condition.complete())) {
                throw new IllegalArgumentException(
                        "A statement-membership binding requires a PID and either value "
                                + "QIDs or a complete qualifier condition");
            }
            clazz.seedQids().clear();
            clazz.instanceMapping().sourceLabel("");
            clazz.instanceMapping().propertyLabel("");
            clazz.membership(EntityBound.qualifiedRelation(pid, values,
                    Boolean.parseBoolean(binding.parameter("includeSubclasses")), condition,
                    Boolean.parseBoolean(binding.parameter("fromValues"))));
        } else {
            throw new IllegalArgumentException(
                    "Unsupported Wikidata class-population operation: "
                            + binding.operationId());
        }
        clazz.declaredPopulationSource(fromLegacy(clazz));
    }

    static SourceRecipe fromLegacy(GeneratedClassModel clazz) {
        return fromLegacy(clazz, null);
    }

    /** Includes inherited membership; subclass discriminators remain separate rules. */
    static SourceRecipe fromLegacy(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (clazz == null || clazz.materializedByTransformation()
                || clazz.ownedClass() || clazz.reifiesStatements()) return null;
        EntityBound membership = project == null
                ? clazz.membership() : clazz.effectiveMembership(project);
        return recipe(clazz, membership);
    }

    static SourceRecipe fromNamedSelection(GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (clazz.isImported() || MembershipPattern.of(clazz, project).classifiedLocally()) return null;
        // The class that names the population acquires it. Its subclasses can be
        // classified from those instances without querying the same selection as their own.
        EntityBound bound = clazz.membership();
        if (bound.kind() != EntityBound.Kind.VOCABULARY) return null;
        EntityBound resolved = bound.resolved(project.resolveSelection(bound.selectionId(), bound.selectionName()));
        return resolved == bound ? null : recipe(clazz, resolved);
    }

    private static SourceRecipe recipe(GeneratedClassModel clazz, EntityBound membership) {
        String pid = clean(membership.relationPid()).toUpperCase();
        List<String> targets = new ArrayList<>();
        membership.qids().forEach(value -> addQid(targets, value));
        List<String> seeds = clazz.seedQids().stream().map(PopulationSourceBindings::clean)
                .map(String::toUpperCase).filter(WikidataIds::isQid).distinct().toList();

        // A bound AND seeds is an INTERSECTION — the seeds restrict the membership
        // ("the twelve Olympians, and only those that are gods"), which the rule tree
        // emits as the membership triple plus VALUES ?value. No catalogue operation can
        // say that: each maps to ONE PopulationRequest, RELATION or EXPLICIT. This used
        // to answer with the membership alone, silently dropping the restriction, and
        // assigning that answer back deleted the seeds. Naming a parameter for it would
        // only move the drop into the provider, which ignores what it does not read, so
        // this class has no catalogue binding until one can express the intersection.
        if (!targets.isEmpty() && !seeds.isEmpty()) {
            return null;
        }

        wikidata.QualifierCondition condition = membership.qualifierCondition();
        if (WikidataIds.isPid(pid) && (!targets.isEmpty() || condition != null)) {
            LinkedHashMap<String, String> parameters = new LinkedHashMap<>();
            parameters.put("property", pid);
            parameters.put("values", String.join(",", targets));
            parameters.put("includeSubclasses",
                    String.valueOf(membership.includeDescendants()));
            if (membership.fromValues()) parameters.put("fromValues", "true");
            if (condition != null) {
                if (condition.absent()) parameters.put("conditionAbsent", "true");
                parameters.put("conditionProperty", condition.qualifierPid());
                parameters.put("conditionValues", String.join(",", condition.allowedQids()));
            }
            return new SourceRecipe(WikidataDatasourceProvider.ID,
                    WikidataDatasourceProvider.STATEMENT_MEMBERSHIP, parameters);
        }
        // An explicit bound lists the members themselves, just like a seed-only
        // population. Use the same operation without copying them into seedQids.
        List<String> explicitMembers = membership.kind() == EntityBound.Kind.EXPLICIT
                ? targets : seeds;
        if (!explicitMembers.isEmpty()) {
            return new SourceRecipe(WikidataDatasourceProvider.ID,
                    WikidataDatasourceProvider.SEED_LIST,
                    java.util.Map.of("ids", String.join(",", explicitMembers)));
        }
        return null;
    }

    static void synchronize(GeneratedProjectModel model) {
        if (model == null) return;
        for (GeneratedClassModel clazz : model.classes()) {
            if (clazz == null) continue;
            SourceRecipe declared = clazz.declaredPopulationSource();
            if (ownsPopulation(declared)) {
                // The declared provider is the authored population. A stale legacy
                // membership can be introduced by an older editor or a partially
                // applied edit, but it must neither replace that source nor survive as
                // a second population decision in the saved model.
                clearReplacedMembership(clazz, declared);
                clazz.seedQids().clear();
                continue;
            }
            SourceRecipe derived = fromLegacy(clazz);
            if (derived != null) {
                clazz.declaredPopulationSource(derived);
            } else if (declared != null
                    && WikidataDatasourceProvider.ID.equals(declared.providerId())) {
                // A removed legacy Wikidata population must also retract its old
                // persisted projection; bindings owned by another provider survive.
                clazz.declaredPopulationSource(null);
            }
        }
    }

    /** Return from an alternative provider to the population authored in the class editor. */
    static void clearAlternative(GeneratedClassModel clazz) {
        if (clazz == null) return;
        SourceRecipe declared = clazz.declaredPopulationSource();
        if (ownsPopulation(declared)) {
            clazz.declaredPopulationSource(null);
        }
    }

    static boolean ownsPopulation(SourceRecipe recipe) {
        return recipe != null && (!WikidataDatasourceProvider.ID.equals(recipe.providerId())
                || ConfiguredLookup.namesLookup(recipe)
                || WikidataDatasourceProvider.STATEMENT_MEMBERSHIP.equals(recipe.operationId())
                        && !recipe.parameter(WikidataDatasourceProvider.MEMBERSHIP_TYPES).isBlank()
                || domain.datasource.wikidata.RankedCollectionPopulation.ID.equals(recipe.operationId()));
    }

    private static void clearReplacedMembership(GeneratedClassModel clazz, SourceRecipe recipe) {
        if (ConfiguredLookup.namesLookup(recipe)) {
            clazz.membership(EntityBound.unbounded());
        } else {
            clearMembership(clazz);
        }
    }

    private static void addQid(List<String> result, String value) {
        String qid = clean(value).toUpperCase();
        if (WikidataIds.isQid(qid) && !result.contains(qid)) result.add(qid);
    }

    private static List<String> parseQids(String text) {
        List<String> result = new ArrayList<>();
        if (text == null) return result;
        for (String value : text.split("[,\\s|]+")) addQid(result, value);
        return result;
    }

    private static void clearMembership(GeneratedClassModel clazz) {
        clazz.membership(EntityBound.unbounded());
        FieldSourceMapping mapping = clazz.instanceMapping();
        mapping.sourceLabel("");
        mapping.propertyLabel("");
        mapping.allowedTypeQids().clear();
        mapping.excludedTypeQids().clear();
    }

    private static String clean(String value) {
        if (value == null) return "";
        String clean = value.trim();
        int slash = clean.lastIndexOf('/');
        return slash < 0 ? clean : clean.substring(slash + 1);
    }
}

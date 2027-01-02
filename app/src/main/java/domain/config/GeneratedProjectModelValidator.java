package domain.config;

import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBinding;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation;

import objectview.field.TypedMapEntries;

import domain.datasource.Datasources;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.ClassPopulationOperation;
import domain.datasource.text.TextDatasourceProvider;
import domain.datasource.schema.FieldType;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Structural validation for the editable generated-project model.
 *
 * <p>This validator does not issue network requests and does not verify that a
 * Wikidata PID or QID actually exists. It verifies the relationships internal
 * to the model so malformed StatementClass configuration fails before SPARQL
 * generation or reification.</p>
 */
public final class GeneratedProjectModelValidator {

    private GeneratedProjectModelValidator() {
    }

    /** Errors introduced by an edit, so existing problems can be corrected one at a time. */
    public static List<Problem> introducedErrors(GeneratedProjectModel applied,
            GeneratedProjectModel candidate) {
        var problems = validate(candidate).errors();
        if (problems.isEmpty()) return problems;
        var existing = validate(applied).errors();
        return problems.stream().filter(problem -> !existing.contains(problem)).toList();
    }

    public static ValidationResult validate(GeneratedProjectModel project) {
        return validate(project, false);
    }

    private static ValidationResult validate(GeneratedProjectModel project, boolean acquiring) {
        List<Problem> problems = new ArrayList<>();

        if (project == null) {
            problems.add(Problem.error(
                    "",
                    "Project model is missing."));
            return new ValidationResult(problems);
        }

        validateUniqueClassNames(project, problems);
        validateUniqueDeclarationIds(project, problems);
        ConfigurationReferenceInventory references =
                ConfigurationReferenceInventory.of(project);
        validateSelectionsAndKindRules(project, problems);
        for (String id : project.populationInputIds()) {
            if (!(project.findSelectionById(id) instanceof PopulationSelection population)
                    || !population.isImported() || !population.publishesInstances(project)) {
                problems.add(Problem.error("Population inputs", "A population input must name an imported publication."));
            }
        }
        validateTextSources(project, problems);
        String pageMapProblem = project.pageMapProblem();
        if (!pageMapProblem.isEmpty()) problems.add(Problem.error("Page maps", pageMapProblem));
        String webPageSourceProblem = project.webPageSourceProblem();
        if (!webPageSourceProblem.isEmpty()) problems.add(Problem.error("Web page sources", webPageSourceProblem));
        validateGroupTemplates(project, problems);
        validateGroupedMaps(project, problems);
        validateTransformations(project, problems);
        validateTransformationBuildSteps(project, problems);
        validateImportedGraphInputs(project, problems);
        validateDependencyCycles(project, problems);
        FieldSourceBindings.datasourceConfigurationProblems(project).forEach(problem ->
                problems.add(Problem.error(problem.location(), problem.message())));
        var installed = domain.datasource.Datasources.standard();
        domain.datasource.api.DatasourceRegistry projectRegistry;
        try {
            projectRegistry = ModelSourceExecutionPlan.registryFor(project, installed);
        } catch (IllegalArgumentException invalid) {
            problems.add(Problem.error(project.name(), invalid.getMessage()));
            return new ValidationResult(problems);
        }
        for (DatasourceClass declaration : project.datasourceClasses()) {
            if (declaration.name().isBlank()
                    || declaration.methodIds().stream().distinct().count() != declaration.methodIds().size()) {
                problems.add(Problem.error(declaration.name(), "A datasource class needs a name and distinct methods."));
            }
            if (declaration.instanceFieldIds().stream().distinct().count() != declaration.instanceFieldIds().size()
                    || declaration.instanceFieldIds().size() != declaration.instanceFields(projectRegistry).size()) {
                problems.add(Problem.error(declaration.name(), "Choose distinct instance fields supplied by its factory methods."));
            }
            for (var method : declaration.methods()) {
                try {
                    if (method.resolve(projectRegistry, DatasourceOperation.class).methodDeclaration().isEmpty()) {
                        problems.add(Problem.error(declaration.name(), "Unknown datasource method " + method.reference() + "."));
                    }
                } catch (IllegalArgumentException | IllegalStateException invalid) {
                    problems.add(Problem.error(declaration.name() + "." + method, invalid.getMessage()));
                }
            }
        }
        FieldSourceCompatibility.placementProblems(project, projectRegistry).forEach(problem ->
                problems.add(Problem.error(problem.location(), problem.message())));
        // A warning, not an error: errors refuse Save model, and a half-finished edit
        // must stay savable. Generate refuses the same mismatch when it compiles the plan.
        FieldSourceCompatibility.problems(project, installed)
                .forEach(problem -> problems.add(
                        Problem.warning(problem.location(), problem.message())));

        for (GeneratedClassModel clazz : project.classes()) {
            // A class of another domain is validated where it is configured.
            if (clazz == null || clazz.isReferenced()) {
                continue;
            }

            validateClassReferences(project, clazz, references, acquiring, problems);
            for (var field : clazz.fields()) {
                if (!OnDemandFields.isOnDemand(field)) continue;
                try {
                    OnDemandFields.validate(project, clazz, field, OnDemandFields.binding(field), installed);
                } catch (IllegalArgumentException | IllegalStateException invalid) {
                    problems.add(Problem.error(clazz.className() + "." + field.name(), invalid.getMessage()));
                }
            }
            if (clazz.populationHierarchy() != null && !clazz.isImported()) {
                if (clazz.classKind() != ClassKind.SOURCE || clazz.materializedByTransformation()) {
                    problems.add(Problem.error(clazz.className(),
                            "A hierarchy scope requires a generated source class."));
                } else if (project.hierarchyUsesPopulation(clazz)) {
                    problems.add(Problem.error(clazz.className(),
                            "Configure one hierarchy scope for the population."));
                } else {
                    try {
                        clazz.populationHierarchy().configurationFor(project, clazz);
                    } catch (IllegalArgumentException invalid) {
                        problems.add(Problem.error(clazz.className(), invalid.getMessage()));
                    }
                }
            }
            if (!clazz.isImported() && !clazz.populationAncestorQids().isEmpty()
                    && clazz.populationHierarchy() == null && !project.hierarchyUsesPopulation(clazz)) {
                problems.add(Problem.error(clazz.className(),
                        "A hierarchy scope must use this population's ancestor QIDs."));
            }
            validateSubclassCondition(project, clazz, problems);
            validateOwnedClass(project, clazz, problems);
            validateOwnedComponentFields(project, clazz, problems);
            for (var field : clazz.fields()) {
                if (field == null) continue;
                if (field.mapping().productionKind() == FieldProductionKind.REFERENCE_PRESENT
                        && (field.type() != FieldType.BOOLEAN || field.cardinality() != FieldCardinality.SINGLE
                                || !ReferencePresenceField.sources(project, clazz).contains(field.mapping().presenceSourceField()))) {
                    problems.add(Problem.error(path(clazz, field),
                            "A reference flag is a single Boolean and needs a reference field on its class."));
                }
                if (PopulationRankField.isRank(field)) {
                    if (field.type() != FieldType.NUMBER || field.cardinality() != FieldCardinality.SINGLE) {
                        problems.add(Problem.error(path(clazz, field), "A class rank holds one number."));
                    }
                    if (!PopulationRankField.measures(project, clazz, field).contains(field.mapping().rankBy())) {
                        problems.add(Problem.error(path(clazz, field), "Choose a single numeric field to rank the class by."));
                    }
                }
                if (field.mapping().qualifierItemLabel() && !StatementFieldSemantics.readsQualifierItemLabels(clazz, field)) {
                    problems.add(Problem.error(path(clazz, field), "Reading item labels requires a list of text from a statement qualifier."));
                }
                if (TypedMapEntries.KEY.equals(field.name())) {
                    problems.add(Problem.error(path(clazz, field), "This field name is reserved for map keys."));
                }
                if (field.linkPopulationBound() != null
                        && (!LinkPopulationBound.supports(field.definition())
                                || field.linkPopulationBound().selectionId().isBlank())) {
                    problems.add(Problem.error(path(clazz, field),
                            "Choose a published population of this field's cross-domain target class."));
                }
                if (field.renderMode() == FieldRenderMode.WITH_SOURCES
                        && !FieldRenderMode.supportsTextSources(field.definition())
                        && !StatementFieldSemantics.isUnclassedEntityQualifierList(clazz, field)) {
                    problems.add(Problem.error(path(clazz, field),
                            "With sources is available for text lists and unclassed entity qualifier lists."));
                }
                var chart = field.collectionChart();
                if (chart == null) continue;
                String problem = chart.problem(field.definition(),
                        CollectionChart.memberFields(project, field.entityClassName()));
                if (problem != null) problems.add(Problem.error(path(clazz, field), problem));
            }
            validateInverseFields(project, clazz, problems);
            for (var field : clazz.fields()) {
                var kind = field.mapping().productionKind();
                var binding = FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
                if (WikipediaTableReferenceFieldOperation.readsReferences(binding)) {
                    validateTableReferenceShape(project, clazz, field, binding, problems);
                    continue;
                }
                if (field.cardinality() != FieldCardinality.MAP && !StatementMapFields.isMapProduction(kind)) continue;
                var details = project.resolveClass(field.entityDeclarationId(), field.entityClassName());
                if (field.cardinality() != FieldCardinality.MAP || field.type() != FieldType.ENTITY
                        || !StatementMapFields.isMapProduction(kind) || details == null) {
                    problems.add(Problem.error(path(clazz, field),
                            "Configure a statement and both reciprocal fields to produce a map."));
                } else if (!details.reifiesStatements()) {
                    try {
                        if (StatementMapFields.savedSubject(project, clazz, field) == null) {
                            problems.add(Problem.error(path(clazz, field), "Choose a statement for this map."));
                        }
                    } catch (IllegalArgumentException invalid) {
                        problems.add(Problem.error(path(clazz, field), invalid.getMessage()));
                    }
                }
            }
            validateUnionFields(project, clazz, problems);
            validateCanonical(project, clazz, problems);
            validateStatementSubjectFields(project, clazz, problems);
            validateValueLanguages(clazz, problems);
            for (var field : clazz.fields()) {
                if (field != null && field.edgeMembership() == EdgeMembershipMode.SELECTED_POPULATION
                        && (field.type() != FieldType.ENTITY
                        || EdgeMembershipMode.exactPopulation(project, field.entityClassName()).kind()
                                != EntityBound.Kind.EXPLICIT)) {
                    String target = field.entityClassName();
                    problems.add(Problem.error(path(clazz, field), target.isBlank()
                            ? "Choose an entity class with an exact selected population."
                            : "The selected target class " + target + " must have an exact selected population."));
                }
            }
            validateQualifierConditions(project, clazz, problems);
            validateRankedRelatedFields(project, clazz, problems);
            validateArticlePassageInstances(project, clazz, problems);
            validateArticleTableRowInstances(project, clazz, problems);
            validateTextPassageInstances(project, clazz, problems);
            validateWikipediaBuildLinkRecipes(clazz, problems);
            validateAggregateClass(project, clazz, problems);
            validateGraphClass(project, clazz, problems);
            validateGroupClass(project, clazz, problems);
            validateAlternativePopulationSource(project, clazz, problems);
            validateAdditionalPopulationSource(project, clazz, problems);
            validatePopulationAdmission(project, clazz, problems);
            if (clazz.reifiesStatements()) {
                validateStatementClass(
                        project,
                        clazz,
                        problems);
            }
        }

        return new ValidationResult(problems);
    }

    private static void validateTableReferenceShape(GeneratedProjectModel project, GeneratedClassModel owner,
            GeneratedFieldModel field, SourceBinding binding, List<Problem> problems) {
        try {
            var spec = new WikipediaTableReferenceFieldOperation().prepare(binding)
                    .configuration(WikipediaTableReferenceFieldOperation.Spec.class);
            if (field.cardinality() == FieldCardinality.MAP || spec.details() != null) {
                TableReferenceMaps.require(project, owner, field, spec.details(), spec.reciprocal());
            }
        } catch (IllegalArgumentException invalid) {
            problems.add(Problem.error(path(owner, field), invalid.getMessage()));
        }
    }

    private static void validatePopulationAdmission(GeneratedProjectModel project,
            GeneratedClassModel clazz, List<Problem> problems) {
        if (clazz.isImported()) return;
        var recipe = ClassSourceBindings.populationAdmission(clazz);
        if (recipe == null) return;
        try {
            var primary = clazz.populationSource();
            var mapping = clazz.effectiveInstanceMapping(project);
            if (clazz.classKind() != ClassKind.SOURCE || primary == null
                    || !WikidataDatasourceProvider.ID.equals(primary.providerId())
                    || !WikidataDatasourceProvider.STATEMENT_MEMBERSHIP.equals(primary.operationId())
                    || !FieldSourceMapping.RANK_BY_SITELINKS.equals(mapping.rankBy())) {
                throw new IllegalArgumentException("Admit only needs a Wikidata statement population ranked by sitelinks.");
            }
            var binding = new SourceBinding(SourceBindingTarget.populationAdmission(clazz.className()), recipe);
            var operation = ModelSourceExecutionPlan.resolve(project, binding, Datasources.standard());
            if (operation instanceof AcquiringClassPopulationOperation acquiring) {
                acquiring.acquisition(recipe);
            } else if (operation instanceof ClassPopulationOperation declared && declared.suppliesExplicitMembers()) {
                declared.selection(recipe);
            } else {
                throw new IllegalArgumentException("Choose a datasource that supplies candidate identities.");
            }
        } catch (IllegalArgumentException invalid) {
            problems.add(Problem.error(clazz.className() + " admit only", invalid.getMessage()));
        }
    }

    private static void validateAdditionalPopulationSource(GeneratedProjectModel project,
            GeneratedClassModel clazz, List<Problem> problems) {
        if (clazz.isImported()) return;
        for (var recipe : ClassSourceBindings.additionalPopulationSources(clazz)) {
            validateAdditionalPopulationRecipe(project, clazz, recipe, problems);
        }
    }

    private static void validateAdditionalPopulationRecipe(GeneratedProjectModel project,
            GeneratedClassModel clazz, SourceRecipe recipe, List<Problem> problems) {
        try {
            if (clazz.classKind() != ClassKind.SOURCE || clazz.materializedByTransformation()
                    || MembershipPattern.of(clazz, project).classifiedLocally()) {
                throw new IllegalArgumentException("Only a source class can find additional candidates.");
            }
            var binding = new SourceBinding(SourceBindingTarget.additionalClassPopulation(clazz.className()), recipe);
            var operation = ModelSourceExecutionPlan.resolve(project, binding, Datasources.standard());
            if (!ClassPopulationOperation.suppliesAdditionalCandidates(operation)) {
                throw new IllegalArgumentException("Choose a datasource that supplies additional candidate identities.");
            }
            if (operation instanceof domain.datasource.wikidata.CurrentReferencePopulation) {
                domain.datasource.wikidata.CurrentReferencePopulation.productionOrder(project, List.of(clazz));
            }
            if (operation instanceof AcquiringClassPopulationOperation acquiring) {
                acquiring.acquisition(recipe);
            } else {
                ((ClassPopulationOperation) operation).selection(recipe);
            }
        } catch (IllegalArgumentException invalid) {
            problems.add(Problem.error(clazz.className() + " additional candidates", invalid.getMessage()));
        }
    }

    private static void validateImportedGraphInputs(GeneratedProjectModel project, List<Problem> problems) {
        Set<String> graphs = new HashSet<>();
        for (var input : project.importedGraphInputs()) {
            var graph = project.findClassById(input.graphId());
            if (graph == null || !graph.isImported() || graph.graphSource() == null) {
                problems.add(Problem.error("Graph inputs", "Local inputs must name an imported graph."));
                continue;
            }
            if (!graphs.add(input.graphId())) {
                problems.add(Problem.error(graph.className(), "Set its local graph inputs only once."));
            }
            if (input.start() == null && input.filterUsingGraphId().isEmpty()) {
                problems.add(Problem.error(graph.className(), "Choose a local starting class or population."));
            }
            String problem = project.importedGraphInputProblem(graph.graphSource(), input);
            if (problem != null) problems.add(Problem.error(graph.className(), problem));
        }
    }

    private static void validateGroupClass(
            GeneratedProjectModel project,
            GeneratedClassModel clazz,
            List<Problem> problems) {
        for (var field : clazz.fields()) {
            if (field != null && field.corroboratedMembership()) {
                try {
                    CorroboratedMembershipInputs.resolve(project, clazz, field);
                } catch (IllegalArgumentException invalid) {
                    problems.add(Problem.error(clazz.className() + "." + field.name(), invalid.getMessage()));
                }
            }
        }
        // The template reports its own fields; only its generated groups are checked here.
        var template = GroupTemplate.forSource(project, clazz);
        var memberClass = template == null ? null : template.memberClass(project);
        if (memberClass == null) return;
        var groupIds = new java.util.HashSet<String>();
        var groupNames = new java.util.HashSet<String>();
        var ruleIds = new java.util.HashSet<String>();
        String memberClassName = memberClass.className();
        for (var rule : template.generatedGroups()) {
            var population = rule.population();
            var match = population.matching();
            String location = clazz.className() + " → " + rule.name();
            if (rule.id().isBlank() || !ruleIds.add(rule.id())) {
                problems.add(Problem.error(location, "Each generated group needs its own stored identity."));
            }
            if (rule.name().isBlank() || !groupNames.add(rule.name())) {
                problems.add(Problem.error(location, "Each generated group needs a distinct name."));
            }
            if (!rule.existingQid().isBlank() && (!wikidata.WikidataIds.isQid(rule.existingQid())
                    || !groupIds.add(rule.existingQid()))) {
                problems.add(Problem.error(location, "Each reused group item must be a distinct Wikidata item."));
            }
            if (!project.isSameOrSubclass(population.className(), memberClassName)) {
                problems.add(Problem.error(location,
                        "Choose a member class accepted by " + clazz.className() + "." + template.membersField() + "."));
            }
            if (match != null && match.kind() != EntityBound.Kind.EXPLICIT
                    && match.kind() != EntityBound.Kind.RELATION) {
                problems.add(Problem.error(location, "Choose explicit members or a Wikidata statement to match."));
            }
        }
    }

    private static void validateAlternativePopulationSource(GeneratedProjectModel project,
            GeneratedClassModel clazz, List<Problem> problems) {
        domain.datasource.api.SourceRecipe recipe =
                ClassSourceBindings.alternativePopulationSource(clazz);
        if (recipe == null) return;
        try {
            var binding = new SourceBinding(SourceBindingTarget.classPopulation(clazz.className()), recipe);
            var operation = ModelSourceExecutionPlan.resolve(project, binding, Datasources.standard());
            var prepared = operation.prepare(binding);
            if (prepared.execution()
                    != domain.datasource.api.PreparedSourceOperation.Execution.ACQUIRE) {
                problems.add(Problem.error(clazz.className(), prepared.description()));
            }
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            problems.add(Problem.error(clazz.className(), invalid.getMessage()));
        }
    }

    /**
     * Validates a project as something that is about to acquire instances. A reusable
     * model may leave acquisition decisions open, but a run must satisfy the same
     * acquisition rules as a domain.
     */
    public static ValidationResult validateForAcquisition(GeneratedProjectModel project) {
        if (project == null || project.acquiresInstances()) return validate(project, true);
        if (project.isStaticDatasource()) {
            return new ValidationResult(List.of(Problem.error(project.name(), "This static datasource uses saved records.")));
        }
        GeneratedProjectModel acquiring = project.copy();
        acquiring.projectKind(GeneratedProjectModel.ProjectKind.DOMAIN);
        return validate(acquiring, true);
    }

    /**
     * Every cycle in the class dependency graph, over the kinds that must not have one.
     *
     * <p>Three checks stood here — base, owned, aggregate — and each walked only its own
     * kind of edge. A cycle that ALTERNATES kinds, an aggregate grouped from a class
     * owned by that aggregate, was invisible to all three: the model validated and then
     * failed downstream at whichever walker was running. One walk over {@link
     * ClassDependencies} sees them all, and the message names the kinds on the cycle so a
     * modeller still knows whether to look at inheritance or at production.
     */
    private static void validateDependencyCycles(
            GeneratedProjectModel project, List<Problem> problems) {
        for (ClassDependencies.Cycle cycle : ClassDependencies.cycles(project)) {
            problems.add(Problem.error(cycle.classes().getFirst(),
                    "Class dependency cycle: " + cycle + "."));
        }
    }

    private static void validateUniqueDeclarationIds(
            GeneratedProjectModel project, List<Problem> problems) {
        Set<String> ids = new HashSet<>();
        for (GeneratedClassModel clazz : project.classes()) {
            if (clazz == null || clazz.declarationId().isBlank()) continue;
            if (!ids.add(clazz.declarationId())) {
                problems.add(Problem.error(clazz.className(),
                        "Declaration identity is also used by another class or selection: "
                                + clazz.declarationId()));
            }
        }
        for (Selection selection : project.selections()) {
            if (selection == null || selection.declarationId().isBlank()) continue;
            if (!ids.add(selection.declarationId())) {
                problems.add(Problem.error(selection.name(),
                        "Declaration identity is also used by another class or selection: "
                                + selection.declarationId()));
            }
        }
        for (TextSource text : project.textSources()) {
            if (text == null || text.declarationId().isBlank()) continue;
            if (!ids.add(text.declarationId())) {
                problems.add(Problem.error(text.name(),
                        "Declaration identity is also used by another declaration: "
                                + text.declarationId()));
            }
        }
        for (var template : project.groupTemplates()) {
            if (!template.id().isBlank() && !ids.add(template.id())) {
                problems.add(Problem.error(template.name(), "This identity is shared by another declaration."));
            }
        }
    }

    private static void validateGroupedMaps(GeneratedProjectModel project, List<Problem> problems) {
        var names = new HashSet<String>();
        for (var template : project.groupedMapTemplates()) {
            if (!names.add(template.name()) || template.keyClass(project, project).isEmpty()) {
                problems.add(Problem.error(template.name(), "Use a unique map template name and a group with a member class."));
            }
        }
        for (var use : project.groupedMapUses()) {
            var owner = use.owner(project);
            var input = use.input(project);
            if (owner == null || owner.isImported() || input == null) {
                problems.add(Problem.error(use.field(), "Choose a typed statement backlink on a class owned by this project."));
                continue;
            }
            boolean duplicate = project.groupedMapUses().stream().filter(other -> use.field().equals(other.field()))
                    .map(other -> other.owner(project)).filter(java.util.Objects::nonNull)
                    .filter(other -> project.isSameOrSubclass(owner.className(), other.className())).count() > 1;
            if (duplicate) {
                problems.add(Problem.error(owner.className() + "." + use.field(), "A map template already groups this backlink."));
            }
            if (project.name().equals(use.templateProject())) {
                var template = project.groupedMapTemplate(use.templateId());
                if (template == null || !project.isSameOrSubclass(input.mapKeyClassName(), template.keyClass(project, project))) {
                    problems.add(Problem.error(use.field(), "Choose a template whose group members match the map keys."));
                }
            }
        }
    }

    private static void validateGroupTemplates(GeneratedProjectModel project, List<Problem> problems) {
        Set<String> names = new HashSet<>();
        for (var template : project.groupTemplates()) {
            if (!names.add(template.name())) {
                problems.add(Problem.error(template.name(), "Each group template needs its own name."));
            }
            template.problems(project).forEach(message -> problems.add(Problem.error(template.name(), message)));
        }
        for (var clazz : project.classes()) {
            for (var field : clazz.fields()) {
                var location = clazz.className() + "." + field.name();
                String valueField = field.membershipValueField();
                boolean readsValues = !valueField.isEmpty();
                String mapField = field.membershipMapField();
                if (field.membershipTemplateId().isBlank()) {
                    if (readsValues || !mapField.isEmpty()) {
                        problems.add(Problem.error(location, "Choose a group template to supply the values."));
                    }
                    continue;
                }
                var template = project.findGroupTemplate(field.membershipTemplateId());
                if (template == null) {
                    problems.add(Problem.error(location, "Choose an existing group template."));
                } else if (mapField.isEmpty() && !template.acceptsMemberClass(project, clazz.className())) {
                    problems.add(Problem.error(location, "Choose a group template that accepts this class as a member."));
                } else if (!mapField.isEmpty() && template.membershipMapFields(project, clazz).stream()
                        .noneMatch(candidate -> candidate.name().equals(mapField))) {
                    problems.add(Problem.error(location, "Choose a map whose key class is a member of " + template.name() + "."));
                } else if (readsValues && !template.groupTextFields().contains(valueField)) {
                    problems.add(Problem.error(location, "Choose a configured group text field on " + template.name() + "."));
                }
                boolean validType = readsValues ? field.type() == FieldType.STRING && !field.unclassedEntity()
                        : field.type() == FieldType.ENTITY && field.unclassedEntity();
                if (!validType || field.cardinality() != FieldCardinality.COLLECTION
                        || !field.mapping().propertyPid().isBlank()
                        || (!readsValues && !field.sourceBindings().isEmpty())
                        || field.fallbackMapping() != null || field.wikipediaCategoryRule() != null) {
                    problems.add(Problem.error(location, readsValues
                            ? "Group values must be a collection of text values supplied by the template."
                            : "Group membership must be a collection of group references supplied by the template."));
                }
            }
        }
    }

    /** A text source is named once in its project and names its work and pages. */
    private static void validateTextSources(
            GeneratedProjectModel project, List<Problem> problems) {
        Set<String> names = new HashSet<>();
        for (TextSource text : project.textSources()) {
            if (text == null) continue;
            String where = "text source " + (text.name().isBlank() ? "(unnamed)" : text.name());
            if (text.name().isBlank()) {
                problems.add(Problem.error(where, "A text source needs a name."));
            } else if (!names.add(text.name().toLowerCase(java.util.Locale.ROOT))) {
                problems.add(Problem.error(where, "Another text source has the same name."));
            }
            if (!text.workProblem().isEmpty()) {
                problems.add(Problem.error(where, text.workProblem()));
            }
            if (!text.locatorProblem().isEmpty()) {
                problems.add(Problem.error(where, text.locatorProblem()));
            }
        }
    }

    /** The recipe's text sources exist here, and its fields have the shapes it writes. */
    private static void validateTextPassageInstances(
            GeneratedProjectModel project, GeneratedClassModel owner, List<Problem> problems) {
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null) continue;
            for (domain.datasource.api.SourceBinding binding : FieldSourceBindings.bindings(
                    field, domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE)) {
                if (!TextDatasourceProvider.textPassageInstanceOperation(binding)) continue;
                var spec = TextDatasourceProvider.textPassageInstances(binding);
                String where = path(owner, field);
                if (spec.textSources().isEmpty()) {
                    problems.add(Problem.error(where,
                            "Text passage instances name at least one text source."));
                }
                for (String id : spec.textSources()) {
                    var source = project.findTextSourceById(id);
                    if (source == null) {
                        problems.add(Problem.error(where, "Text source " + id
                                + " is not declared or imported by this project."));
                    } else if (source.retainedPassage() != null && !wikidata.WikidataIds.isQid(source.workQid())) {
                        problems.add(Problem.error(where, "Text source “" + source.name()
                                + "” is a cited passage without a Wikidata work. Read it directly in Discovery."));
                    }
                }
                if (field.type() != FieldType.ENTITY
                        || field.cardinality() != FieldCardinality.COLLECTION
                        || field.entityClassName().isBlank()) {
                    problems.add(Problem.error(where, "Text passage instances require a "
                            + "list-valued ENTITY field with a declared target class."));
                    continue;
                }
                GeneratedClassModel target = project.findClass(field.entityClassName());
                if (target == null) continue;
                java.util.function.Function<String, GeneratedFieldModel> declared = name ->
                        target.effectiveFields(project).stream()
                                .filter(candidate -> name.equals(candidate.name()))
                                .findFirst().orElse(null);
                GeneratedFieldModel text = declared.apply(spec.textField());
                if (text == null || text.type() != FieldType.TEXT
                        || text.cardinality() != FieldCardinality.SINGLE) {
                    problems.add(Problem.error(where, "Passage text target '" + target.className()
                            + "." + spec.textField() + "' must be one Text value."));
                }
                GeneratedFieldModel source = declared.apply(spec.sourceField());
                if (source == null || source.type() != FieldType.ENTITY
                        || !project.isSameOrSubclass(owner.className(), source.entityClassName())) {
                    problems.add(Problem.error(where, "Source instance target '"
                            + target.className() + "." + spec.sourceField()
                            + "' must be an ENTITY field that accepts " + owner.className() + "."));
                }
                if (!spec.titleField().isBlank()) {
                    GeneratedFieldModel title = declared.apply(spec.titleField());
                    if (title == null || title.type() != FieldType.TEXT
                            || title.cardinality() != FieldCardinality.SINGLE) {
                        problems.add(Problem.error(where, "Passage title target '"
                                + target.className() + "." + spec.titleField()
                                + "' must be one Text value."));
                    }
                }
                if (!spec.partField().isBlank()) {
                    GeneratedFieldModel part = declared.apply(spec.partField());
                    if (part == null || part.type() != FieldType.TEXT
                            || part.cardinality() != FieldCardinality.SINGLE) {
                        problems.add(Problem.error(where, "Passage part target '"
                                + target.className() + "." + spec.partField()
                                + "' must be one Text value."));
                    }
                }
                if (!spec.referencesField().isBlank()) {
                    GeneratedFieldModel named = declared.apply(spec.referencesField());
                    if (named == null || named.type() != FieldType.ENTITY
                            || named.cardinality() != FieldCardinality.COLLECTION
                            || named.entityClassName().isBlank()) {
                        problems.add(Problem.error(where, "Named instances target '"
                                + target.className() + "." + spec.referencesField()
                                + "' must be an ENTITY list with a declared target class."));
                    }
                }
            }
        }
    }

    private static void validateTransformations(
            GeneratedProjectModel project, List<Problem> problems) {
        for (GeneratedClassModel output : project.classes()) {
            if (output == null) continue;
            TransformationClassSource source = output.transformationSource();
            if (!output.materializedByTransformation()) {
                if (source != null) {
                    problems.add(Problem.error(output.className(),
                            "A transformation source requires Materialized transform population."));
                }
                continue;
            }
            if (source == null) {
                problems.add(Problem.error(output.className(),
                        "Materialized transform class has no transformation source."));
                continue;
            }
            GeneratedClassModel input = project.resolveClass(
                    source.inputClassId(), source.inputClassName());
            if (input == null) {
                problems.add(Problem.error(output.className(),
                        "Transformation input class '" + source.inputClassName()
                                + "' does not exist."));
            } else if (input.declarationId().equals(output.declarationId())) {
                problems.add(Problem.error(output.className(), "A transformation cannot read "
                        + "its own output class; choose the class it filters as its input."));
            } else if (!project.isSameOrSubclass(output.className(), input.className())) {
                problems.add(Problem.error(output.className(), "Materialized class must extend "
                        + "its transformation input class '" + input.className() + "'."));
            }
            if (!source.configured()) {
                problems.add(Problem.error(output.className(),
                        "Transformation source needs an input class and configured steps."));
            }
        }
    }

    /**
     * Whether the authored build runs each transformation and publishes each population
     * drawn from one. The build list is user-authored (directive 11): saving a subclass from
     * TransformApp used to insert and remove these steps itself, before the first graph or
     * save step — the wrong place for Historical Positions, which re-applies a graph before
     * its transformation. Now nothing edits the list on the user's behalf; this says what is
     * missing or left over, and the user places it in ModelBuilder's Build list.
     */
    /** The build-list problems alone, for an editor that saves a transformation and must
     *  say which steps the user still has to place. */
    public static List<Problem> transformationBuildProblems(GeneratedProjectModel project) {
        List<Problem> problems = new ArrayList<>();
        if (project != null) validateTransformationBuildSteps(project, problems);
        return List.copyOf(problems);
    }

    private static void validateTransformationBuildSteps(
            GeneratedProjectModel project, List<Problem> problems) {
        List<BuildOperation> operations = project.buildOperations();
        if (project.isStaticDatasource() && !operations.isEmpty()) {
            problems.add(Problem.error(project.name(), "A static datasource uses saved records and has no Build steps."));
        }
        java.util.function.BiPredicate<BuildOperation.Kind, String> has = (kind, id) ->
                operations.stream().anyMatch(operation -> operation != null
                        && operation.kind() == kind && id.equals(operation.targetDeclarationId()));
        for (GeneratedClassModel output : project.classes()) {
            if (output == null || output.isImported()
                    || !output.materializedByTransformation()) continue;
            if (!has.test(BuildOperation.Kind.RUN_TRANSFORMATION, output.declarationId())) {
                problems.add(Problem.warning(output.className(), "The build has no step "
                        + "Run transformation " + output.className() + ", so its population "
                        + "is never materialized; add it to the Build list."));
            }
        }
        for (Selection selection : project.selections()) {
            if (!(selection instanceof PopulationSelection population)
                    || population.isImported()) continue;
            if (!population.omitMembersListedIn().isBlank()
                    && !population.memberReferenceFields(project).contains(population.omitMembersListedIn())) {
                problems.add(Problem.error(population.name(),
                        "Choose a declared entity reference field for omitting published members."));
            }
            if (!population.publishesInstances(project)) continue;
            if (!has.test(BuildOperation.Kind.PUBLISH_POPULATION, population.declarationId())) {
                problems.add(Problem.warning(population.name(), "The build has no step "
                        + "Publish population " + population.name() + ", so no importer can "
                        + "read its " + population.className() + " members; add it to the Build "
                        + "list."));
            }
        }
        for (BuildOperation operation : operations) {
            if (operation == null) continue;
            String orphan = switch (operation.kind()) {
                case RUN_TRANSFORMATION -> {
                    GeneratedClassModel target = operation.target(project);
                    yield target != null && target.materializedByTransformation() ? null
                            : "its class is not a materialized transformation";
                }
                case PUBLISH_POPULATION -> {
                    yield operation.selectionTarget(project) instanceof PopulationSelection population
                            && !population.isImported() && population.publishesInstances(project) ? null
                            : "its population is not configured for publication";
                }
                default -> null;
            };
            if (orphan != null) {
                problems.add(Problem.warning("Build", "Step " + operation.describe(project)
                        + " cannot run: " + orphan + "; remove it from the Build list."));
            }
        }
    }

    /**
     * A graph class needs a start it can read QIDs from and an output class it produces.
     *
     * <p>Both are named by name and both can be renamed or removed out from under the
     * graph, so this says what a traversal cannot run without, in the same place every
     * other kind's requirements are said.
     */
    private static void validateGraphClass(GeneratedProjectModel project,
            GeneratedClassModel graphClass, List<Problem> problems) {
        GraphClassSource graph = graphClass.graphSource();
        if (graphClass.classKind() != ClassKind.GRAPH && graph == null) return;
        if (graph == null || graph.startNode() == null) {
            problems.add(Problem.error(graphClass.className(),
                    "Graph class requires a start: a class whose loaded instances supply "
                            + "the QIDs, or a saved population selection."));
            return;
        }
        String startSelection = graph.startNode().populationSelection();
        if (!startSelection.isBlank()) {
            if (!(project.findSelection(startSelection) instanceof PopulationSelection)) {
                problems.add(Problem.error(graphClass.className(),
                        "Graph start population selection '" + startSelection
                                + "' does not exist."));
            }
        } else if (project.findClass(graph.startNode().qidSourceClass()) == null) {
            problems.add(Problem.error(graphClass.className(),
                    "Graph start class '" + graph.startNode().qidSourceClass()
                            + "' does not exist."));
        }
        // An edgeless graph is a start node someone has saved and not finished, which
        // the editor reports and Run refuses. It is not a broken model, so it is not an
        // error here; what IS an error is naming an output class that is not there.
        String output = graph.outputClassName();
        if (!output.isBlank() && project.findClass(output) == null) {
            problems.add(Problem.error(graphClass.className(),
                    "Graph output class '" + output + "' does not exist."));
        }
        long outputNodes = graph.nextNodes().stream()
                .filter(node -> node.use()
                        == domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION)
                .count();
        if (!graph.nextNodes().isEmpty()
                && (outputNodes != 1 || graph.nextNodes().getLast().use()
                        != domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION)) {
            problems.add(Problem.error(graphClass.className(),
                    "Graph requires one output class on its last node; earlier nodes "
                            + "must be Intermediate only."));
        }
        for (int index = 0; index < graph.nextNodes().size(); index++) {
            var node = graph.nextNodes().get(index);
            if (node.levelCutoff() != null) {
                try {
                    node.withResolvedLevels(GraphClassSource.levelOrder(project, node));
                } catch (IllegalArgumentException invalidOrder) {
                    problems.add(Problem.error(graphClass.className(),
                            "Graph node " + (index + 1) + ": " + invalidOrder.getMessage()));
                }
            }
            // Only the output node's entities are in a graph's result, so only they can be
            // decided. An intermediate node told to wait would continue silently and never
            // be asked about: it has to say what it does with undecidable entities itself.
            if (node.use() != domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION
                    && node.evidenceCondition() != null
                    && node.evidenceCondition().reviewDisposition()
                    == domain.datasource.graph.constraint.GraphEvidenceCondition.ReviewDisposition.AWAIT_DECISION) {
                problems.add(Problem.error(graphClass.className(),
                        "Graph node " + (index + 1) + " is intermediate: its entities are not in "
                                + "the result, so they cannot be decided. Choose to include or "
                                + "exclude its undecidable entities."));
            }
            String population = node.admissionPopulationSelection();
            if (!population.isBlank()
                    && !(project.findSelection(population) instanceof PopulationSelection)) {
                problems.add(Problem.error(graphClass.className(),
                        "Graph node " + (index + 1) + " admission population selection '"
                                + population + "' does not exist."));
            }
        }
    }

    private static void validateAggregateClass(GeneratedProjectModel project,
            GeneratedClassModel aggregate, List<Problem> problems) {
        AggregateClassSource spec = aggregate.aggregateSource();
        if (aggregate.classKind() != ClassKind.AGGREGATE && spec == null) return;
        if (spec == null || !spec.configured()) {
            problems.add(Problem.error(aggregate.className(),
                    "Aggregate class requires a source class, grouping key and members field."));
            return;
        }
        GeneratedClassModel source = project.findClass(spec.sourceClassName());
        if (source == null || source == aggregate) {
            problems.add(Problem.error(aggregate.className(),
                    "Aggregate source class '" + spec.sourceClassName() + "' does not exist."));
            return;
        }
        GeneratedFieldModel members = findField(aggregate, spec.membersField());
        if (members == null || members.type() != FieldType.ENTITY
                || members.cardinality() != FieldCardinality.COLLECTION
                || !source.className().equals(members.entityClassName())) {
            problems.add(Problem.error(aggregate.className(),
                    "Aggregate members field must be a list-valued ENTITY field of class "
                            + source.className() + "."));
        }
        Set<String> targets = new LinkedHashSet<>();
        for (AggregateClassSource.Key key : spec.keys()) {
            GeneratedFieldModel target = findField(aggregate, key.targetField());
            GeneratedFieldModel input = findField(source, key.sourceField());
            if (target == null) problems.add(Problem.error(aggregate.className(),
                    "Aggregate key target field '" + key.targetField() + "' does not exist."));
            if (input == null) problems.add(Problem.error(aggregate.className(),
                    "Aggregate key source field '" + key.sourceField() + "' does not exist on "
                            + source.className() + "."));
            if (!targets.add(key.targetField())) problems.add(Problem.error(aggregate.className(),
                    "Aggregate key target field '" + key.targetField() + "' is repeated."));
            if (target != null && target.cardinality() == FieldCardinality.COLLECTION
                    || input != null && input.cardinality() == FieldCardinality.COLLECTION) {
                problems.add(Problem.error(aggregate.className(),
                        "Aggregate grouping fields must be scalar: " + key.targetField() + "."));
            }
            // A grouped field takes its values from the source field, so it must be
            // able to hold them. The pair chooser only OFFERS matching types, which is
            // not a guarantee: the field editor can change either side afterwards, and
            // nothing said so — the offer was standing in for a rule.
            if (target != null && input != null && target.type() != input.type()) {
                problems.add(Problem.error(aggregate.className(),
                        "Aggregate key '" + key.targetField() + "' is " + target.type()
                                + " but takes its values from " + source.className() + "."
                                + key.sourceField() + ", which is " + input.type() + "."));
            }
            if (target != null && input != null
                    && target.type() == FieldType.ENTITY
                    && input.type() == FieldType.ENTITY
                    && !java.util.Objects.equals(
                            target.entityClassName(), input.entityClassName())) {
                problems.add(Problem.error(aggregate.className(),
                        "Aggregate key '" + key.targetField() + "' targets "
                                + target.entityClassName() + " but takes its values from "
                                + source.className() + "." + key.sourceField()
                                + ", which targets " + input.entityClassName() + "."));
            }
        }
    }

    /**
     * The shared Value language control has two representations: entity-valued
     * language projections use a Wikidata QID, while monolingual text uses a language
     * code. Validate that distinction before a generation run starts.
     */
    private static void validateValueLanguages(
            GeneratedClassModel owner, List<Problem> problems) {
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null) continue;
            String configured = clean(field.mapping().valueLanguage());
            if (configured.isBlank()) continue;
            try {
                if (field.type() == FieldType.ENTITY) {
                    wikidata.WikidataLanguageDefaults.entityQid(configured);
                } else if (field.type() == FieldType.STRING
                        || field.type() == FieldType.TEXT) {
                    wikidata.WikidataLanguageDefaults.literalCode(configured);
                } else {
                    // Inert, not wrong. A field that changed type keeps the language it
                    // was given, and that leftover produces no bad data — it selects
                    // nothing on a kind of value that states no language. Blocking a
                    // run for it would fail models that were correct before this check
                    // existed; saying so lets the reader clear it when they pass by.
                    problems.add(Problem.warning(path(owner, field),
                            "Value language is ignored on a " + field.type()
                                    + " field; it applies to ENTITY, STRING and TEXT."));
                }
            } catch (IllegalArgumentException invalid) {
                problems.add(Problem.error(path(owner, field), invalid.getMessage()));
            }
        }
    }

    private static void validateRankedRelatedFields(GeneratedProjectModel project,
            GeneratedClassModel owner, List<Problem> problems) {
        for (var field : owner.fields()) {
            if (field == null) continue;
            var mapping = field.mapping();
            String candidates = mapping.additionalRankedCandidates();
            var ranking = mapping.relatedRanking();
            var bands = mapping.parentRankLimits();
            var fallback = mapping.catalogueReferenceFallback();
            if (fallback != null) {
                String problem = fallback.configurationProblem(!bands.isEmpty(), mapping.requireSitelink());
                if (!problem.isEmpty()) problems.add(Problem.error(path(owner, field), problem));
            }
            if (ranking.isEmpty() && candidates.isBlank() && bands.isEmpty()) continue;

            String where = path(owner, field);
            var targetClass = project.findClass(field.entityClassName());
            boolean namedLookup = RelatedObjectLookup.of(project, field) != null;
            boolean relatedField = field.type() == FieldType.ENTITY && field.cardinality() != FieldCardinality.MAP
                    && mapping.productionKind() == FieldProductionKind.CHILD_OBJECTS
                    && (mapping.sourceType() == FieldSourceType.SPARQL || namedLookup)
                    && !owner.reifiesStatements() && targetClass != null;
            if (!bands.isEmpty()) {
                var parentSource = owner.effectiveInstanceMapping(project);
                int preparedLimit = ClassSourceBindings.rankedPopulationLimit(project, owner);
                boolean sitelinks = FieldSourceMapping.RANK_BY_SITELINKS.equals(parentSource.rankBy())
                        && parentSource.rankDescending() && owner.populationSource() != null;
                if (!relatedField || !field.collection() || namedLookup
                        || !ranking.isEmpty() || !candidates.isBlank()
                        || (!sitelinks && preparedLimit == 0)) {
                    problems.add(Problem.error(where, "Limits by parent rank need a Wikidata related-object collection "
                            + "on an ordered population. They rank related items by sitelinks."));
                }
                int previousRank = 0;
                for (var band : bands) {
                    if (band.throughRank() <= previousRank) {
                        problems.add(Problem.error(where, "The last rank of each band must increase."));
                        break;
                    }
                    previousRank = band.throughRank();
                }
                if (previousRank < (preparedLimit > 0 ? preparedLimit : parentSource.limit())) {
                    problems.add(Problem.error(where, "The bands must cover the parent population limit."));
                }
            }
            if (!ranking.isEmpty()) {
                if (!relatedField || mapping.limit() <= 0) {
                    problems.add(Problem.error(where, "Rank by needs a related-object field with a positive limit."));
                }
                var seen = new HashSet<List<String>>();
                for (var criterion : ranking) {
                    if (criterion.kind() == null) {
                        problems.add(Problem.error(where, "Choose a kind for each ranking criterion."));
                        continue;
                    }
                    if (!seen.add(List.of(criterion.kind().name(), criterion.field().toLowerCase(java.util.Locale.ROOT)))) {
                        problems.add(Problem.error(where, "Each ranking criterion may appear only once."));
                    }
                    if (criterion.kind() == RelatedRankCriterion.Kind.TYPE) {
                        boolean defaultTypes = !namedLookup && !mapping.allowedTypeQids().isEmpty()
                                && mapping.allowedTypeQids().stream().allMatch(WikidataIds::isQid);
                        var subjects = mapping.startingSubjects();
                        boolean subjectTypes = subjects != null && !subjects.isEmpty()
                                && subjects.values().stream().anyMatch(subject ->
                                        subject != null && !subject.allowedTypeQids().isEmpty()
                                                && subject.allowedTypeQids().stream().allMatch(WikidataIds::isQid));
                        if (!criterion.field().isBlank() || !defaultTypes && !subjectTypes) {
                            problems.add(Problem.error(where, "Type order needs an ordered list of allowed types."));
                        }
                    } else if (criterion.field().contains(".") || !RelatedRankCriterion.canRankBy(ConfigurationReferenceInventory.resolveField(
                            project, field.entityClassName(), criterion.field()))) {
                        problems.add(Problem.error(where, "Choose a single-value field read directly from Wikidata for Rank by: "
                                + criterion.field()));
                    }
                }
            }
            if (candidates.isBlank()) continue;
            var related = ConfigurationReferenceInventory.resolveField(project, owner.className(), candidates);
            if (ranking.isEmpty() || !field.collection() || candidates.equals(field.name())
                    || candidates.startsWith(field.name() + ".") || related == null
                    || related.type() != FieldType.ENTITY
                    || !field.entityClassName().equals(related.cardinality() == FieldCardinality.MAP
                            ? related.mapKeyClassName() : related.entityClassName())) {
                problems.add(Problem.error(where, "Choose another field path that supplies objects of the ranked class."));
            }
        }
    }

    /** A qualifier condition applies only where a reader can select the field's own statements. */
    private static void validateQualifierConditions(GeneratedProjectModel project,
            GeneratedClassModel owner, List<Problem> problems) {
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null) continue;
            FieldSourceMapping mapping = field.mapping();
            wikidata.QualifierCondition condition = mapping.qualifierCondition();
            String where = path(owner, field);
            var binding = FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
            var sharedLookup = RelatedObjectLookup.of(project, binding);
            if (RelatedObjectLookup.namesLookup(binding)) {
                String problem = sharedLookup == null ? "The bound related-object lookup is unavailable."
                        : sharedLookup.bindingProblem(field, binding);
                if (!problem.isEmpty()) problems.add(Problem.error(where, problem));
            }
            if (mapping.includeRelatedSubclasses()
                    && (field.type() != FieldType.ENTITY || mapping.productionKind() != FieldProductionKind.CHILD_OBJECTS
                        || mapping.sourceType() != FieldSourceType.SPARQL || owner.reifiesStatements())) {
                problems.add(Problem.error(where, "Including subclasses applies to the types kept by a Wikidata related-object field."));
            }
            var additional = mapping.additionalRelation();
            if (additional != null) {
                if (field.type() != FieldType.ENTITY || mapping.productionKind() != FieldProductionKind.CHILD_OBJECTS
                        || mapping.sourceType() != FieldSourceType.SPARQL || owner.reifiesStatements()) {
                    problems.add(Problem.error(where, "An additional relationship applies to Wikidata related objects."));
                }
                if (!WikidataIds.isPid(mapping.propertyPid()) || !WikidataIds.isPid(additional.propertyPid())
                        || !additional.absentPropertyPid().isBlank() && !WikidataIds.isPid(additional.absentPropertyPid())) {
                    problems.add(Problem.error(where, "The relationships and the related instance filter must name Wikidata properties."));
                }
            }
            if (mapping.startingSubjects() != null) {
                if (field.type() != FieldType.ENTITY || mapping.productionKind() != FieldProductionKind.CHILD_OBJECTS
                        || mapping.sourceType() != FieldSourceType.SPARQL && sharedLookup == null) {
                    problems.add(Problem.error(where, "Starting instances apply to Wikidata related objects."));
                }
                if (!mapping.allowedTypeQids().isEmpty()) {
                    problems.add(Problem.error(where, "Set the types to keep on each starting instance."));
                }
                mapping.startingSubjects().forEach((qid, subject) -> {
                    if (!WikidataIds.isQid(qid)) {
                        problems.add(Problem.error(where, "Starting instances must have Wikidata QIDs."));
                    }
                    if (subject == null || subject.allowedTypeQids().stream().anyMatch(type -> !WikidataIds.isQid(type))) {
                        problems.add(Problem.error(where, "The types to keep for " + qid + " must have Wikidata QIDs."));
                    }
                });
            }
            if (condition == null) continue;
            if (!condition.complete()) {
                problems.add(Problem.error(where, "A qualifier condition needs a "
                        + "qualifier property (Pxx) and, unless it reads statements "
                        + "without that qualifier, at least one allowed value (Qxx); it has " + condition.display() + "."));
            }
            if (mapping.sourceType() != FieldSourceType.SPARQL) {
                problems.add(Problem.error(where, "A qualifier condition applies to a "
                        + "Wikidata property; this field is read from "
                        + mapping.sourceType() + "."));
            }
            FieldProductionKind kind = mapping.productionKind();
            boolean childObjects = kind == FieldProductionKind.CHILD_OBJECTS
                    || kind == FieldProductionKind.AUTO && !field.fields().isEmpty();
            boolean ownValue = kind == FieldProductionKind.AUTO
                    || kind == FieldProductionKind.INLINE_VALUE
                    || kind == FieldProductionKind.DELAYED_ENTITY_FIELD;
            if (owner.reifiesStatements() || mapping.isQualifier()) {
                problems.add(Problem.error(where, "A qualifier condition selects the "
                        + "statements an ordinary field reads; a statement class "
                        + "represents each statement, so it does not apply here."));
            } else if (!ownValue && !childObjects) {
                problems.add(Problem.error(where, "A qualifier condition applies to a "
                        + "field read from a property; this field is "
                        + kind + "."));
            }
        }
    }

    /** The passage recipe names model fields, so its strings are valid only while they
     * still describe the declared target schema. The editor offers valid choices; this
     * check also covers later field edits and hand-edited models. */
    private static void validateArticlePassageInstances(
            GeneratedProjectModel project,
            GeneratedClassModel owner,
            List<Problem> problems) {
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null) continue;
            for (domain.datasource.api.SourceBinding binding : FieldSourceBindings.bindings(
                    field, domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE)) {
                if (!domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articlePassageInstanceOperation(binding)) continue;
                String where = path(owner, field);
                if (field.type() != FieldType.ENTITY
                        || field.cardinality() != FieldCardinality.COLLECTION
                        || field.entityClassName().isBlank()) {
                    problems.add(Problem.error(where, "Article passage instances require a "
                            + "list-valued ENTITY field with a declared target class."));
                    continue;
                }
                GeneratedClassModel target = project.findClass(field.entityClassName());
                if (target == null) continue; // ordinary reference validation owns this error
                var spec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articlePassageInstances(binding);
                if (spec == null) {
                    problems.add(Problem.error(where, "Article passage instances require both "
                            + "a passage text field and a source instance field on "
                            + target.className() + "."));
                    continue;
                }
                GeneratedFieldModel text = target.effectiveFields(project).stream()
                        .filter(candidate -> spec.textField().equals(candidate.name()))
                        .findFirst().orElse(null);
                if (text == null || text.type() != FieldType.TEXT
                        || text.cardinality() != FieldCardinality.SINGLE) {
                    problems.add(Problem.error(where, "Passage text target '"
                            + target.className() + "." + spec.textField()
                            + "' must be one Text value."));
                }
                GeneratedFieldModel source = target.effectiveFields(project).stream()
                        .filter(candidate -> spec.sourceField().equals(candidate.name()))
                        .findFirst().orElse(null);
                if (source == null || source.type() != FieldType.ENTITY
                        || source.cardinality() != FieldCardinality.COLLECTION
                        || !project.isSameOrSubclass(
                                owner.className(), source.entityClassName())) {
                    problems.add(Problem.error(where, "Source instance target '"
                            + target.className() + "." + spec.sourceField()
                            + "' must be an ENTITY list that accepts " + owner.className() + "."));
                }
            }
        }
    }

    private static void validateArticleTableRowInstances(
            GeneratedProjectModel project,
            GeneratedClassModel owner,
            List<Problem> problems) {
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null) continue;
            for (domain.datasource.api.SourceBinding binding : FieldSourceBindings.bindings(
                    field, domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE)) {
                if (!domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articleTableRowInstanceOperation(binding)) continue;
                String where = path(owner, field);
                if (field.type() != FieldType.ENTITY
                        || field.cardinality() != FieldCardinality.COLLECTION
                        || field.entityClassName().isBlank()) {
                    problems.add(Problem.error(where, "Article table-row instances require a "
                            + "list-valued ENTITY field with a declared target class."));
                    continue;
                }
                var spec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articleTableRowInstances(binding);
                if (spec == null) {
                    problems.add(Problem.error(where, "Article table-row instances require a "
                            + "section, display column, concrete row class and row-details field."));
                    continue;
                }
                GeneratedClassModel target = project.findClass(spec.targetClass());
                if (target == null) {
                    problems.add(Problem.error(where, "Table-row target class '"
                            + spec.targetClass() + "' does not exist."));
                    continue;
                }
                if (!project.isSameOrSubclass(
                        target.className(), field.entityClassName())) {
                    problems.add(Problem.error(where, "Table-row target class '"
                            + target.className() + "' must be " + field.entityClassName()
                            + " or one of its subclasses."));
                }
                GeneratedFieldModel details = target.effectiveFields(project).stream()
                        .filter(candidate -> spec.detailsField().equals(candidate.name()))
                        .findFirst().orElse(null);
                if (details == null || details.type() != FieldType.TEXT
                        || details.cardinality() != FieldCardinality.COLLECTION) {
                    problems.add(Problem.error(where, "Row details target '"
                            + target.className() + "." + spec.detailsField()
                            + "' must be a Text list."));
                }
                if (!spec.sourceField().isBlank()) {
                    GeneratedFieldModel source = target.effectiveFields(project).stream()
                            .filter(candidate -> spec.sourceField().equals(candidate.name()))
                            .findFirst().orElse(null);
                    if (source == null || source.type() != FieldType.ENTITY
                            || source.cardinality() != FieldCardinality.COLLECTION
                            || !project.isSameOrSubclass(
                                    owner.className(), source.entityClassName())) {
                        problems.add(Problem.error(where, "Source instance target '"
                                + target.className() + "." + spec.sourceField()
                                + "' must be an ENTITY list that accepts " + owner.className() + "."));
                    }
                }
                if (!spec.referencesField().isBlank()) {
                    GeneratedFieldModel references = target.effectiveFields(project).stream()
                            .filter(candidate -> spec.referencesField().equals(candidate.name()))
                            .findFirst().orElse(null);
                    if (references == null || references.type() != FieldType.ENTITY
                            || references.cardinality() != FieldCardinality.COLLECTION
                            || references.entityClassName().isBlank()) {
                        problems.add(Problem.error(where, "Resolved references target '"
                                + target.className() + "." + spec.referencesField()
                                + "' must be an ENTITY list with a declared target class."));
                    }
                }
            }
        }
    }

    private static void validateWikipediaBuildLinkRecipes(
            GeneratedClassModel owner, List<Problem> problems) {
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null) continue;
            for (domain.datasource.api.SourceBinding binding : FieldSourceBindings.bindings(
                    field, domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE)) {
                boolean infobox = WikipediaDatasourceProvider.infoboxRowLinkOperation(binding);
                var sentence = WikipediaDatasourceProvider.articleSentenceLinks(binding);
                if (!infobox && sentence == null) continue;
                String where = path(owner, field);
                boolean statementMap = field.cardinality() == FieldCardinality.MAP
                        && field.mapping().productionKind() == FieldProductionKind.STATEMENT_SUBJECT_MAP
                        && infobox && (WikipediaDatasourceProvider.fillsMissingInfoboxStatement(binding)
                            || WikipediaDatasourceProvider.prefersInfoboxStatementMap(binding)
                            || !WikipediaDatasourceProvider.authoritativeInfoboxOwnerQid(binding).isBlank());
                if (field.type() != FieldType.ENTITY
                        || (field.cardinality() != FieldCardinality.COLLECTION && !statementMap)
                        || field.entityClassName().isBlank()) {
                    problems.add(Problem.error(where, "Wikipedia links require a "
                            + "list-valued ENTITY field or a configured statement subject map."));
                }
                if (sentence != null) {
                    if (!sentence.configured() || binding.target().fieldPath().contains(".")) {
                        problems.add(Problem.error(where, "Article sentence links during Build require "
                                + "an owner QID, a section path, a sentence prefix and a direct field."));
                    }
                    continue;
                }
                if (domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .infoboxRowLinks(binding) == null) {
                    problems.add(Problem.error(where, "Rendered infobox links require a "
                            + "complete Rendered.<label> value key."));
                }
                String authoritative = domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .authoritativeInfoboxOwnerQid(binding);
                if (WikipediaDatasourceProvider.addsPublishedInfoboxLinks(binding)
                        && (field.cardinality() != FieldCardinality.COLLECTION
                                || DomainReference.of(field.entityClassName()).isEmpty()
                                || field.linkPopulationBound() == null
                                || binding.target().fieldPath().contains(".")
                                || WikipediaDatasourceProvider.applyInfoboxLinksDuringBuild(binding)
                                || WikipediaDatasourceProvider.infoboxMembershipClaimKind(binding) != null
                                || !authoritative.isEmpty())) {
                    problems.add(Problem.error(where, "Adding missing links from retained rows "
                            + "requires a direct reference list with a published target population "
                            + "and a separate recipe from Build link replacement or group membership."));
                }
                if (!authoritative.isEmpty() && (!wikidata.WikidataIds.isQid(authoritative)
                        || !domain.datasource.wikipedia.WikipediaDatasourceProvider
                                .applyInfoboxLinksDuringBuild(binding))) {
                    problems.add(Problem.error(where, "Replacing links from an infobox row "
                            + "requires a valid owner QID and the During Build option."));
                }
                if (Boolean.parseBoolean(binding.recipe().parameter(
                        WikipediaDatasourceProvider.INFOBOX_ONLY_NAMED_OWNER)) && authoritative.isEmpty()) {
                    problems.add(Problem.error(where, "Reading only the named owner requires a replacement owner QID."));
                }
            }
        }
    }

    private static void validateStatementSubjectFields(
            GeneratedProjectModel project,
            GeneratedClassModel owner,
            List<Problem> problems) {
        int subjects = 0;
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null) {
                continue;
            }
            if (field.mapping().productionKind()
                    == FieldProductionKind.STATEMENT_PARTICIPANTS) {
                if (!owner.reifiesStatements()) {
                    problems.add(Problem.error(path(owner, field),
                            "Statement participants are available only on a Statement class."));
                }
                if (field.type() != FieldType.ENTITY
                        || field.cardinality() != FieldCardinality.COLLECTION) {
                    problems.add(Problem.error(path(owner, field),
                            "Statement participants must be a list-valued ENTITY field."));
                }
                if (!wikidata.WikidataIds.isPid(
                        clean(field.mapping().qualifierPid()))) {
                    problems.add(Problem.error(path(owner, field),
                            "Statement participants require an entity qualifier PID."));
                }
                continue;
            }
            if (field.mapping().productionKind()
                    != FieldProductionKind.STATEMENT_SUBJECT) continue;
            subjects++;
            if (!owner.reifiesStatements()) {
                problems.add(Problem.error(path(owner, field),
                        "Statement subject is available only on a Statement class."));
            }
            if (field.type() != FieldType.ENTITY
                    || field.cardinality() == FieldCardinality.COLLECTION) {
                problems.add(Problem.error(path(owner, field),
                        "Statement subject must be a single ENTITY field."));
            }
            if (!clean(field.mapping().propertyPid()).isBlank()
                    || !clean(field.mapping().qualifierPid()).isBlank()) {
                problems.add(Problem.error(path(owner, field),
                        "Statement subject must not declare a property or qualifier."));
            }
        }
        if (subjects > 1) {
            problems.add(Problem.error(owner.className(),
                    "A Statement class must declare at most one Statement subject field; "
                            + subjects + " are configured."));
        }
        int objects = 0;
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null || field.mapping().productionKind()
                    != FieldProductionKind.STATEMENT_OBJECT) continue;
            objects++;
            if (!owner.reifiesStatements()) {
                problems.add(Problem.error(path(owner, field),
                        "Statement object is available only on a Statement class."));
            }
            if (field.cardinality() == FieldCardinality.COLLECTION) {
                problems.add(Problem.error(path(owner, field),
                        "Statement object must be a single-valued field."));
            }
            if (!clean(field.mapping().propertyPid()).isBlank()
                    || !clean(field.mapping().qualifierPid()).isBlank()) {
                problems.add(Problem.error(path(owner, field),
                        "Statement object must not declare a property or qualifier; "
                                + "the Statement class triple declares its property."));
            }
        }
        if (objects > 1) {
            problems.add(Problem.error(owner.className(),
                    "A Statement class must declare at most one Statement object field; "
                            + objects + " are configured."));
        }
        // Where the two ends go is required to GENERATE, not merely to declare.
        // Subject and object are one triple and use the same acquisition-scoped
        // severity: a missing end makes the generated record incomplete either way.
        if (owner.reifiesStatements() && !hasStatementMaps(project, owner)) {
            addMissingStatementEnd(
                    project,
                    owner,
                    StatementFieldSemantics.hasStatementSubjectBinding(owner),
                    "subject",
                    "explicitly expose its subject as a single ENTITY field, a "
                            + "subject-fallback field, or a participants list",
                    problems);

            if (StatementFieldSemantics.statementValueFieldName(owner).isEmpty()) {
                List<GeneratedFieldModel> legacy =
                        StatementFieldSemantics.legacyObjectRoleCandidates(owner);
                String action = legacy.size() > 1
                        ? "resolve the ambiguous legacy fields "
                            + legacy.stream().map(GeneratedFieldModel::name).toList()
                            + " (each still declares "
                            + clean(owner.statementSource().propertyPid())
                            + ") by choosing exactly one and setting Load as to "
                            + "Statement object"
                        : "choose a field and set Load as to Statement object";
                addMissingStatementEnd(
                        project, owner, false, "object", action, problems);
            }
        }
        for (GeneratedFieldModel field : owner.fields()) {
            if (!StatementFieldSemantics.receivesStatementSubject(owner, field)
                    || field.entityClassName().isBlank()) continue;
            GeneratedClassModel target = project.findClass(field.entityClassName());
            if (target != null && MembershipPattern.kindRule(target, project) != null) {
                problems.add(Problem.error(path(owner, field),
                        "A statement subject cannot directly assert the evidence-admitted class '"
                                + target.className() + "'. Target a role class and represent it as "
                                + target.className() + " when its admission evidence matches."));
            }
        }
    }

    private static void addMissingStatementEnd(
            GeneratedProjectModel project,
            GeneratedClassModel owner,
            boolean present,
            String end,
            String action,
            List<Problem> problems) {
        if (present) return;
        String message = project.acquiresInstances()
                ? "A Statement class must " + action + "; otherwise reified records "
                    + "have an empty " + end + "."
                : "No Statement " + end + " destination yet: the acquiring domain "
                    + "must " + action + ".";
        problems.add(project.acquiresInstances()
                ? Problem.error(owner.className(), message)
                : Problem.warning(owner.className(), message));
    }

    private static void validateInverseFields(
            GeneratedProjectModel project, GeneratedClassModel owner,
            List<Problem> problems) {
        for (GeneratedFieldModel inverse : owner.fields()) {
            if (inverse == null || inverse.mapping().productionKind()
                    != FieldProductionKind.INVERT) continue;
            if (inverse.type() != FieldType.ENTITY) {
                problems.add(Problem.error(path(owner, inverse),
                        "An inverse must be an entity reference."));
                continue;
            }
            GeneratedClassModel forwardOwner =
                    project.findClass(inverse.entityClassName());
            if (forwardOwner == null) continue; // ordinary reference validation owns it
            if (inverse.mapping().exactInverseSourceClass() && !forwardOwner.isReferenced()) {
                problems.add(Problem.error(path(owner, inverse),
                        "Excluding source subclasses requires an inverse from a saved domain."));
            }
            var candidates = InverseFieldResolution.forwardFields(
                    project, forwardOwner.className(), owner.className());
            String selected = clean(inverse.mapping().inverseField());
            // Ask the question generation asks, not a stricter one: a property match
            // resolves two class references to a single answer, and reporting that as
            // ambiguous would fail a model that inverts correctly.
            String pid = clean(inverse.mapping().propertyPid());
            if (InverseFieldResolution.resolve(selected, pid, candidates) != null) {
                continue;
            }
            problems.add(Problem.error(path(owner, inverse),
                    !selected.isBlank()
                            ? "Inverse field '" + forwardOwner.className() + "."
                              + selected + "' does not reference " + owner.className() + "."
                            : candidates.isEmpty()
                            ? "No field on " + forwardOwner.className()
                              + " references " + owner.className() + "."
                            : "To resolve references from " + forwardOwner.className()
                              + ", choose the exact inverse field."));
        }
    }

    private static void validateUnionFields(
            GeneratedProjectModel project, GeneratedClassModel owner,
            List<Problem> problems) {
        for (GeneratedFieldModel union : owner.fields()) {
            if (union == null || union.mapping().productionKind()
                    != FieldProductionKind.UNION) continue;
            if (union.cardinality() != FieldCardinality.COLLECTION) {
                problems.add(Problem.error(path(owner, union),
                        "A field union must produce a collection."));
            }
            List<String> sources = union.mapping().unionSourcePaths();
            if (sources.isEmpty()) {
                problems.add(Problem.error(path(owner, union),
                        "A field union requires at least one source field path."));
                continue;
            }
            for (String sourcePath : sources) {
                validateUnionSourcePath(project, owner, union, sourcePath, problems);
            }
        }
    }

    private static void validateUnionSourcePath(
            GeneratedProjectModel project, GeneratedClassModel owner,
            GeneratedFieldModel union, String sourcePath, List<Problem> problems) {
        String cleanPath = clean(sourcePath);
        String[] segments = cleanPath.split("\\.", -1);
        if (cleanPath.isBlank() || java.util.Arrays.stream(segments)
                .anyMatch(String::isBlank)) {
            problems.add(Problem.error(path(owner, union),
                    "Union source path '" + sourcePath + "' is not a valid field path."));
            return;
        }
        if (segments[0].equals(union.name())) {
            problems.add(Problem.error(path(owner, union),
                    "Union source path '" + cleanPath
                            + "' reads the field it is producing."));
            return;
        }
        var filter = union.mapping().unionMemberFilter();
        if (filter != null) {
            var collection = findEffectiveField(owner, project, segments[0]);
            var member = collection == null ? null : project.findClass(collection.entityClassName());
            var match = member == null ? null : findEffectiveField(member, project, clean(filter.field()));
            if (segments.length < 2 || collection == null || !collection.collection() || match == null
                    || match.type() != FieldType.STRING || clean(filter.value()).isBlank()) {
                problems.add(Problem.error(path(owner, union),
                        "A filtered union needs a text field and value on the members of " + segments[0] + "."));
            }
        }
        GeneratedClassModel current = owner;
        GeneratedFieldModel source = null;
        for (int index = 0; index < segments.length; index++) {
            source = findEffectiveField(current, project, segments[index]);
            if (source == null) {
                problems.add(Problem.error(path(owner, union),
                        "Union source path '" + cleanPath + "' has no field '"
                                + segments[index] + "' on " + current.className() + "."));
                return;
            }
            if (index < segments.length - 1) {
                if (source.type() != FieldType.ENTITY) {
                    problems.add(Problem.error(path(owner, union),
                            "Union source path '" + cleanPath + "' cannot continue through "
                                    + current.className() + "." + source.name()
                                    + " because it is not an entity field."));
                    return;
                }
                current = project.findClass(source.entityClassName());
                if (current == null) {
                    problems.add(Problem.error(path(owner, union),
                            "Union source path '" + cleanPath + "' cannot continue through "
                                    + source.entityClassName() + " because that class does not exist."));
                    return;
                }
            }
        }
        if (!compatibleUnionValues(project, union, source)) {
            problems.add(Problem.error(path(owner, union),
                    "Union source path '" + cleanPath + "' produces "
                            + source.displayType() + ", not " + union.displayType() + "."));
        }
    }

    private static boolean compatibleUnionValues(
            GeneratedProjectModel project, GeneratedFieldModel target,
            GeneratedFieldModel source) {
        if (source == null || target.type() != source.type()) return false;
        if (target.type() != FieldType.ENTITY) return true;
        String expected = clean(target.entityClassName());
        String actual = clean(source.entityClassName());
        return expected.isEmpty() || (!actual.isEmpty()
                && (project.isSameOrSubclass(actual, expected)
                || EntityRepresentations.mayRepresent(project, expected, actual)));
    }

    private static GeneratedFieldModel findEffectiveField(
            GeneratedClassModel owner, GeneratedProjectModel project, String name) {
        if (owner == null) return null;
        return owner.effectiveFields(project).stream()
                .filter(field -> field != null && name.equals(field.name()))
                .findFirst().orElse(null);
    }

    private static void validateOwnedClass(
            GeneratedProjectModel project, GeneratedClassModel clazz,
            List<Problem> problems) {
        if (!clazz.ownedClass()) {
            for (GeneratedFieldModel field : clazz.fields()) {
                if (field != null && field.mapping().productionKind()
                        == FieldProductionKind.OWNER_REFERENCE) {
                    problems.add(Problem.error(path(clazz, field),
                            "An owner reference belongs only to an Owned class."));
                }
            }
            return;
        }
        GeneratedFieldModel reserved = OwnedClassSemantics.authoredOwnerNameCollision(clazz);
        if (reserved != null) {
            problems.add(Problem.error(path(clazz, reserved),
                    "'" + OwnedClassSemantics.OWNER_FIELD + "' is reserved on an Owned "
                            + "class for the reference to the instance that produced it. "
                            + "Rename this field."));
        }
        long ownerReferences = clazz.fields().stream()
                .filter(field -> OwnedClassSemantics.isOwnerReferenceField(clazz, field))
                .count();
        if (reserved == null && ownerReferences != 1) {
            problems.add(Problem.error(clazz.className(),
                    "Owned class '" + clazz.className() + "' declares " + ownerReferences
                            + " owner references; it has exactly one."));
        }
        String ownerTarget = OwnedClassSemantics.ownerTargetClassName(project, clazz);
        boolean requiresOwnerRole = OwnedClassSemantics.requiresOwnerRole(project, clazz);
        GeneratedClassModel target = project.findClass(ownerTarget);
        if (requiresOwnerRole && target == null) {
            problems.add(Problem.error(clazz.className(),
                    "Owned class '" + clazz.className() + "' declares '"
                            + OwnedClassSemantics.OWNER_ROLE
                            + "' as its owner-reference target, but that class does not "
                            + "exist. Add the '" + OwnedClassSemantics.OWNER_ROLE
                            + "' class explicitly."));
        } else if (!ownerTarget.isBlank() && target == null) {
            problems.add(Problem.error(clazz.className(),
                    "Owned class '" + clazz.className()
                            + "' has an owner-reference target '" + ownerTarget
                            + "' that does not exist."));
        } else if (target != null) {
            for (GeneratedClassModel producer
                    : OwnedClassSemantics.ownerClasses(project, clazz)) {
                if (project.isSameOrSubclass(producer.className(), target.className())
                        || EntityRepresentations.mayRepresent(
                                project, target.className(), producer.className())) {
                    continue;
                }
                problems.add(Problem.error(clazz.className(),
                        "Owner reference target '" + target.className()
                                + "' cannot hold instances produced by '"
                                + producer.className() + "'. Add the contextual representation '"
                                + target.className() + " → " + producer.className() + "'."));
            }
        }
        if (clazz.hasBase()) {
            GeneratedClassModel base = project.findClass(clazz.baseClassName());
            if (base != null && !ClassExtensionRules.mayExtend(clazz, base)) {
                problems.add(Problem.error(clazz.className(),
                        "An Owned class can extend only another Owned class; '"
                                + base.className() + "' is " + base.classKind() + "."));
            }
        }
        if (clazz.reifiesStatements() || !clazz.seedQids().isEmpty()
                || clazz.membership().bounded()) {
            problems.add(Problem.error(clazz.className(),
                    "An Owned class cannot also define an independent membership source."));
        }
        // A class with no entity of its own has no label to take. Its instances render
        // as their fields; a TEMPLATE over those fields is the way to give one a name.
        if (clazz.canonical() != null && clazz.canonical().displayNameMode()
                == CanonicalSpec.DisplayNameMode.LABEL) {
            problems.add(Problem.warning(clazz.className(),
                    "An Owned class has no Wikidata entity of its own, so a LABEL "
                            + "display name would be its OWNER's. Its instances render "
                            + "as their fields; use a TEMPLATE to name them."));
        }
        // An Owned class may be produced at several sites. Its fields are one shared
        // schema; each producing field may override only their acquisition sources.
        // The runtime identity already includes the site, so distinct owners neither
        // collapse nor require artificial subclasses merely to name their provenance.
    }

    private static void validateOwnedComponentFields(
            GeneratedProjectModel project, GeneratedClassModel owner,
            List<Problem> problems) {
        for (GeneratedFieldModel field : owner.fields()) {
            if (field == null) continue;
            if (field.mapping().productionKind()
                    != FieldProductionKind.OWNED_COMPONENT) {
                if (!field.ownedFieldSources().isEmpty()) {
                    problems.add(Problem.error(path(owner, field),
                            "Owned-field source overrides require an Owned component field."));
                }
                continue;
            }
            if (field.type() != FieldType.ENTITY
                    || field.cardinality() != FieldCardinality.SINGLE) {
                problems.add(Problem.error(path(owner, field),
                        "An owned component must be a single ENTITY field."));
            }
            if (!clean(field.mapping().propertyPid()).isBlank()) {
                problems.add(Problem.error(path(owner, field),
                        "An owned component field has no property; its target fields "
                                + "load properties using the owner identity."));
            }
            GeneratedClassModel target = project.findClass(field.entityClassName());
            if (target == null) continue; // ordinary reference validation reports it
            if (!target.ownedClass()) {
                problems.add(Problem.error(path(owner, field),
                        "QID-from-owner production requires target class '"
                                + target.className() + "' to be configured as Owned."));
            }
            // Equality is the self-cycle diagnosed by validateOwnedComponentCycles.
            // This check is specifically for a distinct owner that already inherits
            // the target and would redundantly compose it a second time.
            if (!owner.className().equals(target.className())
                    && project.isSameOrSubclass(owner.className(), target.className())) {
                problems.add(Problem.error(path(owner, field),
                        "The owner already is a " + target.className()
                                + " through class extension; a nested component is redundant."));
            }
            boolean independentlyPopulated = target.reifiesStatements()
                    || !target.seedQids().isEmpty()
                    || target.effectiveMembership(project).bounded()
                    || MembershipPattern.kindRule(target, project) != null;
            if (independentlyPopulated) {
                problems.add(Problem.error(path(owner, field),
                        "Owned component class '" + target.className()
                                + "' must not define an independent membership source."));
            }
            validateOwnedFieldSources(project, owner, field, target, problems);
        }
    }

    private static void validateOwnedFieldSources(
            GeneratedProjectModel project, GeneratedClassModel owner,
            GeneratedFieldModel ownershipField, GeneratedClassModel target,
            List<Problem> problems) {
        Set<String> paths = new LinkedHashSet<>();
        for (OwnedFieldSource override : ownershipField.ownedFieldSources()) {
            if (override == null) continue;
            String fieldPath = clean(override.fieldPath());
            if (fieldPath.isBlank()) {
                problems.add(Problem.error(path(owner, ownershipField),
                        "An owned-field source override needs a component field path."));
                continue;
            }
            if (!paths.add(fieldPath)) {
                problems.add(Problem.error(path(owner, ownershipField),
                        "Owned-field source path '" + fieldPath
                                + "' is configured more than once."));
                continue;
            }
            var componentField = target == null ? null : OwnedFieldSources.declaredField(
                    project, target.className(), fieldPath);
            if (target != null && componentField == null) {
                problems.add(Problem.error(path(owner, ownershipField),
                        "Owned-field source path '" + fieldPath + "' is not a field of '"
                                + target.className() + "'."));
            }
            if (override.mapping().sourceType() == FieldSourceType.SPARQL
                    && !clean(override.mapping().qualifierPid()).isBlank()
                    && !override.mapping().readsPropertyQualifier()) {
                problems.add(Problem.error(path(owner, ownershipField),
                        "The qualifier source for '" + fieldPath
                                + "' requires a valid owner property and qualifier."));
            }
        }
    }



    private static void validateSelectionsAndKindRules(
            GeneratedProjectModel project, List<Problem> problems) {
        for (Selection selection : project.selections()) {
            if (!(selection instanceof RoleSelection role)) continue;
            GeneratedClassModel owner = project.findClass(role.ownerClassName());
            if (owner == null) {
                problems.add(Problem.error(role.name(), "Role owner class '"
                        + role.ownerClassName() + "' does not exist."));
                continue;
            }
            GeneratedFieldModel field = owner.fields().stream()
                    .filter(value -> value != null
                            && role.fieldName().equals(value.name()))
                    .findFirst().orElse(null);
            if (field == null) {
                problems.add(Problem.error(role.name(), "Role field '"
                        + role.ownerClassName() + "." + role.fieldName()
                        + "' does not exist."));
            } else if (field.type() != FieldType.ENTITY) {
                problems.add(Problem.error(role.name(), "Role field must be entity-valued."));
            }
        }
        for (EntityKindRule rule : project.entityKindRules()) {
            if (rule == null || !rule.isConfigured()) {
                problems.add(Problem.error("Entity kinds", "Kind rule is incomplete."));
            } else if (project.findClass(rule.className()) == null) {
                problems.add(Problem.error("Entity kinds", "Kind class '"
                        + rule.className() + "' does not exist."));
            }
        }
        java.util.HashSet<String> representations = new java.util.HashSet<>();
        java.util.Map<String, java.util.Set<String>> storedEvidence = new java.util.HashMap<>();
        for (EntityRepresentationRule rule : project.entityRepresentationRules()) {
            if (rule == null || !rule.isConfigured()) {
                problems.add(Problem.error("Entity representations",
                        "Representation rule is incomplete."));
                continue;
            }
            GeneratedClassModel role = project.resolveClass(
                    rule.roleClassId(), rule.roleClassName());
            GeneratedClassModel target = project.resolveClass(
                    rule.representationClassId(), rule.representationClassName());
            if (role == null) {
                problems.add(Problem.error("Entity representations", "Role class '"
                        + rule.roleClassName() + "' does not exist."));
            }
            if (target == null) {
                problems.add(Problem.error("Entity representations",
                        "Representation class '" + rule.representationClassName()
                                + "' does not exist."));
            } else if (EntityRepresentations.evidenceForRepresentation(project, rule) == null
                    && !OwnedClassSemantics.isOwnerRepresentation(
                            project, role, target)) {
                problems.add(Problem.error("Entity representations",
                        "Representation class '" + target.className()
                                + "' has no admission rule. Enter the instance-of types that make a "
                                + rule.roleClassName() + " a " + target.className() + "."));
            } else if (!rule.evidenceQids().isEmpty()
                    && MembershipPattern.kindRule(target, project) != null) {
                problems.add(Problem.error("Entity representations",
                        rule.roleClassName() + " -> " + target.className() + " stores instance-of types, but "
                                + target.className() + " already has an admission rule. Remove the stored types."));
            } else if (!rule.evidenceQids().isEmpty()) {
                var stored = storedEvidence.putIfAbsent(target.className(),
                        java.util.Set.copyOf(rule.evidenceQids()));
                if (stored != null && !stored.equals(java.util.Set.copyOf(rule.evidenceQids()))) {
                    problems.add(Problem.error("Entity representations",
                            "Representations as " + target.className()
                                    + " store different instance-of types. Use the same types in each."));
                }
            }
            String key = rule.roleClassName() + "\0" + rule.representationClassName();
            if (!representations.add(key)) {
                problems.add(Problem.error("Entity representations",
                        "Duplicate representation " + rule.roleClassName() + " -> "
                                + rule.representationClassName() + "."));
            }
        }
    }

    private static void validateUniqueClassNames(
            GeneratedProjectModel project,
            List<Problem> problems) {

        Set<String> names = new HashSet<>();
        for (GeneratedClassModel clazz : project.classes()) {
            if (clazz == null) {
                continue;
            }

            String normalized =
                    clean(clazz.className()).toLowerCase();
            if (!names.add(normalized)) {
                problems.add(Problem.error(
                        clazz.className(),
                        "Class name is duplicated."));
            }
        }
    }

    private static void validateClassReferences(
            GeneratedProjectModel project,
            GeneratedClassModel clazz,
            ConfigurationReferenceInventory references,
            boolean acquiring,
            List<Problem> problems) {

        ConfigurationReferenceInventory.Reference baseReference = references.fromClass(clazz)
                .stream().filter(reference -> reference.relation()
                        == ConfigurationReferenceInventory.Relation.EXTENDS)
                .findFirst().orElse(null);
        if (baseReference != null && project.groupAcquisitionRecord(baseReference.target().className())) {
            problems.add(Problem.error(clazz.className(), "A group template cannot be a superclass."));
        }
        if (baseReference != null && project.resolveClass(
                baseReference.target().declarationId(),
                baseReference.target().className()) == null) {
            problems.add(Problem.error(
                    clazz.className(),
                    "Base class '"
                            + baseReference.target().className()
                            + "' does not exist."));
        }

        for (ConfigurationReferenceInventory.Reference reference
                : references.fromClass(clazz)) {
            if (reference.relation()
                    != ConfigurationReferenceInventory.Relation.ENTITY_FIELD_TARGET
                    && reference.relation()
                    != ConfigurationReferenceInventory.Relation.OWNED_COMPONENT_TARGET) {
                continue;
            }
            GeneratedFieldModel referencedField = ConfigurationReferenceInventory
                    .resolveField(project, reference.source().className(),
                            reference.source().fieldPath());
            if (referencedField == null || referencedField.type() != FieldType.ENTITY
                    || referencedField.unclassedEntity()) continue;
            var target = reference.target();
            if (target.kind() == ConfigurationReferenceInventory.SiteKind.SELECTION) {
                if (acquiring && !(project.resolveSelection(target.declarationId(), target.name())
                        instanceof VocabularySelection)) {
                    problems.add(Problem.error(reference.source().displayName(),
                            "Selection '" + target.name() + "' is not a vocabulary. Choose a class or vocabulary."));
                }
                continue;
            }
            if (project.resolveClass(target.declarationId(), target.className()) == null) {
                String location = reference.source().displayName();
                String message = "Referenced entity class '" + target.className() + "' is not modeled";
                problems.add(acquiring
                        ? Problem.error(location, message + ". Declare or import it, or choose a vocabulary.")
                        : Problem.warning(location, message + "; the field renders as a string."));
            }
        }

        for (GeneratedFieldModel field : clazz.fields()) {
            if (field == null) {
                continue;
            }

            if (field.graphExpansionPolicy()
                    != domain.datasource.graph.GraphExpansionPolicy.NONE) {
                if (!WikidataFieldGraphTraversalEligibility
                        .hasTypedModeledTarget(project, field)) {
                    problems.add(Problem.error(path(clazz, field),
                            "Graph expansion requires a typed entity field targeting "
                                    + "a modeled class."));
                }
                if (!WikidataFieldGraphTraversalEligibility
                        .hasRecursiveTarget(project, field)) {
                    problems.add(Problem.error(path(clazz, field),
                            "A field frontier must target its own declaring class; "
                                    + "cross-class traversal requires a composed graph plan."));
                }
                if (!WikidataFieldGraphTraversalEligibility.hasPropertySource(field)) {
                    problems.add(Problem.error(path(clazz, field),
                            "Wikidata graph expansion requires a Pxx property source."));
                }
            }
            WikipediaCategoryRule category = field.wikipediaCategoryRule();
            if (category != null) {
                long placeholders = category.pattern().split("<value>", -1).length - 1L;
                if (!category.pattern().isBlank() && placeholders != 1) {
                    problems.add(Problem.error(path(clazz, field),
                            "A Wikipedia category pattern must contain exactly one "
                                    + "<value> placeholder."));
                }
                java.util.Set<String> exactCategories = new java.util.HashSet<>();
                for (WikipediaCategoryMapping mapping : category.mappings()) {
                    if (mapping == null || !mapping.configured()) {
                        problems.add(Problem.error(path(clazz, field),
                                "Each exact Wikipedia category mapping needs a category "
                                        + "title and a valid Wikidata value QID."));
                    } else if (!exactCategories.add(
                            mapping.category().toLowerCase(java.util.Locale.ROOT))) {
                        problems.add(Problem.error(path(clazz, field),
                                "A Wikipedia category may be mapped only once: "
                                        + mapping.category() + "."));
                    }
                }
                if (!category.configured()) {
                    problems.add(Problem.error(path(clazz, field),
                            "A Wikipedia category source needs either one <value> pattern "
                                    + "or at least one exact category-to-QID mapping."));
                }
                if (category.policy() != CategoryCandidatePolicy.EVIDENCE_ONLY
                        && !WikipediaCategoryRule.fillsFieldOfType(field.type())) {
                    problems.add(Problem.error(path(clazz, field),
                            "A category relation that produces values requires an "
                                    + "entity-valued field."));
                }
            }
        }
    }

    private static void validateSubclassCondition(
            GeneratedProjectModel project,
            GeneratedClassModel clazz,
            List<Problem> problems) {
        SubclassCondition condition = clazz.subclassCondition();
        if (condition.kind() == SubclassCondition.Kind.PROPERTY_VALUE) {
            if (MembershipPattern.of(clazz) == MembershipPattern.UNCONFIGURED
                    && clazz.hasBase()) {
                GeneratedClassModel base = project.findClass(clazz.baseClassName());
                if (!PopulationSourceBindings.hasNarrowableWikidataPopulation(base)) {
                    problems.add(Problem.error(clazz.className(),
                            "A property/value subclass condition requires its base "
                                    + "class to declare a Wikidata relation population."));
                }
            }
            return;
        }
        if (!condition.populationBased()) return;
        if (!clazz.hasBase()) {
            problems.add(Problem.error(clazz.className(),
                    "A population subclass condition requires a base class."));
            return;
        }
        Selection selection = project.findSelection(condition.selectionName());
        if (!(selection instanceof PopulationSelection population)) {
            problems.add(Problem.error(clazz.className(),
                    "Subclass population '" + condition.selectionName()
                            + "' does not exist or is not a Population selection."));
            return;
        }
        GeneratedClassModel base = project.findClass(clazz.baseClassName());
        if (base != null && !EntityRepresentations.fieldAccepts(
                project, base.className(), java.util.Set.of(population.className()))) {
            problems.add(Problem.error(clazz.className(),
                    "Subclass population '" + population.name() + "' contains "
                            + population.className() + " instances, not "
                            + base.className() + " instances."));
        }
    }


    /**
     * An end bounded by a named selection is bounded only while that selection names
     * entities. The validator has to ask the project, because the bound itself carries a
     * reference and cannot know what answers to it — and asking a weaker question here
     * than execution asks is how "at least one end must be bounded" was satisfied by a
     * bound that supplied nothing at all.
     */
    private static void validateSelectionBound(
            GeneratedProjectModel project,
            GeneratedClassModel clazz,
            String end,
            EntityBound bound,
            List<Problem> problems) {
        if (bound == null || bound.kind() != EntityBound.Kind.VOCABULARY) return;
        Selection selection = project.findSelection(bound.selectionName());
        if (selection == null) {
            problems.add(Problem.error(clazz.className(),
                    "The " + end + " is bounded by selection '" + bound.selectionName()
                            + "', which this project does not declare. Choose a saved "
                            + "selection, or bound the " + end + " another way."));
            return;
        }
        if (!project.acquiresInstances()) return;
        boolean supplies = selection instanceof VocabularySelection vocabulary
                ? !vocabulary.valueQids().isEmpty()
                        || !clean(vocabulary.valueTypeQid()).isBlank()
                : !(selection instanceof PopulationSelection population)
                        || !population.instanceQids().isEmpty();
        if (!supplies) {
            problems.add(Problem.error(clazz.className(),
                    "The " + end + " is bounded by selection '" + selection.name()
                            + "', which names no entities, so it bounds nothing. Add "
                            + "members to it before generating."));
        }
    }

    private static void validateStatementClass(
            GeneratedProjectModel project,
            GeneratedClassModel clazz,
            List<Problem> problems) {

        StatementClassSource source = clazz.statementSource();
        try {
            StatementMapFields.resolve(project, clazz);
        } catch (IllegalArgumentException invalid) {
            problems.add(Problem.error(clazz.className(), invalid.getMessage()));
        }

        if (source == null
                || !clean(source.propertyPid()).matches("(?i)P\\d+")) {
            problems.add(Problem.error(
                    clazz.className(),
                    "Statement property must be a valid PID."));
            return;
        }

        validateSelectionBound(project, clazz, "subject", source.subjectBound(), problems);
        validateSelectionBound(project, clazz, "object", source.objectBound(), problems);
        validateSelectionBound(project, clazz, "subject-discovery object",
                source.discoveryObjectBound(), problems);

        if (source.qualifierCondition() != null && !source.qualifierCondition().complete()) {
            problems.add(Problem.error(clazz.className(), "Enter a valid Wikidata qualifier to exclude."));
        }
        if (source.excludedTypeQids().stream().anyMatch(id -> !WikidataIds.isQid(id))) {
            problems.add(Problem.error(clazz.className(), "Excluded value types must be Wikidata item IDs."));
        }

        if (!source.propertyRoles().isEmpty() || !source.propertyRoleField().isBlank()) {
            var roleField = findField(clazz, source.propertyRoleField());
            var roles = source.propertyRoles();
            boolean invalid = roles.stream().anyMatch(role ->
                    !wikidata.WikidataIds.isPid(role.propertyPid()) || role.role().isBlank()
                            || role.condition() != null && !role.condition().complete()
                            || roles.stream().filter(role::sameMatch).count() > 1);
            if (!source.hasSourceClass() || invalid
                    || roles.stream().noneMatch(role -> role.propertyPid().equals(source.propertyPid()))
                    || roleField == null || roleField.type() != FieldType.STRING || !roleField.collection()
                    || roleField.mapping().isQualifier()) {
                problems.add(Problem.error(clazz.className(), "Property roles need a source class, "
                        + "distinct property and optional qualifier conditions including the main property, "
                        + "and a text list for the roles."));
            }
        }

        // The source class is OPTIONAL: blank means the reify DISCOVERS its subjects
        // (the entities carrying the property into the value domain). That needs a
        // bounded value domain — a value-type filter, an explicit value set, or a
        // referenced VOCABULARY — else the membership scan is unbounded.
        if (clean(source.sourceClassName()).isBlank()) {
            // Bounding exists so a membership scan cannot run unbounded. A model never
            // scans, so a class that is structurally sound but not independently
            // generatable is a legitimate thing for a model to declare — the domain
            // that gives it a population is where the bound has to exist.
        // No doubly-bounded check: the state is unrepresentable. It caught a vocabulary
        // AND a type filter, which were two fields that looked combinable while only one
        // reached the query. Both are the object end's ONE bound now — a bound has one
        // kind — so nothing can be written for this to find.

            // EITHER end bounded is enough: each pins one side of the join, which is
            // what stops the scan (R16). This demanded the OBJECT end specifically,
            // which was never the requirement — it was the only end that COULD be
            // bounded, so a missing capability read as a rule.
            if (project.acquiresInstances()
                    && !source.hasBoundedEnd(source.objectBound().bounded())) {
                problems.add(Problem.error(
                        clazz.className(),
                        "A statement class with no source class discovers its "
                                + "subjects, so at least one end of the triple must be "
                                + "bounded: allowed objects in this triple, or a bound on "
                                + "which entities may be the subject."));
            }
            return;
        }

        GeneratedClassModel sourceClass =
                project.findClass(source.sourceClassName());

        if (sourceClass == null) {
            problems.add(Problem.error(
                    clazz.className(),
                    "Statement source class '"
                            + source.sourceClassName()
                            + "' does not exist."));
        } else if (sourceClass == clazz) {
            problems.add(Problem.error(
                    clazz.className(),
                    "A statement class cannot reify its own statements."));
        }

        // Whether an absent qualifier stays absent or resolves to the statement subject
        // decides both what the record contains and whether its denormalized copy
        // collapses into it. A field that states nothing takes whatever the default is
        // at the time, so the same model can mean two different things in two releases
        // — which is precisely how the Oscars nominee/forWork fallbacks were lost.
        // A warning, not an error: it must be visible without blocking a save.
        for (GeneratedFieldModel field : clazz.fields()) {
            if (StatementFieldSemantics.supportsMissingQualifierPolicy(clazz, field)
                    && field.mapping().missingQualifierPolicy() == null) {
                problems.add(Problem.warning(
                        path(clazz, field),
                        "No missing-qualifier policy: this field follows the current "
                                + "default (leave missing). State it explicitly — a "
                                + "reference like an edition should stay missing, while "
                                + "a role the subject itself plays needs the statement "
                                + "subject."));
            }
        }

        Set<String> fieldNames = fieldNames(clazz);

        for (GeneratedFieldModel field : clazz.fields()) {
            if (field == null) {
                continue;
            }

            FieldSourceMapping mapping = field.mapping();
            MissingQualifierPolicy policy =
                    mapping.missingQualifierPolicy();

            if (policy != null && !mapping.isQualifier()) {
                problems.add(Problem.error(
                        path(clazz, field),
                        "Missing-qualifier policy requires a qualifier PID."));
            }

            if (policy == MissingQualifierPolicy.STATEMENT_VALUE
                    && !hasStatementValueField(clazz)) {
                problems.add(Problem.error(
                        path(clazz, field),
                        "STATEMENT_VALUE fallback requires a statement-value field."));
            }

            validateFieldReference(
                    clazz,
                    field,
                    "subject field",
                    mapping.subjectField(),
                    fieldNames,
                    problems);

            validateFieldReference(
                    clazz,
                    field,
                    "match value field",
                    mapping.matchValueField(),
                    fieldNames,
                    problems);

            validateFieldReference(
                    clazz,
                    field,
                    "match role field",
                    mapping.matchRoleField(),
                    fieldNames,
                    problems);
        }
    }

    private static void validateCanonical(
            GeneratedProjectModel project,
            GeneratedClassModel clazz,
            List<Problem> problems) {

        CanonicalSpec canonical = clazz.canonical();

        Set<String> fieldNames = fieldNames(clazz);

        if (clazz.classKind().usesCanonicalKey() && !canonical.keepIndividualStatements()
                        && !hasStatementMaps(project, clazz)
                || clazz.classKind() == ClassKind.SOURCE
                        && !canonical.keyFields().isEmpty()) {
            if (canonical.keyFields().isEmpty()) {
                // An empty key is no longer a state with a meaning. It used to be
                // read as surrogate identity, but nothing produced that: keyOf over an
                // empty field list returns the same value for every candidate, so what
                // made records distinct was a guard skipping reduction entirely. The
                // grain a class generates at is a decision, and this says nobody has
                // made it — for a project that generates. A model may leave it open,
                // as it may leave an acquisition unbounded.
                problems.add(project.acquiresInstances()
                        ? Problem.error(clazz.className(),
                                "No identity: a statement class needs a key, and nothing "
                                        + "will choose one for it. Tick the fields that "
                                        + "tell two records apart — the editor offers the "
                                        + "subject and object as a starting point.")
                        : Problem.warning(clazz.className(),
                                "No identity yet; the domain that generates this class "
                                        + "must choose its key."));
            }

            Set<String> seen = new LinkedHashSet<>();
            for (String keyField : canonical.keyFields()) {
                String name = clean(keyField);

                if (name.isBlank()) {
                    problems.add(Problem.error(
                            clazz.className(),
                            "Canonical key contains a blank field name."));
                    continue;
                }

                if (!fieldNames.contains(name)) {
                    problems.add(Problem.error(
                            clazz.className(),
                            "Canonical key field '"
                                    + name
                                    + "' does not exist."));
                    continue;
                }

                if (!seen.add(name)) {
                    problems.add(Problem.warning(
                            clazz.className(),
                            "Canonical key field '"
                                    + name
                                    + "' is repeated."));
                }

                GeneratedFieldModel field =
                        findField(clazz, name);
                if (field != null && !StatementFieldSemantics.isCanonicalKeyCandidate(field)) {
                    problems.add(Problem.error(
                            path(clazz, field),
                            "Only scalar runtime fields and normalized Statement "
                                    + "participants can participate in a canonical key."));
                }
            }
        }

        // #92: a declared canonical-list marker that cannot mark anything would fall
        // back to the inference it was written to override — silently, and only for
        // this class. Say so at validation instead.
        String primaryList = clean(canonical.primaryListField());
        if (!primaryList.isBlank()) {
            GeneratedFieldModel field = findField(clazz, primaryList);
            if (field == null) {
                problems.add(Problem.error(
                        clazz.className(),
                        "Canonical list field '" + primaryList + "' does not exist."));
            } else if (!StatementFieldSemantics.isRuntimeStatementField(field)
                    || !field.mapping().isQualifier()
                    || field.type() != FieldType.ENTITY
                    || field.cardinality() == null
                    || !field.cardinality().isCollection()) {
                problems.add(Problem.error(
                        path(clazz, field),
                        "Only a multi-valued entity qualifier can mark the canonical "
                                + "copy of a statement."));
            }
        }

        if (canonical.displayNameMode()
                == CanonicalSpec.DisplayNameMode.FIELD) {
            String displayField =
                    clean(canonical.displayNameField());

            if (displayField.isBlank()
                    || !fieldNames.contains(displayField)) {
                problems.add(Problem.error(
                        clazz.className(),
                        "Display-name field '"
                                + displayField
                                + "' does not exist."));
            }
        }
    }

    private static boolean hasStatementMaps(GeneratedProjectModel project, GeneratedClassModel details) {
        try {
            return StatementMapFields.resolve(project, details) != null;
        } catch (IllegalArgumentException invalid) {
            return false; // validateStatementClass reports the cause.
        }
    }

    private static boolean hasStatementValueField(GeneratedClassModel clazz) {
        return !StatementFieldSemantics.statementValueFieldName(clazz).isEmpty();
    }

    private static void validateFieldReference(
            GeneratedClassModel clazz,
            GeneratedFieldModel owner,
            String role,
            String referencedName,
            Set<String> fieldNames,
            List<Problem> problems) {

        String reference = clean(referencedName);

        // "source" is the synthetic subject of a reified statement; a dotted path
        // (e.g. date.year) is a typed projection resolved against another class at
        // compile time, not a flat field of THIS class. Neither is a local field
        // name to check here — path validity is settled downstream, not structurally.
        if (reference.isBlank()
                || "source".equals(reference)
                || reference.contains(".")) {
            return;
        }

        if (!fieldNames.contains(reference)) {
            problems.add(Problem.error(
                    path(clazz, owner),
                    "Unknown "
                            + role
                            + " '"
                            + reference
                            + "'."));
        }
    }

    private static Set<String> fieldNames(
            GeneratedClassModel clazz) {

        Set<String> names = new LinkedHashSet<>();
        for (GeneratedFieldModel field : clazz.fields()) {
            if (field != null) {
                names.add(field.name());
            }
        }
        return names;
    }

    private static GeneratedFieldModel findField(
            GeneratedClassModel clazz,
            String name) {

        for (GeneratedFieldModel field : clazz.fields()) {
            if (field != null
                    && name.equals(field.name())) {
                return field;
            }
        }
        return null;
    }

    private static String path(
            GeneratedClassModel clazz,
            GeneratedFieldModel field) {

        return clazz.className() + "." + field.name();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    public enum Severity {
        WARNING,
        ERROR
    }

    public record Problem(
            Severity severity,
            String location,
            String message) {

        public static Problem warning(
                String location,
                String message) {
            return new Problem(
                    Severity.WARNING,
                    clean(location),
                    message);
        }

        public static Problem error(
                String location,
                String message) {
            return new Problem(
                    Severity.ERROR,
                    clean(location),
                    message);
        }

        @Override
        public String toString() {
            String prefix =
                    location == null || location.isBlank()
                            ? ""
                            : location + ": ";
            return severity + ": " + prefix + message;
        }
    }

    public record ValidationResult(List<Problem> problems) {

        public ValidationResult {
            problems = problems == null
                    ? List.of()
                    : List.copyOf(problems);
        }

        public boolean valid() {
            return problems.stream()
                           .noneMatch(problem ->
                                              problem.severity()
                                                      == Severity.ERROR);
        }

        public List<Problem> errors() {
            return problems.stream()
                           .filter(problem ->
                                           problem.severity()
                                                   == Severity.ERROR)
                           .toList();
        }

        public List<Problem> warnings() {
            return problems.stream()
                           .filter(problem ->
                                           problem.severity()
                                                   == Severity.WARNING)
                           .toList();
        }

        public String format() {
            if (problems.isEmpty()) {
                return "Model is valid.";
            }

            return problems.stream()
                           .map(Problem::toString)
                           .collect(
                                   java.util.stream.Collectors
                                           .joining(System.lineSeparator()));
        }
    }
}

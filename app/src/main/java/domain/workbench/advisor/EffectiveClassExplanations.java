package domain.workbench.advisor;

import domain.build.GraphResults;
import domain.compile.CompiledClass;
import domain.compile.CompiledProjectModel;
import domain.compile.ProjectModelCompiler;
import domain.config.BuildOperation;
import domain.config.ClassConfigurationProjection;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.ImportedPopulationInputs;
import domain.config.MembershipPattern;
import domain.config.OwnedClassSemantics;
import domain.config.PopulationSelection;
import domain.config.Selection;
import domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation;
import domain.datasource.wikidata.WikidataDatasourceProvider;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** The one derivation of the effective class explanation shown by ModelBuilder. */
public final class EffectiveClassExplanations {
    private EffectiveClassExplanations() { }

    public static EffectiveClassExplanation explain(
            GeneratedProjectModel project, GeneratedClassModel declaration) {
        if (project == null || declaration == null) return unavailable("", "No class selected");
        final CompiledProjectModel effective;
        final CompiledClass compiled;
        try {
            effective = ProjectModelCompiler.compile(project);
            compiled = effective
                    .findClass(declaration.className()).orElse(null);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return unavailable(declaration.className(), invalid.getMessage());
        }
        if (compiled == null) {
            return unavailable(declaration.className(), "The compiled model has no such class");
        }

        Set<String> ownNames = new LinkedHashSet<>();
        compiled.ownFields().forEach(field -> ownNames.add(field.name()));
        String inheritedFrom = compiled.hasBase() ? compiled.baseClassName() : "";
        List<EffectiveClassExplanation.Field> fields = compiled.effectiveFields().stream()
                .map(field -> new EffectiveClassExplanation.Field(
                        field.name(), fieldType(field),
                        ownNames.contains(field.name()) ? declarationOrigin(declaration)
                                : "inherited through " + inheritedFrom,
                        partOf(compiled, field),
                        filledBy(compiled, field)))
                .toList();

        return new EffectiveClassExplanation(
                compiled.displayClassName(),
                declarationDescription(declaration, compiled),
                instanceDescription(declaration, project),
                fields,
                identityDescription(declaration),
                reductionDescription(declaration),
                // ModelDeclarationGraph will own the reverse declaration index. Do not
                // create a second field/rule scan here while that shared construct is
                // still only designed — and say nothing rather than guess, because
                // "no references" is a finding this cannot make yet.
                java.util.Optional.empty(),
                "");
    }

    public static EffectiveFieldExplanation explainField(
            GeneratedProjectModel project,
            GeneratedClassModel owner,
            GeneratedFieldModel declaration) {
        if (project == null || owner == null || declaration == null) {
            return unavailableField("No field selected");
        }
        try {
            CompiledClass compiledOwner = ProjectModelCompiler.compile(project)
                    .findClass(owner.className()).orElse(null);
            var field = compiledOwner == null ? null
                    : compiledOwner.field(declaration.name()).orElse(null);
            if (field == null) return unavailableField("The compiled model has no such field");
            String target = field.entityReference()
                    ? (field.entityClassName().isBlank()
                    ? "Unresolved entity class" : field.entityClassName())
                    : "Scalar value";
            boolean ownerReference = domain.config.OwnedClassSemantics
                    .isOwnerReferenceField(owner, declaration);
            if (ownerReference) {
                target = "Producing instance (concrete type carried by the reference)";
            }
            return new EffectiveFieldExplanation(
                    compiledOwner.displayClassName(), field.name(),
                    field.type() + (field.collection() ? " list" : " value"),
                    ownerReference ? "Derived from the owned production site"
                            : sourceDescription(field.source()), target,
                    ownerReference ? "owner reference"
                            : field.source().roleKind().toString().toLowerCase()
                                    .replace('_', ' '), "");
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return unavailableField(invalid.getMessage());
        }
    }

    private static String sourceDescription(
            domain.compile.CompiledFieldSource source) {
        if (!source.inverseField().isBlank()) return "Inverse of " + source.inverseField();
        if (!source.unionSourcePaths().isEmpty()) {
            return "Union of " + String.join(", ", source.unionSourcePaths());
        }
        if (!source.qualifierPid().isBlank()) {
            return source.sourceType() + " qualifier " + source.displayQualifier()
                    + (source.qualifierItemLabel()
                    ? " · item label as text, with the Wikidata item and source kept as evidence" : "");
        }
        if (!source.propertyPid().isBlank()) {
            String direction = source.direction() == domain.config.RuleDirection.ITEM_TO_ROOT
                    ? "incoming" : "outgoing";
            return source.sourceType() + " · " + source.displayProperty()
                    + " · " + direction;
        }
        return "No value source declared";
    }

    /** The configured producer shown in both class settings and the explanation. */
    public static String instanceDescription(GeneratedClassModel declaration, GeneratedProjectModel project) {
        var pattern = MembershipPattern.of(declaration, project);
        var graphs = additiveGraphs(project, declaration);
        String primary = primaryInstanceSource(declaration, project, pattern);
        if (graphs.isEmpty()) return primary.isBlank() ? "No population producer configured" : primary;
        String fromGraphs = "Added by " + String.join(", ", graphs) + " during Build";
        return primary.isBlank() ? fromGraphs : primary + " · " + fromGraphs;
    }

    private static String primaryInstanceSource(GeneratedClassModel declaration,
            GeneratedProjectModel project, MembershipPattern pattern) {
        if (pattern == MembershipPattern.OWNED_COMPONENT) {
            var sites = MembershipPattern.ownedBy(declaration, project);
            return sites.isEmpty() ? "Created where a consuming project configures an owning field"
                    : MembershipPattern.describe(declaration, project);
        }
        if (declaration.isImported()) {
            var populations = ImportedPopulationInputs.of(project).selectionNamesFor(declaration.className());
            if (!populations.isEmpty()) return "Imported population " + String.join(", ", populations);
            if (pattern != MembershipPattern.REFERENCED && !pattern.classifiedLocally()) {
                return "Configuration imported from " + declaration.importedFrom();
            }
        }
        if (pattern == MembershipPattern.MATERIALIZED_TRANSFORM) {
            var source = declaration.transformationSource();
            return source == null || !source.configured() ? "Transformation incomplete"
                    : "Transformation from " + source.inputClassName();
        }
        var recipe = declaration.populationSource();
        if (recipe != null && !WikidataDatasourceProvider.ID.equals(recipe.providerId())) {
            return ClassConfigurationProjection.operationName(project, recipe);
        }
        if (pattern == MembershipPattern.REFERENCED) {
            var source = MembershipPattern.derivedFrom(declaration, project);
            var owner = project.findClass(source.ownerClass());
            if (owner != null && owner.fields().stream().anyMatch(field ->
                    source.fieldName().equals(field.name()) && OwnedClassSemantics.isOwnerReferenceField(owner, field))) {
                return "Existing owner referenced by " + source.ownerClass() + "." + source.fieldName();
            }
            var kind = MembershipPattern.kindRule(declaration, project);
            String evidence = kind == null ? "" : kind.propertyPid() + " = " + String.join(", ", kind.evidenceQids());
            // A self-reference presupposes membership, so only the kind rule can explain it here.
            if (source.ownerClass().equals(declaration.className())) {
                return evidence.isBlank() ? "" : "Classified from acquired entities when " + evidence;
            }
            if (kind != null) {
                return MembershipPattern.describe(declaration, project) + " · represented as "
                        + declaration.className() + " when " + evidence;
            }
        }
        if (MembershipPattern.schemaOnlyBase(declaration, project)) return "Provides schema for subclasses";
        if (pattern == MembershipPattern.UNCONFIGURED || pattern == MembershipPattern.POPULATION) return "";
        return MembershipPattern.describe(declaration, project);
    }

    private static List<String> additiveGraphs(GeneratedProjectModel project, GeneratedClassModel declaration) {
        if (project == null) return List.of();
        return project.buildOperations().stream()
                .filter(op -> op.kind() == BuildOperation.Kind.APPLY_GRAPH_DECISIONS)
                .map(op -> op.target(project)).filter(Objects::nonNull)
                .filter(graph -> graph.graphSource() != null
                        && declaration.className().equals(graph.graphSource().outputClassName())
                        && GraphResults.populationOperation(graph.graphSource()) == PopulationOperation.ADD)
                .map(GeneratedClassModel::className).distinct().toList();
    }

    /** The population selections this class is configured to publish, whether or not built yet. */
    public static List<String> buildPublications(GeneratedProjectModel project, GeneratedClassModel declaration) {
        return project.buildOperations().stream()
                .filter(op -> op.kind() == BuildOperation.Kind.PUBLISH_POPULATION)
                .map(op -> op.selectionTarget(project))
                .filter(PopulationSelection.class::isInstance).map(PopulationSelection.class::cast)
                .filter(selection -> declaration.className().equals(selection.className()))
                .map(Selection::name).distinct().toList();
    }

    private static String declarationDescription(
            GeneratedClassModel declaration, CompiledClass compiled) {
        String owner = declaration.isImported()
                ? "Imported from model '" + declaration.importedFrom() + "'"
                : "Declared in this project";
        return compiled.hasBase() ? owner + "; extends " + compiled.baseClassName() : owner;
    }

    /**
     * Which job a field does on a reified statement.
     *
     * <p>Read from compilation, not guessed again here: compilation delegates the
     * subject/value decisions to {@code StatementFieldSemantics} and carries the
     * resulting production kind and resolved value field. The explanation consumes
     * those decisions so it cannot develop a second statement grammar.
     * Whether a qualifier also DISTINGUISHES two records is the canonical key's answer,
     * and it is a real difference: the same person held the same position twice, and
     * only the dates tell those two records apart.
     */
    private static EffectiveClassExplanation.Part partOf(
            CompiledClass owner, domain.compile.CompiledField field) {
        if (owner == null || field == null || !owner.statementClass()) {
            return EffectiveClassExplanation.Part.PLAIN;
        }
        // The RESOLVED subject role, not the raw production kind. A model that never
        // marked its subject explicitly still HAS one, and asking the stored kind alone
        // dropped it into "said about it" with nothing filling it.
        if (owner.statementSource().subjectField().equals(field.name())) {
            return EffectiveClassExplanation.Part.SUBJECT;
        }
        if (owner.statementSource().valueField().equals(field.name())) {
            return EffectiveClassExplanation.Part.VALUE;
        }
        if (field.source().qualifier()) {
            return owner.canonical().keyFields().contains(field.name())
                    ? EffectiveClassExplanation.Part.DISTINGUISHING
                    : EffectiveClassExplanation.Part.DESCRIBING;
        }
        return EffectiveClassExplanation.Part.DESCRIBING;
    }

    /** The class an entity field points at, which says more than "Entity/Object". */
    private static String fieldType(domain.compile.CompiledField field) {
        String target = field.entityClassName();
        String base = target == null || target.isBlank()
                ? String.valueOf(field.type()) : target;
        return base + (field.collection() ? " list" : "");
    }

    /**
     * What puts a value in this field — the question a reader asks of a field, and the
     * one the declaration origin ("this project") does not answer. For a statement
     * class each part is filled differently: the subject comes from the statement, the
     * value from the statement's own property, a qualifier from its own PID.
     */
    private static String filledBy(
            CompiledClass owner, domain.compile.CompiledField field) {
        if (owner == null || field == null) return "";
        return switch (partOf(owner, field)) {
            case SUBJECT -> "the entity the statement is about";
            case VALUE -> {
                // No null check: VALUE is only returned for a statement class, and
                // statementClass() already proved the source non-null.
                var source = owner.statementSource();
                String named = field.source().displayProperty();
                String described = named.isBlank()
                        || named.equals(field.source().propertyPid())
                        ? source.displayProperty() : named;
                yield "the statement's value · " + described;
            }
            case DISTINGUISHING, DESCRIBING -> {
                String qualifier = field.source().displayQualifier();
                yield qualifier.isBlank() ? field.source().displayProperty()
                        : "qualifier · " + qualifier;
            }
            case PLAIN -> {
                yield field.source().productionKind()
                        == domain.config.FieldProductionKind.UNION
                        ? "union of " + String.join(", ",
                                field.source().unionSourcePaths())
                        : field.source().displayProperty();
            }
        };
    }

    private static Set<String> keyFields(GeneratedClassModel declaration) {
        var canonical = declaration.canonical();
        return canonical == null ? Set.of() : new LinkedHashSet<>(canonical.keyFields());
    }

    /**
     * What tells one record from another, and what happens when two still collide.
     * Without it a reader cannot tell why a class holds 179 records over 173 distinct
     * subject/value pairs.
     */
    private static String identityDescription(GeneratedClassModel declaration) {
        // Asked of the compiled plan, so this says what generation will do rather than
        // a second reading of the same fields. It also shows a STRUCTURAL key, which
        // listing key field names could not: an entity class is identified by its source
        // and a part by where it was produced, and neither is a field.
        var key = domain.compile.CanonicalizationPlans
                .of(declaration).key();
        if (key.isEmpty()) return "";
        return key.stream().map(Object::toString)
                .collect(java.util.stream.Collectors.joining(" + "));
    }

    /**
     * What becomes of the other fields when two candidates share the key.
     *
     * <p>The third stage, and the one that was invisible. It used to be one class-wide
     * sentence — "two records with the same key keep one" — which could not say that
     * Nobel's laureates combine while its category must agree. Per field, and only where
     * something can actually combine: a class whose fields are all key components says
     * so instead of listing nothing.
     */
    private static String reductionDescription(GeneratedClassModel declaration) {
        var plan = domain.compile.CanonicalizationPlans.of(declaration);
        if (!plan.identified()) return "";
        if (plan.reductionByField().isEmpty()) {
            return "every field is part of the key, so nothing is combined";
        }
        return plan.reductionByField().entrySet().stream()
                .map(entry -> entry.getKey() + ": " + entry.getValue())
                .collect(java.util.stream.Collectors.joining("; "));
    }

    private static String declarationOrigin(GeneratedClassModel declaration) {
        return declaration.isImported()
                ? "model " + declaration.importedFrom() : "this project";
    }

    private static EffectiveClassExplanation unavailable(String name, String reason) {
        // A model that could not be compiled has said nothing about uses either.
        return new EffectiveClassExplanation(name, "", "", List.of(), "", "",
                java.util.Optional.empty(),
                reason == null || reason.isBlank() ? "Effective class is unavailable" : reason);
    }

    private static EffectiveFieldExplanation unavailableField(String reason) {
        return new EffectiveFieldExplanation("", "", "", "", "", "",
                reason == null || reason.isBlank() ? "Effective field is unavailable" : reason);
    }
}

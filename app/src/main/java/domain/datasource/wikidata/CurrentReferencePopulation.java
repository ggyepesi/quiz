package domain.datasource.wikidata;

import domain.config.ClassSourceBindings;
import domain.config.FieldProductionKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ModelConfigurationReference;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationSource;
import domain.runtime.WikidataDynamicObject;
import wikidata.WikidataIds;
import work.Query;
import work.QueryContext;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Additional members nominated by a child-object field acquired in this run. */
public final class CurrentReferencePopulation implements AcquiringClassPopulationOperation {
    public static final String ID = "current-reference-members";
    private static final ParameterDescriptor OWNER = new ParameterDescriptor(
            "ownerClass", "Starting class", ParameterDescriptor.Kind.TEXT, true, "", List.of(),
            "A local class acquired before this population.");
    private static final ParameterDescriptor FIELD = new ParameterDescriptor(
            "field", "Reference field", ParameterDescriptor.Kind.TEXT, true, "", List.of(),
            "A related-objects field on the starting class whose target is this class.");

    public record Input(GeneratedProjectModel model, Collection<WikidataDynamicObject> members) { }

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Members from a field in this run"; }
    @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }
    @Override public List<ParameterDescriptor> parameters() { return List.of(OWNER, FIELD); }
    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
    }

    @Override public Optional<MethodDeclaration> methodDeclaration() {
        return Optional.of(new MethodDeclaration("currentReferenceMembers", SourceBindingSlot.ADDITIONAL_CLASS_POPULATION,
                parameters().stream().map(p -> MethodArgument.parameter("Text", p.key(), p)).toList()));
    }

    @Override public List<ModelConfigurationReference> configurationReferences(SourceBinding binding) {
        String owner = binding.recipe().parameter(OWNER.key());
        String field = binding.recipe().parameter(FIELD.key());
        if (owner.isBlank() || field.isBlank()) return List.of();
        return List.of(ModelConfigurationReference.fieldParameterReference(
                owner, field, FIELD.label(), OWNER.key(), FIELD.key(), true));
    }

    public static List<GeneratedClassModel> productionOrder(
            GeneratedProjectModel project, Collection<GeneratedClassModel> requested) {
        var ordered = new LinkedHashSet<GeneratedClassModel>();
        var visiting = new LinkedHashSet<GeneratedClassModel>();
        for (var clazz : requested) visitCurrentReferences(project, clazz, visiting, ordered);
        return List.copyOf(ordered);
    }

    private static void visitCurrentReferences(GeneratedProjectModel project, GeneratedClassModel clazz,
            Set<GeneratedClassModel> visiting, Set<GeneratedClassModel> ordered) {
        if (ordered.contains(clazz)) return;
        if (!visiting.add(clazz)) {
            throw new IllegalArgumentException("Current-run population cycle at " + clazz.className() + ".");
        }
        for (var recipe : ClassSourceBindings.additionalPopulationSources(clazz)) {
            if (WikidataDatasourceProvider.ID.equals(recipe.providerId()) && ID.equals(recipe.operationId())) {
                visitCurrentReferences(project, owner(project, clazz, recipe),
                        visiting, ordered);
            }
        }
        visiting.remove(clazz);
        ordered.add(clazz);
    }

    private static GeneratedClassModel owner(GeneratedProjectModel model, GeneratedClassModel target, SourceRecipe recipe) {
        String name = required(recipe, OWNER);
        var owner = model.findClass(name);
        if (owner == null || owner.isImported() || owner.populationSource() == null) {
            throw new IllegalArgumentException("Choose a local starting class with its own population: " + name);
        }
        if (owner.generationDepth() < 1) {
            throw new IllegalArgumentException("Set the generation depth of " + name + " to at least 1 to read its related objects.");
        }
        var field = field(model, owner, required(recipe, FIELD));
        if (field == null || field.mapping().productionKind() != FieldProductionKind.CHILD_OBJECTS
                || !target.className().equals(field.entityClassName())) {
            throw new IllegalArgumentException("Choose a related-objects field on " + name
                    + " targeting " + target.className() + ".");
        }
        if (domain.config.ReferenceCycles.of(model).onCycle(name, field)) {
            throw new IllegalArgumentException(name + "." + field.name() + " is on a population-producing reference cycle.");
        }
        return owner;
    }

    @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
        String ownerClass = required(recipe, OWNER);
        String field = required(recipe, FIELD);
        return new PopulationAcquisition(EntityRef.WIKIDATA, displayName(), new Query<>() {
            @Override public String purpose() { return "Read " + ownerClass + "." + field + " from this run"; }
            @Override public String skeleton() { return ownerClass + "." + field; }
            @Override public Map<String, String> parameters() { return recipe.parameters(); }
            @Override public int rowCount(AcquiredPopulation result) { return result.members().size(); }

            @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                var input = context.require(Input.class);
                var declaration = field(input.model(), input.model().findClass(ownerClass), field);
                String property = declaration.mapping().propertyPid();
                return context.step(purpose(), "Current run", skeleton(), parameters(), step -> {
                    var sources = new LinkedHashMap<EntityRef, LinkedHashSet<PopulationSource>>();
                    var owners = input.members().stream().filter(member -> member.directClassNames().stream()
                            .anyMatch(type -> input.model().isSameOrSubclass(type, ownerClass)))
                            .sorted(java.util.Comparator.comparing(WikidataDynamicObject::qid)).toList();
                    for (var owner : owners) {
                        context.cancellation().throwIfCancelled();
                        Object value = owner.get(field);
                        Collection<?> references = value instanceof Collection<?> values ? values
                                : value == null ? List.of() : List.of(value);
                        for (var member : references) {
                            if (!(member instanceof WikidataDynamicObject reference)
                                    || !WikidataIds.isQid(reference.qid())) continue;
                            var evidence = sources.computeIfAbsent(EntityRef.wikidata(reference.qid()),
                                    ignored -> new LinkedHashSet<>());
                            String subject = declaration.mapping().direction() == domain.config.RuleDirection.ROOT_TO_ITEM
                                    ? owner.qid() : reference.qid();
                            if (WikidataIds.isQid(subject) && WikidataIds.isPid(property)) {
                                evidence.add(new PopulationSource(EntityRef.WIKIDATA, subject, property,
                                        "https://www.wikidata.org/wiki/" + subject + "#" + property));
                            }
                        }
                    }
                    var citations = new LinkedHashMap<EntityRef, List<PopulationSource>>();
                    sources.forEach((id, evidence) -> citations.put(id, List.copyOf(evidence)));
                    return new AcquiredPopulation(List.copyOf(sources.keySet()), List.of(), citations);
                });
            }
        });
    }

    private static domain.config.GeneratedFieldModel field(
            GeneratedProjectModel model, GeneratedClassModel owner, String name) {
        return owner.effectiveFields(model).stream().filter(field -> name.equals(field.name()))
                .findFirst().orElse(null);
    }

    private static String required(SourceRecipe recipe, ParameterDescriptor parameter) {
        String value = recipe.parameter(parameter.key()).trim();
        if (value.isBlank()) throw new IllegalArgumentException(parameter.label() + " is required.");
        return value;
    }
}

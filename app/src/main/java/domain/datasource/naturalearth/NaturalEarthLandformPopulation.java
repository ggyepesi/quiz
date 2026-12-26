package domain.datasource.naturalearth;

import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.ClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationRequest;
import domain.datasource.api.acquisition.PopulationSource;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Supplies the Wikidata identities for which the selected landform map can draw a feature. */
record NaturalEarthLandformPopulation(List<MapGeometryLayers.Layer> layers)
        implements AcquiringClassPopulationOperation, ClassPopulationOperation, MapGeometryLayers.FromMethod {
    private static final String FEATURE = "feature";
    private static final String ENGLISH_NAME_FALLBACK = "englishNameFallback";
    private static final ParameterDescriptor FEATURE_PARAMETER = new ParameterDescriptor(
            FEATURE, "Geometry method", ParameterDescriptor.Kind.CHOICE, true, "",
            Arrays.stream(NaturalEarthLandforms.Kind.values()).map(kind -> kind.method).toList(),
            "Read the same declared Natural Earth layers as this map method.");
    private static final ParameterDescriptor FALLBACK_PARAMETER = new ParameterDescriptor(
            ENGLISH_NAME_FALLBACK, "Use Natural Earth English name if Wikidata has no label",
            ParameterDescriptor.Kind.BOOLEAN, false, "false", List.of(),
            "Use the English name on the same feature that supplied the map geometry.");

    @Override public String id() { return "landformPopulation"; }
    @Override public String displayName() { return "Natural Earth landforms"; }
    @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }
    @Override public List<ParameterDescriptor> parameters() { return List.of(FEATURE_PARAMETER, FALLBACK_PARAMETER); }
    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
    }
    @Override public Optional<MethodDeclaration> methodDeclaration() {
        return Optional.of(new MethodDeclaration(id(), SourceBindingSlot.CLASS_POPULATION,
                List.of(MethodArgument.parameter("Text", FEATURE, FEATURE_PARAMETER),
                        MethodArgument.parameter("Boolean", ENGLISH_NAME_FALLBACK, FALLBACK_PARAMETER))));
    }

    @Override public String geometryMethod(SourceRecipe recipe) { return kind(recipe).method; }

    @Override public NaturalEarthLandformPopulation withGeometryLayers(List<MapGeometryLayers.Layer> layers) {
        return new NaturalEarthLandformPopulation(MapGeometryLayers.ordered(layers));
    }

    @Override public PreparedSourceOperation prepare(SourceBinding binding) {
        return AcquiringClassPopulationOperation.super.prepare(binding);
    }

    @Override public PopulationRequest selection(SourceRecipe recipe) {
        return PopulationRequest.explicit(EntityRef.WIKIDATA, population(configuredKind(recipe), false).members());
    }

    @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
        var feature = configuredKind(recipe);
        boolean useEnglishName = Boolean.parseBoolean(recipe.parameter(ENGLISH_NAME_FALLBACK));
        String label = "Natural Earth " + feature.method + " population";
        return new PopulationAcquisition(EntityRef.WIKIDATA, label, new Query<>() {
            @Override public String purpose() { return "Read " + label; }
            @Override public String skeleton() { return String.join("\n", layers.stream()
                    .map(MapGeometryLayers.Layer::sourceUrl).toList()); }
            @Override public Map<String, String> parameters() { return recipe.parameters(); }
            @Override public int rowCount(AcquiredPopulation result) { return result.members().size(); }

            @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                return context.step(purpose(), "Natural Earth", skeleton(), parameters(), log -> {
                    context.cancellation().throwIfCancelled();
                    return population(feature, useEnglishName);
                });
            }
        });
    }

    private AcquiredPopulation population(NaturalEarthLandforms.Kind feature, boolean useEnglishName) {
        var members = new LinkedHashMap<EntityRef, List<PopulationSource>>();
        var unresolved = new ArrayList<String>();
        for (String id : NaturalEarthLandforms.candidateIds(feature, layers)) {
            var match = NaturalEarthLandforms.match(feature, layers, id);
            if (match == null) {
                unresolved.add(id + " (no unique usable geometry)");
            } else {
                var layer = match.layer();
                String fallback = useEnglishName ? NaturalEarthLandforms.englishName(feature, layer, id) : null;
                members.put(EntityRef.wikidata(id), List.of(new PopulationSource(
                        NaturalEarthDatasourceProvider.ID, id, layer.name(), layer.sourceUrl(), fallback)));
            }
        }
        return new AcquiredPopulation(List.copyOf(members.keySet()), unresolved, members);
    }

    private NaturalEarthLandforms.Kind configuredKind(SourceRecipe recipe) {
        var feature = kind(recipe);
        if (layers.isEmpty()) throw new IllegalArgumentException("Choose a map method with declared geometry layers.");
        layers.forEach(layer -> NaturalEarthLandforms.validate(feature, layer));
        return feature;
    }

    private static NaturalEarthLandforms.Kind kind(SourceRecipe recipe) {
        String selected = recipe.parameter(FEATURE);
        return Arrays.stream(NaturalEarthLandforms.Kind.values()).filter(kind -> kind.method.equals(selected))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Choose a landform map method."));
    }
}

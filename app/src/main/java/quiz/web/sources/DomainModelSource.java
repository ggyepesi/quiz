package quiz.web.sources;

import domain.DomainModel;
import domain.config.ClassKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.OpenMapBinding;
import domain.config.VocabularySelection;
import domain.datasource.schema.FieldType;
import domain.group.ViewableGroup;
import domain.transform.app.ConfiguredGroups;
import domain.transform.ui.ProjectBacking;
import objectview.Viewable;
import objectview.facet.Facet;
import objectview.facet.FacetGrouper;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import quiz.web.ViewableSource;
import quiz.web.ViewableStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A generic {@link ViewableSource} over a {@link DomainModel} — serves the domain's
 * instances of one type. The unified seam: the SAME abstraction that powers the
 * transform workbench serves the web, so any domain (a Wikidata snapshot, a
 * built-in Viewable domain, an in-memory transform result) is servable without a
 * bespoke source or a generated model. Loads lazily and shares one loaded domain
 * across its per-type sources.
 *
 * <p>Uses the domain's groups by default. Callers can pass explicit {@link Facet}s
 * from a view configuration to group the same members.
 */
public final class DomainModelSource implements ViewableSource {

    /** Loads the domain on first access (may be slow / throw). */
    public interface Loader {
        DomainModel get() throws Exception;
    }

    /** How the configured facets shape the tree: FLAT lays every facet out as a
     *  parallel dimension off the root; NESTED drills down facet by facet. */
    public enum GroupMode { FLAT, NESTED }

    private final String type;
    private final Loader loader;
    private final List<Facet<Viewable>> facets;
    private final GroupMode mode;
    private final String rootName;
    private DomainModel cached;
    private List<Viewable> instances;

    public DomainModelSource(String type, Loader loader) {
        this(type, loader, List.of(), GroupMode.NESTED, null);
    }

    /** @param facets view facets to apply, or empty to use the domain's groups */
    public DomainModelSource(String type, Loader loader, List<Facet<Viewable>> facets) {
        this(type, loader, facets, GroupMode.NESTED, null);
    }

    public DomainModelSource(String type, Loader loader, List<Facet<Viewable>> facets,
                             GroupMode mode, String rootName) {
        this.type = type;
        this.loader = loader;
        this.facets = facets == null ? List.of() : facets;
        this.mode = mode == null ? GroupMode.NESTED : mode;
        this.rootName = rootName == null || rootName.isBlank() ? type : rootName;
    }

    @Override public String type() { return type; }

    @Override public synchronized List<Viewable> load() throws Exception {
        if (instances == null) {
            instances = domain().instancesOf(type).stream()
                    .sorted(Comparator.comparing(Viewable::getDisplayName,
                            Comparator.nullsFirst(String.CASE_INSENSITIVE_ORDER)))
                    .toList();
        }
        return instances;
    }

    @Override public FieldSchema fieldSchema(String logicalType) {
        try {
            return domain().fieldSchema(logicalType);
        } catch (Exception failure) {
            throw new IllegalStateException("Could not load the schema for " + logicalType, failure);
        }
    }

    @Override public String cardType(Viewable instance) throws Exception {
        String primary = instance.typeName();
        DomainModel model = domain();
        if (model.isSubclassOf(primary, type)) return primary;
        String compatible = model.mostSpecificClass(instance, type);
        return compatible == null ? primary : compatible;
    }

    @Override public List<OpenMapInput> openMapInputs(Viewable instance, String logicalType) throws Exception {
        var model = savedModel(domain());
        if (model == null) return List.of();
        var fields = FieldSet.of(instance, fieldSchema(logicalType));
        return OpenMapBinding.calls(model, model.findClass(logicalType)).stream()
                .map(call -> new OpenMapInput(model, call, fields)).toList();
    }

    @Override public objectview.group.ViewableGroup<?> rootGroup() throws Exception {
        if (facets.isEmpty()) return ConfiguredGroups.forClass(domain(), type, load());
        return mode == GroupMode.FLAT
                ? FacetGrouper.group(ViewableGroup::new, rootName, load(), facets)
                : FacetGrouper.groupNested(ViewableGroup::new, rootName, load(), facets);
    }

    @Override public List<Coverage.FieldCoverage> coverage() throws Exception {
        var domain = domain();
        var model = savedModel(domain);
        Map<String, Dimension> paths = new LinkedHashMap<>();
        FieldSchema schema = domain.fieldSchema(type);
        if (schema != null) {
            for (FieldRef field : schema.fields()) {
                if (field.role().domainValue() && !field.structural()) {
                    paths.putIfAbsent(field.name(),
                            new Dimension(field.label(), field.name(), Dimension.Kind.VALUE));
                }
            }
        }
        for (String[] path : nestedVocabularyPaths(type, model)) {
            paths.putIfAbsent(path[0], new Dimension(path[1], path[0], Dimension.Kind.VALUE));
        }
        Map<String, String> expectations = new LinkedHashMap<>();
        paths.keySet().forEach(path -> expectations.put(path, expectation(model, type, path)));
        return Coverage.of(load(), List.copyOf(paths.values()), expectations);
    }

    // One hop to a referenced class, then a field declared against a vocabulary.
    static List<String[]> nestedVocabularyPaths(String type, GeneratedProjectModel model) {
        var owner = model == null ? null : model.findClass(type);
        if (owner == null) return List.of();
        List<String[]> paths = new ArrayList<>();
        for (var field : owner.effectiveFields(model)) {
            if (field.type() != FieldType.ENTITY) continue;
            var target = model.findClass(field.entityClassName());
            if (target == null) continue;
            for (var nested : target.effectiveFields(model)) {
                if (nested.type() == FieldType.ENTITY && !nested.entityClassName().isBlank()
                        && model.findClass(nested.entityClassName()) == null
                        && model.findSelection(nested.entityClassName()) instanceof VocabularySelection) {
                    paths.add(new String[] {field.name() + "." + nested.name(), nested.name()});
                }
            }
        }
        return paths;
    }

    private static String expectation(GeneratedProjectModel model, String type, String path) {
        GeneratedFieldModel field = null;
        GeneratedClassModel owner = model == null ? null : model.findClass(type);
        for (String segment : path.split("\\.")) {
            if (owner == null) return "NONE";
            field = owner.effectiveFields(model).stream().filter(f -> segment.equals(f.name()))
                    .findFirst().orElse(null);
            if (field == null) return "NONE";
            owner = model.findClass(field.entityClassName());
        }
        return field == null ? "NONE" : field.expectation().name();
    }

    private static GeneratedProjectModel savedModel(DomainModel domain) {
        ProjectBacking project = domain.capability(ProjectBacking.class);
        return project == null ? null : project.projectModel();
    }

    private synchronized DomainModel domain() throws Exception {
        if (cached == null) {
            cached = loader.get();
        }
        return cached;
    }

    public static void register(ViewableStore store, DomainModel domain) {
        register(store, "", domain);
    }

    /** Publish the class schemas and populations of one already-loaded domain. */
    public static List<String> register(ViewableStore store, String name, DomainModel domain) {
        var model = savedModel(domain);
        List<String> addresses = new ArrayList<>();
        for (String type : domain.servedTypes()) {
            var declared = model == null ? null : model.findClass(type);
            // Graph annotations are records of discovery runs, even in old snapshots
            // that stamped them as top-level members.
            if (declared != null && declared.classKind() == ClassKind.GRAPH) continue;
            store.register(new DomainModelSource(type, () -> domain), name);
            addresses.add(new ViewableStore.Address(name, type).toString());
        }
        if (!addresses.isEmpty()) store.registerGroupLinks(name, domain);
        return List.copyOf(addresses);
    }
}

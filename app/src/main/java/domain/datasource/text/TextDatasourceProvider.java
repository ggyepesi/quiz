package domain.datasource.text;

import domain.config.TextSource;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.ModelConfigurationReference;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.perseus.PerseusChapterUrn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A review operation over the model's declared editions, not over an article correspondence. */
public final class TextDatasourceProvider implements DatasourceProvider {
    public static final String ID = "text-sources";
    public static final String TEXT_PASSAGE_INSTANCES = "text-passage-instances";
    public static final String TEXT_SOURCES = "textSources";
    public static final String PASSAGE_TEXT_FIELD = "passageTextField";
    public static final String PASSAGE_SOURCE_FIELD = "passageSourceField";
    public static final String PASSAGE_TITLE_FIELD = "passageTitleField";
    public static final String PASSAGE_PART_FIELD = "passagePartField";
    public static final String PASSAGE_REFERENCES_FIELD = "passageReferencesField";

    private static final SourceEffect PASSAGE_REVIEW = SourceEffect.of("Authored passages",
            List.of(SourceEffect.Stage.FIND_DATA), SourceEffect.change(SourceEffect.Kind.CREATE_ON_ACCEPT));

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Configured text sources"; }
    @Override public List<? extends DatasourceOperation> operations() {
        return List.of(new TextPassageInstances());
    }

    /** Read-only description of a declared document input; neither resolves nor fetches it. */
    public static List<String> documentOverview(TextSource source) {
        if (source.site() == TextSource.Site.CITED_PASSAGE) {
            return List.of("Form: An exact saved passage.", "Scope: " + source.description(),
                    "Support: The selected wording and its citation.",
                    "Permission: Read the saved text without fetching the publication.");
        }
        String divisions = source.site().hasConfigurableDivision() ? source.division().label()
                : "Numbered sections from the edition";
        String locatorKind = source.site() == TextSource.Site.PERSEUS ? "edition chapters" : "pages";
        String locations = source.pages().isEmpty() ? "No " + locatorKind + " configured."
                : "Configured " + locatorKind + ": " + String.join(", ", source.pages()) + ".";
        String work = source.workQid().isBlank() ? "No work configured." : "Work: " + source.workQid() + ".";
        return List.of(
                "Form: Cited text passages from " + source.site().label() + ". " + divisions + ".",
                "Scope: Document or edition, not a corpus-wide search. " + work + " " + locations,
                "Support: The wording at the cited location. A mention can suggest a link to a loaded"
                        + " instance for review; it does not establish a domain relation or membership.",
                "Permission: If a recipe names this source, " + PASSAGE_REVIEW.runsDuringText()
                        + " " + PASSAGE_REVIEW.changesText() + ". Looking at this overview sends no requests.",
                "Reuse rights: Check the exact edition or page. This overview does not verify its terms.",
                "Example: " + passageExample(source));
    }

    private static String passageExample(TextSource source) {
        String problem = source.locatorProblem();
        if (!problem.isEmpty()) return problem;
        String location = source.pages().getFirst();
        if (source.site().hasConfigurableDivision()) {
            return location + " → one passage for each of its "
                    + source.division().label().toLowerCase(Locale.ROOT) + ".";
        }
        var chapter = PerseusChapterUrn.parse(location);
        String citation = "…:" + chapter.book() + "." + chapter.chapter();
        return location + " → one passage per numbered section (illustrative citations: "
                + citation + ".1, " + citation + ".2; not fetched).";
    }

    /**
     * One proposed target-class instance per passage of the work's named text sources.
     * A text source is a project declaration (a work's texts are not reachable through its
     * Wikidata sitelink), so the recipe names text sources by declaration id and a work
     * reads those whose work is itself; each source's own divisions bound each passage;
     * names in a passage propose loaded instances for an optional reference field, for
     * review only.
     */
    private record TextPassageInstances() implements DatasourceOperation {
        @Override public SourceEffect effect(SourceBinding binding) {
            return PASSAGE_REVIEW;
        }
        @Override public String id() { return TEXT_PASSAGE_INSTANCES; }
        @Override public String displayName() { return "Text passages as instances"; }
        @Override public String summary(SourceBinding binding) {
            TextPassageInstanceSpec spec = textPassageInstances(binding);
            return spec.configured() ? "Text passages — " + spec.description()
                    : "Text passages — incomplete";
        }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(
                    new ParameterDescriptor(TEXT_SOURCES, "Text sources",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Declaration ids of the project's text sources, separated by |; "
                                    + "each work reads the text sources of that work"),
                    new ParameterDescriptor(PASSAGE_TEXT_FIELD, "Passage text field",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Text field on the proposed instance"),
                    new ParameterDescriptor(PASSAGE_SOURCE_FIELD, "Source instance field",
                            ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                            "Reference field on the proposed instance that receives the source"),
                    new ParameterDescriptor(PASSAGE_TITLE_FIELD, "Title field",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Optional text field that receives page, chapter and first words"),
                    new ParameterDescriptor(PASSAGE_PART_FIELD, "Part field",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Optional text field that receives the part of the work the "
                                    + "passage is in, as named by its source"),
                    new ParameterDescriptor(PASSAGE_REFERENCES_FIELD, "Named instances field",
                            ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                            "Optional reference list that receives loaded instances the "
                                    + "passage names uniquely, for review"));
        }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, "model");
        }
        @Override public List<ModelConfigurationReference> configurationReferences(
                SourceBinding binding) {
            TextPassageInstanceSpec spec = textPassageInstances(binding);
            List<ModelConfigurationReference> references = new ArrayList<>();
            for (String id : spec.textSources()) {
                references.add(ModelConfigurationReference.textSourceReference(
                        id, "text source", TEXT_SOURCES, true));
            }
            record Target(String field, String label, boolean required) { }
            for (var target : List.of(
                    new Target(spec.textField(), "passage text field", true),
                    new Target(spec.sourceField(), "source instance field", true),
                    new Target(spec.titleField(), "passage title field", false),
                    new Target(spec.partField(), "passage part field", false),
                    new Target(spec.referencesField(), "named instances field", false))) {
                if (!target.field().isBlank()) {
                    references.add(ModelConfigurationReference.bindingTargetField(
                            target.field(), target.label(), target.required()));
                }
            }
            return List.copyOf(references);
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            TextPassageInstanceSpec spec = textPassageInstances(binding);
            return new PreparedSourceOperation(TEXT_PASSAGE_INSTANCES,
                    displayName(),
                    PreparedSourceOperation.Execution.RETAIN,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " — review one target-class instance per passage",
                    Map.of(
                            "input", spec.textSources().size() + " text source(s)",
                            "operation", "Read the work’s configured text sources at their "
                                    + "authored divisions; propose one instance per passage",
                            "output", "Fill " + spec.textField() + " with the passage and "
                                    + spec.sourceField() + " with its source instance"
                                    + (spec.referencesField().isBlank() ? ""
                                            : "; propose uniquely named loaded instances for "
                                                    + spec.referencesField())),
                    spec, List.of());
        }
    }

    /** The text sources the recipe reads, by declaration id, and the target-class fields. */
    public record TextPassageInstanceSpec(
            List<String> textSources,
            String textField, String sourceField, String titleField, String partField,
            String referencesField) {
        public TextPassageInstanceSpec {
            textSources = textSources == null ? List.of() : List.copyOf(textSources);
            textField = textField == null ? "" : textField.trim();
            sourceField = sourceField == null ? "" : sourceField.trim();
            titleField = titleField == null ? "" : titleField.trim();
            partField = partField == null ? "" : partField.trim();
            referencesField = referencesField == null ? "" : referencesField.trim();
        }
        public boolean configured() {
            return !textSources.isEmpty() && !textField.isBlank() && !sourceField.isBlank();
        }
        public String description() {
            return textSources.size() + " text source(s)";
        }
    }

    /** Whether the binding is this provider's text-passage-instances recipe. */
    public static boolean textPassageInstanceOperation(SourceBinding binding) {
        return binding != null && binding.recipe() != null
                && ID.equals(binding.recipe().providerId())
                && TEXT_PASSAGE_INSTANCES.equals(binding.recipe().operationId());
    }

    public static TextPassageInstanceSpec textPassageInstances(SourceBinding binding) {
        if (!textPassageInstanceOperation(binding)) {
            return new TextPassageInstanceSpec(List.of(), "", "", "", "", "");
        }
        var recipe = binding.recipe();
        List<String> ids = new ArrayList<>();
        for (String id : recipe.parameter(TEXT_SOURCES).split("\\|")) {
            String clean = id.trim();
            if (!clean.isEmpty() && !ids.contains(clean)) ids.add(clean);
        }
        return new TextPassageInstanceSpec(ids,
                recipe.parameter(PASSAGE_TEXT_FIELD), recipe.parameter(PASSAGE_SOURCE_FIELD),
                recipe.parameter(PASSAGE_TITLE_FIELD), recipe.parameter(PASSAGE_PART_FIELD),
                recipe.parameter(PASSAGE_REFERENCES_FIELD));
    }

}

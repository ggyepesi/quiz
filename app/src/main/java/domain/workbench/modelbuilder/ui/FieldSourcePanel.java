package domain.workbench.modelbuilder.ui;

import domain.config.TableReferenceMaps;
import domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation;
import domain.config.RelatedObjectLookup;

import com.fasterxml.jackson.databind.JsonNode;
import domain.DomainSchemas;
import domain.build.FieldSourceTargeting;
import objectview.field.ViewableContractFieldSet;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigEditor;
import domain.config.FieldSourceBindings;
import domain.config.FieldSourceMapping.StartingSubject;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleTextProjection;
import domain.runtime.WikidataDynamicObject;
import domain.workbench.ui.GroupedChoiceButton;
import domain.workbench.ui.GeometryLayersPanel;
import domain.workbench.ui.SourceChoicePicker;
import domain.workbench.ui.SimpleDocumentListener;
import domain.provenance.WikidataStatementSource;
import domain.datasource.wikidata.CatalogueReferenceFallback;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import wikidata.ui.WikidataLabels;
import domain.workbench.ui.OrderedChoiceList;
import domain.config.RelatedRankCriterion;
import objectview.Viewable;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.EvidenceRecipes;
import domain.datasource.text.TextDatasourceProvider;
import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.BindingScope;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.schema.FieldType;
import domain.config.InverseFieldResolution;

import wikidata.WikidataIds;

import objectview.utils.swing.GridBagUtils;

import domain.compile.ProjectModelCompiler;
import domain.compile.codegen.GeneratedViewableSourceGenerator;
import domain.compile.filter.WikidataValueFilterOperator;
import domain.compile.rule.RuleNode;
import domain.compile.rule.RuleTreeCompiler;
import wikidata.explore.WikidataProperty;
import wikidata.explore.WikidataPropertyScore;
import wikidata.explore.query.logical.PreviewRelatedPopulationTypesQuery;
import domain.config.*;
import domain.workbench.execution.ui.SwingQueryRunner;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import domain.workbench.ui.DatasourceOperationForm;
import domain.workbench.ui.DbpediaPropertyPicker;
import domain.workbench.ui.FieldDefinitionPanel;
import domain.workbench.ui.WikipediaCategoryPicker;
import domain.workbench.ui.WikipediaInfoboxPicker;
import domain.workbench.ui.ConfigurationTreePanel;
import domain.datasource.graph.GraphExpansionPolicy;
import process.swing.Dialogs;


public class FieldSourcePanel extends JPanel {

    private static final String NEW_CLASS_SENTINEL = "New class...";
    private static final String NEW_VOCAB_SENTINEL = "New vocabulary...";

    private GeneratedFieldModel field;
    private GeneratedProjectModel projectModel;
    private boolean inspectingSavedField;
    private boolean allowsImportedSourceOverrides;
    // Evaluated on every edit, never captured: a class renamed or added since this
    // panel was built must appear in the target list without rebuilding anything.
    private java.util.function.Supplier<java.util.List<String>> targetClassCandidates =
            java.util.List::of;
    private SwingQueryRunner queryRunner;
    private SwingQueryRunner relatedPreviewRunner;
    private Supplier<? extends Collection<? extends Viewable>> sourceInstances = List::of;

    private final JButton discoverExternalButton = new JButton("Discover properties");
    // Optional Wikipedia (DBpedia) fallback for this field — used per instance only when the
    // primary source has no usable value (persisted on the field model).
    private final JButton fallbackButton = new JButton("Set Wikipedia fallback…");
    private final JButton clearFallbackButton = new JButton("Clear");
    private final JLabel fallbackLabel = new JLabel("none");
    private final JButton categoryButton = new JButton("Configure…");
    private final JButton clearCategoryButton = new JButton("Clear");
    private final JLabel categoryLabel = new JLabel("none");
    private enum CandidateEvidenceChoice {
        NONE("None"),
        INTRODUCTION_MENTIONS("Loaded target instances mentioned in the introduction"),
        INFOBOX_ROW_LINKS("Loaded target instances linked from a rendered infobox row"),
        ARTICLE_SENTENCE_LINKS("Linked members in one article sentence during Build"),
        TABLE_COLUMN_LINKS(
                "Loaded target instances linked from one article table column"),
        TABLE_ROW_INSTANCES("One target instance per configured article table row"),
        ARTICLE_PASSAGES("Bounded passages from the full article"),
        ARTICLE_PASSAGE_INSTANCES(
                "One target instance per bounded article passage"),
        TEXT_PASSAGE_INSTANCES(
                "One target instance per passage of the work's text sources");

        private final String label;
        CandidateEvidenceChoice(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }
    private final ConfiguredConstructList<domain.datasource.api.SourceBinding,
            CandidateEvidenceChoice> candidateEvidenceRecipes =
            new ConfiguredConstructList<>("Configured evidence recipes");
    private final JTextField infoboxEvidenceKeyField = new JTextField(24);
    private final JCheckBox infoboxGroupList = new JCheckBox("Group-side list for corroborated membership");
    private final JCheckBox applyInfoboxLinksDuringBuild = new JCheckBox(
            "Add exact links during Build; review conflicts");
    private final JCheckBox addPublishedInfoboxLinks = new JCheckBox(
            "Add missing links to published cards from retained rows");
    private final JCheckBox fillMissingInfoboxStatement = new JCheckBox(
            "Fill a missing relationship during Build");
    private final JCheckBox preferInfoboxStatementMap = new JCheckBox("Prefer infobox with Wikidata fallback");
    private final JTextField infoboxOwnersForReview = new JTextField(24);
    private final JTextField authoritativeInfoboxOwner = new JTextField(12);
    private final JTextField infoboxStatementQualifierField = new JTextField(16);
    private final JTextField infoboxStatementQualifierValue = new JTextField(12);
    private final JTextField infoboxStatementQualifierHeadings = new JTextField(30);
    private final JCheckBox infoboxOnlyNamedOwner = new JCheckBox("Read only the named owner");
    private final JTextField infoboxExcludedTitles = new JTextField(24);
    private final JTextField evidenceOwnerQidField = new JTextField(12);
    private final JTextField sentencePrefixField = new JTextField(30);
    private final JTextField introductionLinkAfterField = new JTextField(30);
    private final JTextField tableEvidenceSectionField = new JTextField(28);
    private final JTextField tableEvidenceNameField = new JTextField(24);
    private final JTextField tableContextColumnField = new JTextField(24);
    private final JTextField tableEvidenceColumnField = new JTextField(24);
    private final JComboBox<String> passageTextFieldBox = new JComboBox<>();
    private final JComboBox<String> passageSourceFieldBox = new JComboBox<>();
    private final JComboBox<String> passageBlockKindBox = new JComboBox<>();
    private final JComboBox<String> tableRowTargetClassBox = new JComboBox<>();
    private final JComboBox<String> tableRowDetailsFieldBox = new JComboBox<>();
    private final JComboBox<String> tableRowSourceFieldBox = new JComboBox<>();
    private final JComboBox<String> tableRowReferencesFieldBox = new JComboBox<>();
    // Text sources are project declarations named by id; the list shows their names.
    private final OrderedChoiceList<String> textPassageSources = new OrderedChoiceList<>(true);
    private final JComboBox<String> textPassageTextFieldBox = new JComboBox<>();
    private final JComboBox<String> textPassageSourceFieldBox = new JComboBox<>();
    private final JComboBox<String> textPassageTitleFieldBox = new JComboBox<>();
    private final JComboBox<String> textPassagePartFieldBox = new JComboBox<>();
    private final JComboBox<String> textPassageNamedFieldBox = new JComboBox<>();
    private final JButton examplesButton = new JButton("Examples…");
    private final JLabel applyStatusLabel = new JLabel(" ");

    private Consumer<Void> afterChange = v -> {};
    // Rows hidden when they cannot apply to the field being configured. Only rows
    // whose rule ALREADY exists are held here; inventing a relevance rule in the
    // editor is how it drifts from what actually compiles.
    private FormRow productionRow;
    private FormRow directPropertyRow;
    private FormRow propertyDirectionRow;
    private FormRow inverseFieldRow;
    private FormRow exactInverseSourceRow;
    private FormRow populationRankRow;
    private FormRow referencePresenceRow;
    private FormRow unionSourcesRow;
    private FormRow unionFilterFieldRow;
    private FormRow unionFilterValueRow;
    private FormRow graphExpansionRow;
    private FormRow corroboratedMembershipRow;
    private FormRow linkPopulationRow;
    private final JCheckBox corroboratedMembership =
            new JCheckBox(CorroboratedMembershipInputs.POLICY_NAME);
    private final EffectiveClassPanel explanation = new EffectiveClassPanel();
    private String appliedMembershipDescription = "";
    private FormRow subjectFieldRow;
    private FormRow matchValueRow;
    private FormRow matchRoleRow;
    // Settings OF a qualifier. The qualifier source itself stays visible even where it
    // cannot apply, deliberately, so the class/field relationship is explicit — but
    // where there is no qualifier there is nothing about one to configure.
    private FormRow qualifierTimeRow;
    private FormRow qualifierItemLabelRow;
    private FormRow missingQualifierRow;
    private FormRow reifyRoleRow;
    private final JComponent evidenceReadsHeading = sectionLabel("Reads");
    private final JComponent evidenceActivitiesHeading = sectionLabel("Runs during");
    private final JComponent evidenceChangesHeading = sectionLabel("May change");
    private final JComponent evidenceScopeHeading = sectionLabel("Applies to");
    /** Each evidence heading and the rows laid out beneath it, up to the next heading.
     *  A heading shows exactly when one of its rows applies to the selected recipe. */
    private final Map<JComponent, List<FormRow>> evidenceHeadingRows = new java.util.LinkedHashMap<>();
    private FormRow sourceContextRow;
    private FormRow statementQualifierRow;
    private FormRow valueLanguageRow;
    private FormRow qualifierConditionRow;
    private FormRow allowedEntityValuesRow;
    private FormRow startingSubjectsRow;
    private FormRow relatedLimitRow;
    private FormRow parentRankLimitsRow;
    private FormRow catalogueFallbackRow;
    private final OrderedChoiceList<ParentRankLimit> parentRankLimits = new OrderedChoiceList<>(
            true, java.util.function.UnaryOperator.identity(), ParentRankLimit::throughRank);
    private FormRow relatedRankingRow;
    private FormRow additionalRankedCandidatesRow;
    private final OrderedChoiceList<RelatedRankCriterion> relatedRanking = new OrderedChoiceList<>(
            true, java.util.function.UnaryOperator.identity(), key -> List.of(key.kind(), key.field()));
    private final JButton chooseRankedCandidates = new JButton(SourceChoicePicker.CHOOSE);
    private String additionalRankedCandidates = "";
    private final StartingInstancesEditor startingInstances = new StartingInstancesEditor(this::resolveStartingSubject);
    private FormRow additionalRelationRow;
    private final JPanel additionalRelationSettings = new JPanel(new BorderLayout());
    private final JTextField additionalRelationProperty = new JTextField();
    private final JComboBox<RuleDirection> additionalRelationDirection = new JComboBox<>(RuleDirection.values());
    private final JTextField additionalRelationAbsentProperty = new JTextField();
    private FormRow passageTextFieldRow;
    private FormRow textPassageSourcesRow;
    private FormRow textPassageTextFieldRow;
    private FormRow textPassageSourceFieldRow;
    private FormRow textPassageTitleFieldRow;
    private FormRow textPassagePartFieldRow;
    private FormRow textPassageNamedFieldRow;
    private FormRow passageSourceFieldRow;
    private FormRow passageBlockKindRow;
    private FormRow infoboxEvidenceKeyRow;
    private FormRow infoboxGroupListRow;
    private FormRow infoboxBuildRow;
    private FormRow infoboxPublishedLinksRow;
    private FormRow infoboxFillMissingRow;
    private FormRow preferInfoboxStatementMapRow;
    private FormRow infoboxOwnersForReviewRow;
    private FormRow authoritativeInfoboxOwnerRow;
    private FormRow infoboxStatementQualifierFieldRow;
    private FormRow infoboxStatementQualifierValueRow;
    private FormRow infoboxStatementQualifierHeadingsRow;
    private FormRow infoboxOnlyNamedOwnerRow;
    private FormRow infoboxExcludedTitlesRow;
    private FormRow evidenceOwnerQidRow;
    private FormRow sentencePrefixRow;
    private FormRow introductionLinkAfterRow;
    private FormRow tableEvidenceSectionRow;
    private FormRow tableEvidenceNameRow;
    private FormRow tableEvidenceColumnRow;
    private FormRow tableContextColumnRow;
    private FormRow tableRowTargetClassRow;
    private FormRow tableRowDetailsFieldRow;
    private FormRow tableRowSourceFieldRow;
    private FormRow tableRowReferencesFieldRow;
    private boolean updatingTableRowFields;

    private Consumer<GeneratedFieldModel> afterApplyField = f -> {};
    private Consumer<String> onReloadField = key -> {};

    private final ConfigurationTreePanel configuration =
            new ConfigurationTreePanel("modelbuilder.field.configuration", "Field settings");
    private JPanel acquisitionForm;
    private final Map<String, JComponent> configurationDetails =
            new java.util.LinkedHashMap<>();

    private Map<String, WikidataProperty> propertyCache = Map.of();
    private boolean updatingObjectTypeBox = false;


    private final FieldDefinitionPanel fieldDefinitionPanel = new FieldDefinitionPanel();
    private final CollectionChartEditor collectionChart = new CollectionChartEditor();
    private static final LinkPopulationBound ANY_LINK_TARGET = new LinkPopulationBound("", "Any target");
    private final JComboBox<LinkPopulationBound> linkPopulationBox = new JComboBox<>();
    private final JTextField fieldNameField = fieldDefinitionPanel.nameField();
    private final JComboBox<domain.config.EdgeMembershipMode> edgeMembershipBox =
            new JComboBox<>(domain.config.EdgeMembershipMode.values());
    // Advanced: constrain related values to the chosen class's membership
    // (checked = INHERIT, unchecked = NONE). Replaces the "Edge membership" combo.
    private final JCheckBox onlyRelatedOfTypeBox =
            new JCheckBox("only related items that are the chosen class", true);

    private final JTextField relatedLimit = new JTextField(5);

    private final JComboBox<FieldType> typeBox = fieldDefinitionPanel.typeBox();
    private final JComboBox<String> objectTypeBox = fieldDefinitionPanel.targetTypeBox();
    private final JComboBox<FieldCardinality> shapeBox =
            fieldDefinitionPanel.cardinalityBox();
    private final JComboBox<FieldRenderMode> renderModeBox =
            fieldDefinitionPanel.renderModeBox();
    private final JComboBox<String> tableMapKey = new JComboBox<>();
    private FormRow tableMapKeyRow;

    private final JCheckBox requiredBox =
            new JCheckBox("Required (membership filter — drops entities without it)");

    // Post-transform expectation (#96) for a reified/statement class's field:
    // NONE / EXPECTED (keep + report the missing) / REQUIRED (drop the missing).
    private final JComboBox<domain.config.FieldExpectation> expectationBox =
            new JComboBox<>(domain.config.FieldExpectation.values());

    // Optional numeric filter on a numeric property (e.g. apparentMagnitude
    // <= 3 to keep bright/notable stars). "—" = no filter.
    private static final String NO_OP = "—";
    private final JComboBox<String> filterOpBox =
            new JComboBox<>(new String[]{NO_OP, "<=", "<", ">=", ">", "=", "!="});
    private final JTextField filterValueField = new JTextField(6);

    // Which way the property points. Only consumed for related-object edges:
    // outgoing = this entity has the property (?this Pxx ?value); incoming =
    // other entities point here (?value Pxx ?this), e.g. stars whose
    // "constellation" (P59) is this constellation.
    private final JComboBox<RuleDirection> directionBox =
            new JComboBox<>(RuleDirection.values());

    // How a related value is loaded: Auto decides; "Related objects"
    // (CHILD_OBJECTS) fetches full sub-objects with their own fields (a
    // sub-class, e.g. a constellation's stars with magnitude); "Related entity
    // values" keeps just id+label references that resolve within the set.
    /** Says what fills a field that acquisition does not. */
    private final javax.swing.JLabel producedBy = new javax.swing.JLabel(" ");
    // OWNER_REFERENCE is declared by the system on every owned class, never chosen:
    // it is offered only while that one field is shown (see showProductionKind).
    private final JComboBox<FieldProductionKind> productionBox =
            new JComboBox<>(java.util.Arrays.stream(FieldProductionKind.values())
                    .filter(kind -> kind != FieldProductionKind.OWNER_REFERENCE
                            && kind != FieldProductionKind.REFERENCE_PRESENT
                            && !StatementMapFields.isMapProduction(kind))
                    .toArray(FieldProductionKind[]::new));
    private final JComboBox<String> inverseFieldBox = new JComboBox<>();
    private final JComboBox<String> populationRankBox = new JComboBox<>();
    private final JComboBox<String> referencePresenceBox = new JComboBox<>();
    private final JCheckBox exactInverseSource = new JCheckBox("Exclude subclasses of the source class");
    // A union's sources are picked from the owning class's declared field tree with
    // the finite field picker the quiz key uses; a typed path is how a model drifts
    // from what it names (directive 14).
    private final JPanel unionSourcesHolder = new JPanel(new BorderLayout());
    private final JTextField unionFilterField = new JTextField(16);
    private final JTextField unionFilterValue = new JTextField(16);
    private objectview.viewconfig.ViewConfigEditor unionSourcesPicker;
    private GeneratedFieldModel unionPickerField;
    private final JComboBox<GraphExpansionPolicy> graphExpansionBox =
            new JComboBox<>(GraphExpansionPolicy.values());

    private final JTextField propertyPidField = new JTextField(10);
    private final JLabel directPropertyArgument = new JLabel("Property:");
    // For a field of a statement-reification class: the qualifier PID this field
    // draws from (e.g. P585 → year). Blank = a direct/value field.
    private final JTextField qualifierPidField = new JTextField(6);
    private final JTextField valueLanguageField = new JTextField(6);
    // Which statements of the property this field reads (QualifierCondition): only
    // those whose qualifier has one of the allowed values. Both blank = all of them.
    private final JTextField conditionQualifierField = new JTextField(6);
    private final JTextField conditionValuesField = new JTextField(14);
    private final JTextField allowedEntityValueIds = new JTextField();
    private final WikidataIdListEditor allowedEntityValues =
            new WikidataIdListEditor(allowedEntityValueIds, WikidataIdListEditor.Kind.QID);
    // The condition's form: the qualifier has one of the values, or is absent.
    private static final String CONDITION_ONE_OF = "is one of";
    private static final String CONDITION_ABSENT = "is absent";
    private final JComboBox<String> conditionTestBox =
            new JComboBox<>(new String[]{CONDITION_ONE_OF, CONDITION_ABSENT});
    private final JComboBox<QualifierDateMode> qualifierDateModeBox =
            new JComboBox<>(QualifierDateMode.values());
    private final JCheckBox qualifierItemLabel = new JCheckBox("Use the item’s label as text");
    private final JLabel propertyLabel = new JLabel("(not selected)");

    // COMPANION_MATCH: which of THIS record's fields form the match key — the
    // subject (the entity that carries the companion statement, e.g. nominee), the
    // value (matched to the companion's ps value), and the role (matched to the
    // companion's role qualifier). Subject blank = the reify source.
    private final JComboBox<String> subjectBox = new JComboBox<>();
    private final JComboBox<String> matchValueBox = new JComboBox<>();
    private final JComboBox<String> matchRoleBox = new JComboBox<>();

    // Reify decomposition (#92): for a qualifier field of a statement class.
    // What a statement-class ENTITY qualifier gets when the qualifier is absent
    // (MissingQualifierPolicy). "Auto" is the safe default: absence stays absent.
    private static final String POL_AUTO = "Auto (leave missing)";
    private static final String POL_SUBJECT = "Statement subject";
    private static final String POL_VALUE = "Statement value";
    private static final String POL_MISSING = "Leave missing";
    private final JComboBox<String> missingQualifierBox = new JComboBox<>(
            new String[]{POL_AUTO, POL_SUBJECT, POL_VALUE, POL_MISSING});

    // #99: the SEMANTIC role this qualifier plays when reified. IDENTITY = the
    // subject's own role (e.g. nominee — the subject IS the nominee), so a witness
    // that references the subject through it is NOT evidence of a denormalized copy.
    // REFERENCE (default) = a pointer to another entity (forWork, edition).
    private final JComboBox<domain.config.RoleKind> roleKindBox =
            new JComboBox<>(domain.config.RoleKind.values());

    private final JLabel recommendationLabel =
            new JLabel("Load method: Auto");


    private final JButton applyButton =
            new JButton("Apply field source");

    // A declaration already fetched is skipped by Enrich — that is what stops it
    // re-asking for the thousands of entities Wikidata has no answer for. Refreshing a
    // field's VALUES therefore has to say so explicitly, per field.
    private final JButton reloadFieldButton =
            new JButton("Re-fetch on next enrich");

    private record ReadingChoice(FieldSourceType type, String provider, String operation) { }

    private final GroupedChoiceButton<ReadingChoice> readsFrom = new GroupedChoiceButton<>();
    private final OrderedChoiceList<ArticleTextProjection> introductionProjection = new OrderedChoiceList<>(false);
    private final OrderedChoiceList<String> infoboxKey = new OrderedChoiceList<>(false);
    private final JButton chooseSourceProperty = new JButton(SourceChoicePicker.CHOOSE);
    private FormRow introductionProjectionRow;
    private FormRow infoboxKeyRow;
    private FormRow datasourceMethodRow;
    private FormRow infoboxArticleRow;
    private FormRow infoboxResultRow;
    private FormRow infoboxTargetRow;
    private FormRow infoboxTimingRow;
    private final JButton datasourceMethod = DatasourceClassEditor.methodLink();
    private final JLabel infoboxArticleArgument = new JLabel();
    private final JLabel infoboxPropertyArgument = new JLabel();
    private DatasourceClass.Method datasourceDeclaration;
    private Consumer<DatasourceClass.Method> onDatasourceMethod = ignored -> { };
    private final JLabel infoboxArticle = new JLabel();
    private final JLabel infoboxResult = new JLabel();
    private final JLabel infoboxTarget = new JLabel();
    private final JLabel infoboxTiming = new JLabel();
    private FormRow manualSourceRow;
    private final JComboBox<SourceContext> sourceContextBox = new JComboBox<>();
    private final JLabel sourceContextLabel = new JLabel();
    private final JLabel chooseProductionSite = new JLabel("Select a production site in the tree to configure an override.");
    // Operations no source type above names; the registry declares them and their inputs.
    private final domain.datasource.api.DatasourceRegistry datasources =
            domain.datasource.Datasources.standard();
    private final DatasourceOperationForm datasourceOperationForm =
            new DatasourceOperationForm(datasources, FieldSourceBindings::registryOnly);
    private final DatasourceOperationForm catalogueFallbackForm =
            new DatasourceOperationForm(datasources, recipe ->
                    WikidataDatasourceProvider.ID.equals(recipe.providerId())
                            && WikidataDatasourceProvider.PROPERTY_VALUE.equals(recipe.operationId()));
    private final DatasourceOperationForm onDemandOperation =
            new DatasourceOperationForm(datasources, BindingScope.ON_DEMAND_FIELD, null);
    private final JPanel onDemandForm = new JPanel(new BorderLayout(4, 4));
    private final JButton onDemandDeclaration = DatasourceClassEditor.methodLink();
    private final GeometryLayersPanel onDemandGeometry = new GeometryLayersPanel();
    private final JButton onDemandView = new JButton("Edit result view…");
    private com.fasterxml.jackson.databind.JsonNode onDemandResultView;
    private FormRow datasourceOperationRow;
    private final JButton clearSourceOverrideButton =
            new JButton("Use shared default");
    private boolean updatingSourceContext;
    private boolean fieldEditsOnly;
    private int shownSourceContext = -1;
    private ConfigurationNode.Id shownConfigurationNode;
    private boolean switchingSourceContext;
    private boolean restoringConfigurationSelection;
    private boolean advancedRefreshPending;
    private boolean refreshingAdvancedTree;
    private FieldConfigurationProjection.SourceDraft projectedSourceDraft;
    private final GeneratedProjectModelStore modelStore = new GeneratedProjectModelStore();
    private java.util.function.BiFunction<String, String, process.swing.Dialogs.UnappliedEdits>
            unappliedDecision = (construct, action) ->
                    process.swing.Dialogs.unappliedEdits(this, construct, action);

    record SourceContext(String label, OwnedComponentSite site) {
        @Override public String toString() { return label; }
    }

    public FieldSourcePanel() {
        super(new BorderLayout(4, 4));
        directionBox.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index,
                    boolean sel, boolean focus) {
                super.getListCellRendererComponent(list, value, index, sel, focus);
                if (value == RuleDirection.ROOT_TO_ITEM) {
                    setText("outgoing — this → value");
                } else if (value == RuleDirection.ITEM_TO_ROOT) {
                    setText("incoming — value → this");
                }
                return this;
            }
        });
        directionBox.setToolTipText(
                "<html>Direction of the property — used for <b>related-object</b> "
                        + "(Entity list) fields.<br>Outgoing: this entity has the property. "
                        + "Incoming: other entities point here (e.g. stars whose "
                        + "constellation P59 = this).</html>");
        // A floating explanation (with an example) per option: shown while you
        // hover each choice in the open dropdown, and on the combo itself for
        // the current selection.
        productionBox.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index,
                    boolean sel, boolean focus) {
                super.getListCellRendererComponent(list, value, index, sel, focus);
                if (value instanceof FieldProductionKind k) {
                    list.setToolTipText(productionExplain(k));
                }
                return this;
            }
        });
        onDemandOperation.setName("modelbuilder.field.on-demand");
        onDemandDeclaration.setName("field.onDemand.declaration");
        onDemandOperation.classFields((operation, parameter) ->
                operation instanceof MapViewOperation method && method.contextArguments().contains(parameter)
                        ? OpenMapBinding.referenceFields(projectModel, ownerClass())
                        : OpenMapBinding.textFields(projectModel, ownerClass()));
        onDemandOperation.onChange(this::refreshOnDemandMethod);
        onDemandDeclaration.addActionListener(event -> {
            var method = onDemandMethod();
            if (method != null) onDatasourceMethod.accept(method);
        });
        onDemandView.addActionListener(event -> {
            var method = onDemandMethod();
            if (method != null) onDemandResultView = editResultView(method.owner(), onDemandResultView);
        });
        productionBox.addActionListener(e -> {
            productionBox.setToolTipText(
                    productionExplain((FieldProductionKind) productionBox.getSelectedItem()));
            refreshCompanionRows();
            refreshStatementFieldControls();
            refreshOwnedComponentControls();
            refreshInverseFieldChoices();
            if (productionBox.getSelectedItem() == FieldProductionKind.UNION
                    && (unionSourcesPicker == null || unionPickerField != field)) {
                refreshUnionSourcePicker();
            }
            updateRecommendation();
        });
        productionBox.setToolTipText(
                productionExplain((FieldProductionKind) productionBox.getSelectedItem()));
        inverseFieldBox.setName("field.source.inverseField");
        populationRankBox.setName("field.source.populationRank");
        populationRankBox.setToolTipText("Rank all loaded instances of this class by this value, highest first.");
        exactInverseSource.setName("field.source.exactInverseClass");
        inverseFieldBox.setToolTipText("The forward reference on the target class whose "
                + "values this collection reverses. No datasource query is issued.");
        unionSourcesHolder.setToolTipText("Tick the fields whose values are combined, read "
                + "from this instance. Example: moons and moonKinds → moons.");
        graphExpansionBox.setToolTipText("Whether graph discovery follows this typed "
                + "entity relation. Curated frontier waits for explicit selection.");
        shapeBox.setToolTipText(
                "<html>How many values this field holds per entity:<br>"
                        + "<b>Single value</b> — at most one (e.g. area, magnitude, "
                        + "abbreviation).<br>"
                        + "<b>List</b> — possibly many (e.g. a constellation's "
                        + "sharesBorderWith / stars, a figure's children or siblings).<br><br>"
                        + "Sampling shows real values but does not change this choice.</html>");
        String filterTip =
                "<html>Optional numeric filter on this property — keep only "
                        + "entities whose value satisfies it.<br>E.g. <b>apparentMagnitude "
                        + "&le; 3</b> keeps only bright/notable stars. \"—\" = no "
                        + "filter.</html>";
        filterOpBox.setToolTipText(filterTip);
        filterValueField.setToolTipText(filterTip);
        buildUi();

        candidateEvidenceRecipes.kinds(java.util.Arrays.stream(
                        CandidateEvidenceChoice.values())
                .filter(value -> value != CandidateEvidenceChoice.NONE).toList());
        candidateEvidenceRecipes.factory(this::newCandidateEvidenceBinding);
        candidateEvidenceRecipes.beforeSelectionChanges(
                ignored -> captureSelectedCandidateEvidence());
        candidateEvidenceRecipes.selectionChanged(this::showCandidateEvidenceBinding);
        candidateEvidenceRecipes.describe(this::candidateEvidenceDescription);
        textPassageSources.describe(this::textSourceName);
        for (JComboBox<String> box : textPassageFieldBoxes()) {
            box.setRenderer(new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(JList<?> list,
                        Object value, int index, boolean selected, boolean focus) {
                    super.getListCellRendererComponent(list, value, index, selected, focus);
                    if (value != null && value.equals(box.getClientProperty("unavailableField"))) {
                        setText(value + " (unavailable for this target)");
                    }
                    return this;
                }
            });
        }
        passageBlockKindBox.addItem("ALL");
        java.util.Arrays.stream(
                        domain.datasource.evidence.WikipediaArticle.Block.Kind.values())
                .map(Enum::name).forEach(passageBlockKindBox::addItem);
        tableRowTargetClassBox.addActionListener(event -> {
            if (!updatingTableRowFields) refreshTableRowTargetFields(null);
        });

        qualifierPidField.getDocument().addDocumentListener(
                new javax.swing.event.DocumentListener() {
                    @Override
                    public void insertUpdate(
                            javax.swing.event.DocumentEvent event) {
                        refreshStatementFieldControls();
                    }

                    @Override
                    public void removeUpdate(
                            javax.swing.event.DocumentEvent event) {
                        refreshStatementFieldControls();
                    }

                    @Override
                    public void changedUpdate(
                            javax.swing.event.DocumentEvent event) {
                        refreshStatementFieldControls();
                    }
                });
        propertyPidField.getDocument().addDocumentListener(
                new javax.swing.event.DocumentListener() {
                    public void insertUpdate(javax.swing.event.DocumentEvent e) {
                        refreshDirectPropertyRows();
                        refreshGraphExpansionControl();
                    }
                    public void removeUpdate(javax.swing.event.DocumentEvent e) {
                        refreshDirectPropertyRows();
                        refreshGraphExpansionControl();
                    }
                    public void changedUpdate(javax.swing.event.DocumentEvent e) {
                        refreshDirectPropertyRows();
                        refreshGraphExpansionControl();
                    }
                });
    }

    /**
     * What fills this field, when something other than acquisition does.
     *
     * <p>An aggregate class is built offline from records that already exist: its key
     * fields take their values from the source class's fields, through the pairs the
     * class editor lists, and its members field receives the grouped records
     * themselves. Nothing is fetched for any of them. The editor showed the ordinary
     * acquisition controls anyway, so a field that CANNOT be configured looked like one
     * that had not been configured yet — and a field outside the recipe, which nothing
     * fills at all, looked exactly like one inside it.
     */
    /** Whether this class's recipe fills this field — a key target, or the members. */
    private boolean filledByRecipe(GeneratedClassModel owner) {
        domain.config.AggregateClassSource recipe =
                owner == null ? null : owner.aggregateSource();
        if (field == null || recipe == null) return false;
        if (field.name().equals(recipe.membersField())) return true;
        for (domain.config.AggregateClassSource.Key key : recipe.keys()) {
            if (field.name().equals(key.targetField())) return true;
        }
        return false;
    }

    private void refreshProducedBy() {
        if (field != null && field.cardinality() == FieldCardinality.MAP) {
            producedBy.setText("Keys link to " + field.mapKeyClassName() + " instances.");
            return;
        }
        GeneratedClassModel owner = ownerClass();
        domain.config.AggregateClassSource recipe =
                owner == null ? null : owner.aggregateSource();
        if (field == null || recipe == null) {
            producedBy.setText(" ");
            return;
        }
        if (field.name().equals(recipe.membersField())) {
            producedBy.setText("<html><i>Filled by this class's recipe: it receives the "
                    + "grouped <b>" + recipe.sourceClassName() + "</b> records "
                    + "themselves.</i></html>");
            return;
        }
        for (domain.config.AggregateClassSource.Key key : recipe.keys()) {
            if (field.name().equals(key.targetField())) {
                producedBy.setText("<html><i>Filled by this class's recipe: grouped from "
                        + "<b>" + recipe.sourceClassName() + "." + key.sourceField()
                        + "</b>.</i></html>");
                return;
            }
        }
        producedBy.setText("<html><i>Nothing fills this field: an aggregate's fields "
                + "come from its recipe — the grouped-from pairs, or the members field "
                + "— and this one is in neither.</i></html>");
    }

    private void refreshOwnedComponentControls() {
        refreshProducedBy();
        GeneratedClassModel owningClass = ownerClass();
        refreshRecipeShapeAccess();
        applicable(productionRow, owningClass == null || owningClass.aggregateSource() == null);
        // An aggregate is assembled from records that already exist, so none of its
        // fields is acquired — the same "derived, not fetched" state owned and inverted
        // fields are already shown in.
        boolean owned = productionBox.getSelectedItem()
                == FieldProductionKind.OWNED_COMPONENT;
        boolean inverse = productionBox.getSelectedItem()
                == FieldProductionKind.INVERT;
        boolean union = productionBox.getSelectedItem()
                == FieldProductionKind.UNION;
        boolean statementEnd = productionBox.getSelectedItem()
                == FieldProductionKind.STATEMENT_SUBJECT
                || productionBox.getSelectedItem()
                == FieldProductionKind.STATEMENT_OBJECT;
        boolean acquired = acquiredFromOwnProperty();
        productionBox.setEnabled(!(productionBox.getSelectedItem() instanceof FieldProductionKind kind)
                || !StatementMapFields.isMapProduction(kind));
        acquisitionForm.setVisible(acquired);
        onDemandForm.setVisible(productionBox.getSelectedItem() == FieldProductionKind.ON_DEMAND);
        onDemandOperation.setEnabled(owningClass == null || !owningClass.isImported());
        refreshOnDemandMethod();
        boolean sharedLookup = selectedRelatedLookup() != null;
        reloadFieldButton.setVisible(acquired && !fieldEditsOnly && !sharedLookup);
        applicable(statementQualifierRow, !sharedLookup);
        applicable(valueLanguageRow, !sharedLookup);
        applicable(qualifierConditionRow, acquired && !sharedLookup
                && (owningClass == null || !owningClass.reifiesStatements()));
        refreshAllowedEntityValues();
        boolean relatedObjects = acquired && productionBox.getSelectedItem() == FieldProductionKind.CHILD_OBJECTS
                && selectedSourceType() == FieldSourceType.SPARQL;
        boolean relatedLookup = relatedObjects || sharedLookup;
        startingInstances.sharedLookup(sharedLookup);
        applicable(startingSubjectsRow, relatedLookup);
        boolean collection = shapeBox.getSelectedItem() == FieldCardinality.COLLECTION;
        boolean rankedParents = owningClass != null && (FieldSourceMapping.RANK_BY_SITELINKS.equals(
                owningClass.effectiveInstanceMapping(projectModel).rankBy())
                || domain.config.ClassSourceBindings.rankedPopulationLimit(projectModel, owningClass) > 0);
        boolean hasRankLimits = !parentRankLimits.chosen().isEmpty();
        applicable(parentRankLimitsRow, relatedObjects && collection && (rankedParents || hasRankLimits));
        applicable(catalogueFallbackRow,
                CatalogueReferenceFallback.isConfigured(catalogueFallbackForm.recipe())
                        || (relatedObjects && collection && hasRankLimits
                                && field != null && field.mapping().requireSitelink()));
        applicable(relatedLimitRow, relatedLookup && collection && !hasRankLimits);
        relatedLimit.setToolTipText(sharedLookup ? "Enter a positive limit for each starting instance."
                : "Maximum results for each starting instance. Leave blank for no limit.");
        applicable(relatedRankingRow, relatedLookup && !hasRankLimits);
        applicable(additionalRankedCandidatesRow, relatedLookup && !hasRankLimits && ranksAdditionalCandidates());
        applicable(additionalRelationRow, relatedObjects);
        readsFrom.setEnabled(acquired);
        introductionProjection.setEditingEnabled(acquired);
        infoboxKey.setEditingEnabled(acquired);
        chooseSourceProperty.setEnabled(acquired);
        directionBox.setEnabled(acquired);
        requiredBox.setEnabled(acquired);
        onlyRelatedOfTypeBox.setEnabled(acquired);
        edgeMembershipBox.setEnabled(acquired);
        FieldSourceType selectedSource = selectedSourceType();
        propertyPidField.setEnabled(acquired && (selectedSource == null
                || selectedSource.usesPropertyInput()));
        if (owned) {
            qualifierPidField.setEnabled(false);
            typeBox.setSelectedItem(FieldType.ENTITY);
            shapeBox.setSelectedItem(FieldCardinality.SINGLE);
            if (!(renderModeBox.getSelectedItem() instanceof FieldRenderMode mode) || !mode.inline()) {
                renderModeBox.setSelectedItem(FieldRenderMode.INLINE);
            }
            propertyPidField.setText("");
            qualifierPidField.setText("");
            requiredBox.setSelected(false);
        } else if (inverse) {
            qualifierPidField.setEnabled(false);
            typeBox.setSelectedItem(FieldType.ENTITY);
            // The inverse's members may open with their owner; any other mode shows them as links.
            if (!(renderModeBox.getSelectedItem() instanceof FieldRenderMode mode) || !mode.inline()) {
                renderModeBox.setSelectedItem(FieldRenderMode.REFERENCE);
            }
            propertyPidField.setText("");
            qualifierPidField.setText("");
            requiredBox.setSelected(false);
        } else if (union) {
            qualifierPidField.setEnabled(false);
            shapeBox.setSelectedItem(FieldCardinality.COLLECTION);
            propertyPidField.setText("");
            qualifierPidField.setText("");
            requiredBox.setSelected(false);
        } else if (statementEnd) {
            qualifierPidField.setEnabled(false);
            propertyPidField.setText("");
            qualifierPidField.setText("");
        }
    }

    private void buildAdditionalRelationSettings() {
        additionalRelationProperty.setName("field.source.additionalRelation");
        additionalRelationDirection.setName("field.source.additionalDirection");
        additionalRelationAbsentProperty.setName("field.source.additionalAbsentProperty");
        additionalRelationDirection.setToolTipText("Choose which end of the relationship is the starting instance.");

        var relationship = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        relationship.add(WikidataIdLines.pid(additionalRelationProperty));
        relationship.add(additionalRelationDirection);
        additionalRelationSettings.add(relationship, BorderLayout.NORTH);

        var filter = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        filter.add(new JLabel("Related instance has no:"));
        filter.add(WikidataIdLines.pid(additionalRelationAbsentProperty));
        filter.setVisible(false);
        additionalRelationSettings.add(filter, BorderLayout.SOUTH);
        additionalRelationProperty.getDocument().addDocumentListener(SimpleDocumentListener.of(() ->
                filter.setVisible(!additionalRelationProperty.getText().isBlank())));
    }

    /** The aggregate recipe determines the type, target class and cardinality. */
    private void refreshRecipeShapeAccess() {
        boolean canSetShape = !filledByRecipe(ownerClass())
                && productionBox.getSelectedItem() != FieldProductionKind.ON_DEMAND;
        typeBox.setEnabled(canSetShape);
        objectTypeBox.setEnabled(canSetShape);
        shapeBox.setEnabled(canSetShape);
    }

    void setEditingEnabled(boolean editable) {
        setEditingEnabled(editable, false);
    }

    void setEditingEnabled(boolean editable, boolean allowsSiteEdits) {
        editable &= !inspectingSavedField;
        allowsImportedSourceOverrides = allowsSiteEdits && !inspectingSavedField;
        EditableComponents.setEditable(this, editable);
        relatedRanking.setEditingEnabled(editable);
        parentRankLimits.setEditingEnabled(editable);
        if (editable) refreshRecipeShapeAccess();
        refreshImportedSourceEditability();
        refreshDatasourceNavigation();
    }

    boolean canEditImportedSource() {
        var owner = ownerClass();
        var site = selectedSourceSite();
        if (!allowsImportedSourceOverrides || owner == null || !owner.isImported()
                || site == null || OwnedClassSemantics.isOwnerReferenceField(owner, field)) return false;
        var producer = projectModel.findClass(site.ownerClass());
        return producer != null && !producer.isImported();
    }

    private void refreshImportedSourceEditability() {
        var owner = ownerClass();
        if (owner == null || !owner.isImported()) return;
        boolean localSite = canEditImportedSource();
        EditableComponents.setEditable(acquisitionForm, localSite);
        EditableComponents.setEditable(startingInstances, false);
        relatedLimit.setEditable(false);
        relatedRanking.setEditingEnabled(false);
        parentRankLimits.setEditingEnabled(false);
        EditableComponents.setEditable(additionalRelationSettings, false);
        refreshStatementFieldControls();
        qualifierPidField.setEnabled(localSite && contextReadsOwnerClaim());
        EditableComponents.setEditable(propertyPidField, localSite);
        sourceContextBox.setEnabled(allowsImportedSourceOverrides && sourceContextBox.getItemCount() > 1);
        clearSourceOverrideButton.setEnabled(localSite && activeOverride(false) != null);
        applyButton.setEnabled(localSite);
    }

    /** Temporarily bind this very editor to the saved field the review is about. */
    Runnable inspectSavedField(GeneratedProjectModel saved, GeneratedFieldModel declaration, Runnable restored) {
        var previousModel = projectModel;
        var previousField = field;
        var previousNode = configuration.selectedNode();
        Runnable restore = () -> {
            inspectingSavedField = false;
            configuration.setReferenceNavigationEnabled(true);
            loadForInspection(previousModel, previousField);
            if (previousNode != null) configuration.select(previousNode.id());
            restored.run();
        };
        inspectingSavedField = true;
        configuration.setReferenceNavigationEnabled(false);
        try {
            loadForInspection(saved, declaration);
            setEditingEnabled(false);
            return restore;
        } catch (RuntimeException failure) {
            restore.run();
            throw failure;
        }
    }

    private void loadForInspection(GeneratedProjectModel model, GeneratedFieldModel declaration) {
        wikidata.ui.WikidataLabels.withCachedLabels(() -> {
            projectModel = model;
            edit(declaration);
        });
    }

    /** Whether this field is fetched through its own property. Only then do the
     *  acquisition controls (property, direction, "only related of type") apply. */
    private boolean acquiredFromOwnProperty() {
        GeneratedClassModel owningClass = ownerClass();
        boolean aggregated = owningClass != null
                && owningClass.aggregateSource() != null;
        Object production = productionBox.getSelectedItem();
        return !aggregated
                && production != FieldProductionKind.ON_DEMAND
                && production != FieldProductionKind.OWNED_COMPONENT
                && production != FieldProductionKind.INVERT
                && production != FieldProductionKind.UNION
                && production != FieldProductionKind.POPULATION_RANK
                && production != FieldProductionKind.REFERENCE_PRESENT
                && production != FieldProductionKind.OWNER_REFERENCE
                && production != FieldProductionKind.STATEMENT_SUBJECT
                && production != FieldProductionKind.STATEMENT_OBJECT
                && production != FieldProductionKind.STATEMENT_SUBJECT_MAP
                && production != FieldProductionKind.STATEMENT_OBJECT_MAP;
    }

    public void afterChange(Consumer<Void> afterChange) {
        this.afterChange = afterChange == null ? v -> {} : afterChange;
    }

    public void onNavigateConfiguration(
            Consumer<ConfigurationReferenceInventory.Site> navigate) {
        configuration.onNavigate(navigate);
    }

    void onDatasourceMethod(Consumer<DatasourceClass.Method> navigate) {
        onDatasourceMethod = navigate;
    }

    public void setPropertyCache(Map<String, WikidataProperty> cache) {
        this.propertyCache = cache == null ? Map.of() : cache;
    }

    /** The classes (and vocabulary selections) a reference field may target. */
    public void targetClassCandidates(
            java.util.function.Supplier<java.util.List<String>> candidates) {
        targetClassCandidates = candidates == null
                ? java.util.List::of : candidates;
    }

    public void setProjectModel(GeneratedProjectModel projectModel) {
        this.projectModel = projectModel;
        refreshReadingChoices();
        refreshConfigurationTree();
    }

    public void setQueryRunner(SwingQueryRunner queryRunner) {
        this.queryRunner = queryRunner;
        if (queryRunner != null) queryRunner.registerRunButton(categoryButton);
        // Discovery + the pick dialog live in the shared DbpediaPropertyPicker (the same one
        // curate uses), so the two source-config flows can't drift apart.
        discoverExternalButton.addActionListener(e -> discoverExternalProperty());
    }

    /** The configuration and plan host has no sampling or query session of its own. */
    void showLocalFieldEditor() {
        fieldEditsOnly = true;
        datasourceOperationForm.showAdvancedSeparately();
        sourceContextBox.setVisible(false);
        sourceContextLabel.setVisible(true);
        fallbackButton.setVisible(false);
        categoryButton.setVisible(false);
        reloadFieldButton.setVisible(false);
    }

    /** Group membership supplies the built-in collection shape. */
    void fixGroupMembersShape() {
        fieldNameField.setEditable(false);
        typeBox.setEnabled(false);
        shapeBox.setEnabled(false);
        renderModeBox.setEnabled(false);
    }

    /** DBpedia discovery is an explicit request through its existing picker. */
    private void discoverExternalProperty() {
        String typeQid = classTypeQid();
        if (typeQid == null) return;
        DbpediaPropertyPicker.findPropertyByType(this, queryRunner, typeQid, 8,
                (property, example) -> {
                    propertyPidField.setText(property);
                    propertyLabel.setText("(DBpedia infobox property)");
                });
    }

    private void chooseSourceProperty() {
        if (selectedSourceType() == FieldSourceType.DBPEDIA) {
            SourceChoicePicker.choose(this, "Choose a DBpedia property", "Search properties",
                    List.<SourceChoicePicker.Choice<String>>of(), "Enter the property this field should read.", null,
                    new SourceChoicePicker.Manual<>("Enter a DBpedia property such as country.", String::strip),
                    propertyPidField::setText);
            return;
        }
        var choices = sourceMembers().stream().flatMap(member -> member.wikidataStatementSources().stream())
                .map(WikidataStatementSource::property).filter(WikidataIds::isPid).distinct()
                .map(pid -> {
                    String label = WikidataLabels.label(pid);
                    return new SourceChoicePicker.Choice<>(pid,
                            label == null || label.isBlank() ? pid : label + " (" + pid + ")");
                }).sorted(java.util.Comparator.comparing(SourceChoicePicker.Choice::label,
                        String.CASE_INSENSITIVE_ORDER)).toList();
        SourceChoicePicker.choose(this, "Choose a Wikidata property", "Search properties", choices,
                choices.isEmpty() ? "No retained statement properties. You can enter a property ID."
                        : "Properties from retained statements", propertyPidField.getText(),
                new SourceChoicePicker.Manual<>("Enter a Wikidata property ID such as P31.", entered -> {
                    String pid = RuleNode.cleanPid(entered);
                    if (!WikidataIds.isPid(pid)) throw new IllegalArgumentException("Enter a property ID such as P31.");
                    return pid;
                }), pid -> {
                    propertyPidField.setText(pid);
                    String label = WikidataLabels.label(pid);
                    propertyLabel.setText(label == null || label.isBlank() ? pid : label);
                });
    }

    /** Choose this field's additional source and write it onto the model. Choosing is
     *  {@link domain.workbench.ui.AdditionalSourcePicker}'s; what to do with the answer is this
     *  panel's, and it is the only part the two workbenches did not have in common. */
    private void chooseFallback() {
        if (field == null) return;
        String typeQid = classTypeQid();
        if (typeQid == null) return;
        domain.workbench.ui.AdditionalSourcePicker.choose(this, queryRunner,
                domain.workbench.ui.AdditionalSourcePicker.ofType(typeQid, 8),
                choice -> {
                    OwnedFieldSource override = sourceContext().site() == null
                            ? null : activeOverride(true);
                    FieldSourceMapping fallback = override == null
                            ? field.ensureFallbackMapping()
                            : override.ensureFallbackMapping();
                    fallback.sourceType(choice.sourceType());
                    fallback.propertyPid(choice.property());
                    fallback.propertyLabel(choice.label());
                    FieldSourceBindings.synchronizeForSave(projectModel);
                    refreshFallbackLabel();
                    refreshConfigurationTree();
                    afterChange.accept(null);
                },
                null);
    }

    private void refreshFallbackLabel() {
        FieldSourceMapping fallback = activeFallbackMapping();
        boolean set = fallback != null && !fallback.propertyPid().isBlank();
        fallbackLabel.setText(set ? fallback.propertyPid() + " ("
                + fallback.sourceType() + ")" : "none");
        clearFallbackButton.setEnabled(set);
    }

    private void configureCategoryRule() {
        if (field == null) return;
        String typeQid = classTypeQid();
        if (typeQid == null) return;
        WikipediaCategoryPicker.findByType(this, queryRunner, typeQid, 8,
                this::editCategoryRule);
    }

    /** Reached with an observed category, or with null when discovery found nothing and
     *  when the reader dismissed it — the editor still opens on what is configured, so a
     *  rule stays editable on a class whose sample happens to carry no categories. */
    private void editCategoryRule(String observedCategory) {
        if (field == null) return;
        WikipediaCategoryRule existing = activeCategoryRule();
        WikipediaCategoryRule edited = domain.workbench.ui.WikipediaCategoryRuleEditor.edit(
                this, existing, observedCategory);
        if (edited == null) return;
        OwnedFieldSource override = sourceContext().site() == null
                ? null : activeOverride(true);
        if (override == null) field.wikipediaCategoryRule(edited);
        else override.wikipediaCategoryRule(edited);
        FieldSourceBindings.synchronizeForSave(projectModel);
        refreshCategoryLabel();
        refreshConfigurationTree();
        afterChange.accept(null);
    }

    private void refreshCategoryLabel() {
        WikipediaCategoryRule rule = activeCategoryRule();
        boolean set = rule != null && rule.configured();
        categoryLabel.setText(domain.workbench.ui.WikipediaCategoryRuleEditor.summary(rule));
        clearCategoryButton.setEnabled(set);
    }

    /** The owning class's Wikidata type QID, or null (with a prompt) if unset. For a
     *  field on an owned component the type is the OWNER's: the component's instances
     *  are the owner's entities, so they are the ones that carry the properties. */
    private String classTypeQid() {
        GeneratedClassModel owner = ownerClass();
        OwnedComponentSite site = selectedSourceSite();
        if (owner != null && owner.ownedClass() && site == null
                && sourceContextBox.getItemCount() > 2) {
            JOptionPane.showMessageDialog(this,
                    "Choose the owner field whose entities should be inspected in "
                            + "'Source applies to'.",
                    "Choose owner site", JOptionPane.INFORMATION_MESSAGE);
            return null;
        }
        if (site != null && projectModel != null) {
            owner = projectModel.findClass(site.ownerClass());
        }
        GeneratedClassModel bearer = projectModel == null
                ? null : MembershipPattern.owningEntityClass(owner, projectModel);
        if (bearer != null) owner = bearer;
        String typeQid = MembershipPattern.typeQid(owner, projectModel);
        if (typeQid == null || !WikidataIds.isQid(typeQid)) {
            JOptionPane.showMessageDialog(this,
                    "Set the owning class's Wikidata type first.",
                    "No class type", JOptionPane.INFORMATION_MESSAGE);
            return null;
        }
        return typeQid;
    }

    /** Called with the declaration key ⟨class.field:PID⟩ whose fetch record should be
     *  dropped, so the next Enrich loads it again. */
    public void onReloadField(Consumer<String> consumer) {
        onReloadField = consumer == null ? key -> {} : consumer;
    }

    private void requestReload() {
        // The key must describe the model, not a mixture of an applied field name and
        // an unapplied PID currently sitting in the editor.
        apply();
        GeneratedClassModel owner = ownerClass();
        FieldSourceMapping source = activeSourceMapping(false);
        String pid = source == null ? null
                : RuleNode.cleanPid(source.propertyPid());
        if (field == null || owner == null || pid == null || pid.isBlank()) {
            JOptionPane.showMessageDialog(this,
                    "Only a field loaded from a property can be re-fetched.",
                    "Re-fetch", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        OwnedComponentSite site = selectedSourceSite();
        onReloadField.accept(domain.runtime.LoadedDeclaration.key(
                site == null ? owner.className() : site.key(), field.name(), pid));
        applyStatusLabel.setText("✓ will re-fetch " + field.name());
    }

    public void afterApplyField(Consumer<GeneratedFieldModel> afterApplyField) {
        this.afterApplyField =
                afterApplyField == null ? f -> {} : afterApplyField;
    }

    /** The pending property value, package-private so a test can leave one unflushed —
     *  which is the state the whole flush-before-save rule exists for. */
    javax.swing.JTextField pendingPropertyField() {
        return propertyPidField;
    }

    javax.swing.JTextField pendingFieldNameField() {
        return fieldNameField;
    }

    javax.swing.JComboBox<SourceContext> sourceContextBox() {
        return sourceContextBox;
    }

    ConfigurationTreePanel configurationTree() {
        return configuration;
    }

    javax.swing.JComboBox<String> passageTextFieldBox() {
        return passageTextFieldBox;
    }

    javax.swing.JComboBox<String> passageBlockKindBox() {
        return passageBlockKindBox;
    }

    javax.swing.JTextField infoboxEvidenceKeyField() {
        return infoboxEvidenceKeyField;
    }

    JCheckBox infoboxBuildMode() { return applyInfoboxLinksDuringBuild; }
    JCheckBox infoboxGroupList() { return infoboxGroupList; }
    JTextField authoritativeInfoboxOwner() { return authoritativeInfoboxOwner; }

    javax.swing.JTextField tableEvidenceSectionField() {
        return tableEvidenceSectionField;
    }

    OrderedChoiceList<String> textPassageSources() { return textPassageSources; }

    java.util.List<JComboBox<String>> textPassageFieldBoxes() {
        return java.util.List.of(textPassageTextFieldBox, textPassageSourceFieldBox,
                textPassageTitleFieldBox, textPassagePartFieldBox, textPassageNamedFieldBox);
    }

    void addCandidateEvidenceRecipe(String label) {
        selectConfigurationDetail(FieldConfigurationProjection.EVIDENCE);
        java.util.Arrays.stream(CandidateEvidenceChoice.values())
                .filter(value -> value.toString().equals(label))
                .findFirst().ifPresent(candidateEvidenceRecipes::add);
    }

    java.util.List<String> candidateEvidenceRecipeDescriptions() {
        return candidateEvidenceRecipes.values().stream()
                .map(this::candidateEvidenceDescription).toList();
    }

    /** Selects the first node whose detail is that section; false when none offers it. */
    boolean selectConfigurationDetail(String detailKey) {
        return configuration.selectDetail(detailKey);
    }

    void selectBinding(ConfigurationReferenceInventory.Site site) {
        configuration.nodes().stream()
                .filter(node -> node.bindingSite() != null && node.bindingSite().bindingSite().equals(site))
                .findFirst().ifPresent(node -> configuration.select(node.id()));
    }

    javax.swing.JTextField tableEvidenceNameField() {
        return tableEvidenceNameField;
    }

    javax.swing.JTextField tableEvidenceColumnField() {
        return tableEvidenceColumnField;
    }

    javax.swing.JComboBox<String> passageSourceFieldBox() {
        return passageSourceFieldBox;
    }

    javax.swing.JComboBox<String> tableRowTargetClassBox() {
        return tableRowTargetClassBox;
    }

    javax.swing.JComboBox<String> tableRowDetailsFieldBox() {
        return tableRowDetailsFieldBox;
    }

    javax.swing.JComboBox<String> tableRowSourceFieldBox() {
        return tableRowSourceFieldBox;
    }

    javax.swing.JComboBox<String> tableRowReferencesFieldBox() {
        return tableRowReferencesFieldBox;
    }

    public void edit(GeneratedFieldModel field) {
        OwnedComponentSite previousSite = this.field == field
                ? selectedSourceSite() : null;
        if (this.field != field) shownConfigurationNode = null;
        this.field = field;

        if (field == null) {
            clear();
            return;
        }

        var demand = OnDemandFields.binding(field);
        onDemandOperation.show(demand == null ? null : demand.recipe());
        onDemandResultView = field.resultView();
        FieldSourceMapping m = field.mapping();
        allowedEntityValueIds.setText(String.join(" ", m.allowedQids()));
        allowedEntityValues.draftField().setText("");
        var unionFilter = m.unionMemberFilter();
        unionFilterField.setText(unionFilter == null ? "" : unionFilter.field());
        unionFilterValue.setText(unionFilter == null ? "" : unionFilter.value());
        exactInverseSource.setSelected(field.mapping().exactInverseSourceClass());


        fieldDefinitionPanel.edit(field.definition());
        tableMapKey.removeAllItems();
        tableMapKey.addItem(null);
        if (projectModel != null) {
            projectModel.classes().stream().map(GeneratedClassModel::className).distinct().sorted()
                    .forEach(tableMapKey::addItem);
        }
        tableMapKey.setSelectedItem(field.mapKeyClassName().isBlank() ? null : field.mapKeyClassName());
        corroboratedMembership.setSelected(field.corroboratedMembership());
        refreshSourceContexts(previousSite);
        // What is stored, not a guess: a blank class is an unclassed reference to
        // generation, and showing a class derived from the field name made the flush
        // store one nobody chose. The guess still seeds a field when its property is
        // chosen (autoAdjustFromProperty), which is an explicit act.
        refreshObjectTypeBox(field.entityClassName());
        refreshCollectionChart();
        collectionChart.edit(field.collectionChart());
        refreshLinkPopulation(field.linkPopulationBound());
        requiredBox.setSelected(field.required());
        requiredBox.setEnabled(!field.isNameField());
        edgeMembershipBox.setSelectedItem(field.edgeMembership());
        refreshEdgeMembershipControl();
        onlyRelatedOfTypeBox.setSelected(field.edgeMembership()
                                                 != domain.config.EdgeMembershipMode.NONE);
        relatedLimit.setText(m.limit() > 0 ? Integer.toString(m.limit()) : "");
        showProductionKind(m.productionKind());
        startingInstances.edit(m.startingSubjects(), m.allowedTypeQids(),
                m.includeRelatedSubclasses(), m.excludedTypeQids());
        var owner = ownerClass();
        relatedRanking.show(m.relatedRanking(), List.of());
        parentRankLimits.show(m.parentRankLimits(), List.of());
        startingInstances.showTypeOrder(hasRankedType());
        showRankedCandidates(m.additionalRankedCandidates());
        var additional = m.additionalRelation();
        additionalRelationProperty.setText(additional == null ? "" : additional.propertyPid());
        additionalRelationDirection.setSelectedItem(additional == null ? RuleDirection.ROOT_TO_ITEM : additional.direction());
        additionalRelationAbsentProperty.setText(additional == null ? "" : additional.absentPropertyPid());
        refreshUnionSourcePicker();
        refreshInverseFieldChoices();
        graphExpansionBox.setSelectedItem(field.graphExpansionPolicy());
        filterOpBox.setSelectedItem(symbolOf(field.filterOperator()));
        filterValueField.setText(field.filterValue() == null
                                         ? "" : trimDouble(field.filterValue()));

        missingQualifierBox.setSelectedItem(
                policyLabel(m.missingQualifierPolicy()));
        roleKindBox.setSelectedItem(m.roleKind());
        refreshStatementFieldControls();
        expectationBox.setSelectedItem(field.expectation());
        refreshCompanionRows();
        refreshFallbackLabel();
        refreshCategoryLabel();
        refreshCandidateEvidenceControl();
        updateRecommendation();
        refreshOwnedComponentControls();
        refreshGraphExpansionControl();
        refreshMembershipPolicyControl();
        refreshConfigurationTree();
        markClean();
    }

    /** The field-source editor owns this hand-off: discovery produces a neutral typed
     * route, while this method decides whether and where it may be stored. */
    String relationRouteTargetName() {
        GeneratedClassModel owner = ownerClass();
        return field == null ? "" : (owner == null ? "" : owner.className() + ".")
                + field.name();
    }

    String relationRouteUnavailableReason() {
        if (field == null) return "Select an entity-list field first.";
        GeneratedClassModel owner = ownerClass();
        if (owner == null) return "The selected field does not belong to this project.";
        if (owner.isImported()) {
            return "This field is imported; add the route in " + owner.importedFrom() + ".";
        }
        if (field.type() != FieldType.ENTITY
                || field.cardinality() != FieldCardinality.COLLECTION
                || field.entityClassName().isBlank()) {
            return "Relation routes fill a list of references to a configured class.";
        }
        domain.datasource.api.SourceRecipe recipe = storedDatasourceRecipe();
        if (recipe != null && !(domain.datasource.wikidata.WikidataDatasourceProvider.ID
                        .equals(recipe.providerId())
                && domain.datasource.wikidata.WikidataDatasourceProvider.RELATION_ROUTES
                        .equals(recipe.operationId()))) {
            return "The selected field already uses " + recipe.providerId() + "."
                    + recipe.operationId() + "; change that source explicitly first.";
        }
        FieldSourceMapping source = activeSourceMapping(false);
        if (recipe == null && source != null && !source.propertyPid().isBlank()) {
            return "The selected field already reads " + source.propertyPid()
                    + "; change that source explicitly first.";
        }
        return "";
    }

    void addRelationRoute(domain.datasource.graph.RelationRoute route) {
        // Discovery is an explicit editor hand-off, not permission to discard edits
        // already visible in this editor. Flush them before re-reading compatibility
        // or replacing the controls with the newly configured route.
        applyEdits();
        String unavailable = relationRouteUnavailableReason();
        if (!unavailable.isBlank()) throw new IllegalArgumentException(unavailable);
        domain.datasource.api.SourceRecipe existing = storedDatasourceRecipe();
        java.util.List<domain.datasource.graph.RelationRoute> routes = existing == null
                ? new java.util.ArrayList<>()
                : new java.util.ArrayList<>(domain.datasource.wikidata.WikidataRelationRouteSpec
                        .parse(existing.parameter(
                                domain.datasource.wikidata.WikidataDatasourceProvider.ROUTES_PARAMETER))
                        .routes());
        boolean alreadyThere = routes.stream().anyMatch(configured ->
                configured.steps().equals(route.steps()));
        if (alreadyThere) {
            applyStatusLabel.setText("Route already configured on "
                    + relationRouteTargetName() + ".");
            return;
        }
        routes.add(route);
        domain.datasource.wikidata.WikidataRelationRouteSpec spec =
                new domain.datasource.wikidata.WikidataRelationRouteSpec(routes);
        var parameters = new java.util.LinkedHashMap<String, String>();
        if (existing != null) parameters.putAll(existing.parameters());
        parameters.put(domain.datasource.wikidata.WikidataDatasourceProvider.ROUTES_PARAMETER, spec.toJson());
        domain.datasource.api.SourceRecipe recipe = new domain.datasource.api.SourceRecipe(
                domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                domain.datasource.wikidata.WikidataDatasourceProvider.RELATION_ROUTES,
                parameters);
        GeneratedClassModel owner = ownerClass();
        SourceBindingTarget target = primaryFieldTarget(owner);
        domain.datasource.api.SourceBinding binding = new domain.datasource.api.SourceBinding(target, recipe);
        var operation = ModelSourceExecutionPlan.resolve(projectModel, binding, datasources);
        domain.config.FieldSourceCompatibility.requireCompatible(
                binding, operation, field.type(), field.cardinality().isCollection());
        domain.datasource.api.SourceExecutionPlan.prepareStep(binding, operation, ignored -> null);

        FieldSourceMapping source = activeSourceMapping(target.contextual());
        source.sourceType(FieldSourceType.DATASOURCE);
        source.propertyPid("");
        source.propertyLabel("");
        source.qualifierPid("");
        source.qualifierLabel("");
        OwnedFieldSource override = activeOverride(false);
        if (override == null) FieldSourceBindings.put(field, binding);
        else FieldSourceBindings.put(override, binding);
        FieldSourceBindings.synchronizeForSave(projectModel);
        edit(field);
        applyStatusLabel.setText("Added route \"" + route.label() + "\" to "
                + relationRouteTargetName() + ". Save model/domain to keep it.");
        afterChange.accept(null);
    }

    private void showProductionKind(FieldProductionKind kind) {
        boolean ownerReference = kind == FieldProductionKind.OWNER_REFERENCE;
        DefaultComboBoxModel<FieldProductionKind> choices =
                (DefaultComboBoxModel<FieldProductionKind>) productionBox.getModel();
        int offered = choices.getIndexOf(FieldProductionKind.OWNER_REFERENCE);
        if (ownerReference && offered < 0) {
            choices.addElement(FieldProductionKind.OWNER_REFERENCE);
        } else if (!ownerReference && offered >= 0) {
            choices.removeElementAt(offered);
        }
        for (var mapKind : List.of(FieldProductionKind.STATEMENT_SUBJECT_MAP, FieldProductionKind.STATEMENT_OBJECT_MAP)) {
            if (kind == mapKind && choices.getIndexOf(mapKind) < 0) choices.addElement(mapKind);
            if (kind != mapKind) choices.removeElement(mapKind);
        }
        refreshPresenceChoice();
        productionBox.setSelectedItem(kind);
    }

    private void refreshPresenceChoice() {
        var choices = (DefaultComboBoxModel<FieldProductionKind>) productionBox.getModel();
        var presence = FieldProductionKind.REFERENCE_PRESENT;
        int offered = choices.getIndexOf(presence);
        if (typeBox.getSelectedItem() == FieldType.BOOLEAN && shapeBox.getSelectedItem() == FieldCardinality.SINGLE) {
            if (offered < 0) choices.addElement(presence);
        } else if (offered >= 0) {
            if (productionBox.getSelectedItem() == presence) productionBox.setSelectedItem(FieldProductionKind.AUTO);
            choices.removeElementAt(offered);
        }
    }

    private void refreshSourceContexts(OwnedComponentSite selectedSite) {
        updatingSourceContext = true;
        sourceContextBox.removeAllItems();
        sourceContextBox.addItem(new SourceContext("Shared default", null));
        GeneratedClassModel component = ownerClass();
        if (component != null && component.ownedClass() && projectModel != null) {
            for (MembershipPattern.OwnedBy ownedBy :
                    MembershipPattern.ownedBy(component, projectModel)) {
                SourceContext context = new SourceContext(
                        ownedBy.ownerClass() + "." + ownedBy.fieldName(),
                        new OwnedComponentSite(component.className(),
                                ownedBy.ownerClass(), ownedBy.fieldName()));
                sourceContextBox.addItem(context);
                if (context.site().equals(selectedSite)) {
                    sourceContextBox.setSelectedItem(context);
                }
            }
        }
        if (sourceContextBox.getSelectedItem() == null) sourceContextBox.setSelectedIndex(0);
        updatingSourceContext = false;
        boolean hasSites = sourceContextBox.getItemCount() > 1;
        applicable(sourceContextRow, hasSites);
        loadSelectedSourceContext();
    }

    void sourceInstances(Supplier<? extends Collection<? extends Viewable>> instances) {
        sourceInstances = instances;
    }

    private List<WikidataDynamicObject> sourceMembers() {
        GeneratedClassModel owner = ownerClass();
        if (owner == null || field == null) return List.of();
        SourceBindingTarget target = primaryFieldTarget(owner);
        return sourceInstances.get().stream().filter(WikidataDynamicObject.class::isInstance)
                .map(WikidataDynamicObject.class::cast)
                .filter(object -> FieldSourceTargeting.applies(projectModel, object, owner, target)).toList();
    }

    private String resolveStartingSubject(String name) {
        var matches = new java.util.LinkedHashMap<String, String>();
        var saved = field.mapping().startingSubjects();
        if (saved != null) saved.forEach((qid, subject) -> {
            if (subject.label().equalsIgnoreCase(name)) matches.put(qid, subject.label());
        });
        for (var member : sourceMembers()) {
            if (!WikidataIds.isQid(member.qid())) continue;
            if (member.getDisplayName().strip().equalsIgnoreCase(name)
                    || member.aliases().stream().anyMatch(alias -> alias.strip().equalsIgnoreCase(name))) {
                matches.put(member.qid(), member.getDisplayName());
            }
        }
        if (matches.size() != 1) {
            throw new IllegalArgumentException(matches.isEmpty()
                    ? "No loaded instance matches “" + name + "”. Enter its Wikidata QID or load instances first."
                    : "Several instances match “" + name + "”. Enter the Wikidata QID.");
        }
        WikidataLabels.seed(matches);
        return matches.keySet().iterator().next();
    }

    void relatedPopulationPreviewRunner(SwingQueryRunner runner) {
        relatedPreviewRunner = runner;
        startingInstances.offerTypePreview(runner == null ? null : this::chooseStartingInstanceToPreview);
    }

    private void chooseStartingInstanceToPreview() {
        var owner = ownerClass();
        var runner = relatedPreviewRunner;
        if (owner == null || owner.isImported() || inspectingSavedField || runner == null || runner.isRunning()) return;
        var choices = startingInstancePreviewChoices();
        if (choices.isEmpty()) {
            startingInstances.previewStatus("Load " + owner.className() + " instances to choose by name, or add a QID.");
            return;
        }
        SourceChoicePicker.choose(this, "Preview types for " + owner.className() + "." + field.name(),
                "Search " + owner.className(), choices, "Choose a starting instance.", startingInstances.selectedSubject(),
                null, id -> choices.stream().filter(choice -> choice.value().equals(id)).findFirst()
                        .ifPresent(choice -> previewStartingInstance(runner, owner, id, choice.label())));
    }

    List<SourceChoicePicker.Choice<String>> startingInstancePreviewChoices() {
        Map<String, String> labels = new LinkedHashMap<>();
        var saved = field.mapping().startingSubjects();
        if (saved != null) saved.forEach((qid, subject) -> labels.put(qid, subject.label()));
        for (String id : startingInstances.subjectIds()) labels.putIfAbsent(id, "");
        for (var member : sourceMembers()) {
            if (WikidataIds.isQid(member.qid())) labels.put(member.qid(), member.getDisplayName());
        }
        return labels.entrySet().stream()
                .map(item -> new SourceChoicePicker.Choice<>(item.getKey(),
                        item.getValue().isBlank() ? item.getKey() : item.getValue(), item.getKey(), ""))
                .sorted(Comparator.comparing(SourceChoicePicker.Choice<String>::label, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private void previewStartingInstance(SwingQueryRunner runner, GeneratedClassModel owner, String id, String label) {
        var openedField = field;
        var openedModel = projectModel;
        String subject = label == null || label.isBlank() ? id : label;
        try {
            var rule = relatedPopulationDraftRule(owner);
            var query = new PreviewRelatedPopulationTypesQuery(rule, id, subject);
            startingInstances.previewStatus("Reading related types for " + subject + "…");
            runner.runOnCompletion(query, result -> SwingUtilities.invokeLater(() -> {
                if (field != openedField || projectModel != openedModel) return;
                startingInstances.previewStatus("");
                RelatedPopulationTypesPreview.show(this, subject, result, rule.includeRelatedSubclasses(), types -> {
                    if (field != openedField || projectModel != openedModel || !startingInstances.isRestricted()) return;
                    Map<String, String> names = new LinkedHashMap<>();
                    names.put(id, subject);
                    result.types().forEach(type -> names.put(type.qid(), type.label()));
                    WikidataLabels.seed(names);
                    startingInstances.addPreviewTypes(id, types);
                    startingInstances.previewStatus("Types added for " + subject + ". Press Apply to keep them.");
                });
            }), error -> {
                if (field != openedField || projectModel != openedModel) return;
                startingInstances.previewStatus("");
                Dialogs.showMessage(this, error.getMessage(), "Could not preview related types", JOptionPane.ERROR_MESSAGE);
            }, () -> {
                if (field == openedField && projectModel == openedModel) startingInstances.previewStatus("");
            });
        } catch (IllegalArgumentException incomplete) {
            Dialogs.showMessage(this, incomplete.getMessage(), "Could not preview related types", JOptionPane.WARNING_MESSAGE);
        }
    }

    private RuleNode relatedPopulationDraftRule(GeneratedClassModel owner) {
        var draft = editedField();
        if (draft == null) throw new IllegalArgumentException("Select an editable related-object field.");
        if (draft.write().refusal() != null) throw new IllegalArgumentException(draft.write().refusal());
        return relatedPopulationRule(draft.model(), owner.className(), field.name());
    }

    static RuleNode relatedPopulationRule(GeneratedProjectModel model, String owner, String fieldName) {
        var compiled = ProjectModelCompiler.compile(model);
        return RuleTreeCompiler.compileClass(compiled.findClass(owner).orElseThrow(), compiled).edges().stream()
                .filter(edge -> edge.fieldName().equals(fieldName)).map(edge -> edge.childNode()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Configure the relationship property before previewing types."));
    }

    private Map<String, StartingSubject> configuredStartingSubjects() {
        if (!startingInstances.isRestricted()) return null;
        var labelsByQid = new java.util.LinkedHashMap<String, String>();
        var saved = field.mapping().startingSubjects();
        if (saved != null) saved.forEach((qid, subject) -> labelsByQid.put(qid, subject.label()));
        sourceMembers().forEach(member -> labelsByQid.put(member.qid(), member.getDisplayName()));
        return startingInstances.selectedSubjects(labelsByQid);
    }

    private SourceBindingTarget primaryFieldTarget(GeneratedClassModel owner) {
        OwnedComponentSite site = selectedSourceSite();
        String path = componentFieldPath();
        return site == null ? SourceBindingTarget.fieldValue(owner.className(), path,
                SourceBindingSlot.PRIMARY_FIELD_VALUE)
                : SourceBindingTarget.ownedFieldValue(site.targetClass(), path, site.ownerClass(),
                        site.ownerField(), SourceBindingSlot.PRIMARY_FIELD_VALUE);
    }

    private static ReadingChoice readingChoice(FieldSourceType type, SourceRecipe recipe) {
        if (type == FieldSourceType.DATASOURCE) {
            return recipe == null ? null : new ReadingChoice(type, recipe.providerId(), recipe.operationId());
        }
        var coverage = FieldSourceBindings.coverage(type);
        FieldSourceType choice = coverage.operationId().equals(WikipediaDatasourceProvider.ARTICLE_INTRODUCTION)
                ? FieldSourceType.WIKIPEDIA_ARTICLE_INTRODUCTION : type;
        return new ReadingChoice(choice, coverage.providerId(), coverage.operationId());
    }

    private FieldSourceType selectedSourceType() {
        ReadingChoice choice = readsFrom.getSelectedItem();
        if (choice == null) return FieldSourceType.DATASOURCE;
        if (choice.type() == FieldSourceType.WIKIPEDIA_ARTICLE_INTRODUCTION) {
            return FieldSourceBindings.articleTextSourceType(selectedIntroduction());
        }
        return choice.type();
    }

    private void configureReadingChoices() {
        readsFrom.setName("field.source.reads-from");
        datasourceOperationForm.operationChooserVisible(false);
        datasourceOperationForm.wikipediaSectionInstances(this::sourceMembers);
        datasourceOperationForm.classFields((operation, parameter) -> {
            if (!(operation instanceof WikipediaTableReferenceFieldOperation)) return siblingFieldNames();
            var value = projectModel == null ? null : projectModel.findClass(selectedEntityClass());
            return TableReferenceMaps.outputPaths(projectModel, value, parameter.key());
        });
        datasourceOperationForm.ownerImageFields(this::ownerImageFieldNames);
        datasourceOperationForm.onOpenAdvanced(() -> configurationTree().selectDetail(FieldConfigurationProjection.ADVANCED));
        refreshReadingChoices();
        introductionProjection.setName("field.source.introduction-projection");
        introductionProjection.describe(FieldSourcePanel::introductionLabel);
        introductionProjection.chooseOneUsing(() -> {
            var choices = java.util.Arrays.stream(ArticleTextProjection.values())
                    .map(part -> new SourceChoicePicker.Choice<>(part, introductionLabel(part))).toList();
            SourceChoicePicker.choose(this, "Choose part of the introduction", "Search introduction parts",
                    choices, "Which part should this field read?", selectedIntroduction(), null,
                    introductionProjection::append);
        });
        introductionProjection.onChange(this::refreshReadingControls);

        infoboxKey.setName("field.source.infobox-key");
        infoboxKey.chooseOneUsing(() -> WikipediaInfoboxPicker.chooseRetained(this, sourceMembers(),
                infoboxKey.chosen().stream().findFirst().orElse(""), infoboxKey::append));
        infoboxKey.onChange(this::refreshReadingControls);
    }

    private void refreshReadingChoices() {
        var selected = readsFrom.getSelectedItem();
        readsFrom.clearChoices();
        var legacyOperations = FieldSourceBindings.sourceTypeCoverage();
        var registeredOperations = datasourceOperationForm.choices();
        for (var provider : datasources.providers()) {
            for (var operation : provider.operations()) {
                var legacy = legacyOperations.stream()
                        .filter(coverage -> coverage.providerId().equals(provider.id())
                                && coverage.operationId().equals(operation.id())).findFirst();
                if (legacy.isPresent()) {
                    readsFrom.addChoice(provider.displayName(), readingChoice(legacy.get().sourceType(), null),
                            operation.displayName());
                } else if (registeredOperations.contains(new DatasourceOperationForm.Choice(provider, operation))) {
                    readsFrom.addChoice(provider.displayName(),
                            new ReadingChoice(FieldSourceType.DATASOURCE, provider.id(), operation.id()),
                            operation.displayName());
                }
            }
        }
        if (projectModel != null) {
            for (var declaration : projectModel.datasourceClasses()) {
                for (var configured : declaration.configuredLookups()) {
                    if (!(configured instanceof RelatedObjectLookup lookup)) continue;
                    readsFrom.addChoice(declaration.name(),
                            new ReadingChoice(FieldSourceType.DATASOURCE, declaration.providerId(), lookup.id()),
                            lookup.displayName());
                }
            }
        }
        readsFrom.addChoice("", readingChoice(FieldSourceType.MANUAL, null), "Manual");
        readsFrom.setSelectedItem(selected);
    }

    private RelatedObjectLookup selectedRelatedLookup() {
        var choice = readsFrom.getSelectedItem();
        if (choice == null || projectModel == null) return null;
        var method = projectModel.datasourceMethod(choice.provider(), choice.operation());
        return method != null && method.configuredLookup() instanceof RelatedObjectLookup lookup ? lookup : null;
    }

    private static String introductionLabel(ArticleTextProjection projection) {
        String label = projection.displayName();
        return Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

    private ArticleTextProjection selectedIntroduction() {
        return introductionProjection.chosen().stream().findFirst().orElse(ArticleTextProjection.INTRODUCTION);
    }

    private String selectedProperty() {
        return selectedSourceType() == FieldSourceType.WIKIPEDIA_INFOBOX
                ? infoboxKey.chosen().stream().findFirst().orElse("") : propertyPidField.getText();
    }

    private void refreshReadingRows() {
        refreshAllowedEntityValues();
        ReadingChoice choice = readsFrom.getSelectedItem();
        var methodReference = choice == null || projectModel == null ? null
                : projectModel.datasourceMethod(choice.provider(), choice.operation());
        var registry = ModelSourceExecutionPlan.registryFor(projectModel, datasources);
        var operation = methodReference != null ? methodReference.resolve(registry, DatasourceOperation.class)
                : choice == null ? null
                : registry.operation(choice.provider(), choice.operation(), DatasourceOperation.class).orElse(null);
        var method = operation == null ? null : operation.methodDeclaration().orElse(null);
        applicable(introductionProjectionRow, choice != null
                && choice.type() == FieldSourceType.WIKIPEDIA_ARTICLE_INTRODUCTION);
        refreshDatasourceMethod(choice, operation, methodReference);
        refreshInfoboxBindings(choice, method);
        applicable(manualSourceRow, selectedSourceType() == FieldSourceType.MANUAL);
        applicable(datasourceOperationRow, selectedSourceType() == FieldSourceType.DATASOURCE
                && selectedRelatedLookup() == null);
        boolean tableReader = operation instanceof WikipediaTableReferenceFieldOperation;
        if (tableMapKeyRow != null) {
            fieldDefinitionPanel.offerDatasourceMap(tableReader);
            applicable(tableMapKeyRow, tableReader && shapeBox.getSelectedItem() == FieldCardinality.MAP);
        }
    }

    private void refreshAllowedEntityValues() {
        var owner = ownerClass();
        applicable(allowedEntityValuesRow, field != null && selectedSourceSite() == null
                && (owner == null || !owner.isImported())
                && supportsAllowedEntityValues(fieldDefinitionPanel.definition(), selectedSourceType(),
                        (FieldProductionKind) productionBox.getSelectedItem()));
    }

    private static boolean supportsAllowedEntityValues(FieldDefinition definition, FieldSourceType source,
            FieldProductionKind production) {
        return definition.isUnclassedEntityList() && source == FieldSourceType.SPARQL
                && (production == FieldProductionKind.INLINE_VALUE || production == FieldProductionKind.AUTO);
    }

    private void refreshDatasourceMethod(ReadingChoice choice, DatasourceOperation operation,
            DatasourceClass.Method method) {
        datasourceDeclaration = operation != null && operation.methodDeclaration().isPresent() ? method : null;
        boolean linked = datasourceDeclaration != null;
        applicable(datasourceMethodRow, linked);
        refreshDatasourceNavigation();
        if (linked) {
            datasourceMethod.setText(DatasourceClassEditor.signature(
                    datasourceDeclaration.owner().name(), operation, choice.operation()));
        }
        directPropertyArgument.setText(linked && choice.type() == FieldSourceType.SPARQL
                ? FieldSourceBindings.PROPERTY + " ←" : "Property:");
    }

    private void refreshInfoboxBindings(ReadingChoice choice, DatasourceOperation.MethodDeclaration declaration) {
        boolean chosen = choice != null && choice.type() == FieldSourceType.WIKIPEDIA_INFOBOX;
        applicable(infoboxKeyRow, chosen);
        GeneratedClassModel owner = field == null || !chosen ? null : ownerClass();
        if (chosen && declaration != null) {
            var arguments = declaration.arguments();
            infoboxArticleArgument.setText(arguments.getFirst().name() + " ←");
            infoboxPropertyArgument.setText(arguments.getLast().name() + " ←");
            infoboxPropertyArgument.setToolTipText(arguments.getLast().description());
        }

        var mapping = owner == null ? null : activeSourceMapping(false).copy();
        if (mapping != null) {
            mapping.sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
            mapping.propertyPid(selectedProperty());
        }
        var binding = mapping == null ? null : FieldSourceBindings.primary(primaryFieldTarget(owner), mapping);
        boolean configured = binding != null;
        applicable(infoboxArticleRow, configured);
        applicable(infoboxResultRow, configured);
        applicable(infoboxTargetRow, configured);
        applicable(infoboxTimingRow, configured);
        if (!configured) return;

        SourceExecutionPlan.Step step;
        try {
            step = ModelSourceExecutionPlan.prepareStep(binding,
                    ModelSourceExecutionPlan.resolve(projectModel, binding, datasources), ignored -> null);
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            infoboxArticle.setText(unavailable.getMessage());
            infoboxResult.setText("");
            infoboxTarget.setText(binding.target().description());
            infoboxTiming.setText("");
            return;
        }
        infoboxArticle.setText(step.prepared().details().get("input"));
        var type = (FieldType) typeBox.getSelectedItem();
        infoboxResult.setText((type == FieldType.STRING ? "Text" : type) + " · " + shapeBox.getSelectedItem());
        infoboxTarget.setText(binding.target().description());
        infoboxTiming.setText(DatasourceClassEditor.timing(step.effect()));
    }

    private void refreshDatasourceNavigation() {
        datasourceMethod.setEnabled(datasourceDeclaration != null && !inspectingSavedField);
    }

    private void refreshReadingControls() {
        refreshReadingRows();
        refreshStatementFieldControls();
        updateRecommendation();
        refreshGraphExpansionControl();
        requestAdvancedRefresh();
    }

    private void loadSelectedSourceContext() {
        FieldSourceMapping mapping = activeSourceMapping(false);
        if (mapping == null) mapping = field == null ? null : field.mapping();
        if (mapping == null) return;
        sourceContextLabel.setText(sourceContext().label());
        SourceRecipe recipe = storedDatasourceRecipe();
        readsFrom.setSelectedItem(readingChoice(mapping.sourceType(), recipe));
        introductionProjection.show(List.of(FieldSourceBindings.articleTextProjection(mapping.sourceType())), List.of());
        boolean infobox = mapping.sourceType() == FieldSourceType.WIKIPEDIA_INFOBOX;
        infoboxKey.show(infobox && !mapping.propertyPid().isBlank()
                ? List.of(mapping.propertyPid()) : List.of(), List.of());
        datasourceOperationForm.show(selectedRelatedLookup() == null ? recipe : null);
        var fallback = mapping.catalogueReferenceFallback();
        catalogueFallbackForm.show(new SourceRecipe(WikidataDatasourceProvider.ID,
                WikidataDatasourceProvider.PROPERTY_VALUE, fallback == null ? Map.of() : fallback.parameters()));
        refreshReadingRows();
        directionBox.setSelectedItem(mapping.direction());
        propertyPidField.setText(infobox ? "" : mapping.propertyPid());
        qualifierPidField.setText(mapping.qualifierPid());
        valueLanguageField.setText(mapping.valueLanguage());
        wikidata.QualifierCondition condition = mapping.qualifierCondition();
        conditionQualifierField.setText(condition == null ? "" : condition.qualifierPid());
        conditionValuesField.setText(condition == null
                ? "" : String.join(" ", condition.allowedQids()));
        conditionTestBox.setSelectedItem(condition != null && condition.absent()
                ? CONDITION_ABSENT : CONDITION_ONE_OF);
        conditionValuesField.setEnabled(condition == null || !condition.absent());
        qualifierDateModeBox.setSelectedItem(mapping.qualifierDateMode());
        qualifierItemLabel.setSelected(mapping.qualifierItemLabel());
        propertyLabel.setText(mapping.propertyLabel());
        refreshFallbackLabel();
        refreshCategoryLabel();
        updateRecommendation();
        clearSourceOverrideButton.setEnabled(
                selectedSourceSite() != null && activeOverride(false) != null);
        refreshStatementFieldControls();
        refreshImportedSourceEditability();
        refreshAppliedSourceDescriptions();
    }

    private void clearSourceOverride() {
        OwnedComponentSite site = selectedSourceSite();
        if (site == null || projectModel == null || ownerClass() != null
                && ownerClass().isImported() && !canEditImportedSource()) return;
        GeneratedFieldModel ownership = OwnedFieldSources.ownershipField(projectModel, site);
        OwnedFieldSources.removeOverride(ownership, componentFieldPath());
        FieldSourceBindings.synchronizeForSave(projectModel);
        loadSelectedSourceContext();
        refreshConfigurationTree();
        afterChange.accept(null);
    }

    private SourceContext sourceContext() {
        Object selected = sourceContextBox.getSelectedItem();
        return selected instanceof SourceContext context ? context
                : new SourceContext("Shared default", null);
    }

    /** The registry-only operation stored in the primary slot at the selected site. */
    private domain.datasource.api.SourceRecipe storedDatasourceRecipe() {
        if (field == null) return null;
        OwnedFieldSource override = activeOverride(false);
        List<domain.datasource.api.SourceBinding> bindings = override == null
                ? field.sourceBindings() : override.sourceBindings();
        return bindings.stream()
                .filter(binding -> binding.target().slot()
                        == domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE)
                .map(domain.datasource.api.SourceBinding::recipe)
                .filter(domain.config.FieldSourceBindings::registryOnly)
                .findFirst().orElse(null);
    }

    /**
     * The chosen operation bound to this field at the selected site, after the operation
     * itself has accepted it. Refuses with the operation's own reason.
     */
    private domain.datasource.api.SourceBinding editedDatasourceBinding() {
        var lookup = selectedRelatedLookup();
        var recipe = lookup == null ? datasourceOperationForm.recipe()
                : new SourceRecipe(WikidataDatasourceProvider.ID, lookup.id(), Map.of());
        if (recipe == null) {
            throw new IllegalArgumentException("choose a datasource operation");
        }
        GeneratedClassModel owner = ownerClass();
        if (owner == null) throw new IllegalArgumentException("the field has no class");
        SourceBindingTarget target = primaryFieldTarget(owner);
        domain.datasource.api.SourceBinding binding =
                new domain.datasource.api.SourceBinding(target, recipe);
        var operation = ModelSourceExecutionPlan.resolve(projectModel, binding, datasources);
        // Against the shape being applied with it, not the stored one: Apply writes both.
        FieldCardinality shape = (FieldCardinality) shapeBox.getSelectedItem();
        domain.config.FieldSourceCompatibility.requireCompatible(binding, operation,
                (FieldType) typeBox.getSelectedItem(),
                shape != null && shape.isCollection());
        domain.config.FieldSourceCompatibility.requireModelFieldInputs(projectModel, binding, operation);
        domain.datasource.api.SourceExecutionPlan.prepareStep(binding, operation, ignored -> null);
        return binding;
    }

    public OwnedComponentSite selectedSourceSite() {
        return sourceContext().site();
    }

    private String componentFieldPath() {
        return OwnedFieldSources.declaredFieldPath(ownerClass(), field);
    }

    private OwnedFieldSource activeOverride(boolean create) {
        SourceContext context = sourceContext();
        if (context.site() == null || projectModel == null) return null;
        GeneratedFieldModel ownership =
                OwnedFieldSources.ownershipField(projectModel, context.site());
        String path = componentFieldPath();
        OwnedFieldSource override = OwnedFieldSources.override(ownership, path);
        if (override == null && create) {
            override = OwnedFieldSources.ensureOverride(ownership, path);
            override.mapping().copyAcquisitionFrom(field.mapping());
            if (field.fallbackMapping() != null) {
                override.fallbackMapping(field.fallbackMapping().copy());
            }
            if (field.wikipediaCategoryRule() != null) {
                override.wikipediaCategoryRule(field.wikipediaCategoryRule().copy());
            }
        }
        return override;
    }

    private FieldSourceMapping activeSourceMapping(boolean create) {
        OwnedFieldSource override = activeOverride(create);
        return override == null ? field == null ? null : field.mapping()
                : override.mapping();
    }

    private FieldSourceMapping activeFallbackMapping() {
        OwnedFieldSource override = activeOverride(false);
        return override == null ? field == null ? null : field.fallbackMapping()
                : override.fallbackMapping();
    }

    private WikipediaCategoryRule activeCategoryRule() {
        OwnedFieldSource override = activeOverride(false);
        return override == null ? field == null ? null : field.wikipediaCategoryRule()
                : override.wikipediaCategoryRule();
    }

    private void refreshCandidateEvidenceControl() {
        java.util.List<domain.datasource.api.SourceBinding> bindings = field == null
                ? java.util.List.of() : FieldSourceBindings.bindings(field,
                        domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE);
        candidateEvidenceRecipes.show(bindings);
    }

    private void showCandidateEvidenceBinding(
            domain.datasource.api.SourceBinding binding) {
        domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticlePassageInstanceSpec
                passageSpec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articlePassageInstances(binding);
        domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticlePassageSpec
                articlePassageSpec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articlePassageSpec(binding);
        domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleTableColumnLinkSpec
                tableSpec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articleTableColumnLinks(binding);
        domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleTableRowInstanceSpec
                tableRowSpec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articleTableRowInstances(binding);
        var sentence = WikipediaDatasourceProvider.articleSentenceLinks(binding);
        CandidateEvidenceChoice choice = candidateEvidenceChoice(binding);
        evidenceOwnerQidField.setText(sentence != null ? sentence.ownerQid()
                : tableRowSpec == null ? "" : tableRowSpec.ownerQid());
        tableContextColumnField.setText(tableRowSpec == null ? "" : tableRowSpec.contextColumn());
        sentencePrefixField.setText(sentence == null ? "" : sentence.prefix());
        introductionLinkAfterField.setText(WikipediaDatasourceProvider.introductionLinkAfter(binding));
        infoboxEvidenceKeyField.setText(choice == CandidateEvidenceChoice.INFOBOX_ROW_LINKS
                && binding != null ? binding.recipe().parameter("property") : "");
        infoboxGroupList.setSelected(WikipediaDatasourceProvider.infoboxMembershipClaimKind(binding) != null);
        // Each box shows its own stored setting: the combined Build predicate also counts
        // the missing-relationship fill, and reading it here rewrote one as the other.
        boolean infoboxRecipe = WikipediaDatasourceProvider.infoboxRowLinkOperation(binding);
        applyInfoboxLinksDuringBuild.setSelected(infoboxRecipe && Boolean.parseBoolean(
                binding.recipe().parameter(WikipediaDatasourceProvider.APPLY_INFOBOX_LINKS_DURING_BUILD)));
        addPublishedInfoboxLinks.setSelected(WikipediaDatasourceProvider.addsPublishedInfoboxLinks(binding));
        fillMissingInfoboxStatement.setSelected(WikipediaDatasourceProvider.fillsMissingInfoboxStatement(binding));
        preferInfoboxStatementMap.setSelected(WikipediaDatasourceProvider.prefersInfoboxStatementMap(binding));
        infoboxOwnersForReview.setText(infoboxRecipe
                ? binding.recipe().parameter(WikipediaDatasourceProvider.INFOBOX_OWNERS_FOR_REVIEW) : "");
        authoritativeInfoboxOwner.setText(domain.datasource.wikipedia.WikipediaDatasourceProvider
                .authoritativeInfoboxOwnerQid(binding));
        infoboxStatementQualifierField.setText(WikipediaDatasourceProvider.infoboxRowLinkOperation(binding)
                ? binding.recipe().parameter(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_FIELD) : "");
        infoboxStatementQualifierValue.setText(WikipediaDatasourceProvider.infoboxRowLinkOperation(binding)
                ? binding.recipe().parameter(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_VALUE) : "");
        infoboxStatementQualifierHeadings.setText(WikipediaDatasourceProvider.infoboxRowLinkOperation(binding)
                ? binding.recipe().parameter(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_HEADINGS) : "");
        infoboxOnlyNamedOwner.setSelected(!WikipediaDatasourceProvider.infoboxOwnerScope(binding).isEmpty());
        infoboxExcludedTitles.setText(WikipediaDatasourceProvider.infoboxRowLinkOperation(binding)
                ? binding.recipe().parameter(WikipediaDatasourceProvider.INFOBOX_EXCLUDED_TITLES) : "");
        tableEvidenceSectionField.setText(sentence != null ? sentence.sectionPath()
                : tableRowSpec != null ? tableRowSpec.sectionPath()
                : tableSpec == null ? "" : tableSpec.sectionPath());
        tableEvidenceNameField.setText(tableRowSpec != null ? tableRowSpec.table()
                : tableSpec == null ? "" : tableSpec.table());
        tableEvidenceColumnField.setText(tableRowSpec != null ? tableRowSpec.displayColumn()
                : tableSpec == null ? "" : tableSpec.column());
        refreshPassageInstanceFields(passageSpec);
        passageBlockKindBox.setSelectedItem(articlePassageSpec.filtered()
                ? articlePassageSpec.blockKind().name() : "ALL");
        refreshTableRowInstanceFields(tableRowSpec);
        refreshTextPassageFields(choice == CandidateEvidenceChoice.TEXT_PASSAGE_INSTANCES
                ? TextDatasourceProvider.textPassageInstances(binding) : null);
        refreshCandidateEvidenceApplicability();
        refreshAppliedSourceDescriptions();
    }

    private void refreshTextPassageFields(
            TextDatasourceProvider.TextPassageInstanceSpec
                    selected) {
        java.util.List<String> available = projectModel == null ? java.util.List.of()
                : projectModel.textSources().stream().filter(java.util.Objects::nonNull)
                        .filter(source -> source.retainedPassage() == null || !source.workQid().isBlank())
                        .map(domain.config.TextSource::declarationId).toList();
        textPassageSources.show(selected == null ? java.util.List.of() : selected.textSources(),
                available);
        refreshTextPassageDestinations(selected == null ? "" : selected.textField(),
                selected == null ? "" : selected.sourceField(),
                selected == null ? "" : selected.titleField(),
                selected == null ? "" : selected.partField(),
                selected == null ? "" : selected.referencesField());
    }

    /** The part mapping is written only when chosen: a recipe saved before it existed has
     *  no such key, and opening and saving it must not add one (EditorRoundTripGuardTest). */
    private java.util.Map<String, String> textPassageParameters() {
        var parameters = new java.util.LinkedHashMap<String, String>();
        parameters.put(TextDatasourceProvider.TEXT_SOURCES,
                String.join(" | ", textPassageSources.chosen()));
        parameters.put(TextDatasourceProvider.PASSAGE_TEXT_FIELD,
                selectedText(textPassageTextFieldBox));
        parameters.put(TextDatasourceProvider.PASSAGE_SOURCE_FIELD,
                selectedText(textPassageSourceFieldBox));
        parameters.put(TextDatasourceProvider.PASSAGE_TITLE_FIELD,
                selectedText(textPassageTitleFieldBox));
        String part = selectedText(textPassagePartFieldBox);
        if (!part.isBlank()) {
            parameters.put(TextDatasourceProvider.PASSAGE_PART_FIELD,
                    part);
        }
        parameters.put(TextDatasourceProvider.PASSAGE_REFERENCES_FIELD,
                selectedText(textPassageNamedFieldBox));
        return parameters;
    }

    private void refreshTextPassageDestinations() {
        if (candidateEvidenceChoice(candidateEvidenceRecipes.selected())
                != CandidateEvidenceChoice.TEXT_PASSAGE_INSTANCES) return;
        refreshTextPassageDestinations(selectedText(textPassageTextFieldBox),
                selectedText(textPassageSourceFieldBox), selectedText(textPassageTitleFieldBox),
                selectedText(textPassagePartFieldBox), selectedText(textPassageNamedFieldBox));
    }

    private void refreshTextPassageDestinations(
            String textField, String sourceField, String titleField, String partField,
            String namedField) {
        FieldDefinition definition = fieldDefinitionPanel.definition();
        GeneratedClassModel target = definition == null || projectModel == null
                ? null : projectModel.findClass(definition.entityClassName());
        GeneratedClassModel owner = ownerClass();
        List<String> textFields = new ArrayList<>();
        List<String> sourceFields = new ArrayList<>();
        List<String> namedFields = new ArrayList<>();
        if (target != null) {
            for (GeneratedFieldModel candidate : target.effectiveFields(projectModel)) {
                boolean oneText = candidate.type() == FieldType.TEXT
                        && candidate.cardinality() == FieldCardinality.SINGLE;
                if (oneText) {
                    textFields.add(candidate.name());
                }
                if (candidate.type() == FieldType.ENTITY && owner != null
                        && projectModel.isSameOrSubclass(
                                owner.className(), candidate.entityClassName())) {
                    sourceFields.add(candidate.name());
                }
                if (candidate.type() == FieldType.ENTITY
                        && candidate.cardinality() == FieldCardinality.COLLECTION
                        && !candidate.entityClassName().isBlank()) {
                    namedFields.add(candidate.name());
                }
            }
        }
        showDestinationChoices(textPassageTextFieldBox, textFields, textField);
        showDestinationChoices(textPassageSourceFieldBox, sourceFields, sourceField);
        showDestinationChoices(textPassageTitleFieldBox, textFields, titleField);
        showDestinationChoices(textPassagePartFieldBox, textFields, partField);
        showDestinationChoices(textPassageNamedFieldBox, namedFields, namedField);
    }

    private static void showDestinationChoices(JComboBox<String> box, List<String> fields, String selected) {
        boolean unavailable = !selected.isBlank() && !fields.contains(selected);
        box.putClientProperty("unavailableField", unavailable ? selected : null);
        box.removeAllItems();
        box.addItem("");
        fields.forEach(box::addItem);
        if (unavailable) box.addItem(selected);
        box.setSelectedItem(selected);
    }

    /** A text source by name; an id the project does not have says so rather than vanishing. */
    private String textSourceName(String id) {
        domain.config.TextSource text = projectModel == null ? null
                : projectModel.findTextSourceById(id);
        return text == null ? id + " (not declared or imported here)"
                : text.displayName() + (text.isImported() ? " — from " + text.importedFrom() : "");
    }

    private CandidateEvidenceChoice candidateEvidenceChoice(
            domain.datasource.api.SourceBinding binding) {
        return domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articleIntroductionMentions(binding)
                ? CandidateEvidenceChoice.INTRODUCTION_MENTIONS
                : domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .infoboxRowLinkOperation(binding)
                ? CandidateEvidenceChoice.INFOBOX_ROW_LINKS
                : WikipediaDatasourceProvider.articleSentenceLinks(binding) != null
                ? CandidateEvidenceChoice.ARTICLE_SENTENCE_LINKS
                : domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articleTableColumnLinkOperation(binding)
                ? CandidateEvidenceChoice.TABLE_COLUMN_LINKS
                : domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articleTableRowInstanceOperation(binding)
                ? CandidateEvidenceChoice.TABLE_ROW_INSTANCES
                : domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articlePassageInstanceOperation(binding)
                ? CandidateEvidenceChoice.ARTICLE_PASSAGE_INSTANCES
                : domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articlePassages(binding)
                ? CandidateEvidenceChoice.ARTICLE_PASSAGES
                : TextDatasourceProvider.textPassageInstanceOperation(binding)
                ? CandidateEvidenceChoice.TEXT_PASSAGE_INSTANCES
                : CandidateEvidenceChoice.NONE;
    }

    private String candidateEvidenceDescription(
            domain.datasource.api.SourceBinding binding) {
        return EvidenceRecipes.describe(binding,
                source -> ModelSourceExecutionPlan.resolve(projectModel, source, datasources));
    }

    private void refreshPassageInstanceFields(
            domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticlePassageInstanceSpec
                    selected) {
        passageTextFieldBox.removeAllItems();
        passageSourceFieldBox.removeAllItems();
        passageTextFieldBox.addItem("");
        passageSourceFieldBox.addItem("");
        FieldDefinition definition = fieldDefinitionPanel.definition();
        GeneratedClassModel target = definition == null || projectModel == null
                ? null : projectModel.findClass(definition.entityClassName());
        GeneratedClassModel owner = ownerClass();
        if (target != null) {
            for (GeneratedFieldModel candidate : target.effectiveFields(projectModel)) {
                if (candidate.type() == FieldType.TEXT
                        && candidate.cardinality() == FieldCardinality.SINGLE) {
                    passageTextFieldBox.addItem(candidate.name());
                }
                if (candidate.type() == FieldType.ENTITY
                        && candidate.cardinality() == FieldCardinality.COLLECTION
                        && owner != null
                        && projectModel.isSameOrSubclass(
                                owner.className(), candidate.entityClassName())) {
                    passageSourceFieldBox.addItem(candidate.name());
                }
            }
        }
        if (selected != null) {
            passageTextFieldBox.setSelectedItem(selected.textField());
            passageSourceFieldBox.setSelectedItem(selected.sourceField());
        }
    }

    private void refreshTableRowInstanceFields(
            domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleTableRowInstanceSpec
                    selected) {
        updatingTableRowFields = true;
        tableRowTargetClassBox.removeAllItems();
        FieldDefinition definition = fieldDefinitionPanel.definition();
        String base = definition == null ? "" : definition.entityClassName();
        if (projectModel != null && base != null && !base.isBlank()) {
            projectModel.declaredClasses().stream().filter(java.util.Objects::nonNull)
                    .map(GeneratedClassModel::className)
                    .filter(candidate -> projectModel.isSameOrSubclass(candidate, base))
                    .sorted().forEach(tableRowTargetClassBox::addItem);
        }
        if (selected != null) tableRowTargetClassBox.setSelectedItem(selected.targetClass());
        else if (tableRowTargetClassBox.getItemCount() > 0) {
            tableRowTargetClassBox.setSelectedItem(base);
        }
        updatingTableRowFields = false;
        refreshTableRowTargetFields(selected);
    }

    private void refreshTableRowTargetFields(
            domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleTableRowInstanceSpec
                    selected) {
        updatingTableRowFields = true;
        tableRowDetailsFieldBox.removeAllItems();
        tableRowSourceFieldBox.removeAllItems();
        tableRowReferencesFieldBox.removeAllItems();
        tableRowDetailsFieldBox.addItem("");
        tableRowSourceFieldBox.addItem("");
        tableRowReferencesFieldBox.addItem("");
        String targetName = selectedText(tableRowTargetClassBox);
        GeneratedClassModel target = projectModel == null
                ? null : projectModel.findClass(targetName);
        GeneratedClassModel owner = ownerClass();
        if (target != null) {
            for (GeneratedFieldModel candidate : target.effectiveFields(projectModel)) {
                if (candidate.type() == FieldType.TEXT
                        && candidate.cardinality() == FieldCardinality.COLLECTION) {
                    tableRowDetailsFieldBox.addItem(candidate.name());
                }
                if (candidate.type() == FieldType.ENTITY
                        && candidate.cardinality() == FieldCardinality.COLLECTION) {
                    tableRowReferencesFieldBox.addItem(candidate.name());
                    if (owner != null && projectModel.isSameOrSubclass(
                            owner.className(), candidate.entityClassName())) {
                        tableRowSourceFieldBox.addItem(candidate.name());
                    }
                }
            }
        }
        if (selected != null && selected.targetClass().equals(targetName)) {
            tableRowDetailsFieldBox.setSelectedItem(selected.detailsField());
            tableRowSourceFieldBox.setSelectedItem(selected.sourceField());
            tableRowReferencesFieldBox.setSelectedItem(selected.referencesField());
        }
        updatingTableRowFields = false;
    }

    private void refreshCandidateEvidenceApplicability() {
        FieldDefinition definition = fieldDefinitionPanel.definition();
        boolean referenceCollection = definition != null
                && definition.type() == FieldType.ENTITY
                && definition.cardinality() == FieldCardinality.COLLECTION
                && definition.entityClassName() != null
                && !definition.entityClassName().isBlank();
        boolean textField = definition != null
                && definition.type() == FieldType.TEXT
                && definition.cardinality() == FieldCardinality.SINGLE;
        boolean statementMap = field != null && field.mapping().productionKind() == FieldProductionKind.STATEMENT_SUBJECT_MAP;
        CandidateEvidenceChoice selected = candidateEvidenceChoice(
                candidateEvidenceRecipes.selected());
        candidateEvidenceRecipes.allowAdding(referenceCollection || textField || statementMap);
        candidateEvidenceRecipes.setToolTipText(referenceCollection || textField || statementMap
                ? "Every configured recipe is visible here. Add chooses a recipe kind; "
                        + "selecting a row edits that recipe. Results require review unless "
                        + "the recipe explicitly adds exact links."
                : selected != CandidateEvidenceChoice.NONE
                        ? "A configured recipe no longer fits this field shape. Remove it "
                                + "or restore the required field shape."
                        : "Available for a reference list, statement map or one Text value.");
        boolean infobox = selected == CandidateEvidenceChoice.INFOBOX_ROW_LINKS;
        boolean preferred = infobox && statementMap && preferInfoboxStatementMap.isSelected();
        boolean passageInstances = selected
                == CandidateEvidenceChoice.ARTICLE_PASSAGE_INSTANCES;
        boolean articlePassages = selected == CandidateEvidenceChoice.ARTICLE_PASSAGES;
        applicable(infoboxEvidenceKeyRow, infobox);
        applicable(infoboxGroupListRow, infobox && (!preferred || infoboxGroupList.isSelected()));
        applicable(infoboxBuildRow, infobox && (!preferred || applyInfoboxLinksDuringBuild.isSelected()));
        applicable(infoboxPublishedLinksRow, infobox && (addPublishedInfoboxLinks.isSelected()
                || referenceCollection && domain.config.DomainReference.of(definition.entityClassName()).isPresent()));
        applicable(authoritativeInfoboxOwnerRow, infobox && (!preferred || !authoritativeInfoboxOwner.getText().isBlank()));
        boolean statementLinks = infobox && field != null
                && (field.mapping().productionKind() == FieldProductionKind.INVERT || statementMap);
        applicable(infoboxStatementQualifierFieldRow, statementLinks);
        applicable(infoboxStatementQualifierValueRow, statementLinks);
        applicable(infoboxStatementQualifierHeadingsRow, statementLinks);
        applicable(infoboxFillMissingRow, statementLinks && (!preferred || fillMissingInfoboxStatement.isSelected()));
        applicable(preferInfoboxStatementMapRow, infobox && statementMap);
        applicable(infoboxOwnersForReviewRow, preferred);
        applicable(infoboxOnlyNamedOwnerRow, infobox && (!preferred || infoboxOnlyNamedOwner.isSelected()));
        applicable(infoboxExcludedTitlesRow, infobox);
        applyInfoboxLinksDuringBuild.setEnabled(referenceCollection || statementMap && !preferInfoboxStatementMap.isSelected());
        boolean table = selected == CandidateEvidenceChoice.TABLE_COLUMN_LINKS
                || selected == CandidateEvidenceChoice.TABLE_ROW_INSTANCES;
        boolean tableRows = selected == CandidateEvidenceChoice.TABLE_ROW_INSTANCES;
        boolean sentence = selected == CandidateEvidenceChoice.ARTICLE_SENTENCE_LINKS;
        applicable(evidenceOwnerQidRow, sentence || tableRows);
        applicable(tableContextColumnRow, tableRows);
        applicable(sentencePrefixRow, sentence);
        applicable(introductionLinkAfterRow, selected == CandidateEvidenceChoice.INTRODUCTION_MENTIONS);
        applicable(tableEvidenceSectionRow, table || sentence);
        applicable(tableEvidenceNameRow, table);
        applicable(tableEvidenceColumnRow, table);
        applicable(tableRowTargetClassRow, tableRows);
        applicable(tableRowDetailsFieldRow, tableRows);
        applicable(tableRowSourceFieldRow, tableRows);
        applicable(tableRowReferencesFieldRow, tableRows);
        applicable(passageTextFieldRow, passageInstances);
        applicable(passageSourceFieldRow, passageInstances);
        applicable(passageBlockKindRow, articlePassages);
        boolean textPassages = selected == CandidateEvidenceChoice.TEXT_PASSAGE_INSTANCES;
        applicable(textPassageSourcesRow, textPassages);
        applicable(textPassageTextFieldRow, textPassages);
        applicable(textPassageSourceFieldRow, textPassages);
        applicable(textPassageTitleFieldRow, textPassages);
        applicable(textPassagePartFieldRow, textPassages);
        applicable(textPassageNamedFieldRow, textPassages);
        evidenceHeadingRows.forEach((heading, rows) ->
                heading.setVisible(rows.stream().anyMatch(FormRow::applicable)));
        textPassageSources.setEditingEnabled(referenceCollection);
        passageTextFieldBox.setEnabled(referenceCollection);
        passageSourceFieldBox.setEnabled(referenceCollection);
    }

    private void writeCandidateEvidenceRule() {
        if (field == null) return;
        FieldSourceBindings.replaceBindings(field,
                domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE,
                candidateEvidenceRecipes.valuesWithSelected(editedCandidateEvidence()));
    }

    private void captureSelectedCandidateEvidence() {
        candidateEvidenceRecipes.replaceSelected(editedCandidateEvidence());
    }

    private domain.datasource.api.SourceBinding editedCandidateEvidence() {
        domain.datasource.api.SourceBinding selected = candidateEvidenceRecipes.selected();
        CandidateEvidenceChoice choice = candidateEvidenceChoice(selected);
        return selected == null || choice == CandidateEvidenceChoice.NONE
                ? null : candidateEvidenceBinding(choice, selected.target());
    }

    private domain.datasource.api.SourceBinding newCandidateEvidenceBinding(
            CandidateEvidenceChoice choice) {
        GeneratedClassModel owner = ownerClass();
        if (field == null || owner == null || choice == null
                || choice == CandidateEvidenceChoice.NONE) return null;
        String path = OwnedFieldSources.declaredFieldPath(owner, field);
        domain.datasource.api.SourceBindingTarget target =
                new domain.datasource.api.SourceBindingTarget(
                        domain.datasource.api.BindingScope.FIELD_VALUE, owner.className(), path,
                        domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE,
                        owner.declarationId());
        String operation = candidateEvidenceOperation(choice);
        return operation.isBlank() ? null : new domain.datasource.api.SourceBinding(target,
                new domain.datasource.api.SourceRecipe(
                        candidateEvidenceProvider(choice),
                        operation, java.util.Map.of()));
    }

    private domain.datasource.api.SourceBinding candidateEvidenceBinding(
            CandidateEvidenceChoice selected,
            domain.datasource.api.SourceBindingTarget target) {
        String operation = candidateEvidenceOperation(selected);
        java.util.Map<String, String> parameters = selected
                == CandidateEvidenceChoice.ARTICLE_PASSAGE_INSTANCES
                ? java.util.Map.of(
                        domain.datasource.wikipedia.WikipediaDatasourceProvider
                                .PASSAGE_TEXT_FIELD,
                        selectedText(passageTextFieldBox),
                        domain.datasource.wikipedia.WikipediaDatasourceProvider
                                .PASSAGE_SOURCE_FIELD,
                        selectedText(passageSourceFieldBox))
                : selected == CandidateEvidenceChoice.TEXT_PASSAGE_INSTANCES
                ? textPassageParameters()
                : selected == CandidateEvidenceChoice.ARTICLE_PASSAGES
                ? "ALL".equals(selectedText(passageBlockKindBox))
                        ? java.util.Map.of()
                        : java.util.Map.of(
                                domain.datasource.wikipedia.WikipediaDatasourceProvider
                                        .PASSAGE_BLOCK_KIND,
                                selectedText(passageBlockKindBox))
                : selected == CandidateEvidenceChoice.INFOBOX_ROW_LINKS
                ? infoboxLinkParameters()
                : selected == CandidateEvidenceChoice.INTRODUCTION_MENTIONS
                        && !introductionLinkAfterField.getText().isBlank()
                ? Map.of(WikipediaDatasourceProvider.INTRODUCTION_LINK_AFTER,
                        introductionLinkAfterField.getText().strip())
                : selected == CandidateEvidenceChoice.ARTICLE_SENTENCE_LINKS
                ? Map.of(WikipediaDatasourceProvider.SENTENCE_OWNER_QID, evidenceOwnerQidField.getText().trim(),
                        WikipediaDatasourceProvider.TABLE_SECTION, tableEvidenceSectionField.getText().trim(),
                        WikipediaDatasourceProvider.SENTENCE_PREFIX, sentencePrefixField.getText().trim())
                : selected == CandidateEvidenceChoice.TABLE_COLUMN_LINKS
                ? java.util.Map.of(
                        domain.datasource.wikipedia.WikipediaDatasourceProvider.TABLE_SECTION,
                        tableEvidenceSectionField.getText().trim(),
                        domain.datasource.wikipedia.WikipediaDatasourceProvider.TABLE_NAME,
                        tableEvidenceNameField.getText().trim(),
                        domain.datasource.wikipedia.WikipediaDatasourceProvider.TABLE_COLUMN,
                        tableEvidenceColumnField.getText().trim())
                : selected == CandidateEvidenceChoice.TABLE_ROW_INSTANCES
                ? tableRowParameters()
                : java.util.Map.of();
        if (operation.isBlank() || target == null) return null;
        return new domain.datasource.api.SourceBinding(target,
                new domain.datasource.api.SourceRecipe(
                        candidateEvidenceProvider(selected),
                        operation,
                        parameters));
    }

    private Map<String, String> tableRowParameters() {
        var values = new java.util.LinkedHashMap<String, String>();
        values.put(WikipediaDatasourceProvider.TABLE_SECTION, tableEvidenceSectionField.getText().trim());
        values.put(WikipediaDatasourceProvider.TABLE_NAME, tableEvidenceNameField.getText().trim());
        values.put(WikipediaDatasourceProvider.TABLE_COLUMN, tableEvidenceColumnField.getText().trim());
        values.put(WikipediaDatasourceProvider.TABLE_ROW_TARGET_CLASS, selectedText(tableRowTargetClassBox));
        values.put(WikipediaDatasourceProvider.TABLE_ROW_DETAILS_FIELD, selectedText(tableRowDetailsFieldBox));
        values.put(WikipediaDatasourceProvider.TABLE_ROW_SOURCE_FIELD, selectedText(tableRowSourceFieldBox));
        values.put(WikipediaDatasourceProvider.TABLE_ROW_REFERENCES_FIELD, selectedText(tableRowReferencesFieldBox));
        if (!evidenceOwnerQidField.getText().isBlank()) {
            values.put(WikipediaDatasourceProvider.TABLE_ROW_OWNER_QID, evidenceOwnerQidField.getText().trim());
        }
        if (!tableContextColumnField.getText().isBlank()) {
            values.put(WikipediaDatasourceProvider.TABLE_ROW_CONTEXT_COLUMN, tableContextColumnField.getText().trim());
        }
        return values;
    }

    private java.util.Map<String, String> infoboxLinkParameters() {
        var parameters = new java.util.LinkedHashMap<String, String>();
        parameters.put("property", infoboxEvidenceKeyField.getText().trim());
        if (infoboxGroupList.isSelected()) parameters.put(WikipediaDatasourceProvider.MEMBERSHIP_CLAIM_KIND,
                domain.membership.CorroboratedMembership.Kind.GROUP_LIST.name());
        if (applyInfoboxLinksDuringBuild.isSelected()) {
            parameters.put(domain.datasource.wikipedia.WikipediaDatasourceProvider
                    .APPLY_INFOBOX_LINKS_DURING_BUILD, "true");
        }
        if (addPublishedInfoboxLinks.isSelected()) {
            parameters.put(WikipediaDatasourceProvider.ADD_PUBLISHED_INFOBOX_LINKS, "true");
        }
        if (fillMissingInfoboxStatement.isSelected()) {
            parameters.put(WikipediaDatasourceProvider.FILL_MISSING_INFOBOX_STATEMENT, "true");
        }
        if (preferInfoboxStatementMap.isSelected()) {
            parameters.put(WikipediaDatasourceProvider.PREFER_INFOBOX_STATEMENT_MAP, "true");
            if (!infoboxOwnersForReview.getText().isBlank()) {
                parameters.put(WikipediaDatasourceProvider.INFOBOX_OWNERS_FOR_REVIEW, infoboxOwnersForReview.getText().strip());
            }
        }
        if (!authoritativeInfoboxOwner.getText().isBlank()) {
            parameters.put(domain.datasource.wikipedia.WikipediaDatasourceProvider
                    .AUTHORITATIVE_INFOBOX_OWNER_QID, authoritativeInfoboxOwner.getText().trim());
        }
        if (infoboxOnlyNamedOwner.isSelected()) {
            parameters.put(WikipediaDatasourceProvider.INFOBOX_ONLY_NAMED_OWNER, "true");
        }
        if (!infoboxExcludedTitles.getText().isBlank()) {
            parameters.put(WikipediaDatasourceProvider.INFOBOX_EXCLUDED_TITLES,
                    infoboxExcludedTitles.getText().strip());
        }
        if (!infoboxStatementQualifierField.getText().isBlank()) {
            parameters.put(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_FIELD,
                    infoboxStatementQualifierField.getText().strip());
        }
        if (!infoboxStatementQualifierValue.getText().isBlank()) {
            parameters.put(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_VALUE,
                    infoboxStatementQualifierValue.getText().strip());
        }
        if (!infoboxStatementQualifierHeadings.getText().isBlank()) {
            parameters.put(WikipediaDatasourceProvider.INFOBOX_STATEMENT_QUALIFIER_HEADINGS,
                    infoboxStatementQualifierHeadings.getText().strip());
        }
        return parameters;
    }

    private static String candidateEvidenceProvider(CandidateEvidenceChoice choice) {
        return choice == CandidateEvidenceChoice.TEXT_PASSAGE_INSTANCES
                ? TextDatasourceProvider.ID : WikipediaDatasourceProvider.ID;
    }

    private static String candidateEvidenceOperation(CandidateEvidenceChoice selected) {
        return switch (selected == null ? CandidateEvidenceChoice.NONE : selected) {
            case NONE -> "";
            case INTRODUCTION_MENTIONS ->
                    domain.datasource.wikipedia.WikipediaDatasourceProvider
                            .ARTICLE_INTRODUCTION_MENTIONS;
            case INFOBOX_ROW_LINKS ->
                    domain.datasource.wikipedia.WikipediaDatasourceProvider.INFOBOX_ROW_LINKS;
            case ARTICLE_SENTENCE_LINKS -> WikipediaDatasourceProvider.ARTICLE_SENTENCE_LINKS;
            case TABLE_COLUMN_LINKS ->
                    domain.datasource.wikipedia.WikipediaDatasourceProvider
                            .ARTICLE_TABLE_COLUMN_LINKS;
            case TABLE_ROW_INSTANCES ->
                    domain.datasource.wikipedia.WikipediaDatasourceProvider
                            .ARTICLE_TABLE_ROW_INSTANCES;
            case ARTICLE_PASSAGES ->
                    domain.datasource.wikipedia.WikipediaDatasourceProvider
                            .ARTICLE_PASSAGES;
            case ARTICLE_PASSAGE_INSTANCES ->
                    domain.datasource.wikipedia.WikipediaDatasourceProvider
                            .ARTICLE_PASSAGE_INSTANCES;
            case TEXT_PASSAGE_INSTANCES ->
                    TextDatasourceProvider.TEXT_PASSAGE_INSTANCES;
        };
    }

    private static String selectedText(JComboBox<String> box) {
        Object selected = box.getSelectedItem();
        return selected == null ? "" : selected.toString().trim();
    }

    private boolean sourceEditorDiffers(FieldSourceMapping mapping) {
        if (mapping == null) return false;
        return mapping.sourceType() != selectedSourceType()
                || selectedSourceType() == FieldSourceType.DATASOURCE
                        && !java.util.Objects.equals(storedDatasourceRecipe(),
                                datasourceOperationForm.recipe())
                || !mapping.propertyPid().equals(selectedProperty().trim())
                || !mapping.qualifierPid().equals(
                        RuleNode.cleanPid(qualifierPidField.getText()))
                || !mapping.valueLanguage().equals(valueLanguageField.getText().trim())
                || !java.util.Objects.equals(mapping.qualifierCondition(),
                        editedQualifierCondition())
                || mapping.qualifierDateMode() != qualifierDateModeBox.getSelectedItem()
                || mapping.qualifierItemLabel() != configuredQualifierItemLabel()
                || mapping.direction() != directionBox.getSelectedItem();
    }

    // Populate the COMPANION_MATCH match-field pickers from the owning class's
    // sibling fields, select the saved ones, and enable them only in that mode.
    private void refreshCompanionRows() {
        subjectBox.removeAllItems();
        matchValueBox.removeAllItems();
        matchRoleBox.removeAllItems();
        referencePresenceBox.removeAllItems();
        referencePresenceBox.addItem("");
        populationRankBox.removeAllItems();
        populationRankBox.addItem("");

        // Subject may be a sibling field OR the reify "source" — offer both.
        subjectBox.addItem("source");
        // A blank entry leads both match pickers, so "nothing chosen" is a state they
        // can show. Without it the combo selected the first sibling, and the flush
        // stored "source" or "symbol" on date fields that never named a match field.
        matchValueBox.addItem("");
        matchRoleBox.addItem("");
        GeneratedClassModel owner = ownerClass();
        if (owner != null) {
            for (GeneratedFieldModel f : owner.fields()) {
                if (f == null || f == field) {
                    continue;
                }
                subjectBox.addItem(f.name());
                matchValueBox.addItem(f.name());
                matchRoleBox.addItem(f.name());
            }
        }

        if (field != null) {
            FieldSourceMapping m = field.mapping();
            PopulationRankField.measures(projectModel, owner, field).forEach(populationRankBox::addItem);
            if (PopulationRankField.isRank(field)) populationRankBox.setSelectedItem(m.rankBy());
            ReferencePresenceField.sources(projectModel, owner).forEach(referencePresenceBox::addItem);
            referencePresenceBox.setSelectedItem(m.presenceSourceField());
            subjectBox.setSelectedItem(
                    m.subjectField().isEmpty() ? "source" : m.subjectField());
            matchValueBox.setSelectedItem(m.matchValueField());
            matchRoleBox.setSelectedItem(m.matchRoleField());
        }

        refreshCompanionApplicability();
    }

    /** Re-evaluate visibility from live controls without rebuilding their choices. */
    private void refreshCompanionApplicability() {
        Object pk = productionBox.getSelectedItem();
        boolean companion = pk == FieldProductionKind.COMPANION_MATCH;
        applicable(unionSourcesRow, pk == FieldProductionKind.UNION);
        applicable(unionFilterFieldRow, pk == FieldProductionKind.UNION);
        applicable(unionFilterValueRow, pk == FieldProductionKind.UNION);
        applicable(populationRankRow, pk == FieldProductionKind.POPULATION_RANK);
        applicable(referencePresenceRow, pk == FieldProductionKind.REFERENCE_PRESENT);
        // A DATE field (Auto production) can overlay its value from a referenced
        // date — year ← via.source (e.g. edition.date) — a field-level transform
        // that composes with the field's own source. Enable via (Subject field) +
        // source (Match value field); the source lives on the REFERENCED class, so
        // allow typing it.
        FieldDefinition definition = fieldDefinitionPanel.definition();
        boolean dateProjection = definition != null
                && definition.type() == FieldType.DATE
                && pk == FieldProductionKind.AUTO;
        // These three describe how a companion or date-projection field is matched.
        // On any other kind they are not merely unavailable, they are meaningless.
        applicable(subjectFieldRow, companion || dateProjection);
        applicable(matchValueRow, companion || dateProjection);
        matchValueBox.setEditable(dateProjection);
        matchValueBox.setToolTipText(dateProjection
                                             ? "The PATH to project off the reference — e.g. date.year (year), "
                                               + "date.monthDay (birthday), or date (the whole date). "
                                               + "Extraction is the path, not a convention."
                                             : null);
        applicable(matchRoleRow, companion);
    }

    /** Rows are held only after buildUi has run; before that there is nothing to hide. */
    /** The condition as edited; null when both of its controls are blank. Tokens are
     *  kept as typed, so a malformed one reaches validation rather than vanishing. */
    private wikidata.QualifierCondition editedQualifierCondition() {
        return wikidata.QualifierCondition.of(
                RuleNode.cleanPid(conditionQualifierField.getText()),
                java.util.Arrays.asList(
                        conditionValuesField.getText().trim().split("[,;\\s]+")),
                CONDITION_ABSENT.equals(conditionTestBox.getSelectedItem()));
    }

    private static void applicable(FormRow row, boolean applicable) {
        if (row != null) row.applicable(applicable);
    }

    private void refreshInverseFieldChoices() {
        String selected = field == null ? "" : field.mapping().inverseField();
        inverseFieldBox.removeAllItems();
        inverseFieldBox.addItem("");
        GeneratedClassModel owner = ownerClass();
        if (owner != null && projectModel != null) {
            var choices = InverseFieldResolution.forwardFields(
                    projectModel, selectedEntityClass(), owner.className());
            choices.forEach(candidate -> inverseFieldBox.addItem(candidate.path()));
            if (choices.stream().anyMatch(candidate -> candidate.path().equals(selected))) {
                inverseFieldBox.setSelectedItem(selected);
            }
        }
        boolean invert = productionBox.getSelectedItem() == FieldProductionKind.INVERT;
        applicable(inverseFieldRow, invert);
        var source = projectModel == null ? null : projectModel.findClass(selectedEntityClass());
        applicable(exactInverseSourceRow, invert && source != null && source.isReferenced());
    }

    public void useProperty(String pid, String label) {
        if (field == null) {
            return;
        }

        FieldSourceMapping source = activeSourceMapping(
                sourceContext().site() != null);
        source.propertyPid(pid);
        source.propertyLabel(label);

        propertyPidField.setText(source.propertyPid());
        propertyLabel.setText(source.propertyLabel());

        autoAdjustFromProperty(pid, label);

        updateRecommendation();
        afterChange.accept(null);
        afterApplyField.accept(field);
    }

    /**
     * Flushes pending editor values into the model before a save, a generation or a preview.
     *
     * <p>Quietly: no confirmation flash, and no {@code afterApplyField}. That hook re-selects
     * the edited field in the class tree, which is right when a person presses Apply and
     * wrong when a save happens to flush an editor the person has already navigated away
     * from — saving while reading a class node used to jump the selection to whichever field
     * was last touched.
     */
    public void applyEdits() { apply(false); }

    private void buildUi() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        Map<Integer, String> detailForRow = new java.util.LinkedHashMap<>();

        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;

        int y = 0;
        int definitionStart = y;

        // The source-independent definition is shared with TransformApp's New Field.
        GridBagUtils.wideRow(form, y++, fieldDefinitionPanel);
        GridBagUtils.wideRow(form, y++, collectionChart);
        linkPopulationBox.setName("field.linkPopulation");
        linkPopulationBox.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                Object label = value instanceof LinkPopulationBound bound ? bound.selectionName() : value;
                return super.getListCellRendererComponent(list, label, index, selected, focus);
            }
        });
        linkPopulationRow = FormRow.add(form, c, y++, "Allowed link population", linkPopulationBox);
        GridBagUtils.wideRow(form, y++, producedBy);
        productionRow = FormRow.add(form, c, y++, "Load as:", productionBox);
        inverseFieldRow = FormRow.add(form, c, y++, "Inverse of:", inverseFieldBox);
        exactInverseSourceRow = FormRow.add(form, c, y++, "Source scope:", exactInverseSource);
        populationRankRow = FormRow.add(form, c, y++, "Rank by field:", populationRankBox);
        referencePresenceRow = FormRow.add(form, c, y++, "Reference field:", referencePresenceBox);
        unionSourcesRow = FormRow.add(form, c, y++, "Union of fields:",
                unionSourcesHolder);
        unionFilterFieldRow = FormRow.add(form, c, y++, "Filter by field on each member", unionFilterField);
        unionFilterValueRow = FormRow.add(form, c, y++, "Keep members with this value", unionFilterValue);
        graphExpansionRow = FormRow.add(form, c, y++, "Graph expansion:", graphExpansionBox);
        corroboratedMembershipRow = FormRow.add(form, c, y++, "Corroborated membership:", corroboratedMembership);
        assignRows(detailForRow, definitionStart, y, FieldConfigurationProjection.DEFINITION);

        // --- Where it comes from ---
        int primaryStart = y;
        sourceContextBox.setToolTipText("Shared default, or a source override used only "
                + "when this owned component is produced by the selected owner field.");
        JPanel sourceContextPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        sourceContextPanel.add(sourceContextBox);
        sourceContextLabel.setVisible(false);
        sourceContextPanel.add(sourceContextLabel);
        sourceContextPanel.add(clearSourceOverrideButton);
        clearSourceOverrideButton.addActionListener(e -> clearSourceOverride());
        sourceContextRow = FormRow.add(
                form, c, y++, "Source applies to:", sourceContextPanel);
        GridBagUtils.wideRow(form, y++, sectionLabel("Reads"));
        configureReadingChoices();
        GridBagUtils.labeledRow(form, c, y++, "From:", readsFrom);
        introductionProjectionRow = FormRow.add(form, c, y++, "Part of the introduction:", introductionProjection);
        datasourceMethod.setName("field.source.datasource-method");
        datasourceMethod.addActionListener(event -> {
            if (datasourceDeclaration != null) onDatasourceMethod.accept(datasourceDeclaration);
        });
        datasourceMethodRow = FormRow.add(form, c, y++, "Method", datasourceMethod);
        infoboxArticleArgument.setLabelFor(infoboxArticle);
        infoboxPropertyArgument.setLabelFor(infoboxKey);
        infoboxArticleRow = FormRow.add(form, c, y++, infoboxArticleArgument, infoboxArticle);
        infoboxKeyRow = FormRow.add(form, c, y++, infoboxPropertyArgument, infoboxKey);
        infoboxResultRow = FormRow.add(form, c, y++, "Result type", infoboxResult);
        infoboxTargetRow = FormRow.add(form, c, y++, "Writes to", infoboxTarget);
        infoboxTimingRow = FormRow.add(form, c, y++, "Runs when", infoboxTiming);
        manualSourceRow = FormRow.add(form, c, y++, "", new JLabel("Enter values on individual instances through curation."));
        tableMapKey.setName("field.source.table-map-key");
        tableMapKeyRow = FormRow.add(form, c, y++, "Map key class:", tableMapKey);
        datasourceOperationRow = FormRow.add(
                form, c, y++, "Settings:", datasourceOperationForm);
        refreshReadingRows();

        qualifierPidField.setToolTipText("Read this qualifier from a Wikidata statement. An owned "
                + "component reads it from the first best-ranked statement of its owner's configured property.");
        qualifierPidField.setName("field.source.qualifier");
        statementQualifierRow = FormRow.add(form, c, y++, "Statement qualifier:",
                WikidataIdLines.pid(qualifierPidField));
        JPanel propRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        propertyPidField.setName("field.source.property");
        propRow.add(propertyPidField);
        wikidata.ui.WikidataLinks.linkify(propertyLabel,
                () -> RuleNode.cleanPid(propertyPidField.getText()));
        propRow.add(propertyLabel);
        chooseSourceProperty.addActionListener(event -> chooseSourceProperty());
        propRow.add(chooseSourceProperty);
        discoverExternalButton.setVisible(false);
        propRow.add(discoverExternalButton);
        directPropertyArgument.setLabelFor(propertyPidField);
        directPropertyRow = FormRow.add(form, c, y++, directPropertyArgument, propRow);
        valueLanguageField.setToolTipText("Optional language for the value. Entity "
                + "values accept a Wikidata language QID and use their P407 qualifier; "
                + "monolingual text uses a language code on the literal ('en', with "
                + "Q1860 accepted as the shared English equivalent). Blank preserves "
                + "every value. Untagged text is used only when no exact-language "
                + "wording exists.");
        valueLanguageRow = FormRow.add(form, c, y++, "Value language:", valueLanguageField);
        String conditionTip = "<html>Read only the statements of this property whose "
                + "<b>qualifier</b> has one of the allowed values — e.g. apparent "
                + "magnitude (P1215) only in the V band: qualifier <b>P1227</b>, one of "
                + "<b>Q4892529</b>.<br>Or only those <b>without</b> the qualifier — "
                + "e.g. a team's current head coach: qualifier <b>P582</b> (end time) "
                + "is absent.<br>The filter, the ranking and the stored value all "
                + "read those statements. Of them, the preferred ones are used when "
                + "any match. Blank = every statement.</html>";
        conditionQualifierField.setToolTipText(conditionTip);
        conditionValuesField.setToolTipText(conditionTip);
        JPanel conditionPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        conditionPanel.add(new JLabel("qualifier"));
        conditionPanel.add(WikidataIdLines.pid(conditionQualifierField));
        conditionTestBox.setToolTipText(conditionTip);
        conditionTestBox.addActionListener(e -> conditionValuesField.setEnabled(
                !CONDITION_ABSENT.equals(conditionTestBox.getSelectedItem())));
        conditionPanel.add(conditionTestBox);
        conditionPanel.add(WikidataIdLines.qidList(conditionValuesField));
        qualifierConditionRow = FormRow.add(
                form, c, y++, "Only statements where:", conditionPanel);
        allowedEntityValues.setName("field.source.allowedWikidataValues");
        allowedEntityValueIds.setToolTipText("Keep only these Wikidata items. Leave empty to keep all.");
        allowedEntityValuesRow = FormRow.add(form, c, y++, "Allowed Wikidata values:", allowedEntityValues);
        buildAdditionalRelationSettings();
        additionalRelationRow = FormRow.add(form, c, y++, "Additional relationship:", additionalRelationSettings);
        startingSubjectsRow = FormRow.add(form, c, y++, "Starting instances:", startingInstances);
        relatedLimit.setName("field.source.relatedLimit");
        relatedLimitRow = FormRow.add(form, c, y++, "Limit per starting instance:", relatedLimit);
        parentRankLimits.setName("field.source.parentRankLimits");
        parentRankLimits.describe(band -> "Through rank " + band.throughRank() + " · up to " + band.limit());
        parentRankLimits.chooseUsing("Add rank band…", this::addParentRankLimit);
        parentRankLimits.onChange(this::refreshOwnedComponentControls);
        parentRankLimitsRow = FormRow.add(form, c, y++,
                "Limits by parent rank (rank related items by sitelinks):", parentRankLimits);
        catalogueFallbackForm.operationChooserVisible(false);
        catalogueFallbackForm.showOnlyParameters(parameter -> CatalogueReferenceFallback.isParameter(parameter.key()));
        catalogueFallbackRow = FormRow.add(form, c, y++, "Catalogue fallback:", catalogueFallbackForm);
        relatedRanking.setName("field.source.relatedRanking");
        relatedRanking.describe(FieldSourcePanel::rankCriterionLabel);
        relatedRanking.chooseUsing("Add criterion…", this::chooseRankCriterion);
        relatedRankingRow = FormRow.add(form, c, y++, "Rank by:", relatedRanking);
        chooseRankedCandidates.setToolTipText("Choose a field that supplies additional objects for this list.");
        chooseRankedCandidates.addActionListener(event -> chooseRankedCandidates());
        additionalRankedCandidatesRow = FormRow.add(
                form, c, y++, "Also rank values from:", chooseRankedCandidates);
        relatedRanking.onChange(() -> {
            startingInstances.showTypeOrder(hasRankedType());
            applicable(additionalRankedCandidatesRow, ranksAdditionalCandidates());
        });
        assignRows(detailForRow, primaryStart, y, FieldConfigurationProjection.PRIMARY);

        int fallbackStart = y;
        GridBagUtils.wideRow(form, y++, sectionLabel("Reads"));
        JPanel fallbackRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        fallbackLabel.setForeground(new java.awt.Color(90, 90, 90));
        fallbackRow.add(fallbackLabel);
        fallbackButton.setToolTipText("Discover either a native Wikipedia Infobox value "
                + "or its DBpedia projection, used only when the primary has no value.");
        fallbackButton.addActionListener(e -> chooseFallback());
        clearFallbackButton.addActionListener(e -> {
            OwnedFieldSource override = sourceContext().site() == null
                    ? null : activeOverride(true);
            if (override != null) override.fallbackMapping(null);
            else if (field != null) field.fallbackMapping(null);
            FieldSourceBindings.synchronizeForSave(projectModel);
            refreshFallbackLabel();
            refreshConfigurationTree();
            afterChange.accept(null);
        });
        fallbackRow.add(fallbackButton);
        fallbackRow.add(clearFallbackButton);
        GridBagUtils.labeledRow(form, c, y++, "Wikipedia fallback:", fallbackRow);
        assignRows(detailForRow, fallbackStart, y, FieldConfigurationProjection.FALLBACK);
        int categoryStart = y;
        GridBagUtils.wideRow(form, y++, sectionLabel("Reads"));
        JPanel categoryRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        categoryLabel.setForeground(new java.awt.Color(90, 90, 90));
        categoryRow.add(categoryLabel);
        categoryButton.setToolTipText("Interpret matching Wikipedia category memberships "
                + "as an additive, versioned source for this field.");
        categoryButton.addActionListener(e -> configureCategoryRule());
        clearCategoryButton.addActionListener(e -> {
            OwnedFieldSource override = sourceContext().site() == null
                    ? null : activeOverride(true);
            if (override != null) override.wikipediaCategoryRule(null);
            else if (field != null) field.wikipediaCategoryRule(null);
            FieldSourceBindings.synchronizeForSave(projectModel);
            refreshCategoryLabel();
            refreshConfigurationTree();
            afterChange.accept(null);
        });
        categoryRow.add(categoryButton);
        categoryRow.add(clearCategoryButton);
        GridBagUtils.labeledRow(form, c, y++, "Wikipedia categories:", categoryRow);
        assignRows(detailForRow, categoryStart, y, FieldConfigurationProjection.CATEGORY);
        int evidenceStart = y;
        GridBagUtils.labeledRow(form, c, y++, "Wikipedia evidence:",
                candidateEvidenceRecipes);
        GridBagUtils.wideRow(form, y++, evidenceReadsHeading);
        infoboxEvidenceKeyField.setToolTipText(
                "Rendered.<label> selected in Wikipedia Discovery, for example "
                        + "Rendered.Parents.");
        infoboxEvidenceKeyRow = FormRow.add(form, c, y++,
                "Infobox value key:", infoboxEvidenceKeyField);
        infoboxExcludedTitles.setToolTipText("Separate article titles with semicolons.");
        infoboxExcludedTitlesRow = FormRow.add(form, c, y++,
                "Ignore article links during Build:", infoboxExcludedTitles);
        infoboxGroupListRow = FormRow.add(form, c, y++, "Membership claim:", infoboxGroupList);
        sentencePrefixRow = FormRow.add(form, c, y++, "Sentence starts with:", sentencePrefixField);
        introductionLinkAfterField.setToolTipText(
                "Optional. Only propose article links immediately after these words.");
        introductionLinkAfterRow = FormRow.add(form, c, y++,
                "Link after phrase:", introductionLinkAfterField);
        tableEvidenceSectionField.setToolTipText(
                "Exact heading path shown by Wikipedia Discovery, separated by >.");
        tableEvidenceNameField.setToolTipText(
                "Optional exact table caption/name; blank uses matching tables in the section.");
        tableEvidenceColumnField.setToolTipText(
                "Exact header of the column whose links nominate loaded target instances.");
        tableEvidenceSectionRow = FormRow.add(form, c, y++,
                "Article section path:", tableEvidenceSectionField);
        tableEvidenceNameRow = FormRow.add(form, c, y++,
                "Table caption/name:", tableEvidenceNameField);
        tableEvidenceColumnRow = FormRow.add(form, c, y++,
                "Table column:", tableEvidenceColumnField);
        tableContextColumnField.setToolTipText("Pair repeated display columns with this column. "
                + "Keep the paired context and offer entries for review.");
        tableContextColumnRow = FormRow.add(form, c, y++, "Paired context column:", tableContextColumnField);
        passageBlockKindRow = FormRow.add(form, c, y++,
                "Article block kind:", passageBlockKindBox);
        textPassageSources.setToolTipText("The project's text sources this recipe reads; "
                + "each work reads those that name it. Text sources are declared under "
                + "Text sources in the project tree.");
        textPassageSourcesRow = FormRow.add(form, c, y++, "Text sources:", textPassageSources);
        GridBagUtils.wideRow(form, y++, evidenceActivitiesHeading);
        infoboxBuildRow = FormRow.add(form, c, y++, "During Build:", applyInfoboxLinksDuringBuild);
        addPublishedInfoboxLinks.setToolTipText("Read saved rows on direct instances of this class. "
                + "Keep existing values and report links without a published card for review.");
        infoboxPublishedLinksRow = FormRow.add(form, c, y++, "During Generate or Enrich:", addPublishedInfoboxLinks);
        fillMissingInfoboxStatement.setToolTipText("When the relationship list is empty, load the one "
                + "linked item if needed and create the same relationship used by the reciprocal fields.");
        infoboxFillMissingRow = FormRow.add(form, c, y++, "", fillMissingInfoboxStatement);
        preferInfoboxStatementMap.setToolTipText("Use a resolved Wikipedia row for the full list and keep Wikidata as fallback.");
        preferInfoboxStatementMap.addActionListener(event -> {
            if (preferInfoboxStatementMap.isSelected()) applyInfoboxLinksDuringBuild.setSelected(false);
            refreshCandidateEvidenceApplicability();
        });
        preferInfoboxStatementMapRow = FormRow.add(form, c, y++, "", preferInfoboxStatementMap);
        GridBagUtils.wideRow(form, y++, evidenceChangesHeading);
        tableRowTargetClassRow = FormRow.add(form, c, y++,
                "Row instance class:", tableRowTargetClassBox);
        tableRowDetailsFieldRow = FormRow.add(form, c, y++,
                "Row cells go into:", tableRowDetailsFieldBox);
        tableRowSourceFieldRow = FormRow.add(form, c, y++,
                "Source instance goes into:", tableRowSourceFieldBox);
        tableRowReferencesFieldRow = FormRow.add(form, c, y++,
                "Resolved links go into:", tableRowReferencesFieldBox);
        passageTextFieldRow = FormRow.add(form, c, y++,
                "Passage goes into:", passageTextFieldBox);
        passageSourceFieldRow = FormRow.add(form, c, y++,
                "Source instance goes into:", passageSourceFieldBox);
        textPassageTextFieldRow = FormRow.add(form, c, y++,
                "Passage goes into:", textPassageTextFieldBox);
        textPassageSourceFieldRow = FormRow.add(form, c, y++,
                "Source work goes into:", textPassageSourceFieldBox);
        textPassageTitleFieldRow = FormRow.add(form, c, y++,
                "Title goes into:", textPassageTitleFieldBox);
        textPassagePartFieldRow = FormRow.add(form, c, y++,
                "Part of the work goes into:", textPassagePartFieldBox);
        textPassageNamedFieldRow = FormRow.add(form, c, y++,
                "Named instances go into:", textPassageNamedFieldBox);
        GridBagUtils.wideRow(form, y++, evidenceScopeHeading);
        authoritativeInfoboxOwner.setToolTipText("Optional owner QID to replace the full list "
                + "with this row's links during Build. Other owners still keep existing links.");
        authoritativeInfoboxOwnerRow = FormRow.add(form, c, y++,
                "Replace from row for owner QID:", authoritativeInfoboxOwner);
        infoboxStatementQualifierFieldRow = FormRow.add(form, c, y++,
                "Qualifier field on the relationship", infoboxStatementQualifierField);
        infoboxStatementQualifierValueRow = FormRow.add(form, c, y++,
                "Default qualifier value", infoboxStatementQualifierValue);
        infoboxStatementQualifierHeadings.setToolTipText("Use one heading=QID pair per semicolon-separated entry.");
        infoboxStatementQualifierHeadingsRow = FormRow.add(form, c, y++,
                "Qualifier values by heading", infoboxStatementQualifierHeadings);
        infoboxOnlyNamedOwnerRow = FormRow.add(form, c, y++,
                "Owner scope:", infoboxOnlyNamedOwner);
        infoboxOwnersForReview.setToolTipText("Enter owner QIDs separated by spaces. Enrich keeps their saved links for review.");
        infoboxOwnersForReviewRow = FormRow.add(form, c, y++, "Owner QIDs to leave for review:", infoboxOwnersForReview);
        evidenceOwnerQidRow = FormRow.add(form, c, y++, "Owner QID:", evidenceOwnerQidField);
        evidenceHeadingRows.put(evidenceReadsHeading, List.of(infoboxEvidenceKeyRow, infoboxExcludedTitlesRow,
                infoboxGroupListRow,
                sentencePrefixRow, introductionLinkAfterRow,
                tableEvidenceSectionRow, tableEvidenceNameRow, tableEvidenceColumnRow,
                tableContextColumnRow, passageBlockKindRow, textPassageSourcesRow));
        evidenceHeadingRows.put(evidenceActivitiesHeading,
                List.of(infoboxBuildRow, infoboxPublishedLinksRow, infoboxFillMissingRow, preferInfoboxStatementMapRow));
        evidenceHeadingRows.put(evidenceChangesHeading, List.of(tableRowTargetClassRow,
                tableRowDetailsFieldRow, tableRowSourceFieldRow, tableRowReferencesFieldRow,
                passageTextFieldRow, passageSourceFieldRow, textPassageTextFieldRow,
                infoboxStatementQualifierFieldRow, infoboxStatementQualifierValueRow, infoboxStatementQualifierHeadingsRow,
                textPassageSourceFieldRow, textPassageTitleFieldRow, textPassagePartFieldRow,
                textPassageNamedFieldRow));
        evidenceHeadingRows.put(evidenceScopeHeading, List.of(authoritativeInfoboxOwnerRow, infoboxOnlyNamedOwnerRow,
                infoboxOwnersForReviewRow, evidenceOwnerQidRow));
        assignRows(detailForRow, evidenceStart, y, FieldConfigurationProjection.EVIDENCE);
        int primaryContinuation = y;
        qualifierDateModeBox.setToolTipText("YEAR keeps the legacy year-only "
                + "projection; DATE retains Wikidata's stated precision and calendar.");
        qualifierTimeRow = FormRow.add(
                form, c, y++, "Qualifier time:", qualifierDateModeBox);
        qualifierItemLabel.setToolTipText("Keep the Wikidata item and statement sources in the evidence for each label.");
        qualifierItemLabelRow = FormRow.add(form, c, y++, "Qualifier value:", qualifierItemLabel);

        missingQualifierBox.setToolTipText("<html>Reify (#92): what this ENTITY "
                                                   + "qualifier gets when it is <b>absent</b> on a statement.<br>"
                                                   + "<b>Statement subject</b> — the reify source (right for <b>nominee</b>: "
                                                   + "the subject IS the nominee; and a dedup-bridge like <b>forWork</b>).<br>"
                                                   + "<b>Statement value</b> — the ps: value of the statement.<br>"
                                                   + "<b>Leave missing</b> — stay empty (right for a plain reference like "
                                                   + "<b>edition</b>: an absent ceremony must not become the film).<br>"
                                                   + "<b>Auto</b> — leave missing; any fallback must be explicit.</html>");
        missingQualifierRow = FormRow.add(
                form, c, y++, "Missing qualifier:", missingQualifierBox);

        roleKindBox.setToolTipText("<html>Reify (#99): the semantic role this "
                + "qualifier plays.<br><b>IDENTITY</b> — the subject's own role "
                + "(e.g. <b>nominee</b>: the statement subject IS the nominee), so a "
                + "record that names the subject through it is a DIFFERENT event, not "
                + "a denormalized self-copy.<br><b>REFERENCE</b> — a pointer to "
                + "another entity (<b>forWork</b>, <b>edition</b>); the default.</html>");
        reifyRoleRow = FormRow.add(form, c, y++, "Reify role:", roleKindBox);

        // Canonical identity is configured once, at class level, in
        // StatementSourcePanel. Keeping a second per-field dedup control here
        // made CanonicalSpec and the runtime key drift apart.

        // COMPANION_MATCH rows: Property = companion property (e.g. P166 award
        // received), Statement qualifier = the companion role qualifier (e.g. P1686 for
        // work); Subject/value/role pick which of this record's fields to match on.
        subjectBox.setToolTipText("<html>Companion match: this record's field "
                                          + "holding the entity that <b>carries</b> the companion statement "
                                          + "(e.g. <b>nominee</b> — the Oscar win P166 is on the winner). "
                                          + "<b>source</b> = the reify subject.</html>");
        subjectFieldRow = FormRow.add(form, c, y++, "Subject field:", subjectBox);
        matchValueBox.setToolTipText("<html>Companion match: this record's field "
                                             + "whose value must equal the companion statement's value "
                                             + "(e.g. <b>category</b>).</html>");
        matchValueRow = FormRow.add(form, c, y++, "Match value field:", matchValueBox);
        matchRoleBox.setToolTipText("<html>Companion match: this record's field "
                                            + "matched against the companion's role qualifier — or the "
                                            + "companion subject when that qualifier is absent "
                                            + "(e.g. <b>source</b> vs the win's for-work/film).</html>");
        matchRoleRow = FormRow.add(form, c, y++, "Match role field:", matchRoleBox);

        directionBox.setToolTipText("<html>Where the property lives:<br>"
                                            + "<b>this entity</b> (outgoing, ?this P ?value)<br>"
                                            + "<b>related entities</b> (incoming, ?other P ?this) — e.g. "
                                            + "stars whose constellation P59 = this.</html>");
        propertyDirectionRow = FormRow.add(form, c, y++, "Found on:", directionBox);
        assignRows(detailForRow, primaryContinuation, y,
                FieldConfigurationProjection.PRIMARY);

        // --- Refine ---
        int refineStart = y;
        GridBagUtils.wideRow(form, y++, sectionLabel("Refine"));
        GridBagUtils.wideRow(form, y++, requiredBox);

        expectationBox.setToolTipText("<html>Post-transform expectation (#96) for a "
                                              + "reified/statement class's field. <b>NONE</b> = no check. "
                                              + "<b>EXPECTED</b> = keep every record but report coverage and surface "
                                              + "the ones missing this field (a present/missing facet) — use this to "
                                              + "SEE the gap before deciding. <b>REQUIRED</b> = drop records missing "
                                              + "the field (only once you've confirmed the missing ones are bad data; "
                                              + "an absent qualifier is often a legit record).</html>");
        GridBagUtils.labeledRow(form, c, y++, "Expectation:", expectationBox);

        JPanel filterRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        filterRow.add(filterOpBox);
        filterRow.add(filterValueField);
        GridBagUtils.labeledRow(form, c, y++, "Numeric filter:", filterRow);

        onlyRelatedOfTypeBox.setToolTipText("<html>When this field refers to a "
                                                    + "class, keep only related items that ARE that class (P31), "
                                                    + "dropping off-type values reached by the same property.</html>");
        onlyRelatedOfTypeBox.addActionListener(event -> edgeMembershipBox.setSelectedItem(
                onlyRelatedOfTypeBox.isSelected() ? domain.config.EdgeMembershipMode.INHERIT
                        : domain.config.EdgeMembershipMode.NONE));
        GridBagUtils.wideRow(form, y++, onlyRelatedOfTypeBox);
        edgeMembershipBox.setToolTipText("Choose which related items this field accepts.");
        edgeMembershipBox.addActionListener(event -> onlyRelatedOfTypeBox.setSelected(
                edgeMembershipBox.getSelectedItem() != domain.config.EdgeMembershipMode.NONE));
        edgeMembershipBox.setVisible(false);
        GridBagUtils.wideRow(form, y++, edgeMembershipBox);
        assignRows(detailForRow, refineStart, y, FieldConfigurationProjection.REFINE);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        examplesButton.setToolTipText(
                "Worked, explained config recipes — apply one to this field.");
        applyStatusLabel.setForeground(new Color(0x1a7f37));
        buttons.add(applyStatusLabel);
        buttons.add(examplesButton);
        reloadFieldButton.setToolTipText("Forget that this field has been fetched, so "
                + "the next Enrich loads its values again — otherwise a field already "
                + "loaded is skipped, values and all.");
        buttons.add(reloadFieldButton);
        buttons.add(applyButton);

        examplesButton.addActionListener(e -> showExamplesDialog());
        installConfigurationDetails(form, detailForRow);
        add(configuration, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
        configuration.onSelection(node -> {
            if (!inspectingSavedField) {
                configurationSelected(node);
                return;
            }
            wikidata.ui.WikidataLabels.withCachedLabels(() -> configurationSelected(node));
            setEditingEnabled(false);
        });

        applyButton.addActionListener(e -> apply());
        reloadFieldButton.addActionListener(e -> requestReload());
        datasourceOperationForm.onChange(() -> {
            updateRecommendation();
            requestAdvancedRefresh();
        });
        readsFrom.onChange(() -> {
            ReadingChoice choice = readsFrom.getSelectedItem();
            boolean sharedLookup = selectedRelatedLookup() != null;
            datasourceOperationForm.show(choice.type() == FieldSourceType.DATASOURCE && !sharedLookup
                    ? new SourceRecipe(choice.provider(), choice.operation(), Map.of()) : null);
            if (sharedLookup) {
                startingInstances.restrictToStartingInstances();
                productionBox.setSelectedItem(FieldProductionKind.CHILD_OBJECTS);
            }
            refreshReadingControls();
            refreshOwnedComponentControls();
        });
        sourceContextBox.addActionListener(e -> {
            if (updatingSourceContext) return;
            int wanted = sourceContextBox.getSelectedIndex();
            if (!inspectingSavedField && fieldEditsOnly && shownSourceContext >= 0
                    && wanted != shownSourceContext) {
                restoreSourceContext(shownSourceContext);
                if (!leaveSourceContext()) return;
                restoreSourceContext(wanted);
            }
            loadSelectedSourceContext();
            markClean();
            requestAdvancedRefresh();
        });
        objectTypeBox.addActionListener(e -> {
            if (updatingObjectTypeBox) {
                return;
            }
            if (NEW_CLASS_SENTINEL.equals(objectTypeBox.getSelectedItem())) {
                String name = JOptionPane.showInputDialog(
                        this, "New class name:", "Add class",
                        JOptionPane.PLAIN_MESSAGE);
                if (name != null && !name.isBlank()) {
                    name = GeneratedViewableSourceGenerator.sanitizeClassName(name.trim());
                    if (projectModel != null) {
                        projectModel.addClass(new GeneratedClassModel(name));
                    }
                    refreshObjectTypeBox(name);
                } else {
                    refreshObjectTypeBox(
                            field != null ? field.entityClassName() : "");
                }
            } else if (NEW_VOCAB_SENTINEL.equals(objectTypeBox.getSelectedItem())) {
                // A vocabulary target (a value domain / tag set) — NOT a class, so it
                // doesn't show as an Unconfigured class and doesn't block the load's
                // auto-build. Empty now; generation fills it from the field's values.
                String name = JOptionPane.showInputDialog(
                        this, "New vocabulary name:", "Add vocabulary",
                        JOptionPane.PLAIN_MESSAGE);
                if (name != null && !name.isBlank()) {
                    name = GeneratedViewableSourceGenerator.sanitizeClassName(name.trim());
                    if (projectModel != null && projectModel.findSelection(name) == null
                            && projectModel.findClass(name) == null) {
                        projectModel.addSelection(new VocabularySelection(name));
                    }
                    refreshObjectTypeBox(name);
                } else {
                    refreshObjectTypeBox(
                            field != null ? field.entityClassName() : "");
                }
            }
            refreshInverseFieldChoices();
            refreshPassageInstanceFields(null);
            refreshCandidateEvidenceApplicability();
            refreshAllowedEntityValues();
            var reading = readsFrom.getSelectedItem();
            if (!updatingObjectTypeBox && reading != null
                    && WikipediaTableReferenceFieldOperation.ID.equals(reading.operation())) {
                datasourceOperationForm.show(datasourceOperationForm.recipe());
            }
        });
        if (objectTypeBox.getEditor().getEditorComponent() instanceof JTextField targetDraft) {
            targetDraft.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent event) {
                    refreshTextPassageDestinations();
                }

                @Override public void removeUpdate(javax.swing.event.DocumentEvent event) {
                    refreshTextPassageDestinations();
                }

                @Override public void changedUpdate(javax.swing.event.DocumentEvent event) {
                    refreshTextPassageDestinations();
                }
            });
        }

        typeBox.addActionListener(e -> {
            refreshPresenceChoice();
            refreshReadingRows();
            updateRecommendation();
            refreshStatementFieldControls();
            refreshCompanionApplicability();
            if (typeBox.getSelectedItem() == FieldType.ENTITY
                    && selectedEntityClass().isBlank()) {
                String propLabel = field != null && field.mapping() != null
                        ? field.mapping().propertyLabel() : "";
                refreshObjectTypeBox(suggestEntityClassName(
                        propLabel == null ? "" : propLabel.toLowerCase()));
            }
            refreshCandidateEvidenceApplicability();
            refreshPassageInstanceFields(null);
            refreshTextPassageDestinations();
        });
        shapeBox.addActionListener(e -> {
            refreshPresenceChoice();
            refreshReadingRows();
            updateRecommendation();
            refreshStatementFieldControls();
            refreshCandidateEvidenceApplicability();
        });
        renderModeBox.addActionListener(e -> updateRecommendation());
        typeBox.addActionListener(e -> refreshGraphExpansionControl());
        objectTypeBox.addActionListener(e -> refreshGraphExpansionControl());
        objectTypeBox.addActionListener(e -> refreshEdgeMembershipControl());
        typeBox.addActionListener(e -> refreshMembershipPolicyControl());
        objectTypeBox.addActionListener(e -> refreshMembershipPolicyControl());
        shapeBox.addActionListener(e -> refreshMembershipPolicyControl());
        typeBox.addActionListener(e -> refreshCollectionChart());
        objectTypeBox.addActionListener(e -> refreshCollectionChart());
        shapeBox.addActionListener(e -> refreshCollectionChart());
        typeBox.addActionListener(e -> refreshLinkPopulation(selectedLinkPopulation()));
        objectTypeBox.addActionListener(e -> {
            if (!updatingObjectTypeBox) refreshLinkPopulation(null);
        });
    }

    private LinkPopulationBound selectedLinkPopulation() {
        var selected = (LinkPopulationBound) linkPopulationBox.getSelectedItem();
        return ANY_LINK_TARGET.equals(selected) ? null : selected;
    }

    private void refreshLinkPopulation(LinkPopulationBound selected) {
        var definition = fieldDefinitionPanel.definition();
        boolean visible = field != null && LinkPopulationBound.supports(definition);
        applicable(linkPopulationRow, visible);
        linkPopulationBox.removeAllItems();
        linkPopulationBox.addItem(ANY_LINK_TARGET);
        if (!visible) return;
        var target = projectModel == null ? null : projectModel.findClass(definition.entityClassName());
        if (target != null) {
            target.linkPublications().forEach(publication -> linkPopulationBox.addItem(publication.bound()));
        }
        if (selected == null) return;
        var publication = selected.resolve(target);
        // Keep the saved choice visible even if the owning project is temporarily unavailable.
        if (publication == null) linkPopulationBox.addItem(selected);
        linkPopulationBox.setSelectedItem(publication == null ? selected : publication.bound());
    }

    private void refreshCollectionChart() {
        var definition = fieldDefinitionPanel.definition();
        var choices = CollectionChart.memberFields(projectModel, definition.entityClassName());
        boolean eligible = CollectionChart.supports(definition)
                && choices.stream().anyMatch(CollectionChart::labelCandidate)
                && choices.stream().filter(CollectionChart::numberCandidate).count() >= 2;
        collectionChart.setVisible(field != null && (eligible || field.collectionChart() != null));
        if (collectionChart.isVisible()) {
            collectionChart.availableFields(choices);
        }
    }

    private static void assignRows(Map<Integer, String> rows,
            int fromInclusive, int toExclusive, String detailKey) {
        for (int row = fromInclusive; row < toExclusive; row++) {
            rows.put(row, detailKey);
        }
    }

    /**
     * The former editor built one large form. Its controls remain the single editor;
     * this method only places each authored row in the detail section that owns it.
     * Thus the configuration tree cannot acquire a second copy of field semantics.
     */
    private void installConfigurationDetails(
            JPanel assembled, Map<Integer, String> detailForRow) {
        Map<String, JPanel> forms = new java.util.LinkedHashMap<>();
        for (String key : List.of(FieldConfigurationProjection.DEFINITION,
                FieldConfigurationProjection.PRIMARY,
                FieldConfigurationProjection.FALLBACK,
                FieldConfigurationProjection.CATEGORY,
                FieldConfigurationProjection.EVIDENCE,
                FieldConfigurationProjection.REFINE)) {
            JPanel panel = new JPanel(new GridBagLayout());
            panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
            forms.put(key, panel);
        }

        Map<String, Map<Integer, Integer>> displayedRows = new java.util.LinkedHashMap<>();
        for (Component component : assembled.getComponents()) {
            GridBagConstraints original = ((GridBagLayout) assembled.getLayout())
                    .getConstraints(component);
            String detailKey = detailForRow.get(original.gridy);
            if (detailKey == null) {
                throw new IllegalStateException(
                        "Field editor row " + original.gridy + " has no configuration section");
            }
            Map<Integer, Integer> rowMap = displayedRows.computeIfAbsent(
                    detailKey, ignored -> new java.util.LinkedHashMap<>());
            int displayed = rowMap.computeIfAbsent(original.gridy, ignored -> rowMap.size());
            GridBagConstraints placed = (GridBagConstraints) original.clone();
            placed.gridy = displayed;
            forms.get(detailKey).add(component, placed);
        }
        assembled.removeAll();

        for (Map.Entry<String, JPanel> entry : forms.entrySet()) {
            GridBagConstraints filler = new GridBagConstraints();
            filler.gridx = 0;
            filler.gridy = displayedRows.getOrDefault(entry.getKey(), Map.of()).size();
            filler.gridwidth = GridBagConstraints.REMAINDER;
            filler.weighty = 1.0;
            filler.fill = GridBagConstraints.VERTICAL;
            entry.getValue().add(Box.createVerticalGlue(), filler);
            if (!entry.getKey().equals(FieldConfigurationProjection.DEFINITION)
                    && !entry.getKey().equals(FieldConfigurationProjection.PRIMARY)) {
                configurationDetails.put(entry.getKey(),
                        ConfigurationTreePanel.scrollDetail(entry.getValue()));
            }
        }
        JPanel primary = new JPanel(new BorderLayout());
        primary.add(forms.get(FieldConfigurationProjection.DEFINITION), BorderLayout.NORTH);
        acquisitionForm = forms.get(FieldConfigurationProjection.PRIMARY);
        var sources = new JPanel(new BorderLayout());
        sources.add(acquisitionForm, BorderLayout.CENTER);
        var mapControls = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
        mapControls.add(onDemandDeclaration);
        mapControls.add(onDemandView);
        onDemandForm.setBorder(BorderFactory.createTitledBorder("On demand datasource"));
        onDemandForm.add(mapControls, BorderLayout.NORTH);
        onDemandForm.add(onDemandOperation, BorderLayout.CENTER);
        var mapDetails = new JPanel(new BorderLayout());
        mapDetails.add(onDemandGeometry, BorderLayout.CENTER);
        mapDetails.add(new JLabel("Runs when the field is opened or used by a quiz."), BorderLayout.SOUTH);
        onDemandForm.add(mapDetails, BorderLayout.SOUTH);
        sources.add(onDemandForm, BorderLayout.SOUTH);
        primary.add(sources, BorderLayout.CENTER);
        configurationDetails.put(FieldConfigurationProjection.PRIMARY,
                ConfigurationTreePanel.scrollDetail(primary));
        JPanel advanced = new JPanel(new BorderLayout(4, 8));
        advanced.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        advanced.add(datasourceOperationForm.advancedDetail(), BorderLayout.NORTH);
        advanced.add(chooseProductionSite, BorderLayout.CENTER);
        configurationDetails.put(FieldConfigurationProjection.ADVANCED,
                ConfigurationTreePanel.scrollDetail(advanced));
    }

    JComponent explanationView() { return explanation; }

    /** Explain applied settings, never the current text in an unapplied form. */
    private void refreshAppliedSourceDescriptions() {
        var owner = ownerClass();
        appliedMembershipDescription = owner != null && field.corroboratedMembership()
                ? CorroboratedMembershipInputs.describe(projectModel, owner, field) : "";
        List<String> sections = new ArrayList<>();
        if (!appliedMembershipDescription.isBlank()) sections.add(appliedMembershipDescription);
        var override = field == null ? null : activeOverride(false);
        List<SourceBinding> sources = field == null ? List.of()
                : override == null ? field.sourceBindings() : override.sourceBindings();
        for (var slot : List.of(SourceBindingSlot.PRIMARY_FIELD_VALUE, SourceBindingSlot.FALLBACK_FIELD_VALUE,
                SourceBindingSlot.CATEGORY_EVIDENCE, SourceBindingSlot.CANDIDATE_EVIDENCE)) {
            SourceBinding binding;
            if (slot == SourceBindingSlot.CANDIDATE_EVIDENCE) {
                var selected = candidateEvidenceRecipes.selected();
                binding = field != null && selected != null
                        && field.sourceBindings().contains(selected) ? selected : null;
            } else {
                binding = sources.stream().filter(source -> source.target().slot() == slot)
                        .findFirst().orElse(null);
            }
            if (binding == null) continue;
            String title = "Applied source for " + binding.target().description();
            String details;
            try {
                details = String.join("\n", ModelSourceExecutionPlan.prepareStep(binding,
                                ModelSourceExecutionPlan.resolve(projectModel, binding, datasources),
                                id -> projectModel == null ? null : projectModel.findTextSourceById(id))
                        .effect().descriptionElements().stream().map(ConfigurationElement::caption).toList());
            } catch (IllegalArgumentException | IllegalStateException invalid) {
                details = "Could not describe this source: " + invalid.getMessage();
            }
            sections.add(title + "\n" + details);
        }
        if (field != null && !field.membershipValueField().isEmpty()) {
            var template = projectModel.findGroupTemplate(field.membershipTemplateId());
            if (template != null) {
                sections.add((sources.isEmpty() ? "" : "When the source supplies no values\n")
                        + field.groupMembershipDescription(template));
            }
        }
        explanation.showField(projectModel, owner, field, sections);
    }

    private void refreshConfigurationTree() {
        refreshAppliedSourceDescriptions();
        GeneratedClassModel owner = ownerClass();
        if (projectModel == null || owner == null || field == null) {
            configuration.show(null, ignored -> null);
            return;
        }
        projectedSourceDraft = sourceDraft();
        ConfigurationNode root = FieldConfigurationProjection.project(
                projectModel, owner, field, datasources, projectedSourceDraft);
        if (refreshingAdvancedTree && configuration.refreshCaptions(root)) return;
        configuration.show(root, node -> configurationDetails.get(node.detailKey()));
    }

    private FieldConfigurationProjection.SourceDraft sourceDraft() {
        if (!fieldEditsOnly) return null;
        var recipe = selectedSourceType() == FieldSourceType.DATASOURCE
                ? datasourceOperationForm.recipeWithAdvancedSettings() : null;
        return new FieldConfigurationProjection.SourceDraft(selectedSourceSite(), recipe);
    }

    private void requestAdvancedRefresh() {
        if (!fieldEditsOnly || advancedRefreshPending) return;
        advancedRefreshPending = true;
        SwingUtilities.invokeLater(() -> {
            advancedRefreshPending = false;
            if (field == null || java.util.Objects.equals(projectedSourceDraft, sourceDraft())) return;
            refreshingAdvancedTree = true;
            try {
                refreshConfigurationTree();
            } finally {
                refreshingAdvancedTree = false;
            }
        });
    }

    private void configurationSelected(ConfigurationNode node) {
        if (switchingSourceContext || restoringConfigurationSelection) return;
        boolean advanced = FieldConfigurationProjection.ADVANCED.equals(node.detailKey());
        boolean disclosure = advanced && !node.children().isEmpty();
        var context = node.sourceContext();
        if (!refreshingAdvancedTree && !disclosure && context != null && !selectSourceContext(context)) {
            restoringConfigurationSelection = true;
            try {
                configuration.select(shownConfigurationNode);
            } finally {
                restoringConfigurationSelection = false;
            }
            return;
        }
        shownConfigurationNode = node.id();
        if (advanced) {
            boolean currentSite = context != null && sourceDraft().edits(context);
            datasourceOperationForm.advancedDetail().setVisible(currentSite);
            boolean hasSites = node.children().stream()
                    .anyMatch(child -> child.kind() == ConfigurationNode.Kind.AVAILABLE_SLOT);
            chooseProductionSite.setText(hasSites ? "Select a production site in the tree to configure an override."
                    : "Select the source for this production site to edit its advanced settings.");
            chooseProductionSite.setVisible(hasSites || !currentSite);
        }
        ConfigurationReferenceInventory.BindingSite bindingSite = node.bindingSite();
        if (bindingSite == null) return;
        var target = bindingSite.binding().target();
        if (target.slot() == domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE) {
            if (target.contextual()) candidateEvidenceRecipes.selectValue(bindingSite.binding());
            else candidateEvidenceRecipes.selectIndex(bindingSite.authoredIndex());
        }
    }

    /** Switches the edited production site only when the node names another one.
     *  The combo reloads every source control from the model whenever it is set, even
     *  to its current value, so setting it unconditionally discarded unapplied edits
     *  each time a source node was selected. */
    private boolean selectSourceContext(domain.datasource.api.SourceBindingTarget target) {
        int wanted = -1;
        if (!target.contextual()) {
            if (sourceContextBox.getItemCount() > 0) wanted = 0;
        } else {
            for (int index = 0; index < sourceContextBox.getItemCount(); index++) {
                SourceContext context = sourceContextBox.getItemAt(index);
                if (context == null || context.site() == null) continue;
                if (context.site().ownerClass().equals(target.contextClassName())
                        && context.site().ownerField().equals(target.contextFieldPath())) {
                    wanted = index;
                    break;
                }
            }
        }
        if (wanted >= 0 && wanted != sourceContextBox.getSelectedIndex()) {
            sourceContextBox.setSelectedIndex(wanted);
        }
        return wanted < 0 || wanted == sourceContextBox.getSelectedIndex();
    }

    JButton openReferenceButton() { return configuration.openReferenceButton(); }

    JTextField propertyPidField() { return propertyPidField; }

    // MissingQualifierPolicy ↔ combo label (null = safe Auto = leave missing).
    private static String policyLabel(
            domain.config.MissingQualifierPolicy p) {
        if (p == null) {
            return POL_AUTO;
        }
        return switch (p) {
            case STATEMENT_SUBJECT -> POL_SUBJECT;
            case STATEMENT_VALUE -> POL_VALUE;
            case MISSING -> POL_MISSING;
        };
    }

    private static domain.config.MissingQualifierPolicy policyValue(
            JComboBox<String> box) {
        Object s = box.getSelectedItem();
        if (POL_SUBJECT.equals(s)) {
            return domain.config.MissingQualifierPolicy.STATEMENT_SUBJECT;
        }
        if (POL_VALUE.equals(s)) {
            return domain.config.MissingQualifierPolicy.STATEMENT_VALUE;
        }
        if (POL_MISSING.equals(s)) {
            return domain.config.MissingQualifierPolicy.MISSING;
        }
        return null;   // Auto
    }

    /** An explicit Apply: write the values, say so, and leave this field selected. */
    private void apply() {
        apply(true);
    }

    /** What writing the edited values produced, for the refresh that follows. */
    private record WriteResult(String refusal, String propertyLabel, boolean autoAdjusted) { }

    private boolean apply(boolean announce) {
        GeneratedClassModel owner = ownerClass();
        if (inspectingSavedField || field == null || (owner != null && owner.isImported() && !canEditImportedSource())
                || OwnedClassSemantics.isOwnerReferenceField(owner, field)) {
            return false;
        }
        if (fieldEditsOnly) {
            EditedField draft = editedField();
            if (draft == null) return false;
            if (draft.write().refusal() != null) return refuseApply(draft.write().refusal());
            var errors = GeneratedProjectModelValidator.introducedErrors(projectModel, draft.model());
            if (!errors.isEmpty()) return refuseApply(errors.getFirst().toString());
        }
        WriteResult written = writeEdits();
        if (written.refusal() != null) {
            return refuseApply(written.refusal());
        }
        captureSelectedCandidateEvidence();
        if (written.autoAdjusted()) showAutoAdjusted();
        propertyLabel.setText(written.propertyLabel());
        missingQualifierBox.setSelectedItem(
                policyLabel(field.mapping().missingQualifierPolicy()));
        refreshStatementFieldControls();


        updateRecommendation();
        clearSourceOverrideButton.setEnabled(
                selectedSourceSite() != null && activeOverride(false) != null);
        refreshConfigurationTree();

        // The model changed either way — the tree labels and the dirty state depend on it.
        // Only the ANNOUNCEMENT is optional: a confirmation flash and a re-selection make
        // sense for someone who pressed Apply, not for a flush on the way to saving.
        afterChange.accept(null);
        markClean();
        if (announce) {
            flashApplied(field.name());
            afterApplyField.accept(field);
        }
        return true;
    }

    private boolean refuseApply(String reason) {
        applyStatusLabel.setText("✗ Not applied: " + reason);
        return false;
    }

    /**
     * Writes the values the controls hold into {@link #field} and its model, and
     * nothing else: no control changes. Apply calls it on the project model; the
     * unapplied-edits check calls the same method on a copy (#535), so "has unapplied
     * edits" means exactly "Apply would change the model".
     */
    private JsonNode editResultView(DatasourceClass declaration, JsonNode current) {
        var schema = DatasourceResultViews.schema(declaration);
        var config = DatasourceResultViews.read(declaration, current);
        if (config == null) config = new ViewConfig();
        var editor = new ViewConfigEditor(config);
        editor.setPreferredSize(new java.awt.Dimension(560, 420));
        editor.setConfigRows(config, null, DomainSchemas.fieldTypes(type -> schema, declaration.name()),
                java.util.Set.of(ViewableContractFieldSet.DISPLAY_KEY, ViewableContractFieldSet.IDENTITY_KEY));
        editor.offerFieldTabs();
        return JOptionPane.showConfirmDialog(this, editor, declaration.name() + " result view",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION
                ? DatasourceResultViews.write(declaration, editor.getConfig()) : current;
    }

    private DatasourceClass.Method onDemandMethod() {
        var recipe = onDemandOperation.recipe();
        return projectModel == null || recipe == null ? null : ModelSourceExecutionPlan.declaration(projectModel, recipe);
    }

    private void refreshOnDemandMethod() {
        var method = onDemandMethod();
        var operation = method == null ? null : datasources.operation(method.owner().providerId(),
                method.operationId(), DatasourceOperation.class).orElse(null);
        onDemandDeclaration.setText(operation == null ? "" : DatasourceClassEditor.signature(
                method.owner().name(), operation, method.operationId()));
        onDemandDeclaration.setVisible(operation != null);
        onDemandView.setVisible(operation instanceof MapViewOperation);
        onDemandGeometry.setVisible(operation instanceof MapViewOperation.Layered);
        if (onDemandGeometry.isVisible()) {
            onDemandGeometry.showLayers(method.geometryLayers(),
                    layer -> "Open " + method.owner().name() + "." + method + " in Datasources",
                    layer -> onDatasourceMethod.accept(method));
        }
        if (operation != null && productionBox.getSelectedItem() == FieldProductionKind.ON_DEMAND) {
            var output = operation.outputSchema();
            typeBox.setSelectedItem(output.kind().fieldType());
            shapeBox.setSelectedItem(output.collection() ? FieldCardinality.COLLECTION : FieldCardinality.SINGLE);
        }
    }

    private WriteResult writeOnDemand(GeneratedClassModel owner) {
        var recipe = onDemandOperation.recipe();
        if (owner == null || owner.isImported() || !owner.fields().contains(field)) {
            return new WriteResult("Choose an editable class field for this datasource method.", "", false);
        }
        if (recipe == null) return new WriteResult("Choose a datasource method.", "", false);
        try {
            var binding = OnDemandFields.bind(projectModel, owner, field, recipe, datasources);
            var shape = ModelSourceExecutionPlan.resolve(projectModel, binding, datasources).outputSchema();
            var candidate = field.copy();
            candidate.definition(fieldDefinitionPanel.definition());
            candidate.type(shape.kind().fieldType());
            candidate.cardinality(shape.collection() ? FieldCardinality.COLLECTION : FieldCardinality.SINGLE);
            candidate.mapping().copyFrom(new FieldSourceMapping());
            candidate.mapping().productionKind(FieldProductionKind.ON_DEMAND);
            candidate.required(false);
            candidate.sourceBindings().clear();
            candidate.sourceBindings().add(binding);
            candidate.fallbackMapping(null);
            candidate.wikipediaCategoryRule(null);
            OnDemandFields.validate(projectModel, owner, candidate, binding, datasources);
            field.definition(candidate.definition());
            field.mapping().copyFrom(candidate.mapping());
            field.required(false);
            field.sourceBindings().clear();
            field.sourceBindings().add(binding);
            field.fallbackMapping(null);
            field.wikipediaCategoryRule(null);
            field.resultView(onDemandResultView);
            return new WriteResult(null, "", false);
        } catch (IllegalArgumentException invalid) {
            return new WriteResult(invalid.getMessage(), "", false);
        }
    }

    private WriteResult writeEdits() {
        GeneratedClassModel owner = ownerClass();
        var definition = fieldDefinitionPanel.definition();
        FieldProductionKind pk = (FieldProductionKind) productionBox.getSelectedItem();
        boolean relatedObjects = pk == FieldProductionKind.CHILD_OBJECTS && selectedSourceType() == FieldSourceType.SPARQL;
        var bands = relatedObjects && definition.cardinality() == FieldCardinality.COLLECTION
                ? parentRankLimits.chosen() : List.<ParentRankLimit>of();
        CatalogueReferenceFallback catalogueFallback;
        try {
            catalogueFallback = CatalogueReferenceFallback.from(catalogueFallbackForm.recipe());
            if (catalogueFallback != null) {
                String problem = catalogueFallback.configurationProblem(!bands.isEmpty(), field.mapping().requireSitelink());
                if (!problem.isEmpty()) return new WriteResult(problem, "", false);
            }
        } catch (IllegalArgumentException invalid) {
            return new WriteResult(invalid.getMessage(), "", false);
        }
        if (pk == FieldProductionKind.ON_DEMAND) return writeOnDemand(owner);
        var chart = CollectionChart.supports(definition) ? collectionChart.value() : null;
        if (chart != null && (owner == null || !owner.isImported())) {
            String problem = chart.problem(definition,
                    CollectionChart.memberFields(projectModel, definition.entityClassName()));
            if (problem != null) return new WriteResult(problem, "", false);
        }
        // Checked before anything is written, so a recipe the operation refuses leaves
        // the model as it was and says why.
        domain.datasource.api.SourceBinding datasourceBinding;
        WikidataValueFilterOperator filter = operatorOf((String) filterOpBox.getSelectedItem());
        Double filterValue;
        boolean referencePresence = pk == FieldProductionKind.REFERENCE_PRESENT;
        String presenceSource = selectedText(referencePresenceBox);
        if (referencePresence && (definition.type() != FieldType.BOOLEAN
                || definition.cardinality() != FieldCardinality.SINGLE
                || !ReferencePresenceField.sources(projectModel, owner).contains(presenceSource))) {
            return new WriteResult("Choose a reference field and a single Boolean result.", "", false);
        }
        boolean populationRank = pk == FieldProductionKind.POPULATION_RANK;
        if (populationRank && (definition.type() != FieldType.NUMBER
                || definition.cardinality() != FieldCardinality.SINGLE)) {
            return new WriteResult("A class rank holds one number.", "", false);
        }
        String rankMeasure = selectedText(populationRankBox);
        if (populationRank && !PopulationRankField.measures(projectModel, owner, field).contains(rankMeasure)) {
            return new WriteResult("Choose a single numeric field to rank the class by.", "", false);
        }
        boolean sharedLookup = selectedRelatedLookup() != null;
        boolean relatedLookup = relatedObjects || sharedLookup;
        int limit = field.mapping().limit();
        var subjects = relatedLookup ? configuredStartingSubjects() : null;
        try {
            datasourceBinding = !populationRank && !referencePresence && selectedSourceType() == FieldSourceType.DATASOURCE
                    ? editedDatasourceBinding() : null;
            filterValue = filter == null ? null : editedNumericFilterValue();
            if (WikipediaTableReferenceFieldOperation.readsReferences(datasourceBinding)) {
                var spec = new WikipediaTableReferenceFieldOperation().prepare(datasourceBinding)
                        .configuration(WikipediaTableReferenceFieldOperation.Spec.class);
                if (definition.cardinality() == FieldCardinality.MAP || spec.details() != null) {
                    var draft = field.copy();
                    draft.definition(definition);
                    draft.mapKeyClassName(selectedText(tableMapKey));
                    TableReferenceMaps.require(projectModel, owner, draft, spec.details(), spec.reciprocal());
                }
            }
            if (sharedLookup && (pk != FieldProductionKind.CHILD_OBJECTS || subjects == null
                    || definition.type() != FieldType.ENTITY || definition.cardinality() != FieldCardinality.COLLECTION
                    || selectedSourceSite() != null)) {
                throw new IllegalArgumentException("A related-object lookup needs a list of related objects and starting instances.");
            }
            if (relatedLookup && (owner == null || !owner.isImported())) {
                String entered = bands.isEmpty() ? relatedLimit.getText().strip() : "";
                try {
                    limit = entered.isEmpty() ? 0 : Integer.parseInt(entered);
                    if (limit < 1 && (sharedLookup || !entered.isEmpty())) {
                        throw new NumberFormatException();
                    }
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException(sharedLookup
                            ? "The limit per starting instance must be a positive whole number."
                            : "The limit per starting instance must be a positive whole number or blank.");
                }
            }
        } catch (IllegalArgumentException refused) {
            return new WriteResult(refused.getMessage(), "", false);
        }

        // Nothing here reads or rewrites the owning class's identity. It used to: the
        // stored key was compared with a fresh suggestion, and where they still matched
        // it was advanced to a new one after the edit — so configuring "nominee" as a
        // scalar entity qualifier silently changed the class's identity from [category]
        // to [category, nominee]. A key is a decision; editing a field is not a licence
        // to revisit it.

        FieldSourceMapping m = field.mapping();
        if (populationRank || PopulationRankField.isRank(field)) m.rankBy(populationRank ? rankMeasure : "");
        m.presenceSourceField(referencePresence ? presenceSource : "");
        boolean editedValueRestriction = supportsAllowedEntityValues(definition, selectedSourceType(), pk);
        boolean hadValueRestriction = supportsAllowedEntityValues(field.definition(), m.sourceType(),
                m.productionKind());
        OwnedFieldSource existingOverride = activeOverride(false);
        FieldSourceMapping displayedSource = existingOverride == null
                ? m : existingOverride.mapping();
        boolean sourceChanged = sourceEditorDiffers(displayedSource);
        FieldSourceMapping source = sourceContext().site() == null
                ? m : existingOverride != null || sourceChanged
                ? activeSourceMapping(true) : null;
        if (source != null) {
            FieldSourceType selectedSource = selectedSourceType();
            source.sourceType(selectedSource);
            source.propertyPid(selectedSource != null
                    && !selectedSource.usesPropertyInput()
                    ? "" : selectedProperty());
            source.qualifierPid(sharedLookup ? "" : RuleNode.cleanPid(qualifierPidField.getText()));
            source.valueLanguage(sharedLookup ? "" : valueLanguageField.getText());
            source.qualifierCondition(sharedLookup ? null : editedQualifierCondition());
            source.qualifierDateMode(
                    (QualifierDateMode) qualifierDateModeBox.getSelectedItem());
            source.qualifierItemLabel(configuredQualifierItemLabel());
            if (!sharedLookup) source.direction((RuleDirection) directionBox.getSelectedItem());
            if (datasourceBinding != null) {
                OwnedFieldSource override = activeOverride(false);
                if (override == null) {
                    domain.config.FieldSourceBindings.put(field, datasourceBinding);
                } else {
                    domain.config.FieldSourceBindings.put(
                            override, datasourceBinding);
                }
            }
        }
        if (owner != null && owner.isImported()) {
            FieldSourceBindings.synchronizeForSave(projectModel);
            return new WriteResult(null, source == null
                    ? displayedSource.propertyLabel() : source.propertyLabel(), false);
        }
        if (OnDemandFields.isOnDemand(field)) {
            field.sourceBindings().removeIf(binding -> binding.target().scope() == BindingScope.ON_DEMAND_FIELD);
            field.resultView(null);
        }
        if (selectedSourceSite() == null && (editedValueRestriction || hadValueRestriction)) {
            m.allowedQids().clear();
            if (editedValueRestriction) m.allowedQids().addAll(allowedEntityValues.shownIds());
        }
        m.productionKind(pk);
        m.startingSubjects(subjects);
        String additionalPid = RuleNode.cleanPid(additionalRelationProperty.getText());
        m.additionalRelation(relatedObjects && !additionalPid.isBlank()
                ? new AdditionalRelation(additionalPid, (RuleDirection) additionalRelationDirection.getSelectedItem(),
                        RuleNode.cleanPid(additionalRelationAbsentProperty.getText()))
                : null);
        m.allowedTypeQids().clear();
        m.excludedTypeQids().clear();
        if (relatedObjects) {
            m.allowedTypeQids().addAll(startingInstances.commonTypes());
            m.excludedTypeQids().addAll(startingInstances.excludedTypes());
        }
        if (relatedLookup && bands.isEmpty()) m.limit(limit);
        var ranks = relatedLookup ? relatedRanking.chosen() : List.<RelatedRankCriterion>of();
        m.relatedRanking(bands.isEmpty() ? ranks : List.of());
        m.parentRankLimits(bands);
        m.catalogueReferenceFallback(catalogueFallback);
        m.includeRelatedSubclasses(relatedObjects && startingInstances.includesSubclasses());
        m.additionalRankedCandidates(!relatedLookup || !bands.isEmpty() || !ranksAdditionalCandidates()
                ? "" : additionalRankedCandidates);
        boolean ownedComponent = pk == FieldProductionKind.OWNED_COMPONENT;
        boolean inverse = pk == FieldProductionKind.INVERT;
        boolean union = pk == FieldProductionKind.UNION;
        boolean statementSubject = pk == FieldProductionKind.STATEMENT_SUBJECT;
        boolean statementObject = pk == FieldProductionKind.STATEMENT_OBJECT;
        boolean statementParticipants =
                pk == FieldProductionKind.STATEMENT_PARTICIPANTS;
        if (ownedComponent || inverse || union || populationRank || referencePresence || statementSubject || statementObject) {
            // The edge itself is the producer. The component's declared fields load
            // their own properties using the owner's identifier.
            m.propertyPid("");
            m.propertyLabel("");
            m.qualifierPid("");
            m.valueLanguage("");
            m.qualifierCondition(null);
            m.qualifierDateMode(QualifierDateMode.YEAR);
            if (populationRank || referencePresence) m.sourceType(FieldSourceType.SPARQL);
            if (populationRank || referencePresence || statementSubject || statementObject) {
                // Every OTHER producer goes with it. Clearing only the bindings left
                // the fallback mapping and the category rule standing, and the next
                // save re-derived their bindings from those — so the field came back
                // with a source of its own one save after being told it had none.
                field.sourceBindings().clear();
                field.fallbackMapping(null);
                field.wikipediaCategoryRule(null);
            }
        }
        boolean dateProjection = field.type() == FieldType.DATE
                && pk == FieldProductionKind.AUTO;
        if (pk == FieldProductionKind.COMPANION_MATCH || dateProjection) {
            Object s = subjectBox.getSelectedItem();
            Object v = matchValueBox.getSelectedItem();
            Object r = matchRoleBox.getSelectedItem();
            // "source" is the default subject — store blank so it stays the fallback.
            // For a DATE field, subject = the reference to follow (via) and matchValue
            // = the date field to read off it (source).
            String subj = s == null ? "" : s.toString();
            m.subjectField("source".equals(subj) ? "" : subj);
            m.matchValueField(v == null ? "" : v.toString());
            m.matchRoleField(r == null ? "" : r.toString());
        }
        // autoAdjustFromProperty inspects a WIKIDATA property. A post-extraction source
        // does not name one — "numbermainstars", "Infobox film.country" — so the source
        // itself says whether there is a PID here to inspect.
        field.definition(definition);
        if (WikipediaTableReferenceFieldOperation.readsReferences(datasourceBinding)) {
            field.mapKeyClassName(definition.cardinality() == FieldCardinality.MAP ? selectedText(tableMapKey) : "");
        }
        field.collectionChart(chart);
        field.linkPopulationBound(LinkPopulationBound.supports(definition) ? selectedLinkPopulation() : null);
        field.corroboratedMembership(corroboratedMembership.isSelected());
        boolean autoAdjusted = false;
        if (typeBox.getSelectedItem() == FieldType.AUTO
                && source != null && !source.sourceType().filledAfterExtraction()) {
            autoAdjusted = adjustFromProperty(source.propertyPid(), source.propertyLabel());
        }

        writeCandidateEvidenceRule();
        if (ownedComponent) {
            field.type(FieldType.ENTITY);
            field.cardinality(FieldCardinality.SINGLE);
            if (!field.renderInline()) field.renderMode(FieldRenderMode.INLINE);
        } else if (inverse) {
            field.type(FieldType.ENTITY);
            if (!field.renderInline()) field.renderMode(FieldRenderMode.REFERENCE);
        } else if (union) {
            field.cardinality(FieldCardinality.COLLECTION);
        } else if (statementSubject) {
            field.type(FieldType.ENTITY);
            field.cardinality(FieldCardinality.SINGLE);
            field.renderMode(FieldRenderMode.REFERENCE);
            m.roleKind(domain.config.RoleKind.IDENTITY);
        } else if (statementObject) {
            field.cardinality(FieldCardinality.SINGLE);
        } else if (statementParticipants) {
            field.type(FieldType.ENTITY);
            field.cardinality(FieldCardinality.COLLECTION);
            field.renderMode(FieldRenderMode.REFERENCE);
        }
        // Auto display keeps the established inference: AUTO is a stored choice that
        // rendering resolves, so the flush leaves it AUTO. Turning it into REFERENCE or
        // INLINE here changed how a field rendered merely because it was selected.
        field.required(requiredBox.isSelected());
        field.expectation((domain.config.FieldExpectation)
                                  expectationBox.getSelectedItem());
        // Where the control does not apply it is shown disabled with the stored value,
        // and a flush must not turn "not applicable" into NONE: that rewrote INHERIT on
        // every statement end merely by selecting it.
        if (acquiredFromOwnProperty()) {
            field.edgeMembership(edgeMembershipBox.isVisible()
                    ? (domain.config.EdgeMembershipMode) edgeMembershipBox.getSelectedItem()
                    : onlyRelatedOfTypeBox.isSelected()
                    ? domain.config.EdgeMembershipMode.INHERIT
                    : domain.config.EdgeMembershipMode.NONE);
        }
        boolean graphTraversable =
                WikidataFieldGraphTraversalEligibility.canDeclare(projectModel, field);
        field.graphExpansionPolicy(graphTraversable
                ? (GraphExpansionPolicy) graphExpansionBox.getSelectedItem()
                : GraphExpansionPolicy.NONE);
        field.filterOperator(filter);
        field.filterValue(filterValue);

        m.inverseField(m.productionKind() == FieldProductionKind.INVERT
                && inverseFieldBox.getSelectedItem() != null
                ? inverseFieldBox.getSelectedItem().toString() : "");
        var inverseSource = projectModel == null ? null : projectModel.findClass(selectedEntityClass());
        m.exactInverseSourceClass(m.productionKind() == FieldProductionKind.INVERT
                && inverseSource != null && inverseSource.isReferenced() && exactInverseSource.isSelected());
        if (m.productionKind() != FieldProductionKind.UNION) {
            m.unionSourcePaths().clear();
            m.unionMemberFilter(null);
        } else if (unionSourcesPicker != null && unionPickerField == field) {
            List<String> picked = pickedUnionSourcePaths();
            m.unionSourcePaths().clear();
            m.unionSourcePaths().addAll(picked);
            String filterField = unionFilterField.getText().strip();
            String memberValue = unionFilterValue.getText().strip();
            m.unionMemberFilter(filterField.isEmpty() && memberValue.isEmpty() ? null
                    : new FieldSourceMapping.UnionMemberFilter(filterField, memberValue));
        }
        String shownLabel = source == null
                ? displayedSource.propertyLabel() : source.propertyLabel();

        if (StatementFieldSemantics.supportsMissingQualifierPolicy(
                owner,
                field)) {
            m.missingQualifierPolicy(
                    policyValue(missingQualifierBox));
            m.roleKind((domain.config.RoleKind)
                    roleKindBox.getSelectedItem());
        } else {
            // A fallback policy only means something for a scalar ENTITY
            // qualifier loaded directly from a StatementClass.
            m.missingQualifierPolicy(null);
            m.roleKind(domain.config.RoleKind.REFERENCE);
        }

        // Keep the editor, validator and runtime on the shared semantic rule if
        // a type/cardinality/production edit invalidated the policy.
        StatementFieldSemantics.normalizeMissingQualifierPolicy(
                owner,
                field);

        // Apply is the synchronization boundary: the visible tree, validation and the
        // execution plan must agree now, not only after Save model/domain.
        FieldSourceBindings.synchronizeForSave(projectModel);
        return new WriteResult(null, shownLabel, autoAdjusted);
    }

    boolean hasUnappliedEdits() {
        EditedField draft = editedField();
        if (draft == null) return false;
        if (draft.write().refusal() != null) return true;
        GeneratedProjectModel applied = projectModel.copy();
        FieldSourceBindings.synchronizeForSave(applied);
        applied.ensureDeclarationIdentities();
        return !modelStore.sameConfiguration(draft.model(), applied);
    }

    private record EditedField(GeneratedProjectModel model, WriteResult write) { }

    /** Projects the authored controls without changing the live model or the controls. */
    private EditedField editedField() {
        if (field == null || projectModel == null) return null;
        GeneratedClassModel owner = ownerClass();
        if (owner == null || owner.isImported() && !canEditImportedSource()
                || OwnedClassSemantics.isOwnerReferenceField(owner, field)) return null;
        String path = domain.config.OwnedFieldSources.declaredFieldPath(owner, field);
        GeneratedProjectModel copy = projectModel.copy();
        GeneratedClassModel copiedOwner = copy.resolveClass(owner.declarationId(), owner.className());
        GeneratedFieldModel copied = copiedOwner == null ? null
                : domain.config.OwnedFieldSources.declaredField(copy, copiedOwner.className(), path);
        if (copied == null) return null;
        GeneratedFieldModel shownField = field;
        GeneratedProjectModel shownModel = projectModel;
        GeneratedFieldModel shownUnion = unionPickerField;
        field = copied;
        projectModel = copy;
        if (shownUnion == shownField) unionPickerField = copied;
        try {
            WriteResult write = writeEdits();
            copy.ensureDeclarationIdentities();
            return new EditedField(copy, write);
        } finally {
            field = shownField;
            projectModel = shownModel;
            unionPickerField = shownUnion;
        }
    }

    /** Applies as the Apply button does; false when Apply refused and the edits remain. */
    boolean applyUnappliedEdits() {
        return apply(false);
    }

    String editedConstructName() {
        GeneratedClassModel owner = ownerClass();
        return field == null ? "This field" : "Field "
                + (owner == null ? "" : owner.className() + ".") + field.name();
    }

    void unappliedDecision(java.util.function.BiFunction<String, String,
            process.swing.Dialogs.UnappliedEdits> decision) {
        unappliedDecision = decision;
    }

    private boolean leaveSourceContext() {
        if (!hasUnappliedEdits()) return true;
        Dialogs.UnappliedEdits answer = unappliedDecision.apply(editedConstructName(),
                "switching to another production site");
        switchingSourceContext = true;
        try {
            return switch (answer) {
                case APPLY -> applyUnappliedEdits();
                case DISCARD -> {
                    edit(field);
                    yield true;
                }
                case STAY -> false;
            };
        } finally {
            switchingSourceContext = false;
        }
    }

    private void restoreSourceContext(int index) {
        boolean was = updatingSourceContext;
        updatingSourceContext = true;
        try {
            sourceContextBox.setSelectedIndex(index);
        } finally {
            updatingSourceContext = was;
        }
    }

    private void markClean() {
        shownSourceContext = sourceContextBox.getSelectedIndex();
    }

    // Brief "✓ Applied" confirmation so it's obvious the edit took (the change
    // is otherwise only visible as a tree-label update).
    private void flashApplied(String name) {
        applyStatusLabel.setText("✓ Applied " + name);
        javax.swing.Timer timer = new javax.swing.Timer(2500,
                                                        e -> applyStatusLabel.setText(" "));
        timer.setRepeats(false);
        timer.start();
    }

    private void autoAdjustFromProperty(String pid, String label) {
        if (adjustFromProperty(pid, label)) showAutoAdjusted();
    }

    /** Shows what {@link #adjustFromProperty} wrote. */
    private void showAutoAdjusted() {
        typeBox.setSelectedItem(field.type());
        shapeBox.setSelectedItem(field.cardinality());
        renderModeBox.setSelectedItem(field.renderMode());
        refreshObjectTypeBox(field.entityClassName());
        productionBox.setSelectedItem(field.mapping().productionKind()); // …show it
    }

    /** The model half of the property-based adjustment; changes no control. */
    private boolean adjustFromProperty(String pid, String label) {
        if (field == null) {
            return false;
        }

        String cleanPid = RuleNode.cleanPid(pid);

        WikidataProperty cached = propertyCache.get(cleanPid);
        if (cached != null && !cached.datatype().isBlank()) {
            field.type(WikidataPropertyScore.fieldType(cached));
            WikidataPropertyScore.fieldCardinality(cached)
                    .ifPresent(field::cardinality);
            field.renderMode(WikidataPropertyScore.renderMode(cached));
            if (label == null || label.isBlank()) {
                label = cached.label();
            }
        }

        String lower = label == null ? "" : label.toLowerCase();

        if ("P18".equals(cleanPid) || lower.contains("image")) {
            field.type(FieldType.IMAGE);
            field.cardinality(FieldCardinality.SINGLE);
            field.renderMode(FieldRenderMode.INLINE);
        }

        if (field.type() == FieldType.ENTITY && field.entityClassName().isBlank()) {
            field.entityClassName(suggestEntityClassName(lower));
        }

        autoProduction(field.mapping());            // seed a default…
        return true;
    }

    // Per-"Load as" explanation + a concrete example, shown as a floating
    // tooltip while choosing and on the selected value.
    private static String productionExplain(FieldProductionKind kind) {
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            case ON_DEMAND -> "Run the configured datasource method when this field is opened or used by a quiz.";
            case INLINE_VALUE -> "<html><b>Simple property</b> — a literal value "
                    + "stored as-is.<br><i>Example:</i> area = 1303 (number), "
                    + "abbreviation = \"Ori\", birthDate = 1879.</html>";
            case DELAYED_ENTITY_FIELD -> "<html><b>Related entity values</b> — the "
                    + "target entities as id+label <b>references</b>, inlined; "
                    + "clicking one navigates to it if it's in the set. No depth "
                    + "needed.<br><i>Example:</i> father → Zeus; characters → "
                    + "[Heracles, Theseus].</html>";
            case CHILD_OBJECTS -> "<html><b>Related objects</b> — full "
                    + "<b>sub-objects</b> with their own fields, fetched as a "
                    + "separate per-parent query (<b>needs depth ≥ 1</b>).<br>"
                    + "A single outgoing property without a configured ranking keeps a target "
                    + "only when the best-ranked statements agree on one.<br>"
                    + "<i>Example:</i> a constellation's stars, each carrying its "
                    + "own apparent magnitude.</html>";
            case OWNED_COMPONENT -> "<html><b>Owned component</b> — create one "
                    + "object from this owner itself. It uses the owner's QID; the "
                    + "target class's fields load their properties from that QID. "
                    + "No property is configured on this producing field.<br>"
                    + "<i>Example:</i> Person.structuredName → Name, where Name.givenName "
                    + "loads P735 and Name.familyName loads P734.</html>";
            case STATEMENT_SUBJECT -> "<html><b>Statement subject</b> — on a "
                    + "statement class, copy the entity that carries the statement. "
                    + "No property or qualifier is required.<br><i>Example:</i> "
                    + "NobelPrize.laureate is the subject carrying P166.</html>";
            case STATEMENT_OBJECT -> "<html><b>Statement object</b> — on a "
                    + "statement class, store the main value of the statement. The "
                    + "statement class declares the property; this field declares "
                    + "where its object goes.<br><i>Example:</i> "
                    + "OfficeHolding.position is the object of P39.</html>";
            case STATEMENT_SUBJECT_MAP, STATEMENT_OBJECT_MAP -> "The opposite instance is the key. "
                    + "Its statement supplies the details.";
            case STATEMENT_PARTICIPANTS -> "<html><b>Statement participants</b> — on "
                    + "a statement class, combine the entity carrying the statement "
                    + "with the configured entity qualifier values, deduplicated by "
                    + "identity.<br><i>Example:</i> laureates = P166 subject + P1706 "
                    + "values.</html>";
            case INVERT -> "<html><b>Invert</b> — <b>derived</b>, not fetched: the "
                    + "reverse of a forward reference on the referenced class, including "
                    + "a path through its owned fields. Built "
                    + "in memory from data already generated (no query, no depth, no "
                    + "cycle).<br><i>Example:</i> Category.nominees = the reverse of "
                    + "Oscarnominations.categories.</html>";
            case UNION -> "<html><b>Union of fields</b> — <b>derived</b>, not fetched: "
                    + "combine the values already present at the configured field paths, "
                    + "preserving their order and removing duplicates.<br><i>Example:</i> "
                    + "allMoons = moons + moonKinds.moons.</html>";
            case POPULATION_RANK -> "Rank all loaded instances of this class by a numeric field, highest first.";
            case REFERENCE_PRESENT -> "True when the selected reference field has a value on this card.";
            case OWNER_REFERENCE -> "<html><b>Owner reference</b> — <b>derived</b>, "
                    + "not fetched: the instance at the production site that produced "
                    + "this owned instance. Declared once on every Owned class; it is "
                    + "not authored.</html>";
            case COMPANION_MATCH -> "<html><b>Companion match</b> — a <b>Boolean</b> "
                    + "that is true iff a companion statement "
                    + "(<i>Companion&nbsp;property</i>[value, <i>Role&nbsp;qualifier</i>]) "
                    + "exists on this record's subject with the same value and role. A "
                    + "generic field-value match, no value fetched.<br><i>Example:</i> "
                    + "Nomination.won = a P166/P1346 award-received companion to the "
                    + "P1411/P2453 nomination.</html>";
            case AUTO -> "<html><b>Auto</b> — decide from the field's type and "
                    + "shape.<br><i>Example:</i> a number → Simple property; an "
                    + "entity list → Related entity values.</html>";
        };
    }

    private void autoProduction(FieldSourceMapping m) {
        if (field == null) {
            return;
        }

        if (field.type() == FieldType.ENTITY && field.collection()) {
            // A collection that references a CLASS is a child-object edge →
            // generate it as a SEPARATE batched query (safe for large sets, gives
            // typed child objects). A bare entity collection (no class) stays an
            // inlined value list — fine for the small sets that suits.
            // Inlining a large class-collection (e.g. a category's 1000+ nominees)
            // via GROUP_CONCAT overflows the named subquery and returns nothing.
            boolean typed = field.entityClassName() != null
                    && !field.entityClassName().isBlank();
            m.productionKind(typed
                                     ? FieldProductionKind.CHILD_OBJECTS
                                     : FieldProductionKind.DELAYED_ENTITY_FIELD);
        } else if (field.type() == FieldType.IMAGE) {
            m.productionKind(FieldProductionKind.INLINE_VALUE);
        } else {
            m.productionKind(FieldProductionKind.AUTO);
        }
    }

    // Worked, explained recipes: pick one to see its settings + the reason for
    // each, then apply them all to the current field.
    private void showExamplesDialog() {
        if (field == null) {
            return;
        }

        List<FieldRecipe> recipes = FieldRecipes.applicableTo(projectModel, field);
        if (recipes.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "No worked configuration example applies to "
                            + ownerName(field) + "." + field.name() + ".\n"
                            + "Examples never modify an incompatible field.",
                    "Configuration examples", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        JList<FieldRecipe> list = new JList<>(recipes.toArray(new FieldRecipe[0]));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setVisibleRowCount(recipes.size());

        DefaultTableModel stepsModel = new DefaultTableModel(
                new Object[]{"Setting", "Value", "Why"}, 0) {
            @Override public boolean isCellEditable(int r, int col) { return false; }
        };
        JTable steps = new JTable(stepsModel);
        steps.setRowHeight(22);
        steps.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        steps.getColumnModel().getColumn(0).setPreferredWidth(200);
        steps.getColumnModel().getColumn(1).setPreferredWidth(170);
        steps.getColumnModel().getColumn(2).setPreferredWidth(380);

        JLabel summary = new JLabel(" ");
        summary.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));

        JButton applyRecipe = new JButton("Apply to this field");
        applyRecipe.setEnabled(false);

        Runnable refresh = () -> {
            FieldRecipe r = list.getSelectedValue();
            stepsModel.setRowCount(0);
            if (r == null) {
                summary.setText(" ");
                applyRecipe.setEnabled(false);
                return;
            }
            summary.setText("<html><b>" + r.goal() + "</b> — " + r.summary() + "</html>");
            for (FieldRecipe.Step s : r.steps()) {
                stepsModel.addRow(new Object[]{s.setting(), s.value(), s.why()});
            }
            applyRecipe.setEnabled(true);
        };
        list.addListSelectionListener(e -> refresh.run());
        summary.setText("Select a worked example to inspect its changes.");

        JSplitPane split = new JSplitPane(
                JSplitPane.HORIZONTAL_SPLIT,
                new JScrollPane(list),
                new JScrollPane(steps));
        split.setDividerLocation(220);

        JPanel center = new JPanel(new BorderLayout(0, 4));
        center.add(summary, BorderLayout.NORTH);
        center.add(split, BorderLayout.CENTER);

        JDialog dialog = new JDialog(
                SwingUtilities.getWindowAncestor(this),
                "Configuration examples",
                Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setLayout(new BorderLayout(0, 6));
        dialog.add(center, BorderLayout.CENTER);

        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        JButton close = new JButton("Close");
        south.add(applyRecipe);
        south.add(close);
        dialog.add(south, BorderLayout.SOUTH);

        applyRecipe.addActionListener(ev -> {
            FieldRecipe r = list.getSelectedValue();
            if (r != null) {
                int answer = JOptionPane.showConfirmDialog(dialog,
                        "Apply \"" + r.goal() + "\" to field "
                                + ownerName(field) + "." + field.name() + "?\n\n"
                                + "This replaces the field's current type, shape, "
                                + "property and related settings.",
                        "Replace field configuration",
                        JOptionPane.OK_CANCEL_OPTION,
                        JOptionPane.WARNING_MESSAGE);
                if (answer != JOptionPane.OK_OPTION) return;
                r.applyTo(field, projectModel);
                edit(field);                 // reflect the new settings
                afterApplyField.accept(field);
                afterChange.accept(null);
                dialog.dispose();
            }
        });
        close.addActionListener(ev -> dialog.dispose());

        dialog.setPreferredSize(new Dimension(820, 380));
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private String ownerName(GeneratedFieldModel candidate) {
        if (projectModel == null || candidate == null) return "?";
        GeneratedClassModel owner = projectModel.declaringClass(candidate);
        return owner == null ? "?" : owner.className();
    }

    private void chooseRankedCandidates() {
        var owner = ownerClass();
        if (owner == null || field == null) return;
        var builder = domain.runtime.SnapshotFieldGraph.builder();
        builder.declare(projectModel);
        var graph = builder.build();
        String target = fieldDefinitionPanel.definition().entityClassName();
        var choices = new java.util.ArrayList<SourceChoicePicker.Choice<String>>();
        choices.add(new SourceChoicePicker.Choice<>("", "None"));
        domain.DomainSchemas.fields(type -> graph.fieldSchema(type, java.util.Set.of()), owner.className(),
                ref -> ref.reference() && target.equals(ref.mapKeyType().isBlank()
                        ? ref.targetType() : ref.mapKeyType())).stream()
                .filter(candidate -> !candidate.fieldPath().segments().getFirst().equals(field.name()))
                .map(candidate -> candidate.fieldPath().dotted())
                .map(path -> new SourceChoicePicker.Choice<>(path, rankedCandidateCaption(path)))
                .forEach(choices::add);
        SourceChoicePicker.choose(this, "Choose additional candidates", "Search field paths", choices,
                "Choose a field that links to " + target + ".", additionalRankedCandidates, null,
                this::showRankedCandidates);
    }

    private void showRankedCandidates(String path) {
        additionalRankedCandidates = path;
        chooseRankedCandidates.setText(path.isBlank() ? SourceChoicePicker.CHOOSE : rankedCandidateCaption(path));
    }

    private static String rankedCandidateCaption(String path) {
        return String.join(" → ", path.split("\\."));
    }

    record RankedTypeDraft(String fieldName, java.util.function.Predicate<List<String>> addTypes) { }

    RankedTypeDraft rankedTypeDraft() {
        if (!canAddRankedTypes()) return null;
        var openedField = field;
        var openedModel = projectModel;
        return new RankedTypeDraft(ownerName(field) + " → " + field.name(), types -> {
            if (field != openedField || projectModel != openedModel || !canAddRankedTypes()) return false;
            startingInstances.addCommonTypes(types);
            return true;
        });
    }

    private boolean canAddRankedTypes() {
        var owner = ownerClass();
        return field != null && owner != null && !owner.isImported() && !inspectingSavedField
                && productionBox.getSelectedItem() == FieldProductionKind.CHILD_OBJECTS
                && selectedSourceType() == FieldSourceType.SPARQL && relatedRanking.isEnabled()
                && hasRankedType() && !startingInstances.isRestricted();
    }

    // The class that owns the field being edited (so we can sample its
    // instances for DBpedia property discovery).
    /** Shows the owning class's declared fields with this union's sources ticked. Built
     * only for a UNION field: the schema comes from the model's declarations
     * ({@link domain.runtime.SnapshotFieldGraph}), never from instances. */
    private void refreshUnionSourcePicker() {
        unionSourcesHolder.removeAll();
        unionSourcesPicker = null;
        unionPickerField = null;
        GeneratedClassModel owner = ownerClass();
        if (field != null && owner != null && field.mapping().productionKind()
                == FieldProductionKind.UNION) {
            domain.runtime.SnapshotFieldGraph.Builder builder =
                    domain.runtime.SnapshotFieldGraph.builder();
            builder.declare(projectModel);
            domain.runtime.SnapshotFieldGraph graph = builder.build();
            objectview.viewconfig.ViewConfigEditor picker =
                    new objectview.viewconfig.ViewConfigEditor(
                            unionSourcesConfig(field.mapping().unionSourcePaths()), true,
                            graph.shapeSample(owner.className()));
            picker.setPathsThroughReferences(true);
            picker.setSchemas(
                    value -> graph.fieldSchema(value.typeName(), java.util.Set.of()),
                    type -> graph.fieldSchema(type, java.util.Set.of()));
            picker.setPreferredSize(new Dimension(360, 180));
            unionSourcesHolder.add(picker, BorderLayout.CENTER);
            unionSourcesPicker = picker;
            unionPickerField = field;
        }
        unionSourcesHolder.revalidate();
        unionSourcesHolder.repaint();
    }

    /** The stored source paths as the ticks of a finite field selection. */
    private static objectview.viewconfig.ViewConfig unionSourcesConfig(List<String> paths) {
        objectview.viewconfig.ViewConfig root = objectview.viewconfig.ViewConfig.leaf();
        for (String path : paths) {
            objectview.viewconfig.ViewConfig level = root;
            for (String segment : path.split("\\.")) {
                if (segment.isBlank()) continue;
                objectview.viewconfig.ViewConfig next = level.getFieldConfig(segment);
                if (next == null) {
                    next = objectview.viewconfig.ViewConfig.leaf();
                    level.addField(segment, next);
                }
                level = next;
            }
        }
        return root;
    }

    /** The ticked paths that end the selection: a ticked object the reader went on to
     * tick fields under is the way to them, not a source of its own. */
    private List<String> pickedUnionSourcePaths() {
        List<objectview.field.FieldPath> selected = unionSourcesPicker.selectedFieldPaths();
        List<String> dotted = selected.stream().map(objectview.field.FieldPath::dotted).toList();
        return dotted.stream()
                .filter(path -> dotted.stream().noneMatch(other ->
                        other.startsWith(path + ".")))
                .distinct().toList();
    }

    /** The other declared fields of the class that owns the edited field. */
    private List<String> siblingFieldNames() {
        GeneratedClassModel owner = ownerClass();
        if (owner == null) return List.of();
        return owner.effectiveFields(projectModel).stream()
                .map(GeneratedFieldModel::name)
                .filter(name -> field == null || !name.equals(field.name()))
                .toList();
    }

    private List<String> ownerImageFieldNames() {
        OwnedComponentSite site = selectedSourceSite();
        GeneratedClassModel owner = site == null ? null : projectModel.findClass(site.ownerClass());
        return owner == null ? List.of() : owner.effectiveFields(projectModel).stream()
                .filter(field -> field.type() == FieldType.IMAGE)
                .map(GeneratedFieldModel::name).toList();
    }

    private GeneratedClassModel ownerClass() {
        if (projectModel == null || field == null) {
            return null;
        }
        return projectModel.declaringClass(field);
    }

    /**
     * Applies the StatementClass fallback rule to the values currently shown in
     * the editor. The model is not changed until Apply is pressed.
     */
    private void refreshStatementFieldControls() {
        GeneratedClassModel owner = ownerClass();

        boolean statementClass =
                owner != null && owner.reifiesStatements();
        boolean validQualifier = WikidataIds.isPid(
                RuleNode.cleanPid(qualifierPidField.getText()));
        boolean entity =
                typeBox.getSelectedItem() == FieldType.ENTITY;
        boolean scalar =
                shapeBox.getSelectedItem()
                        != FieldCardinality.COLLECTION;
        boolean runtimeField =
                productionBox.getSelectedItem()
                        == FieldProductionKind.AUTO;

        fieldDefinitionPanel.statementQualifier(field != null && !field.isNameField()
                && StatementFieldSemantics.isQualifierField(owner, (FieldProductionKind) productionBox.getSelectedItem(),
                        RuleNode.cleanPid(qualifierPidField.getText())));
        qualifierPidField.setEnabled(runtimeField && (statementClass || contextReadsOwnerClaim()));
        refreshDirectPropertyRows();
        boolean dateQualifier = statementClass
                && validQualifier
                && typeBox.getSelectedItem() == FieldType.DATE
                && runtimeField;
        applicable(qualifierTimeRow, dateQualifier);
        applicable(qualifierItemLabelRow, acceptsQualifierItemLabel());

        boolean policyEnabled =
                statementClass
                        && validQualifier
                        && entity
                        && scalar
                        && runtimeField;

        applicable(missingQualifierRow, policyEnabled);
        if (!policyEnabled) {
            missingQualifierBox.setSelectedItem(POL_AUTO);
        }

        applicable(reifyRoleRow, policyEnabled);
        if (!policyEnabled) {
            roleKindBox.setSelectedItem(domain.config.RoleKind.REFERENCE);
        }

        missingQualifierBox.setToolTipText(
                policyEnabled
                        ? "<html>Value used when this scalar ENTITY qualifier "
                          + "is absent from the statement.</html>"
                        : "<html>Available only for scalar ENTITY qualifier "
                          + "fields of a StatementClass loaded with "
                          + "Auto production.</html>");
    }

    private boolean acceptsQualifierItemLabel() {
        return typeBox.getSelectedItem() == FieldType.STRING
                && shapeBox.getSelectedItem() == FieldCardinality.COLLECTION
                && StatementFieldSemantics.isQualifierField(ownerClass(), (FieldProductionKind) productionBox.getSelectedItem(),
                        RuleNode.cleanPid(qualifierPidField.getText()));
    }

    private boolean configuredQualifierItemLabel() {
        return acceptsQualifierItemLabel() && qualifierItemLabel.isSelected();
    }

    private boolean contextReadsOwnerClaim() {
        return selectedSourceSite() != null
                && selectedSourceType() == FieldSourceType.SPARQL;
    }

    private void refreshDirectPropertyRows() {
        GeneratedClassModel owner = ownerClass();
        boolean qualifierOnly = owner != null && owner.reifiesStatements()
                && StatementFieldSemantics.isRuntimeProduction(
                        (FieldProductionKind) productionBox.getSelectedItem())
                && selectedSourceType() == FieldSourceType.SPARQL
                && WikidataIds.isPid(RuleNode.cleanPid(qualifierPidField.getText()))
                && propertyPidField.getText().isBlank();
        FieldSourceType source = selectedSourceType();
        var operation = readsFrom.getSelectedItem();
        boolean ordinaryProperty = !qualifierOnly && source.usesPropertyInput()
                && source != FieldSourceType.WIKIPEDIA_INFOBOX && source != FieldSourceType.WIKIDATA_SITELINK_COUNT;
        applicable(directPropertyRow, ordinaryProperty);
        applicable(propertyDirectionRow, ordinaryProperty);
        chooseSourceProperty.setVisible(ordinaryProperty && (source == FieldSourceType.DBPEDIA
                || operation != null && WikidataDatasourceProvider.ID.equals(operation.provider())));
    }

    private void updateRecommendation() {
        if (field == null) {
            recommendationLabel.setText(" ");
            return;
        }
        FieldSourceType sourceType = selectedSourceType();

        discoverExternalButton.setVisible(
                sourceType == FieldSourceType.DBPEDIA && queryRunner != null);
        propertyPidField.setEnabled(acquiredFromOwnProperty()
                && (sourceType == null || sourceType.usesPropertyInput()));

        if (sourceType == FieldSourceType.DATASOURCE) {
            if (selectedRelatedLookup() != null) {
                recommendationLabel.setText("Set starting instances, their types, limit and ranking here. "
                        + "Open the method declaration to see the shared relationships and filters.");
                return;
            }
            String description;
            try {
                domain.datasource.api.SourceBinding binding = editedDatasourceBinding();
                description = ModelSourceExecutionPlan.resolve(projectModel, binding, datasources).prepare(binding)
                        .description();
            } catch (RuntimeException refused) {
                description = "not accepted — " + refused.getMessage();
            }
            recommendationLabel.setText("Datasource operation: " + description
                    + ". Read after extraction; the Property field is not used.");
            return;
        }

        if (sourceType == FieldSourceType.DBPEDIA) {
            recommendationLabel.setText(
                    "DBpedia: 'Property' = the Wikipedia infobox property "
                            + "(e.g. numbermainstars, brighteststarname). Joined by "
                            + "owl:sameAs to the entity's Wikidata QID, after extraction.");
            return;
        }

        if (sourceType == FieldSourceType.WIKIPEDIA_INFOBOX) {
            recommendationLabel.setText(
                    "Read the chosen infobox key from the linked English Wikipedia article.");
            return;
        }

        if (sourceType != null && sourceType.wikipediaArticleText()) {
            String projection = sourceType == FieldSourceType.WIKIPEDIA_ARTICLE_LEAD_SENTENCE
                    ? "the first sentence of the lead paragraph"
                    : sourceType == FieldSourceType.WIKIPEDIA_ARTICLE_LEAD_PARAGRAPH
                    ? "the first paragraph of the article introduction"
                    : "the complete article introduction";
            recommendationLabel.setText(
                    "Read " + projection + " from the linked English Wikipedia article.");
            return;
        }

        if (sourceType == FieldSourceType.WIKIDATA_SITELINK_COUNT) {
            recommendationLabel.setText(
                    "Wikidata sitelink count: total Wikimedia sitelinks for each entity. "
                            + "The Property field is not used.");
            return;
        }

        if (sourceType == FieldSourceType.WIKIDATA_INCOMING_COUNT) {
            recommendationLabel.setText(
                    "Wikidata incoming relation count: distinct entities whose selected "
                            + "Pxx property points to this entity.");
            return;
        }

        if (sourceType == FieldSourceType.WIKIDATA_INHERITED_INCOMING_COUNT) {
            recommendationLabel.setText(
                    "Wikidata inherited incoming relation count: distinct entities whose "
                            + "selected Pxx property points to a loaded instance that is a "
                            + "strict P279 descendant of this entity. Descendants outside "
                            + "the loaded population and direct values are not counted.");
            return;
        }

        if (sourceType != null && FieldSourceBindings.coverage(sourceType).kind()
                == FieldSourceBindings.LegacySourceKind.NO_BINDING) {
            recommendationLabel.setText(
                    "Manual: no datasource fills this field; values come from curation.");
            return;
        }

        domain.config.FieldDefinition definition =
                fieldDefinitionPanel.definition();
        GeneratedClassModel target = definition == null || projectModel == null
                ? null : projectModel.findClass(definition.entityClassName());
        if (target != null && target.ownedClass()) {
            recommendationLabel.setText(productionBox.getSelectedItem()
                    == FieldProductionKind.OWNED_COMPONENT
                    ? "Owned target: QID comes explicitly from the owner instance"
                    : "Owned target: choose Load as 'Owned component (QID from owner)'");
            return;
        }

        FieldType type = (FieldType) typeBox.getSelectedItem();
        FieldCardinality card =
                (FieldCardinality) shapeBox.getSelectedItem();
        FieldRenderMode renderMode =
                (FieldRenderMode) renderModeBox.getSelectedItem();

        String text;

        if (type == FieldType.ENTITY && card == FieldCardinality.COLLECTION) {
            text = "Load method: related entity values, loaded after root instances";
        } else if (type == FieldType.IMAGE) {
            text = "Load method: media field";
        } else {
            text = "Load method: Auto";
        }

        if (renderMode == FieldRenderMode.REFERENCE) {
            text += " | Render: clickable references";
        } else if (renderMode != null && renderMode.inline()) {
            text += " | Render: " + renderMode;
        }

        recommendationLabel.setText(text);
    }

    private void refreshGraphExpansionControl() {
        FieldDefinition definition = fieldDefinitionPanel.definition();
        FieldSourceType source = selectedSourceType();
        // Through ownerClass(), which already answers this with both nulls handled: the
        // editor is constructed before a model is set and edit() runs in between.
        GeneratedClassModel owner = ownerClass();
        // The editor decides from live controls, so it cannot pass a saved field —
        // but the RULE is the one validation and compilation use, asked, not restated.
        boolean eligible = definition != null
                && WikidataFieldGraphTraversalEligibility.canDeclare(
                        projectModel,
                        owner == null ? "" : owner.className(),
                        definition.type(),
                        definition.entityClassName(),
                        source,
                        propertyPidField.getText().trim());
        applicable(graphExpansionRow, eligible);
        graphExpansionBox.setToolTipText(eligible
                ? "Expose values reached through this field as a curated graph frontier."
                : "Graph expansion requires a recursive typed Wikidata entity field "
                + "with a Pxx property.");
    }

    private void refreshMembershipPolicyControl() {
        var owner = ownerClass();
        boolean groupMembers = projectModel != null && owner != null && field != null
                && GroupTemplate.suppliesMembers(projectModel, owner, field.name())
                && GroupClassSpec.acceptsMembersDefinition(fieldDefinitionPanel.definition());
        applicable(corroboratedMembershipRow, groupMembers || corroboratedMembership.isSelected());
        corroboratedMembership.setEnabled(owner != null && !owner.isImported()
                && (groupMembers || corroboratedMembership.isSelected()));
    }

    JCheckBox corroboratedMembershipControl() { return corroboratedMembership; }
    String appliedMembershipDescription() { return appliedMembershipDescription; }

    private String suggestEntityClassName(String lower) {
        if (projectModel != null && (
                lower.contains("border")
                        || lower.contains("neighbour")
                        || lower.contains("neighbor"))) {
            return GeneratedViewableSourceGenerator.sanitizeClassName(
                    projectModel.rootClass().className());
        }
        if (field != null && !field.name().isBlank()) {
            return GeneratedViewableSourceGenerator.sanitizeClassName(singularOf(field.name()));
        }
        return "";
    }

    private static String singularOf(String s) {
        if (s == null || s.isBlank()) {
            return s;
        }
        s = s.trim();
        if (s.endsWith("ies") && s.length() > 3) {
            return s.substring(0, s.length() - 3) + "y";
        }
        if (s.endsWith("s") && s.length() > 1) {
            return s.substring(0, s.length() - 1);
        }
        return s;
    }

    // Shown/selected when the field has no object type (e.g. a scalar field
    // like name or apparent magnitude) — otherwise the box would default to
    // the first class and misleadingly show "Constellation".
    private static final String NO_TYPE = FieldDefinitionPanel.NO_CLASS;

    private boolean hasRankedType() {
        return relatedRanking.chosen().stream().anyMatch(key -> key.kind() == RelatedRankCriterion.Kind.TYPE);
    }

    private boolean ranksAdditionalCandidates() {
        return shapeBox.getSelectedItem() == FieldCardinality.COLLECTION && !relatedRanking.chosen().isEmpty();
    }

    private static String rankCriterionLabel(RelatedRankCriterion key) {
        String label = key.field();
        return switch (key.kind()) {
            case TYPE -> "Use the configured type order";
            case PRESENT -> label + " known first";
            case FIELD -> label + (key.descending() ? " · descending" : " · ascending") + " · missing last";
        };
    }

    private void chooseRankCriterion() {
        var target = projectModel == null ? null : projectModel.findClass(selectedEntityClass());
        var keys = new java.util.ArrayList<RelatedRankCriterion>();
        keys.add(RelatedRankCriterion.typeOrder());
        if (target != null) {
            target.effectiveFields(projectModel).stream().filter(RelatedRankCriterion::canRankBy).forEach(f -> {
                keys.add(RelatedRankCriterion.value(f.name(), false));
                keys.add(RelatedRankCriterion.value(f.name(), true));
                keys.add(RelatedRankCriterion.present(f.name()));
            });
        }
        var choices = keys.stream().filter(key -> relatedRanking.chosen().stream()
                        .noneMatch(chosen -> chosen.kind() == key.kind() && chosen.field().equals(key.field())))
                .map(key -> new SourceChoicePicker.Choice<>(key, rankCriterionLabel(key))).toList();
        SourceChoicePicker.choose(this, "Add ranking criterion", "Search criteria", choices,
                "The criteria higher in Rank by take precedence.", null, null, relatedRanking::append);
    }

    private void addParentRankLimit() {
        var existing = parentRankLimits.chosen();
        int last = existing.isEmpty() ? 0 : existing.getLast().throughRank();
        int previousLimit = existing.isEmpty() ? 25 : existing.getLast().limit();
        var through = new JSpinner(new SpinnerNumberModel(last + 1, last + 1, Integer.MAX_VALUE, 1));
        var limit = new JSpinner(new SpinnerNumberModel(previousLimit, 1, Integer.MAX_VALUE, 1));
        var form = new JPanel(new GridLayout(0, 2, 6, 6));
        form.add(new JLabel("Last parent rank in this band"));
        form.add(through);
        form.add(new JLabel("Maximum related items per parent"));
        form.add(limit);
        if (Dialogs.choose(this, "Add parent rank band", form, new String[] {"Add band", "Cancel"}, 1) == 0) {
            try {
                through.commitEdit();
                limit.commitEdit();
                parentRankLimits.append(new ParentRankLimit((int) through.getValue(), (int) limit.getValue()));
            } catch (java.text.ParseException invalid) {
                Dialogs.showMessage(this, "Enter positive whole numbers that continue the parent ranking.",
                        "Invalid rank band", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    OrderedChoiceList<RelatedRankCriterion> relatedRankingEditor() { return relatedRanking; }

    private void refreshObjectTypeBox(String selectedClass) {
        updatingObjectTypeBox = true;
        try {
            objectTypeBox.removeAllItems();
            objectTypeBox.addItem(NO_TYPE);
            if (projectModel != null) {
                for (GeneratedClassModel cls : projectModel.declaredClasses()) {
                    objectTypeBox.addItem(cls.className());
                }
                // Vocabularies are valid targets too (a value domain / tag set).
                for (Selection s : projectModel.selections()) {
                    if (s instanceof VocabularySelection) {
                        objectTypeBox.addItem(s.name());
                    }
                }
            }
            if (!fieldEditsOnly) {
                objectTypeBox.addItem(NEW_CLASS_SENTINEL);
                objectTypeBox.addItem(NEW_VOCAB_SENTINEL);
            }
            if (selectedClass != null && !selectedClass.isBlank()
                    && !NEW_CLASS_SENTINEL.equals(selectedClass)
                    && !NEW_VOCAB_SENTINEL.equals(selectedClass)) {
                // Add if not already in the list (e.g., a class not yet in registry)
                boolean found = false;
                for (int i = 0; i < objectTypeBox.getItemCount(); i++) {
                    if (selectedClass.equals(objectTypeBox.getItemAt(i))) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    objectTypeBox.insertItemAt(selectedClass,
                            objectTypeBox.getItemCount() - (fieldEditsOnly ? 0 : 1));
                }
                objectTypeBox.setSelectedItem(selectedClass);
            } else {
                objectTypeBox.setSelectedItem(NO_TYPE);
            }
        } finally {
            updatingObjectTypeBox = false;
        }
    }

    private String selectedEntityClass() {
        Object sel = objectTypeBox.getSelectedItem();
        if (sel == null || NO_TYPE.equals(sel) || NEW_CLASS_SENTINEL.equals(sel)) {
            return "";
        }
        return (String) sel;
    }

    private void refreshEdgeMembershipControl() {
        boolean exact = domain.config.EdgeMembershipMode.exactPopulation(projectModel, selectedEntityClass()).kind()
                == domain.config.EntityBound.Kind.EXPLICIT;
        boolean showChoices = exact
                || edgeMembershipBox.getSelectedItem() == domain.config.EdgeMembershipMode.SELECTED_POPULATION;
        edgeMembershipBox.setVisible(showChoices);
        onlyRelatedOfTypeBox.setVisible(!showChoices);
    }

    private void clear() {
        collectionChart.edit(null);
        collectionChart.setVisible(false);
        refreshLinkPopulation(null);
        updatingSourceContext = true;
        sourceContextBox.removeAllItems();
        sourceContextBox.addItem(new SourceContext("Shared default", null));
        updatingSourceContext = false;
        clearSourceOverrideButton.setEnabled(false);
        applicable(sourceContextRow, false);
        fieldNameField.setText("");
        refreshObjectTypeBox("");
        propertyPidField.setText("");
        qualifierPidField.setText("");
        valueLanguageField.setText("");
        conditionQualifierField.setText("");
        conditionValuesField.setText("");
        allowedEntityValueIds.setText("");
        allowedEntityValues.draftField().setText("");
        conditionTestBox.setSelectedItem(CONDITION_ONE_OF);
        // A blank form is a field about to be created, and a new field keeps what
        // the source states; an existing field's own value replaces this on load.
        qualifierDateModeBox.setSelectedItem(QualifierDateMode.DATE);
        qualifierItemLabel.setSelected(false);
        missingQualifierBox.setSelectedItem(POL_AUTO);
        roleKindBox.setSelectedItem(domain.config.RoleKind.REFERENCE);
        propertyLabel.setText("(not selected)");
        renderModeBox.setSelectedItem(FieldRenderMode.AUTO);
        fieldDefinitionPanel.hiddenByDefaultBox().setSelected(false);
        requiredBox.setSelected(false);
        expectationBox.setSelectedItem(domain.config.FieldExpectation.NONE);
        directionBox.setSelectedItem(RuleDirection.ITEM_TO_ROOT);
        productionBox.setSelectedItem(FieldProductionKind.AUTO);
        graphExpansionBox.setSelectedItem(GraphExpansionPolicy.NONE);
        corroboratedMembership.setSelected(false);
        refreshMembershipPolicyControl();
        refreshGraphExpansionControl();
        filterOpBox.setSelectedItem(NO_OP);
        filterValueField.setText("");
        recommendationLabel.setText(" ");
        refreshConfigurationTree();
    }

    private double editedNumericFilterValue() {
        try {
            double value = Double.parseDouble(filterValueField.getText().trim());
            if (Double.isFinite(value)) return value;
        } catch (NumberFormatException ignored) {
            // The selected operator needs a number. Leave the previous filter intact.
        }
        throw new IllegalArgumentException("Enter a number for the numeric filter.");
    }

    private static domain.compile.filter.WikidataValueFilterOperator operatorOf(String symbol) {
        if (symbol == null) return null;
        for (domain.compile.filter.WikidataValueFilterOperator o
                : domain.compile.filter.WikidataValueFilterOperator.values()) {
            if (o.sparql().equals(symbol)) return o;
        }
        return null;
    }

    private static String symbolOf(domain.compile.filter.WikidataValueFilterOperator op) {
        return op == null ? NO_OP : op.sparql();
    }

    private static String trimDouble(double d) {
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }

    // A small bold section divider ("Source", "Refine").
    private static JComponent sectionLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        l.setForeground(new Color(0x55, 0x55, 0x55));
        l.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        return l;
    }
}

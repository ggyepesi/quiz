package domain.datasource.api;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What one configured binding does: what it reads, during which activities it runs, and
 * what it may change, for which owners.
 *
 * <p>The operation that owns the binding's grammar states it ({@link
 * DatasourceOperation#effect}); the editor, the configuration tree and every plan render
 * this one value rather than each wording the binding in its own way. Nothing here is
 * inferred from names: the default comes from the binding's stored slot, and operations
 * whose behaviour differs (Build-time links, instance recipes, owner restrictions) say so
 * from their stored recipe parameters.</p>
 */
public record SourceEffect(String reads, List<Activity> activities) {

    /** The activity during which the binding runs. */
    public enum Stage {
        GENERATE("Generate"),
        ENRICH("Enrich"),
        FIND_DATA("Find data review"),
        BUILD("Build, before Save or Publish"),
        ON_DEMAND("When the field is opened or used by a quiz");

        private final String label;
        Stage(String label) { this.label = label; }
        public String label() { return label; }
    }

    /** What the binding may change. */
    public enum Kind {
        POPULATE("decides which instances exist"),
        FILTER_POPULATION("limits the primary population before ranking"),
        MAKE_GROUPS("creates groups with already-loaded members"),
        ADMIT("adds the accepted instance if missing"),
        NAME("sets identity and names"),
        RETAIN("retains source evidence"),
        FILL("fills the field"),
        LINK("links already-loaded instances"),
        PROPOSE("proposes changes for review"),
        CREATE_ON_ACCEPT("proposes new instances, created only when accepted"),
        ADD("adds links to already-loaded instances"),
        REPLACE("replaces the list"),
        DECIDE_MEMBERSHIP("decides the whole member list (may add or remove members)"),
        REVIEW_CONFLICTS("asks for review when the evidence disagrees"),
        RENDER("renders the field value");

        private final String label;
        Kind(String label) { this.label = label; }
        public String label() { return label; }
    }

    /** One change and the owners it applies to; no owners means every owner. */
    public record Change(Kind kind, List<String> owners) {
        public Change {
            Objects.requireNonNull(kind, "kind");
            owners = owners == null ? List.of() : owners.stream()
                    .filter(Objects::nonNull).map(String::trim).filter(id -> !id.isEmpty())
                    .distinct().toList();
        }

        public String appliesTo() {
            return owners.isEmpty() ? "all owners" : "only " + String.join(", ", owners);
        }

        /** The scope is named only when it is restricted; every owner is the norm. */
        public String describe() {
            return owners.isEmpty() ? kind.label() : kind.label() + " (" + appliesTo() + ")";
        }
    }

    /** The changes one binding can make during exactly one activity. */
    public record Activity(Stage stage, List<Change> changes) {
        public Activity {
            Objects.requireNonNull(stage, "stage");
            changes = List.copyOf(changes);
        }
    }

    public SourceEffect {
        reads = reads == null ? "" : reads.trim();
        activities = List.copyOf(activities);
        if (activities.stream().map(Activity::stage).distinct().count() != activities.size()) {
            throw new IllegalArgumentException("A source effect has only one entry per activity");
        }
    }

    public static SourceEffect of(String reads, List<Stage> runsDuring, Change... changes) {
        return new SourceEffect(reads, runsDuring.stream()
                .map(stage -> during(stage, changes)).toList());
    }

    public static Activity during(Stage stage, Change... changes) {
        return new Activity(stage, Arrays.asList(changes));
    }

    public Optional<SourceEffect> at(Stage stage) {
        return activities.stream().filter(activity -> activity.stage() == stage)
                .findFirst().map(activity -> new SourceEffect(reads, List.of(activity)));
    }

    public List<Stage> runsDuring() {
        return activities.stream().map(Activity::stage).toList();
    }

    public static Change change(Kind kind) { return new Change(kind, List.of()); }

    public static Change change(Kind kind, List<String> owners) { return new Change(kind, owners); }

    public static Change change(Kind kind, String owner) {
        return new Change(kind, owner == null || owner.isBlank() ? List.of() : List.of(owner));
    }

    /** The activities, in the order they occur, as the plan and the tree show them. */
    public String runsDuringText() {
        return String.join(", ", runsDuring().stream().map(Stage::label).toList());
    }

    public String changesText() {
        if (activities.isEmpty()) return "";
        if (sameChangesInEveryActivity()) {
            return describe(activities.getFirst());
        }
        return String.join("; ", activities.stream()
                .map(activity -> activity.stage().label() + ": " + describe(activity)).toList());
    }

    /** A compact explanation that always says when each effect takes place. */
    public String activitiesText() {
        if (activities.isEmpty()) return "";
        return sameChangesInEveryActivity() ? runsDuringText() + ": " + changesText() : changesText();
    }

    /** The key of the Reads row in {@link #descriptionElements()}. */
    public static final String READS = "reads";

    /** Read-only rows shared by the configuration tree and the Datasource workbench. */
    public List<ConfigurationElement> descriptionElements() {
        var rows = new ArrayList<>(List.of(
                new ConfigurationElement(READS, "Reads: " + reads),
                new ConfigurationElement("activities", "Runs during: " + runsDuringText())));
        if (sameChangesInEveryActivity()) {
            rows.add(new ConfigurationElement("changes", "May change: " + changesText()));
        } else {
            for (Activity activity : activities) {
                rows.add(new ConfigurationElement("changes-" + activity.stage().name(),
                        "May change during " + activity.stage().label() + ": " + describe(activity)));
            }
        }
        return List.copyOf(rows);
    }

    private boolean sameChangesInEveryActivity() {
        return activities.stream().allMatch(activity ->
                activity.changes().equals(activities.getFirst().changes()));
    }

    private static String describe(Activity activity) {
        return String.join("; ", activity.changes().stream().map(Change::describe).toList());
    }

    /**
     * The neutral default for a binding, read from its stored slot and the operation's
     * declared output: a slot is the stored statement of a binding's role.
     */
    public static SourceEffect forSlot(SourceBindingSlot slot, String reads, SourceValueSchema output) {
        boolean entities = output != null && output.kind() == SourceValueKind.ENTITY_REFERENCE;
        List<Stage> acquisition = List.of(Stage.GENERATE, Stage.ENRICH);
        return switch (slot) {
            case CLASS_POPULATION, ADDITIONAL_CLASS_POPULATION ->
                    of(reads, List.of(Stage.GENERATE), change(Kind.POPULATE));
            case POPULATION_ADMISSION -> of(reads, List.of(Stage.GENERATE), change(Kind.FILTER_POPULATION));
            case GROUP_POPULATION -> of(reads, List.of(Stage.BUILD), change(Kind.MAKE_GROUPS), change(Kind.REVIEW_CONFLICTS));
            case CLASS_IDENTITY, CLASS_LABEL, CLASS_ALIASES -> of(reads, acquisition, change(Kind.NAME));
            case ARTICLE_CORRESPONDENCE -> of(reads, acquisition, change(Kind.RETAIN));
            case PRIMARY_FIELD_VALUE, FALLBACK_FIELD_VALUE ->
                    of(reads, acquisition, change(entities ? Kind.LINK : Kind.FILL));
            case CATEGORY_EVIDENCE -> new SourceEffect(reads, List.of(
                    during(Stage.GENERATE, change(Kind.RETAIN)),
                    during(Stage.ENRICH, change(Kind.RETAIN)),
                    during(Stage.FIND_DATA, change(Kind.PROPOSE))));
            case CANDIDATE_EVIDENCE -> of(reads, List.of(Stage.FIND_DATA), change(Kind.PROPOSE));
            case ON_DEMAND -> of(reads, List.of(Stage.ON_DEMAND), change(Kind.RENDER));
        };
    }
}

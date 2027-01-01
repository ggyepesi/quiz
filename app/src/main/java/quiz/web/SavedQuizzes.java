package quiz.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.DomainModel;
import domain.datasource.MapViews;
import domain.datasource.SettlementMapPoints;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.regionmap.RegionMapCatalogue;
import domain.persistence.ProjectSaveGuard;
import domain.transform.FacetGroup;
import objectview.Viewable;
import objectview.field.FieldPath;
import quiz.QuizCategories;
import quiz.QuizInputs;
import quiz.QuizHints;
import quiz.data.QuizTopN;
import quiz.model.QuizMode;
import quiz.ordering.OrderingSettings;
import quiz.ordering.QuizSort;
import quiz.ordering.EqualValuePolicy;
import quiz.ordering.OrderingQuizGenerator;
import quiz.graph.ConnectionRule;
import quiz.graph.SixDegreesPaths;
import quiz.web.sources.DomainModelSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/** Named quiz definitions beside their domains, with one generator for checking and playing. */
public final class SavedQuizzes {
    public record Definition(String name, @JsonInclude(JsonInclude.Include.NON_EMPTY) String description,
                      String className, QuizMode mode, String group,
                      List<String> queryFields, List<String> answerFields, int size,
                      @JsonInclude(JsonInclude.Include.NON_EMPTY)
                      List<String> connectionFields,
                      @JsonInclude(JsonInclude.Include.NON_EMPTY)
                      List<String> sharedValueFields, String hintField,
                      @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean hideQueryLinks,
                      @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean hideAnswerLinks,
                      @JsonInclude(JsonInclude.Include.NON_NULL) QuizMapClue.Selection mapClue,
                      @JsonInclude(JsonInclude.Include.NON_NULL) SixDegreesPaths.MoveMode moveMode,
                      @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Integer> promptLimits,
                      @JsonInclude(JsonInclude.Include.NON_NULL) QuizTopN topN,
                      @JsonInclude(JsonInclude.Include.NON_NULL) OrderingSettings ordering) {
        public Definition {
            name = name == null ? "" : name.strip();
            description = description == null ? "" : description.strip();
            group = group == null ? "" : group;
            queryFields = queryFields == null ? List.of() : List.copyOf(queryFields);
            if (mapClue != null && queryFields.isEmpty()) queryFields = List.of(mapClue.field());
            answerFields = answerFields == null ? List.of() : List.copyOf(answerFields);
            connectionFields = connectionFields == null ? List.of() : List.copyOf(connectionFields);
            sharedValueFields = sharedValueFields == null ? List.of() : List.copyOf(sharedValueFields);
            hintField = hintField == null || hintField.isBlank() ? null : hintField.strip();
            if (moveMode == SixDegreesPaths.MoveMode.FREE) moveMode = null;
            promptLimits = promptLimits == null ? Map.of() : Map.copyOf(promptLimits);
        }

        public SixDegreesPaths.MoveMode connectionMoveMode() {
            return moveMode == null ? SixDegreesPaths.MoveMode.FREE : moveMode;
        }
    }

    public record SaveRequest(String domain, Definition quiz, Definition original) { }
    record NodeRequest(String domain, String name, List<String> path, String endNode, String guess, String trial) { }
    record NextNode(ConnectionGame.Step step, SixDegreesPaths.Position position, boolean shortest) { }
    public record Saved(Definition quiz, int count) { }
    record Trial(QuizGame game, String connectionRun) { }
    record DomainQuizzes(String domain, List<Definition> quizzes) { }
    public record Format(QuizMode mode, String label, int defaultSize, int min, Integer max) {
        static final List<Format> AVAILABLE = List.of(
                new Format(QuizMode.ABCD, "ABCD", 10, 1, null),
                new Format(QuizMode.LIST, "List", 10, 1, 50),
                new Format(QuizMode.ORDERING, "Ordering", 10, 1, null),
                new Format(QuizMode.PAIRS, "Pairing", 12, 2, 40),
                new Format(QuizMode.CATEGORIZE, "Categorize", 10, 1, 50),
                new Format(QuizMode.SIX_DEGREES, "Six Degrees", 10, 1, 50),
                new Format(QuizMode.CONNECTIVITY, "Connected? (Yes/No)", 10, 1, 50));

        @Override public String toString() { return label; }
    }

    private static final TypeReference<List<Definition>> DEFINITIONS = new TypeReference<>() { };
    private static final int RETAINED_RUNS = 256;
    private final DomainStorage storage;
    private final ViewableStore instances;
    private final Map<String, List<String>> classes;
    private final SourceRuntimeServices maps;
    private final ObjectMapper json = ViewableJson.mapper();
    private final Map<String, QuizMapClue.Run> mapRuns = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, DraftConnection> connectionRuns = new LinkedHashMap<>(16, 0.75f, true);
    private volatile ConnectionGraph lastConnectionGraph;

    private record ConnectionGraph(String domain, Definition definition, SixDegreesPaths.PlayGraph graph) { }
    private record DraftConnection(String domain, Definition quiz) { }

    /** Uses the already-open domain from QuizApp over the same store and generator as the web. */
    public static SavedQuizzes forDomain(DomainStorage storage, String name, DomainModel domain) {
        var store = new ViewableStore();
        var served = DomainModelSource.register(store, name, domain);
        var classes = QuizInputs.classes(domain).stream().map(QuizInputs.QuizClass::name)
                .filter(type -> served.contains(new ViewableStore.Address(name, type).toString())).toList();
        return new SavedQuizzes(storage, store, Map.of(name, classes));
    }

    public static List<Format> formats() { return Format.AVAILABLE; }

    public List<String> classes(String domain) { return classes.getOrDefault(domain, List.of()); }

    public List<QuizSort.Choice> sortFields(String domain, String type, Viewable sample) {
        return instances.renderer(new ViewableStore.Address(domain, type)).quizSortFields(sample);
    }

    public OrderingGame playOrdering(String domain, Definition quiz) throws Exception {
        if (quiz.mode() != QuizMode.ORDERING) throw new IllegalArgumentException("Choose an Ordering quiz.");
        return (OrderingGame) play(domain, quiz);
    }

    public List<QuizMapClue.Offer> mapOffers(String domain, String type, objectview.Viewable sample) throws Exception {
        if (sample == null) return List.of();
        var address = new ViewableStore.Address(domain, type);
        return instances.openMapInputs(address, sample, type).stream().map(QuizMapClue::offer)
                .filter(java.util.Objects::nonNull).toList();
    }

    SavedQuizzes(DomainStorage storage, ViewableStore instances, Map<String, List<String>> classes) {
        this(storage, instances, classes, MapViews.services(NaturalEarthData.in(storage),
                SettlementMapPoints.bundled(), new RegionMapCatalogue.Loader(storage)));
    }

    SavedQuizzes(DomainStorage storage, ViewableStore instances, Map<String, List<String>> classes,
            SourceRuntimeServices maps) {
        this.storage = storage;
        this.instances = instances;
        this.maps = maps;
        this.classes = new java.util.LinkedHashMap<>(classes);
    }

    Map<String, Object> setup() {
        var domains = classes.entrySet().stream().map(entry -> Map.of("name", entry.getKey(),
                "types", entry.getValue().stream()
                        .map(type -> new ViewableStore.Address(entry.getKey(), type).toString()).toList()))
                .toList();
        var moveModes = Stream.of(SixDegreesPaths.MoveMode.values())
                .map(mode -> Map.of("mode", mode.name(), "label", mode.toString())).toList();
        return Map.of("domains", domains, "formats", Format.AVAILABLE, "sixDegreesMoveModes", moveModes);
    }

    List<DomainQuizzes> catalogue() throws IOException {
        var domains = new ArrayList<DomainQuizzes>();
        for (String domain : classes.keySet()) {
            var definitions = definitions(domain);
            if (!definitions.isEmpty()) domains.add(new DomainQuizzes(domain, definitions));
        }
        return List.copyOf(domains);
    }

    Definition find(String domain, String name) throws IOException {
        if (!classes.containsKey(domain) || name == null) return null;
        return definitions(domain).stream().filter(quiz -> quiz.name().equals(name)).findFirst().orElse(null);
    }

    QuizGame play(String domain, Definition quiz) throws Exception {
        var maps = quiz.mapClue() == null ? null : new QuizMapClue.Run();
        var game = generate(domain, quiz, maps);
        if (maps != null) retainRun(mapRuns, maps.id(), maps);
        if (game instanceof ConnectionGame connection && connection.playGraph() != null) {
            lastConnectionGraph = new ConnectionGraph(domain, quiz, connection.playGraph());
        }
        return game;
    }

    Trial tryDraft(SaveRequest request) throws Exception {
        var quiz = requireDefinition(request);
        var game = play(request.domain(), quiz);
        String run = null;
        if (quiz.mode() == QuizMode.SIX_DEGREES) {
            run = UUID.randomUUID().toString();
            retainRun(connectionRuns, run, new DraftConnection(request.domain(), quiz));
        }
        return new Trial(game, run);
    }

    private static <T> void retainRun(Map<String, T> runs, String id, T run) {
        synchronized (runs) {
            runs.put(id, run);
            if (runs.size() > RETAINED_RUNS) runs.remove(runs.keySet().iterator().next());
        }
    }

    QuizMapClue.Drawing mapClue(String runId, int question) throws IOException {
        var run = mapRun(runId);
        return run == null ? null : run.drawing(question);
    }

    QuizMapClue.Layer mapLayer(String runId, int layer) throws IOException {
        var run = mapRun(runId);
        return run == null ? null : run.layer(layer);
    }

    private QuizMapClue.Run mapRun(String runId) {
        synchronized (mapRuns) {
            return mapRuns.get(runId);
        }
    }

    NextNode nextNode(NodeRequest request) throws Exception {
        if (request == null) throw new IllegalArgumentException("The current round is unavailable.");
        String domain = request.domain();
        Definition quiz;
        if (request.trial() != null) {
            DraftConnection draft;
            synchronized (connectionRuns) {
                draft = connectionRuns.get(request.trial());
            }
            if (draft == null) throw new IllegalArgumentException("This trial has expired. Start Try again.");
            domain = draft.domain();
            quiz = draft.quiz();
        } else {
            quiz = find(domain, request.name());
        }
        if (quiz == null || quiz.mode() != QuizMode.SIX_DEGREES) {
            throw new IllegalArgumentException("This Six Degrees quiz could not be found.");
        }
        var cached = lastConnectionGraph;
        if (cached == null || !cached.domain().equals(domain) || !cached.definition().equals(quiz)) {
            var address = new ViewableStore.Address(domain, quiz.className());
            var renderer = instances.renderer(address);
            cached = new ConnectionGraph(domain, quiz, SixDegreesPaths.playGraph(
                    instances.list(address), connectionRules(quiz), renderer::schema));
            lastConnectionGraph = cached;
        }
        var move = cached.graph().move(request.path(), request.endNode(), request.guess(), quiz.connectionMoveMode());
        return new NextNode(move.step() == null ? null : ConnectionGame.Step.of(move.step()),
                move.position(), move.shortest());
    }

    public static List<ConnectionRule> connectionRules(Definition quiz) {
        return Stream.concat(
                quiz.connectionFields().stream().map(field -> new ConnectionRule(FieldPath.parse(field), ConnectionRule.Kind.RELATION)),
                quiz.sharedValueFields().stream().map(field -> new ConnectionRule(FieldPath.parse(field), ConnectionRule.Kind.SHARED_VALUE)))
                .distinct().toList();
    }

    public Saved save(SaveRequest request) throws Exception {
        Definition quiz = requireDefinition(request);
        String domain = request.domain();
        if (quiz.name().isBlank() || quiz.name().length() > 120) {
            throw new IllegalArgumentException("Enter a quiz name between 1 and 120 characters.");
        }
        var game = generate(domain, quiz);
        return ProjectSaveGuard.exclusive(storage, () -> {
            var definitions = new ArrayList<>(definitions(domain));
            var original = request.original();
            int position = original == null ? -1 : definitions.indexOf(original);
            if (original != null && position < 0) {
                throw new IllegalArgumentException("The saved quiz changed after you opened it. Reload it to edit the current version.");
            }
            if (definitions.stream().anyMatch(existing -> !existing.equals(original)
                    && existing.name().equalsIgnoreCase(quiz.name()))) {
                throw new IllegalArgumentException("A quiz with that name already exists in this domain.");
            }
            if (position < 0) definitions.add(quiz);
            else definitions.set(position, quiz);
            writeDefinitions(domain, definitions);
            return new Saved(quiz, game.itemCount());
        });
    }

    private static Definition requireDefinition(SaveRequest request) {
        if (request == null || request.quiz() == null) throw new IllegalArgumentException("Enter a quiz definition.");
        return request.quiz();
    }

    boolean delete(String domain, String name) throws Exception {
        if (!classes.containsKey(domain) || name == null || name.isBlank()) return false;
        return ProjectSaveGuard.exclusive(storage, () -> {
            var definitions = new ArrayList<>(definitions(domain));
            if (!definitions.removeIf(quiz -> quiz.name().equals(name))) return false;
            writeDefinitions(domain, definitions);
            return true;
        });
    }

    QuizGame generate(String domain, Definition quiz) throws Exception {
        return generate(domain, quiz, null);
    }

    private QuizGame generate(String domain, Definition quiz, QuizMapClue.Run mapRun) throws Exception {
        var allowedClasses = classes.getOrDefault(domain, List.of());
        if (quiz.className() == null || !allowedClasses.contains(quiz.className())) {
            throw new IllegalArgumentException("Choose a quiz class from the selected domain.");
        }
        var format = Format.AVAILABLE.stream().filter(candidate -> candidate.mode() == quiz.mode())
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Choose a quiz type."));
        Integer maximum = format.max();
        if (quiz.size() < format.min() || maximum != null && quiz.size() > maximum) {
            throw new IllegalArgumentException(maximum == null ? "Enter a positive number of questions."
                    : "Choose between " + format.min() + " and " + maximum + " items.");
        }

        boolean usesConnections = quiz.mode().usesConnectionFields();
        boolean ordering = quiz.mode() == QuizMode.ORDERING;
        var sort = quiz.ordering();
        if (ordering) {
            if (sort == null) throw new IllegalArgumentException("Choose a Sort for Ordering.");
            if (sort.cardsPerRound() < 2) throw new IllegalArgumentException("Choose at least two cards per round.");
        } else if (sort != null) {
            throw new IllegalArgumentException("The sort and cards per round apply to Ordering.");
        }
        if (quiz.mode() != QuizMode.SIX_DEGREES && quiz.moveMode() != null) {
            throw new IllegalArgumentException("The move selection applies to Six Degrees.");
        }
        boolean categorize = quiz.mode() == QuizMode.CATEGORIZE;
        boolean blindMap = quiz.mapClue() != null;
        if (blindMap && quiz.mode() != QuizMode.ABCD && quiz.mode() != QuizMode.LIST) {
            throw new IllegalArgumentException("Choose ABCD or List for a blind map clue.");
        }
        var mapPath = blindMap ? FieldPath.parse(quiz.mapClue().field()) : null;
        if (blindMap && !quiz.queryFields().contains(quiz.mapClue().field())) {
            throw new IllegalArgumentException("Select the map in Query fields.");
        }
        var address = new ViewableStore.Address(domain, quiz.className());
        var root = quiz.group().isBlank() && !categorize ? null : instances.group(address, quiz.group());
        if (!quiz.group().isBlank() && root == null) {
            throw new IllegalArgumentException("The selected group is no longer available.");
        }
        var categoryPath = categorize ? FacetGroup.fieldPathOf(root).orElse(null) : null;
        var query = quiz.queryFields().stream().map(FieldPath::parse).distinct()
                .filter(path -> categoryPath == null || !path.startsWith(categoryPath)).toList();
        var answers = quiz.answerFields().stream().map(FieldPath::parse).distinct().toList();
        var connections = connectionRules(quiz);
        var connectionPaths = connections.stream().map(ConnectionRule::field).distinct().toList();
        var responseFields = usesConnections ? connectionPaths : categorize
                ? (categoryPath == null ? List.<FieldPath>of() : List.of(categoryPath)) : answers;
        var used = Stream.concat(query.stream(), responseFields.stream()).distinct().toList();
        var hintPath = quiz.hintField() == null ? null : FieldPath.parse(quiz.hintField());
        if (QuizHints.overlaps(hintPath, used)) {
            throw new IllegalArgumentException("Choose a hint field that is separate from the question, answer and connection fields.");
        }
        HintField hint = hintPath == null ? null : new HintField(hintPath, used, quiz.hideQueryLinks());
        if (usesConnections) {
            if (query.isEmpty() || connections.isEmpty()) {
                throw new IllegalArgumentException("Select at least one card field and one connection field.");
            }
            if (connectionPaths.size() != connections.size()) {
                throw new IllegalArgumentException("Choose one connection rule per field.");
            }
            if (query.stream().anyMatch(card -> connectionPaths.stream().anyMatch(card::startsWith))) {
                throw new IllegalArgumentException("Keep the connection fields off the cards so they stay hidden until reveal.");
            }
        } else if (ordering) {
            if (query.isEmpty()) throw new IllegalArgumentException("Choose at least one card field.");
            if (!answers.isEmpty() || hint != null || !quiz.promptLimits().isEmpty()) {
                throw new IllegalArgumentException("Ordering reveals the sort values. Use Card fields to choose the clues.");
            }
            if (sort.sort().stream().anyMatch(term -> query.stream().anyMatch(path -> QuizSort.overlaps(term.field(), path)))) {
                throw new IllegalArgumentException("Keep the sort fields off the cards so their values stay hidden until Check.");
            }
        } else if (categorize) {
            if (query.isEmpty()) throw new IllegalArgumentException("Choose a query field besides the category field.");
        } else {
            if ((!blindMap && query.isEmpty()) || answers.isEmpty()) {
                throw new IllegalArgumentException("Select at least one query field and one answer field.");
            }
            String overlap = QuizInputs.disjointFieldProblem(query, answers);
            if (overlap != null) throw new IllegalArgumentException(overlap);
        }

        var values = instances.list(address);
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("This quiz class has no saved instances.");
        }
        var sample = values.iterator().next();
        var renderer = instances.renderer(address);
        var promptPaths = QuizInputs.withoutCoveredParents(query.stream().map(FieldPath::dotted).toList());
        for (var limit : quiz.promptLimits().entrySet()) {
            if (usesConnections || !promptPaths.contains(limit.getKey())
                    || !renderer.quizCollectionPath(sample, FieldPath.parse(limit.getKey()))) {
                throw new IllegalArgumentException("Choose a selected query collection to limit.");
            }
            if (limit.getValue() < 1) {
                throw new IllegalArgumentException("Enter a positive maximum number of items.");
            }
        }
        var selected = categorize ? query : used;
        for (var field : Stream.concat(selected.stream(), Stream.ofNullable(hintPath)).toList()) {
            if (field.equals(mapPath)) continue;
            boolean known = field.size() > 0 && renderer.selectableFields(sample, field.parent().dotted()).stream()
                    .anyMatch(ref -> ref.name().equals(field.leaf()));
            if (!known) {
                throw new IllegalArgumentException("The selected class no longer offers the field “" + field.dotted() + "”.");
            }
        }
        if (ordering) {
            var scope = candidateScope(quiz.topN(), instances.members(address, quiz.group()), sample, renderer);
            return OrderingGame.generate(renderer, address, sample, scope, quiz, promptPaths);
        }
        if (usesConnections) {
            for (var rule : connections) {
                var fields = renderer.selectableFields(sample, rule.field().parent().dotted());
                if (fields.stream().noneMatch(field -> field.name().equals(rule.field().leaf())
                        && rule.kind().supports(field))) {
                    throw new IllegalArgumentException(rule.kind() == ConnectionRule.Kind.RELATION
                            ? "Choose reference fields for direct links."
                            : "Choose fields with comparable values for shared-value connections.");
                }
            }
            boolean yesNo = quiz.mode() == QuizMode.CONNECTIVITY;
            var scope = candidateScope(quiz.topN(), instances.members(address, quiz.group()), sample, renderer);
            var game = ConnectionGame.generate(renderer, address, values, scope,
                    query, connections, quiz.size(), yesNo, hint, quiz.hideQueryLinks(), quiz.connectionMoveMode());
            if (game.itemCount() == 0) {
                throw new IllegalArgumentException(yesNo
                        ? "At least two cards in the selected group need a value in the chosen card fields."
                        : SixDegreesPaths.noRounds());
            }
            return game;
        }
        QuizGame game;
        if (categorize) {
            var categories = QuizCategories.of(root, values.size());
            if (categories.size() < 2) throw new IllegalArgumentException(QuizCategories.NEEDS_SUBGROUPS);
            if (quiz.topN() != null) {
                var candidates = categories.stream().flatMap(category -> category.members().stream()).distinct().toList();
                categories = QuizCategories.retainMembers(categories, candidateScope(quiz.topN(), candidates, sample, renderer));
                if (categories.size() < 2) {
                    throw new IllegalArgumentException("The Top N must include members of at least two subgroups. Increase Top N or choose a different group.");
                }
            }
            game = CategoryQuizGenerator.generate(renderer, address, categories, query, quiz.size(), hint,
                    quiz.hideQueryLinks(), quiz.promptLimits());
        } else {
            var scope = candidateScope(quiz.topN(), instances.members(address, quiz.group()), sample, renderer);
            var queryFields = query.stream().map(FieldPath::dotted).toList();
            var answerFields = answers.stream().map(FieldPath::dotted).toList();
            if (quiz.mode() == QuizMode.PAIRS) {
                game = PairingGenerator.generate(instances, address, scope, queryFields, answerFields, quiz.size(),
                        hint, quiz.hideQueryLinks(), quiz.hideAnswerLinks(), quiz.promptLimits());
            } else {
                var clue = blindMap ? QuizMapClue.prepare(instances, address, sample, quiz.mapClue(), maps) : null;
                game = QuizGenerator.generate(instances, address, scope, queryFields, answerFields, quiz.size(), hint,
                        quiz.mode() == QuizMode.LIST, quiz.hideQueryLinks(), quiz.hideAnswerLinks(), clue, mapRun,
                        quiz.promptLimits());
            }
        }
        if (game.itemCount() == 0) {
            throw new IllegalArgumentException(quiz.topN() == null
                    ? "These settings produce no playable items. Choose different fields or a larger group."
                    : "The top " + quiz.topN().limit() + " cards produce no playable items. Increase Top N or choose different fields.");
        }
        return game;
    }

    private static Collection<Viewable> candidateScope(QuizTopN top, Collection<Viewable> group,
            Viewable sample, ViewableJson renderer) {
        if (top == null) return group;
        if (top.limit() < 1) throw new IllegalArgumentException("Enter a positive Top N.");
        var terms = renderer.quizSort(sample, top.sort(), "Top N");
        var ranked = OrderingQuizGenerator.rank(group, terms, EqualValuePolicy.STABLE_BY_ID)
                .items().stream().limit(top.limit()).map(OrderingQuizGenerator.Ranked::viewable).toList();
        if (ranked.isEmpty()) {
            throw new IllegalArgumentException("The selected group has no cards with values for all Top N sort fields.");
        }
        return ranked;
    }

    private Path file(String domain) { return storage.directory(domain).toPath().resolve("quizzes.json"); }

    private void writeDefinitions(String domain, List<Definition> definitions) throws IOException {
        Path file = file(domain);
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "quizzes-", ".tmp");
        try {
            json.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), definitions);
            DomainStorage.replaceAtomically(temporary.toFile(), file.toFile());
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public List<Definition> definitions(String domain) throws IOException {
        if (!classes.containsKey(domain)) return List.of();
        Path file = file(domain);
        return Files.exists(file) ? json.readValue(file.toFile(), DEFINITIONS) : List.of();
    }
}

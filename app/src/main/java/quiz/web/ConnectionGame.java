package quiz.web;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import objectview.Viewable;
import objectview.field.FieldPath;
import quiz.QuizInputs;
import quiz.graph.ConnectionRule;
import quiz.graph.SixDegreesPaths;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.stream.Stream;

/** The shared shortest paths projected to ordinary web quiz cards. */
record ConnectionGame(List<Round> rounds,
                      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<SixDegreesPaths.Choice> nodeChoices,
                      @JsonIgnore SixDegreesPaths.PlayGraph playGraph) implements QuizGame {
    record Round(List<ViewableView.Field> start, List<ViewableView.Field> end, List<Step> steps,
                 ViewableView.Field startHint, ViewableView.Field endHint, String startNode, String endNode,
                 @JsonInclude(JsonInclude.Include.NON_NULL) SixDegreesPaths.Position position) { }
    record Step(String from, String to, String relationship, boolean forward, boolean undirected,
                @JsonInclude(JsonInclude.Include.NON_EMPTY) List<SixDegreesPaths.Reason> additionalReasons,
                String fromNode, String toNode) {
        static Step of(SixDegreesPaths.Step step) {
            var first = step.reasons().getFirst();
            return new Step(step.from().getDisplayName(), step.to().getDisplayName(),
                    first.relationship(), first.forward(), first.undirected(),
                    step.reasons().subList(1, step.reasons().size()),
                    SixDegreesPaths.nodeKey(step.from()), SixDegreesPaths.nodeKey(step.to()));
        }
    }

    static ConnectionGame generate(ViewableJson renderer, ViewableStore.Address address,
            Collection<Viewable> loaded, Collection<Viewable> scope, List<FieldPath> cards,
            List<ConnectionRule> connections, int count, boolean yesNo, HintField hint, boolean hideQueryLinks,
            SixDegreesPaths.MoveMode moveMode) {
        var fields = QuizInputs.withoutCoveredParents(cards.stream().map(FieldPath::dotted).toList());
        var cardPaths = fields.stream().map(FieldPath::parse).toList();
        var random = new Random();
        var playable = yesNo ? null : SixDegreesPaths.game(loaded, scope, connections, renderer::schema,
                ignored -> cardPaths, count, random);
        var rounds = playable == null
                ? SixDegreesPaths.connectivityRounds(loaded, scope, connections, renderer::schema,
                        ignored -> cardPaths, count, random)
                : playable.rounds();
        var prompts = new IdentityHashMap<Viewable, List<ViewableView.Field>>();
        return new ConnectionGame(rounds.stream().map(round -> new Round(
                prompts.computeIfAbsent(round.start(), value -> prompt(renderer, address, fields, value, hideQueryLinks)),
                prompts.computeIfAbsent(round.end(), value -> prompt(renderer, address, fields, value, hideQueryLinks)),
                round.steps().stream().map(Step::of).toList(),
                hint == null ? null : hint.render(renderer, address.toString(), round.start()),
                hint == null ? null : hint.render(renderer, address.toString(), round.end()),
                SixDegreesPaths.nodeKey(round.start()), SixDegreesPaths.nodeKey(round.end()),
                playable == null || moveMode == SixDegreesPaths.MoveMode.FREE ? null
                        : playable.playGraph().position(List.of(SixDegreesPaths.nodeKey(round.start())),
                                SixDegreesPaths.nodeKey(round.end()), moveMode))).toList(),
                !yesNo && moveMode == SixDegreesPaths.MoveMode.FREE ? SixDegreesPaths.choices(loaded) : List.of(),
                playable == null ? null : playable.playGraph());
    }

    private static List<ViewableView.Field> prompt(ViewableJson renderer, ViewableStore.Address address,
            List<String> fields, Viewable value, boolean hideQueryLinks) {
        return fields.stream().map(field -> {
            var rendered = renderer.servedField(value, field, hideQueryLinks);
            return rendered == null ? null : QuizGenerator.blurredIfNeeded(address.toString(), value, field, rendered);
        }).filter(Objects::nonNull).toList();
    }

    @Override public int itemCount() { return rounds.size(); }
    @Override public Stream<ViewableView.Field> promptFields() {
        return rounds.stream().flatMap(round -> Stream.concat(round.start().stream(), round.end().stream()));
    }
}

package quiz.web;

import objectview.Viewable;
import objectview.field.FieldPath;
import quiz.graph.SixDegreesPaths;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.stream.Stream;

/** The shared shortest paths projected to ordinary web quiz cards. */
record ConnectionGame(List<Round> rounds) implements QuizGame {
    record Round(List<ViewableView.Field> start, List<ViewableView.Field> end, List<Step> steps,
                 ViewableView.Field startHint, ViewableView.Field endHint) { }
    record Step(String from, String to, String relationship, boolean forward) { }

    static ConnectionGame generate(ViewableJson renderer, ViewableStore.Address address,
            Collection<Viewable> loaded, Collection<Viewable> scope, List<FieldPath> cards,
            List<FieldPath> connections, int count, boolean yesNo, HintField hint, boolean hideQueryLinks) {
        var fields = QuizGenerator.withoutCoveredParents(cards.stream().map(FieldPath::dotted).toList());
        var cardPaths = fields.stream().map(FieldPath::parse).toList();
        var random = new Random();
        var rounds = yesNo
                ? SixDegreesPaths.connectivityRounds(loaded, scope, connections, renderer::schema,
                        ignored -> cardPaths, count, random)
                : SixDegreesPaths.rounds(loaded, scope, connections, renderer::schema,
                        ignored -> cardPaths, count, random);
        var prompts = new IdentityHashMap<Viewable, List<ViewableView.Field>>();
        return new ConnectionGame(rounds.stream().map(round -> new Round(
                prompts.computeIfAbsent(round.start(), value -> prompt(renderer, address, fields, value, hideQueryLinks)),
                prompts.computeIfAbsent(round.end(), value -> prompt(renderer, address, fields, value, hideQueryLinks)),
                round.steps().stream().map(step -> new Step(step.from().getDisplayName(),
                        step.to().getDisplayName(), step.relationship(), step.forward())).toList(),
                hint == null ? null : hint.render(renderer, address.toString(), round.start()),
                hint == null ? null : hint.render(renderer, address.toString(), round.end()))).toList());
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

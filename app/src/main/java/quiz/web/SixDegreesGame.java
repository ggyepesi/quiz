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
record SixDegreesGame(List<Round> rounds) implements QuizGame {
    record Round(List<ViewableView.Field> start, List<ViewableView.Field> end, List<Step> steps) { }
    record Step(String from, String to, String relationship, boolean forward) { }

    static SixDegreesGame generate(ViewableJson renderer, ViewableStore.Address address,
            Collection<Viewable> loaded, Collection<Viewable> scope, List<FieldPath> cards,
            List<FieldPath> connections, int count) {
        var fields = QuizGenerator.withoutCoveredParents(cards.stream().map(FieldPath::dotted).toList());
        var prompts = new IdentityHashMap<Viewable, List<ViewableView.Field>>();
        var rounds = SixDegreesPaths.rounds(loaded, scope, connections, renderer::schema, value -> {
            var card = fields.stream().map(field -> {
                var rendered = renderer.servedField(value, field);
                return rendered == null ? null : QuizGenerator.blurredIfNeeded(address.toString(), value, field, rendered);
            }).filter(Objects::nonNull).toList();
            if (card.isEmpty()) return false;
            prompts.put(value, card);
            return true;
        }, count, new Random());
        return new SixDegreesGame(rounds.stream().map(round -> new Round(
                prompts.get(round.start()), prompts.get(round.end()),
                round.steps().stream().map(step -> new Step(step.from().getDisplayName(),
                        step.to().getDisplayName(), step.relationship(), step.forward())).toList())).toList());
    }

    @Override public int itemCount() { return rounds.size(); }
    @Override public Stream<ViewableView.Field> promptFields() {
        return rounds.stream().flatMap(round -> Stream.concat(round.start().stream(), round.end().stream()));
    }
}

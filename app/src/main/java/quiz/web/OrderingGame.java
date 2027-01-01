package quiz.web;

import com.fasterxml.jackson.annotation.JsonIgnore;
import objectview.Viewable;
import quiz.ordering.EqualValuePolicy;
import quiz.ordering.OrderingQuizGenerator;
import quiz.ordering.SortDirection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** The same shuffled cards, sort values, and equivalence ranks for both players. */
public record OrderingGame(List<Criterion> sort, List<List<Item>> rounds) implements QuizGame {
    public record Criterion(String label, SortDirection direction) { }

    public record Item(String id, List<ViewableView.Field> prompts, int rank, List<String> sortValues,
                       @JsonIgnore Viewable viewable) { }

    @Override public int itemCount() { return rounds.size(); }

    @Override public Stream<ViewableView.Field> promptFields() {
        return rounds.stream().flatMap(List::stream).flatMap(item -> item.prompts().stream());
    }

    public static boolean inOrder(List<Item> items) {
        for (int i = 1; i < items.size(); i++) {
            if (items.get(i - 1).rank() > items.get(i).rank()) return false;
        }
        return true;
    }

    static OrderingGame generate(ViewableJson renderer, ViewableStore.Address address, Viewable sample,
                                 Collection<Viewable> candidates, SavedQuizzes.Definition quiz,
                                 List<String> paths) {
        var settings = quiz.ordering();
        var terms = renderer.quizSort(sample, settings.sort(), "Ordering");
        var choices = renderer.quizSortFields(sample);
        var criteria = new ArrayList<Criterion>();
        for (var field : settings.sort()) {
            var choice = choices.stream().filter(option -> option.field().equals(field.field())).findFirst()
                    .orElseThrow();
            criteria.add(new Criterion(choice.label(), field.direction()));
        }
        var deck = new ArrayList<>(OrderingQuizGenerator.rank(candidates, terms, EqualValuePolicy.EQUIVALENT).items());
        Collections.shuffle(deck);
        var prompt = QuizPrompt.of(renderer, sample, paths, List.of(), Map.of(), quiz.hideQueryLinks(), null);
        var rounds = new ArrayList<List<Item>>();
        var round = new ArrayList<Item>();
        for (var card : deck) {
            var display = prompt.render(renderer, address.toString(), card.viewable());
            if (display == null || display.fields().isEmpty()) continue;
            round.add(new Item(card.viewable().getIdentifier(), display.fields(), card.rank(), card.labels(), card.viewable()));
            if (round.size() == settings.cardsPerRound()) {
                if (inOrder(round) && round.getFirst().rank() < round.getLast().rank()) {
                    Collections.swap(round, 0, round.size() - 1);
                }
                rounds.add(List.copyOf(round));
                if (rounds.size() == quiz.size()) break;
                round.clear();
            }
        }
        if (rounds.isEmpty()) throw new IllegalArgumentException("Ordering needs " + settings.cardsPerRound()
                + " cards with the chosen clues and sort values. Choose fewer cards per round or a larger pool.");
        return new OrderingGame(List.copyOf(criteria), List.copyOf(rounds));
    }
}

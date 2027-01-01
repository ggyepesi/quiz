package quiz.ordering;

import objectview.viewconfig.ViewConfig;
import objectview.Viewable;
import quiz.web.ViewableJson;
import quiz.web.ViewableView;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Converts Viewables into an ordered deck. It contains no round/session state.
 * Missing order values and entity-local data errors are reported separately so
 * one malformed entity does not prevent the remaining deck from being used.
 */
public final class OrderingQuizGenerator {
    private OrderingQuizGenerator() {}

    public static GenerationResult generate(
            Collection<? extends Viewable> source,
            OrderingQuizConfig config) {
        var deck = rank(source, List.of(new Term(config.orderKey(), config.direction())), config.equalValuePolicy());
        var items = deck.items().stream().map(item -> new Item(item.viewable().getIdentifier(),
                render(item.viewable(), config.promptView()), render(item.viewable(), config.answerView()),
                item.labels().getFirst())).toList();
        return new GenerationResult(items, deck.missing(), deck.invalidItems());
    }

    public record Term(OrderKey key, SortDirection direction, quiz.data.ViewableKeyExtractor extractor) {
        public Term(OrderKey key, SortDirection direction) {
            this(key, direction, null);
        }

        OrderValue value(Viewable item) {
            return extractor == null ? key.extract(item) : key.extract(item, extractor);
        }
    }
    public record Ranked(Viewable viewable, int rank, List<String> labels) { }
    public record RankedDeck(List<Ranked> items, int missing, List<InvalidItem> invalidItems) { }
    private record Candidate(Viewable viewable, List<OrderValue> values) { }

    /** One comparison for both quiz entry points. Equal sort tuples share a rank. */
    public static RankedDeck rank(Collection<? extends Viewable> source, List<Term> sort,
                                  EqualValuePolicy equality) {
        List<Candidate> ordered = new ArrayList<>();
        List<InvalidItem> invalidItems = new ArrayList<>();
        int missing = 0;
        for (Viewable q : source) {
            try {
                var values = sort.stream().map(term -> term.value(q)).toList();
                if (values.stream().anyMatch(java.util.Objects::isNull)) missing++;
                else ordered.add(new Candidate(q, values));
            } catch (IllegalArgumentException e) {
                invalidItems.add(new InvalidItem(
                        q == null ? null : q.getIdentifier(),
                        q == null ? null : q.getDisplayName(),
                        messageOf(e)));
            }
        }
        Comparator<Candidate> comparator = (a, b) -> {
            for (int i = 0; i < sort.size(); i++) {
                int comparison = sort.get(i).direction().apply(a.values().get(i).compareTo(b.values().get(i)));
                if (comparison != 0) return comparison;
            }
            return 0;
        };
        if (equality == EqualValuePolicy.STABLE_BY_ID) {
            comparator = comparator.thenComparing(item -> item.viewable().getIdentifier(),
                    Comparator.nullsLast(String::compareTo)).thenComparing(item -> item.viewable().typeName());
        }
        ordered.sort(comparator);

        var ranked = new ArrayList<Ranked>(ordered.size());
        Candidate previous = null;
        int rank = 0;
        for (Candidate item : ordered) {
            if (previous == null || comparator.compare(previous, item) != 0) rank++;
            ranked.add(new Ranked(item.viewable(), rank, item.values().stream().map(OrderValue::label).toList()));
            previous = item;
        }
        return new RankedDeck(List.copyOf(ranked), missing, List.copyOf(invalidItems));
    }

    private static List<ViewableView.Field> render(Viewable q, ViewConfig config) {
        List<ViewableView.Field> fields = new ArrayList<>();
        for (String name : config.getFields().keySet()) {
            ViewableView.Field field = ViewableJson.fieldOf(q, name);
            if (field != null) {
                fields.add(field);
            }
        }
        return List.copyOf(fields);
    }

    private static String messageOf(IllegalArgumentException exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank()
                ? exception.getClass().getSimpleName() : message;
    }

    /**
     * Diagnostic details remain a server-side generation concern. The public
     * stateless view exposes only the invalid count, except when no usable item
     * exists and the server includes one example in its error response.
     */
    public record InvalidItem(String id, String name, String message) {}

    public record GenerationResult(
            List<Item> items,
            int missing,
            List<InvalidItem> invalidItems) {

        public GenerationResult {
            items = List.copyOf(items);
            invalidItems = List.copyOf(invalidItems);
            if (missing < 0) {
                throw new IllegalArgumentException("Missing count cannot be negative");
            }
        }

        public int matched() {
            return items.size();
        }

        public int invalid() {
            return invalidItems.size();
        }
    }

    /**
     * {@code id} is transport identity, while all visible identity and detail
     * content comes from the prompt/answer ViewConfigs. {@code orderLabel} is
     * intentionally present in this single-player contract; an authoritative
     * multiplayer session view must withhold it until reveal.
     */
    public record Item(
            String id,
            List<ViewableView.Field> prompt,
            List<ViewableView.Field> answer,
            String orderLabel) {}
}

package quiz.web;

import objectview.Viewable;
import quiz.QuizHints;
import quiz.data.FixedChoiceOptions;
import quiz.ocr.QuizImageBlurrer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Builds an ABCD or List {@link Quiz} from a dataset: each question shows
 * the {@code promptFields} of one Viewable (e.g. its logo, or name + group)
 * and asks for the combination of its {@code answerFields}, with distractors
 * drawn from other items or from the entire answer pool.
 */
public final class QuizGenerator {

    private static final Random R = new Random();
    private static final int OPTIONS = 4;
    private static final String JOIN = " · ";

    private QuizGenerator() {}

    public static Quiz generate(
            ViewableStore store,
            ViewableStore.Address address,
            String group,
            List<String> promptFields,
            List<String> answerFields,
            int n) throws Exception {
        return generate(store, address, group, promptFields, answerFields, n, null, false, false, false);
    }

    static Quiz generate(ViewableStore store, ViewableStore.Address address, String group,
            List<String> promptFields, List<String> answerFields, int n, HintField hint,
            boolean allOptions, boolean hideQueryLinks, boolean hideAnswerLinks) throws Exception {
        return generate(store, address, group, promptFields, answerFields, n, hint,
                allOptions, hideQueryLinks, hideAnswerLinks, null, null);
    }

    static Quiz generate(ViewableStore store, ViewableStore.Address address, String group,
            List<String> promptFields, List<String> answerFields, int n, HintField hint,
            boolean allOptions, boolean hideQueryLinks, boolean hideAnswerLinks,
            QuizMapClue.Prepared map, QuizMapClue.Run maps)
            throws Exception {

        String type = address.toString();

        // A bare collection/ref path (e.g. "stars") defaults to showing its
        // members' names; once a child path under it is also selected (e.g.
        // "stars.Name"), the child specifies what to show and the bare parent is
        // redundant — it duplicated the names (the "appears twice, under stars
        // AND under name" bug). Drop any path that has a strict descendant in
        // the same list.
        promptFields = withoutCoveredParents(promptFields);
        answerFields = withoutCoveredParents(answerFields);

        Collection<Viewable> all = store.members(address, group);
        var renderer = store.renderer(address);
        var mapField = map == null ? null : map.selection().field();
        String prompt = map == null ? fieldLabels(renderer, all, promptFields)
                : promptFields.stream().map(field -> field.equals(mapField) ? "Blind map"
                        : fieldLabels(renderer, all, List.of(field))).collect(java.util.stream.Collectors.joining(", "));
        String ask = fieldLabels(renderer, all, answerFields);
        if (all == null || (map == null && promptFields.isEmpty()) || answerFields.isEmpty()) {
            return new Quiz(type, prompt, ask, List.of());
        }

        // exclude = this entity's own answer value(s); a distractor must not be
        // one of them. For a collection answer field (e.g. sharesBorderWith) the
        // question asks about ONE member, and the other members are excluded
        // from the distractor pool so they aren't offered as wrong answers.
        record Prompt(List<ViewableView.Field> fields, String mapArgument, int mapIndex) { }
        record Entry(Prompt prompt, String answer, Set<String> exclude, ViewableView.Field clue) { }

        // A single answer field can be image-valued -> render options as
        // pictures; and if it's a collection, we quiz one member at a time.
        boolean singleAnswer = answerFields.size() == 1;
        String soleField = singleAnswer ? answerFields.get(0) : null;

        List<Entry> entries = new ArrayList<>();
        LinkedHashSet<String> answerPool = new LinkedHashSet<>();
        // answer identity -> its image URL list (single image => 1 element;
        // a collection => the whole set, rendered as a carousel).
        java.util.Map<String, List<String>> answerImages = new java.util.HashMap<>();
        java.util.Map<String, List<ViewableView.Field>> renderedAnswers = new java.util.HashMap<>();

        // All selected paths (prompt + answer) — used to decide whether a
        // collection's member names are being revealed.
        Set<String> selected = new java.util.HashSet<>(promptFields);
        selected.addAll(answerFields);

        for (Viewable q : all) {
            List<ViewableView.Field> prompts = new ArrayList<>();
            int mapIndex = 0;
            for (String pf : promptFields) {
                if (pf.equals(mapField)) {
                    mapIndex = prompts.size();
                    continue;
                }
                ViewableView.Field fv = imageField(renderer, type, q, pf, selected, hideQueryLinks);
                if (fv != null) {
                    prompts.add(fv);
                }
            }
            String mapArgument = map == null ? null : map.argument(q);
            if (map == null ? prompts.isEmpty() : mapArgument == null) continue;
            var questionPrompt = new Prompt(prompts, mapArgument, mapIndex);

            String answer;
            Set<String> exclude;

            // An image-valued answer field renders options as pictures; the
            // whole value (a single chart, or a set of charts) is one option.
            List<String> imgs = singleAnswer
                    ? imageUrls(imageField(renderer, type, q, soleField, selected, hideAnswerLinks))
                    : List.of();

            if (singleAnswer && !imgs.isEmpty()) {
                answer = renderer.servedStringValue(q, soleField); // hidden identity
                if (answer == null || answer.isBlank()) {
                    continue;
                }
                exclude = Set.of(answer);
                answerPool.add(answer);
                answerImages.putIfAbsent(answer, imgs);
            } else if (singleAnswer) {
                // A (text) collection: quiz ONE member, excluding the rest from
                // the distractor pool.
                LinkedHashSet<String> members =
                        new LinkedHashSet<>(renderer.servedStringValues(q, soleField));
                if (members.isEmpty()) {
                    continue;
                }
                List<String> ml = new ArrayList<>(members);
                answer = ml.get(R.nextInt(ml.size()));
                exclude = members;
                answerPool.addAll(members);
            } else {
                List<String> answerParts = new ArrayList<>();
                for (String af : answerFields) {
                    String s = renderer.servedStringValue(q, af);
                    if (s != null) {
                        answerParts.add(s);
                    }
                }
                if (answerParts.isEmpty()) {
                    continue;
                }
                answer = String.join(JOIN, answerParts);
                exclude = Set.of(answer);
                answerPool.add(answer);
            }

            if (imgs.isEmpty() && !renderedAnswers.containsKey(answer)) {
                var presentation = answerPresentation(renderer, type, q, answerFields, answer, hideAnswerLinks);
                if (presentation != null) renderedAnswers.put(answer, presentation);
            }
            entries.add(new Entry(questionPrompt, answer, exclude, hint == null ? null : hint.render(renderer, type, q)));
        }

        var alternatives = new java.util.HashMap<Prompt, List<Entry>>();
        for (Entry entry : entries) alternatives.computeIfAbsent(entry.prompt(), ignored -> new ArrayList<>()).add(entry);

        List<String> pool = new ArrayList<>(answerPool);
        Collections.shuffle(entries, R);

        List<Quiz.Question> questions = new ArrayList<>();

        boolean hasImages = !answerImages.isEmpty();
        var asked = new java.util.HashSet<Prompt>();

        for (int i = 0; i < entries.size() && questions.size() < n; i++) {
            Entry e = entries.get(i);
            if (!asked.add(e.prompt())) continue;
            var matching = alternatives.get(e.prompt());
            Set<String> correct = new LinkedHashSet<>();
            matching.forEach(entry -> correct.addAll(entry.exclude()));
            QuizHints.Clue<ViewableView.Field> clue = null;
            if (hint != null) {
                if (e.clue() == null) {
                    e = matching.stream().filter(entry -> entry.clue() != null).findFirst().orElse(e);
                }
                // The example must still describe the answer offered for this round.
                var candidates = java.util.stream.Stream.concat(java.util.stream.Stream.of(e.clue()),
                        matching.stream().map(Entry::clue));
                clue = QuizHints.choose(candidates.iterator(), java.util.function.Function.identity());
            }
            var display = new ArrayList<>(e.prompt().fields());
            if (maps != null) display.add(e.prompt().mapIndex(), map.clue(maps, e.prompt().mapArgument()));
            if (allOptions) {
                questions.add(new Quiz.Question(display, null, e.answer(), null, clue, List.copyOf(correct), null));
                continue;
            }
            List<String> opts = FixedChoiceOptions.choose(
                    List.of(e.answer()), correct, pool, OPTIONS, R);
            List<List<String>> optImages = null;
            if (hasImages) {
                optImages = new ArrayList<>(opts.size());
                for (String o : opts) {
                    optImages.add(answerImages.get(o)); // null for a few is fine
                }
            }
            var optionFields = opts.stream().anyMatch(renderedAnswers::containsKey)
                    ? opts.stream().map(renderedAnswers::get).toList() : null;
            questions.add(new Quiz.Question(display, opts, e.answer(), optImages, clue, null, optionFields));
        }

        var choices = allOptions ? pool.stream().sorted(String.CASE_INSENSITIVE_ORDER).map(value ->
                new Quiz.Choice(value, value, answerImages.get(value), renderedAnswers.get(value))).toList() : null;
        return new Quiz(type, prompt, ask, questions, choices);
    }

    static List<ViewableView.Field> answerPresentation(ViewableJson renderer, String type, Viewable owner,
            List<String> paths, String answer, boolean hideInstanceLinks) {
        Set<String> selected = Set.copyOf(paths);
        var fields = paths.stream().map(path -> imageField(renderer, type, owner, path, selected, hideInstanceLinks))
                .filter(java.util.Objects::nonNull).toList();
        if (fields.stream().noneMatch(field -> switch (field.kind()) {
            case "image", "images", "linked-text", "link" -> true;
            default -> false;
        })) return null;
        // A single collection is quizzed one member at a time. Do not render
        // the whole collection as the label of one of its text choices.
        if (paths.size() == 1 && "linked-text".equals(fields.getFirst().kind())
                && !answer.equals(fields.getFirst().value())) return null;
        return fields;
    }

    // The (possibly blurred) image field for a prompt/answer path, or the plain
    // field for a non-image. A nested collection image strip is blurred per
    // member unless the sibling display field is also selected (so it doesn't reveal
    // the answer); a top-level image uses the name-blur endpoint as before.
    private static ViewableView.Field imageField(
            ViewableJson renderer, String type, Viewable q, String field, Set<String> selected, boolean hideInstanceLinks) {
        ViewableView.Field fv = renderer.servedField(q, field, hideInstanceLinks);
        if (fv == null) {
            return null;
        }
        boolean image = "image".equals(fv.kind()) || "images".equals(fv.kind());
        if (!image) {
            return fv;
        }
        if (field.indexOf('.') > 0) {
            if (!selected.contains(siblingNamePath(field))) {
                ViewableView.Field blurred = ViewableJson.blurredImageStrip(q, field);
                if (blurred != null) {
                    return blurred;
                }
            }
            return fv; // nested, name revealed -> direct images
        }
        return blurredIfNeeded(type, q, field, fv);
    }

    // The image URLs of an image field: [url] for a single, all values for a
    // strip, empty for a non-image.
    private static List<String> imageUrls(ViewableView.Field fv) {
        if (fv == null) {
            return List.of();
        }
        if ("image".equals(fv.kind()) && fv.url() != null) {
            return List.of(fv.url());
        }
        if ("images".equals(fv.kind()) && fv.values() != null) {
            return fv.values();
        }
        return List.of();
    }

    static String fieldLabels(ViewableJson renderer, Collection<Viewable> instances, List<String> fields) {
        Viewable sample = instances == null || instances.isEmpty() ? null : instances.iterator().next();
        return fields.stream().map(field -> renderer.quizFieldLabel(sample, field))
                .collect(java.util.stream.Collectors.joining(", "));
    }

    // Drops a path that is a strict prefix of another selected path: "stars" is
    // dropped when "stars.name" (or "stars.apparentMagnitude") is also present,
    // since the child paths now define what to show for that field. Preserves
    // order and keeps standalone paths untouched.
    static List<String> withoutCoveredParents(List<String> fields) {
        if (fields == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String f : fields) {
            boolean covered = false;
            for (String other : fields) {
                if (!other.equals(f) && other.startsWith(f + ".")) {
                    covered = true;
                    break;
                }
            }
            if (!covered) {
                out.add(f);
            }
        }
        return out;
    }

    // For a nested field path, the sibling display path under the same parent.
    private static String siblingNamePath(String path) {
        int i = path.lastIndexOf('.');
        return (i < 0 ? "" : path.substring(0, i + 1))
                + objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
    }

    // For datasets whose image embeds the answer (e.g. a constellation chart
    // labelled with its name), point the prompt at the name-blurring endpoint.
    static ViewableView.Field blurredIfNeeded(
            String type, Viewable q, String field, ViewableView.Field fv) {
        // Route through the blur endpoint when this entity actually has
        // something to hide: a hand mask, or it's a runtime-OCR type. Only for
        // a top-level image of this entity — the blur OCRs *this* entity's name,
        // which is meaningless for a nested (dotted-path) image of some other
        // object, so those are left as their direct image URL.
        if ("image".equals(fv.kind())
                && field.indexOf('.') < 0
                && QuizImageBlurrer.blurs(type, q.getDisplayName())) {
            return ViewableView.Field.image(
                    fv.name(), BlurredImageService.blurUrl(type, q.getIdentifier(), field));
        }
        return fv;
    }
}

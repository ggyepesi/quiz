package quiz.web;

import objectview.Viewable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Builds a {@link Pairing} matching game from a dataset: each item contributes
 * one pair of its {@code promptFields} (e.g. logo, or name) against the
 * combination of its {@code answerFields}. No distractors — every prompt has a
 * matching answer in the round. Mirrors {@link QuizGenerator}'s projection.
 */
public final class PairingGenerator {

    private static final Random R = new Random();
    private static final String JOIN = " · ";

    private PairingGenerator() {}

    public static Pairing generate(
            ViewableStore store,
            ViewableStore.Address address,
            String group,
            List<String> promptFields,
            List<String> answerFields,
            int n) throws Exception {
        return generate(store, address, group, promptFields, answerFields, n, null, false, false);
    }

    static Pairing generate(ViewableStore store, ViewableStore.Address address, String group,
            List<String> promptFields, List<String> answerFields, int n, HintField hint,
            boolean hideQueryLinks, boolean hideAnswerLinks) throws Exception {

        String type = address.toString();

        // Drop a bare parent path when a child path under it is also selected
        // (e.g. "stars" + "stars.name" would render the names twice).
        promptFields = QuizGenerator.withoutCoveredParents(promptFields);
        answerFields = QuizGenerator.withoutCoveredParents(answerFields);

        Collection<Viewable> all = store.members(address, group);
        var renderer = store.renderer(address);
        String prompt = QuizGenerator.fieldLabels(renderer, all, promptFields);
        String ask = QuizGenerator.fieldLabels(renderer, all, answerFields);
        if (all == null || promptFields.isEmpty() || answerFields.isEmpty()) {
            return new Pairing(type, prompt, ask, List.of());
        }

        List<Pairing.Pair> pairs = new ArrayList<>();
        for (Viewable q : all) {
            List<ViewableView.Field> prompts = new ArrayList<>();
            for (String pf : promptFields) {
                ViewableView.Field fv = renderer.servedField(q, pf, hideQueryLinks);
                if (fv != null) {
                    prompts.add(QuizGenerator.blurredIfNeeded(type, q, pf, fv));
                }
            }
            if (prompts.isEmpty()) {
                continue;
            }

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

            String answer = String.join(JOIN, answerParts);
            pairs.add(new Pairing.Pair(prompts, answer, hint == null ? null : hint.render(renderer, type, q),
                    QuizGenerator.answerPresentation(renderer, type, q, answerFields, answer, hideAnswerLinks)));
        }

        Collections.shuffle(pairs, R);
        if (pairs.size() > n) {
            pairs = new ArrayList<>(pairs.subList(0, n));
        }

        return new Pairing(type, prompt, ask, pairs);
    }
}

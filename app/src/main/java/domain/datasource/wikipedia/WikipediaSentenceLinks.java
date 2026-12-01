package domain.datasource.wikipedia;

import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.ContentDigest;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A literal projection from the retained article, with its original link offsets. */
public final class WikipediaSentenceLinks {
    private WikipediaSentenceLinks() { }

    public record Sentence(String text, List<WikipediaArticle.ArticleLink> links) {
        /** The selected sentence survives unrelated revision edits, not changes to this text or its links. */
        public String contentKey() {
            return ContentDigest.sha256(text.strip() + "\n" + links.stream()
                    .map(link -> link.text().strip() + " → " + link.targetTitle().replace('_', ' ').strip())
                    .toList()).encoded();
        }
    }

    public static Sentence find(WikipediaArticle article, String contentKey) {
        for (var section : article.sections()) {
            var sentence = find(section, contentKey);
            if (sentence != null) return sentence;
        }
        return null;
    }

    private static Sentence find(WikipediaArticle.Section section, String contentKey) {
        for (var block : section.blocks()) {
            for (var sentence : sentences(block)) {
                if (sentence.contentKey().equals(contentKey)) return sentence;
            }
        }
        for (var child : section.sections()) {
            var sentence = find(child, contentKey);
            if (sentence != null) return sentence;
        }
        return null;
    }

    public static List<Sentence> select(WikipediaArticle article,
            WikipediaDatasourceProvider.ArticleSentenceLinkSpec spec) {
        if (article == null || !spec.configured()) return List.of();
        var selected = new ArrayList<Sentence>();
        collect(article.sections(), "", spec, selected);
        return List.copyOf(selected);
    }

    private static void collect(List<WikipediaArticle.Section> sections, String parent,
            WikipediaDatasourceProvider.ArticleSentenceLinkSpec spec, List<Sentence> selected) {
        for (var section : sections) {
            String path = parent.isEmpty() ? section.heading() : parent + " > " + section.heading();
            if (path.equalsIgnoreCase(spec.sectionPath())) {
                for (var block : section.blocks()) {
                    for (var sentence : sentences(block)) {
                        String text = sentence.text();
                        if (text.startsWith(spec.prefix()) && (text.length() == spec.prefix().length()
                                || !Character.isLetterOrDigit(text.codePointAt(spec.prefix().length())))) {
                            selected.add(sentence);
                        }
                    }
                }
            }
            collect(section.sections(), path, spec, selected);
        }
    }

    /** The same retained paragraph spans for exploratory and configured consumers. */
    public static List<Sentence> sentences(WikipediaArticle.Block block) {
        if (block.kind() != WikipediaArticle.Block.Kind.PARAGRAPH) return List.of();
        var bounds = BreakIterator.getSentenceInstance(Locale.ENGLISH);
        bounds.setText(block.value());
        List<Sentence> result = new ArrayList<>();
        for (int from = bounds.first(), to = bounds.next(); to != BreakIterator.DONE;
                from = to, to = bounds.next()) {
            int start = block.start() + from;
            int end = block.start() + to;
            result.add(new Sentence(block.value().substring(from, to).strip(), block.links().stream()
                    .filter(link -> link.start() >= start && link.end() <= end).toList()));
        }
        return List.copyOf(result);
    }
}

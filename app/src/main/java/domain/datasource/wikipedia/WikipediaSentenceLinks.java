package domain.datasource.wikipedia;

import domain.datasource.evidence.WikipediaArticle;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A literal projection from the retained article, with its original link offsets. */
public final class WikipediaSentenceLinks {
    private WikipediaSentenceLinks() { }

    public record Sentence(String text, List<WikipediaArticle.ArticleLink> links) { }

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
                    if (block.kind() != WikipediaArticle.Block.Kind.PARAGRAPH) continue;
                    var sentences = BreakIterator.getSentenceInstance(Locale.ENGLISH);
                    sentences.setText(block.value());
                    for (int from = sentences.first(), to = sentences.next(); to != BreakIterator.DONE;
                            from = to, to = sentences.next()) {
                        String text = block.value().substring(from, to).strip();
                        if (!text.startsWith(spec.prefix()) || (text.length() > spec.prefix().length()
                                && Character.isLetterOrDigit(text.codePointAt(spec.prefix().length())))) continue;
                        int start = block.start() + from;
                        int end = block.start() + to;
                        selected.add(new Sentence(text, block.links().stream()
                                .filter(link -> link.start() >= start && link.end() <= end)
                                .toList()));
                    }
                }
            }
            collect(section.sections(), path, spec, selected);
        }
    }
}

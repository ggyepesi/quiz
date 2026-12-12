package domain.datasource.wikipedia;

import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaArticle.ArticleList;
import domain.datasource.evidence.WikipediaArticle.Section;
import domain.datasource.wikipedia.WikipediaGroupSource.ListEntry;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.media.MediaValue;
import wikidata.explore.CommonsMedia;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Groups loaded cards by exact Commons files in the direct lists under a heading. */
final class WikipediaArticleMediaGroups {
    private WikipediaArticleMediaGroups() { }

    static List<ListEntry> read(WikipediaArticle article, List<String> paths, String field,
                                List<? extends Viewable> cards) throws IOException {
        Map<String, Set<Viewable>> byFile = index(cards, field);
        Map<String, List<Section>> sections = new LinkedHashMap<>();
        collectSections(article.sections(), "", sections);
        var missing = paths.stream().filter(path -> !sections.containsKey(path)).toList();
        if (!missing.isEmpty()) throw new IOException("Wikipedia did not supply these section paths: " + String.join(", ", missing));
        List<ListEntry> entries = new ArrayList<>();
        for (String path : paths.isEmpty() ? sections.keySet() : paths) {
            for (Section section : sections.get(path)) {
                var entry = resolve(article, path, section, byFile);
                if (!paths.isEmpty() || !entry.members().isEmpty()) entries.add(entry);
            }
        }
        return List.copyOf(entries);
    }

    private static Map<String, Set<Viewable>> index(List<? extends Viewable> cards, String field) {
        Map<String, Set<Viewable>> byFile = new LinkedHashMap<>();
        for (Viewable card : cards) {
            Object value = FieldSet.of(card).read(field);
            Collection<?> values = value instanceof Collection<?> list ? list : value == null ? List.of() : List.of(value);
            for (Object image : values) {
                String url = image instanceof MediaValue media ? media.mediaUrl()
                        : image instanceof String text ? text : "";
                String file = CommonsMedia.commonsFileName(url);
                if (!file.isBlank()) byFile.computeIfAbsent(file, key -> new LinkedHashSet<>()).add(card);
            }
        }
        return byFile;
    }

    private static void collectSections(List<Section> sections, String parent, Map<String, List<Section>> result) {
        for (Section section : sections) {
            String path = parent.isEmpty() ? section.heading() : parent + " / " + section.heading();
            result.computeIfAbsent(path, key -> new ArrayList<>()).add(section);
            collectSections(section.sections(), path, result);
        }
    }

    private static ListEntry resolve(WikipediaArticle article, String path, Section section,
                                     Map<String, Set<Viewable>> byFile) {
        Map<String, Boolean> files = new LinkedHashMap<>();
        for (var block : section.blocks()) {
            if (block.list() != null && !block.element().contains(".references")) collectFiles(block.list(), files);
        }
        Set<Viewable> members = new LinkedHashSet<>();
        List<String> problems = new ArrayList<>();
        List<String> matches = new ArrayList<>();
        List<String> reviewFiles = new ArrayList<>();
        for (var listed : files.entrySet()) {
            String file = listed.getKey();
            var cards = byFile.getOrDefault(file, Set.of());
            if (cards.isEmpty()) continue;
            members.addAll(cards);
            matches.add(file);
            if (cards.size() > 1 || !listed.getValue()) {
                reviewFiles.add("File:" + file);
                if (cards.size() > 1) problems.add(file + " matches more than one loaded card.");
                if (!listed.getValue()) problems.add(file + " appears only in list items with several images.");
            }
        }
        if (members.isEmpty()) problems.add("No Commons file in this section matches an image on a loaded member.");
        String anchor = section.anchor().isBlank() ? section.heading().replace(' ', '_') : section.anchor();
        if (section.level() == 0) anchor = "";
        var source = WikipediaGroupListOperation.source(article.document().title(), article.document().revision(), anchor);
        return new ListEntry(section.heading(), path, "", source, List.copyOf(members), List.copyOf(reviewFiles),
                List.copyOf(problems), Map.of("Commons files", matches.stream().sorted().toList()));
    }

    private static void collectFiles(ArticleList list, Map<String, Boolean> files) {
        for (var item : list.items()) {
            var itemFiles = item.media().stream().map(image -> CommonsMedia.commonsFileName(image.mediaUrl()))
                    .filter(file -> !file.isBlank()).distinct().toList();
            for (String file : itemFiles) files.merge(file, itemFiles.size() == 1, Boolean::logicalOr);
            for (var nested : item.lists()) collectFiles(nested, files);
        }
    }
}

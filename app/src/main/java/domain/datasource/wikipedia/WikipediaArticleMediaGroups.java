package domain.datasource.wikipedia;

import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaArticle.ArticleList;
import domain.datasource.evidence.WikipediaArticle.ListItem;
import domain.datasource.evidence.WikipediaArticle.Section;
import domain.datasource.wikipedia.WikipediaGroupSource.ListEntry;
import domain.enrichment.WikimediaEntityLookup;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.enrichment.WikipediaLinkedReferenceResolver.Link;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.media.MediaValue;
import wikidata.WikidataIds;
import wikidata.explore.CommonsMedia;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Groups loaded cards from the images and confirmed names in lists under a heading. */
final class WikipediaArticleMediaGroups {
    private static final String END_TIME = "P582";

    private WikipediaArticleMediaGroups() { }

    private record SelectedSection(String path, Section section, List<ListItem> rows,
                                   Map<String, Boolean> files) { }
    private record NamedRow(SelectedSection section, ListItem row, Link link,
                            List<Viewable> candidates) { }
    private record NamedMatch(NamedRow source, Viewable member, String linkedQid, boolean ambiguous) { }

    static List<ListEntry> read(WikipediaArticle article, List<String> paths, String field,
                                List<? extends Viewable> cards, String textField,
                                Map<String, List<String>> sectionValues,
                                boolean skipEmptySections, String namedProperty, List<String> namedNotes,
                                QueryContext context) throws Exception {
        Map<String, Set<Viewable>> byFile = index(cards, field);
        Map<String, List<Section>> sections = new LinkedHashMap<>();
        collectSections(article.sections(), "", sections);
        var missing = paths.stream().filter(path -> !sections.containsKey(path)).toList();
        if (!missing.isEmpty()) throw new IOException("Wikipedia did not supply these section paths: " + String.join(", ", missing));
        List<SelectedSection> selected = new ArrayList<>();
        for (String path : paths.isEmpty() ? sections.keySet() : paths) {
            for (Section section : sections.get(path)) {
                var rows = new ArrayList<ListItem>();
                for (var block : section.blocks()) {
                    if (block.list() != null && !block.element().contains(".references")) collectRows(block.list(), rows);
                }
                var files = new LinkedHashMap<String, Boolean>();
                for (var row : rows) {
                    var itemFiles = row.media().stream().map(image -> CommonsMedia.commonsFileName(image.mediaUrl()))
                            .filter(file -> !file.isBlank()).distinct().toList();
                    for (String file : itemFiles) files.merge(file, itemFiles.size() == 1, Boolean::logicalOr);
                }
                selected.add(new SelectedSection(path, section, rows, files));
            }
        }
        Map<SelectedSection, List<NamedMatch>> named = namedProperty.isEmpty() ? Map.of()
                : namedMatches(selected, cards, byFile, namedProperty, namedNotes, context);
        Map<Viewable, Set<String>> namedSections = new LinkedHashMap<>();
        named.forEach((section, matches) -> matches.forEach(match ->
                namedSections.computeIfAbsent(match.member(), key -> new LinkedHashSet<>()).add(section.path())));
        List<ListEntry> entries = new ArrayList<>();
        for (var section : selected) {
            var values = sectionValues.get(section.path());
            var entry = resolve(article, section, byFile, named.getOrDefault(section, List.of()), namedSections,
                    values == null ? Map.of() : Map.of(textField, values));
            if (!entry.members().isEmpty() || !paths.isEmpty() && !skipEmptySections) entries.add(entry);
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

    private static ListEntry resolve(WikipediaArticle article, SelectedSection selected,
            Map<String, Set<Viewable>> byFile, List<NamedMatch> named, Map<Viewable, Set<String>> namedSections,
            Map<String, List<String>> textFields) {
        var section = selected.section();
        Set<Viewable> members = new LinkedHashSet<>();
        Set<Viewable> confirmed = new LinkedHashSet<>();
        List<String> problems = new ArrayList<>();
        List<String> matches = new ArrayList<>();
        Set<String> reviewLinks = new LinkedHashSet<>();
        for (var listed : selected.files().entrySet()) {
            String file = listed.getKey();
            var cards = byFile.getOrDefault(file, Set.of());
            if (cards.isEmpty()) continue;
            members.addAll(cards);
            matches.add(file);
            if (!listed.getValue()) {
                reviewLinks.add("File:" + file);
                problems.add(file + " appears only in list items with several images.");
            } else {
                confirmed.addAll(cards);
            }
        }
        List<String> namedEvidence = new ArrayList<>();
        boolean namedReview = false;
        for (var match : named) {
            var member = match.member();
            var otherSections = namedSections.get(member);
            members.add(member);
            namedEvidence.add(match.source().row().value() + " → " + match.source().link().targetTitle()
                    + " (" + match.linkedQid() + ")");
            if (match.ambiguous() || otherSections.size() > 1) {
                namedReview = true;
                reviewLinks.add(match.source().link().targetTitle());
                if (match.ambiguous()) {
                    problems.add("The named entry for “" + member.getDisplayName()
                            + "” matches several members or shows several images.");
                }
                if (otherSections.size() > 1) {
                    problems.add("The named entry for “" + member.getDisplayName()
                            + "” appears in several sections: " + String.join(", ", otherSections) + ".");
                }
            } else {
                confirmed.add(member);
            }
        }
        if (members.isEmpty()) problems.add("No Commons file in this section matches an image on a loaded member.");
        String anchor = section.anchor().isBlank() ? section.heading().replace(' ', '_') : section.anchor();
        if (section.level() == 0) anchor = "";
        var source = WikipediaGroupListOperation.source(article.document().title(), article.document().revision(), anchor);
        var identities = new LinkedHashMap<String, List<String>>();
        identities.put("Commons files", matches.stream().sorted().toList());
        if (!namedEvidence.isEmpty()) identities.put("Named entries", namedEvidence.stream().distinct().sorted().toList());
        if (namedReview && !confirmed.isEmpty()) {
            identities.put("Confirmed members", confirmed.stream().map(Viewable::getIdentifier).sorted().toList());
        }
        return new ListEntry(section.heading(), selected.path(), "", source, List.copyOf(members), List.copyOf(reviewLinks),
                List.copyOf(problems), identities, textFields, namedReview ? List.copyOf(confirmed) : List.of());
    }

    private static void collectRows(ArticleList list, List<ListItem> rows) {
        for (var item : list.items()) {
            rows.add(item);
            for (var nested : item.lists()) collectRows(nested, rows);
        }
    }

    private static Map<SelectedSection, List<NamedMatch>> namedMatches(List<SelectedSection> sections,
            List<? extends Viewable> cards, Map<String, Set<Viewable>> byFile, String property,
            List<String> notes, QueryContext context) throws Exception {
        Set<Viewable> withFileMatches = new LinkedHashSet<>();
        for (var section : sections) {
            section.files().keySet().forEach(file -> withFileMatches.addAll(byFile.getOrDefault(file, Set.of())));
        }
        Map<String, List<Viewable>> byName = new LinkedHashMap<>();
        for (var card : cards) {
            if (!withFileMatches.contains(card) && WikidataIds.isQid(card.getIdentifier())) {
                byName.computeIfAbsent(normalized(card.getDisplayName()), ignored -> new ArrayList<>()).add(card);
            }
        }
        var allowed = new LinkedHashSet<>(notes.stream().map(WikipediaArticleMediaGroups::normalized).toList());
        allowed.add("");
        List<NamedRow> rows = new ArrayList<>();
        for (var section : sections) {
            for (var item : section.rows()) {
                if (item.media().isEmpty() || !item.lists().isEmpty()) continue;
                var link = WikipediaLinkedReferenceResolver.fragmentLinks(item.links()).stream()
                        .filter(value -> !value.text().isBlank()).findFirst().orElse(null);
                if (link == null) continue;
                String name = normalized(link.text());
                String text = normalized(item.value());
                var candidates = byName.get(name);
                if (candidates != null && text.startsWith(name)
                        && allowed.contains(text.substring(name.length()).strip())) {
                    rows.add(new NamedRow(section, item, link, candidates));
                }
            }
        }
        if (rows.isEmpty()) return Map.of();
        var lookup = context.optional(WikimediaEntityLookup.class);
        if (lookup == null) lookup = new WikimediaEntityLookup();
        var titles = rows.stream().map(row -> row.link().targetTitle()).distinct().toList();
        var links = lookup.qidsByWikipediaTitles(titles).execute(context);
        var ids = rows.stream().filter(row -> links.containsKey(row.link().targetTitle()))
                .flatMap(row -> row.candidates().stream().filter(card ->
                        !card.getIdentifier().equals(links.get(row.link().targetTitle()))))
                .map(Viewable::getIdentifier).distinct().toList();
        Map<String, List<String>> related = new LinkedHashMap<>();
        for (int start = 0; start < ids.size(); start += 50) {
            lookup.byQids(ids.subList(start, Math.min(start + 50, ids.size()))).execute(context)
                    .forEach((id, entity) -> related.put(id, entity.bestRankedEntityQidsWithoutQualifier(property, END_TIME)));
        }
        Map<SelectedSection, List<NamedMatch>> result = new LinkedHashMap<>();
        for (var row : rows) {
            String linked = links.get(row.link().targetTitle());
            if (linked == null) continue;
            var candidates = row.candidates().stream().filter(member -> linked.equals(member.getIdentifier())
                    || related.getOrDefault(member.getIdentifier(), List.of()).contains(linked)).toList();
            for (var member : candidates) {
                boolean ambiguous = candidates.size() > 1 || row.row().media().size() > 1;
                result.computeIfAbsent(row.section(), ignored -> new ArrayList<>())
                        .add(new NamedMatch(row, member, linked, ambiguous));
            }
        }
        return result;
    }

    private static String normalized(String text) {
        return text.replaceAll("[\\s\\p{Zs}]+", " ").strip().toLowerCase(Locale.ROOT);
    }
}

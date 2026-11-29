package domain.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import domain.datasource.evidence.TextPassages;
import domain.datasource.perseus.PerseusChapterUrn;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A named text of one work: the documents that hold it, and where its
 * author divided it. A project declaration beside classes and selections, with the same
 * identity, ownership and import rules; it is not a {@link Selection}, which picks
 * entities from the pool, while a text source names a document.
 *
 * <p>A project offers only the text sources it declares or imports, so a recipe in one
 * domain is never offered another domain's texts. The division belongs to the text: the
 * Poetic Edda numbers stanzas, Brodeur's Prose Edda numbers chapters.</p>
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@JsonIgnoreProperties(ignoreUnknown = true)
public class TextSource {

    public static final TextPassages.Division DEFAULT_DIVISION = TextPassages.Division.NUMBERED_CHAPTERS;

    public enum Site {
        WIKIPEDIA("Wikipedia (English)"),
        WIKISOURCE("Wikisource (English)"),
        PERSEUS("Perseus Digital Library");

        private final String label;

        Site(String label) { this.label = label; }

        public String label() { return label; }
        public boolean hasConfigurableDivision() { return this != PERSEUS; }
    }

    private String name = "";
    private String declarationId = "";
    private String importedFrom = "";
    private String workQid = "";
    private Site site = Site.WIKISOURCE;
    private final List<String> pages = new ArrayList<>();
    private TextPassages.Division division = DEFAULT_DIVISION;

    public TextSource() {
    }

    public TextSource(String name) {
        declarationId = DeclarationIds.create();
        name(name);
    }

    public String name() { return name == null ? "" : name; }
    public void name(String value) { name = value == null ? "" : value.trim(); }

    public String displayName() { return name() + " — " + site().label(); }

    public String documentDescription() {
        return displayName() + " (" + String.join(", ", pages()) + ")";
    }

    public String declarationId() { return DeclarationIds.clean(declarationId); }
    void ensureDeclarationId(String projectName) {
        if (declarationId().isBlank()) {
            declarationId = DeclarationIds.legacy(projectName, "text source", name());
        }
    }

    public String importedFrom() { return importedFrom == null ? "" : importedFrom; }
    public void importedFrom(String value) { importedFrom = value == null ? "" : value.trim(); }
    public boolean isImported() { return !importedFrom().isBlank(); }

    /** The Wikidata item of the work this is the text of. */
    public String workQid() { return workQid == null ? "" : workQid; }
    public void workQid(String value) {
        workQid = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    public Site site() {
        return site == null ? Site.WIKISOURCE : site;
    }
    @JsonSetter("site")
    public void site(Site value) {
        site = value == null ? Site.WIKISOURCE : value;
        if (!site.hasConfigurableDivision()) division = null;
    }

    /** Page titles or CTS chapter URNs in reading order. */
    public List<String> pages() { return List.copyOf(pages); }
    public void pages(List<String> values) {
        pages.clear();
        if (values == null) return;
        for (String value : values) {
            String title = value == null ? "" : value.trim();
            if (!title.isEmpty() && !pages.contains(title)) pages.add(title);
        }
    }

    /** Only sites that need a configured division have one; otherwise the edition defines it. */
    public TextPassages.Division division() {
        if (!site().hasConfigurableDivision()) return null;
        return division == null ? DEFAULT_DIVISION : division;
    }

    @JsonSetter("division")
    public void division(TextPassages.Division value) {
        if (site().hasConfigurableDivision()) division = value == null ? DEFAULT_DIVISION : value;
    }

    /** A source locator is validated without fetching it. */
    public String locatorProblem() {
        if (site() == Site.PERSEUS) {
            if (pages.isEmpty() || pages.stream().anyMatch(page -> PerseusChapterUrn.parse(page) == null)) {
                return "A Perseus text source needs English edition CTS URNs ending in book.chapter.";
            }
        } else if (pages.isEmpty()) {
            return "A text source names at least one page.";
        }
        return "";
    }

    /** Whether this text names its work and valid source locations. */
    public boolean isConfigured() {
        return !name().isBlank() && WikidataIds.isQid(workQid()) && locatorProblem().isEmpty();
    }

    public String description() {
        if (site() == Site.PERSEUS) {
            return "Perseus CTS: " + String.join(", ", pages) + " — numbered sections";
        }
        return pages.size() + " " + site().label() + " page(s) of " + workQid() + ", by "
                + division().label().toLowerCase(Locale.ROOT);
    }

    public TextSource copy() {
        TextSource copy = new TextSource();
        copy.name = name();
        copy.declarationId = declarationId();
        copy.importedFrom = importedFrom();
        copy.workQid = workQid();
        copy.site = site();
        copy.pages.addAll(pages);
        copy.division = division();
        return copy;
    }
}

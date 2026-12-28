package quiz.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import objectview.viewconfig.ViewConfig;

import java.util.List;

/**
 * Backend-agnostic, JSON-serializable render model for a {@link
 * objectview.Viewable} — the web counterpart of what {@code Card}
 * computes for the Swing UI. The frontend draws a card straight from this.
 *
 * <p>References are <i>lazy</i>: a {@code ref}/{@code refs} field carries
 * only the target's id/name/type, and the client fetches the full view by
 * id when the user expands it (the web equivalent of chip expand/collapse).
 * {@code inline} fields ({@code @Inline}) embed the full nested
 * view, since those are meant to be shown expanded.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ViewableView(
        String id,
        String name,
        String type,
        List<Field> fields,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ViewConfig.Tab> fieldTabs) {

    public ViewableView(String id, String name, String type, List<Field> fields) {
        this(id, name, type, fields, null);
    }

    ViewableView withField(Field field) {
        var visible = new java.util.ArrayList<>(fields);
        visible.add(field);
        return new ViewableView(id, name, type, List.copyOf(visible), fieldTabs);
    }

    /** One run of visible text; a non-null URL makes only this run clickable. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LinkPart(String text, String url, Ref reference) {
        public LinkPart(String text, String url) { this(text, url, null); }
    }

    /** A chip. {@code links} partitions its visible name into independently linked and
     * plain runs; {@code url} remains the single-destination form. {@code inline} carries
     * the body of an object that starts open or has no address to fetch. A pooled
     * collection member's {@code via} identifies the owning card and the config path
     * used to render the member, even when its body is already present inline.
     * {@code ancestorDepth} addresses an already-rendered card, with zero meaning
     * the current card and one its containing card. */
    public record Ref(String id, String name, String type, String thumb,
                      ViewableView inline, Via via, String url,
                      List<LinkPart> links, Integer ancestorDepth,
                      @JsonInclude(JsonInclude.Include.NON_NULL) String hoverText) {
        public Ref(String id, String name, String type, String thumb, ViewableView inline,
                   Via via, String url, List<LinkPart> links, Integer ancestorDepth) {
            this(id, name, type, thumb, inline, via, url, links, ancestorDepth, null);
        }

        Ref withHoverText(String help) {
            return help == null || help.isBlank() ? this
                    : new Ref(id, name, type, thumb, inline, via, url, links, ancestorDepth, help);
        }
        public Ref(String id, String name, String type, String thumb, ViewableView inline,
                   Via via, String url, List<LinkPart> links) {
            this(id, name, type, thumb, inline, via, url, links, null);
        }

        public Ref(String id, String name, String type, String thumb, ViewableView inline) {
            this(id, name, type, thumb, inline, null, null, null);
        }

        public Ref(String id, String name, String type, String thumb,
                   ViewableView inline, Via via) {
            this(id, name, type, thumb, inline, via, null, null);
        }

        public Ref(String id, String name, String type, String thumb,
                   ViewableView inline, Via via, String url) {
            this(id, name, type, thumb, inline, via, url, null);
        }
    }

    public record MapEntry(Ref key, ViewableView details, boolean detailsOpen) { }

    /** The config a lazily fetched member renders under: the child config at
     *  {@code path} of the card {@code type}/{@code id}. */
    public record Via(String type, String id, String path) {}

    /**
     * One rendered field. {@code kind} selects which payload is populated:
     * <ul>
     *   <li>{@code text}   — {@code value}</li>
     *   <li>{@code list}   — {@code values} (collection of scalars)</li>
     *   <li>{@code link}   — {@code label} + {@code url}</li>
     *   <li>{@code linked-text} — {@code value} + independently linked {@code links}</li>
     *   <li>{@code ref}    — {@code ref} (single nested Viewable)</li>
     *   <li>{@code refs}   — {@code refs} (collection/map of Viewables)</li>
     *   <li>{@code inline} — {@code nodes} (fully expanded nested views)</li>
     *   <li>{@code empty}  — nothing: a ticked object with nothing ticked under it shows
     *       its field name alone</li>
     * </ul>
     * A singleton collection is sent as its member's value. Other collections carry
     * {@code size} and {@code open} for the counted heading and disclosure.
     * {@code heading}, when present, is the field's label.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Field(
            String name,
            String kind,
            String value,
            List<String> values,
            String label,
            String url,
            Ref ref,
            List<Ref> refs,
            List<ViewableView> nodes,
            Integer size,
            Boolean open,
            List<LinkPart> links,
            String heading,
            Boolean sourceField,
            List<MapEntry> entries,
            String hoverText) {

        public Field(String name, String kind, String value, List<String> values,
                     String label, String url, Ref ref, List<Ref> refs, List<ViewableView> nodes,
                     Integer size, Boolean open, List<LinkPart> links) {
            this(name, kind, value, values, label, url, ref, refs, nodes, size, open, links, null, null, null, null);
        }

        public Field(String name, String kind, String value, List<String> values,
                     String label, String url, Ref ref, List<Ref> refs,
                     List<ViewableView> nodes) {
            this(name, kind, value, values, label, url, ref, refs, nodes,
                    null, null, null);
        }

        /** Use the schema's field heading while keeping the value's own caption. */
        public Field withHeading(String heading) {
            if (heading == null || heading.isBlank() || heading.equals(name)) return this;
            return new Field(name, kind, value, values, label, url, ref, refs, nodes,
                    size, open, links, heading, sourceField, entries, hoverText);
        }

        /** This field as a collection of {@code size} members that starts unfolded
         *  when {@code open}. */
        public Field collection(int size, boolean open) {
            return new Field(name, kind, value, values, label, url, ref, refs, nodes,
                    size, open, links, heading, sourceField, entries, hoverText);
        }

        public Field asSourceField() {
            return new Field(name, kind, value, values, label, url, ref, refs, nodes,
                    size, open, links, heading, true, entries, hoverText);
        }

        Field withImageUrls(java.util.function.UnaryOperator<String> prepare) {
            if ("image".equals(kind) && url != null) {
                return new Field(name, kind, value, values, label, prepare.apply(url), ref, refs,
                        nodes, size, open, links, heading, sourceField, entries, hoverText);
            }
            if ("images".equals(kind) && values != null) {
                return new Field(name, kind, value, values.stream().map(prepare).toList(), label, url,
                        ref, refs, nodes, size, open, links, heading, sourceField, entries, hoverText);
            }
            return this;
        }

        Field withMaxItems(int max) {
            return new Field(name, kind, value, firstItems(values, max), label, url, ref, firstItems(refs, max),
                    firstItems(nodes, max), size == null ? null : Math.min(size, max), open, links,
                    heading, sourceField, firstItems(entries, max), hoverText);
        }

        private static <T> List<T> firstItems(List<T> items, int max) {
            return items == null || items.size() <= max ? items : List.copyOf(items.subList(0, max));
        }

        Field withHoverText(String help) {
            return help == null || help.isBlank() ? this : new Field(
                    name, kind, value, values, label, url, ref, refs, nodes,
                    size, open, links, heading, sourceField, entries, help);
        }

        public static Field empty(String name) {
            return new Field(name, "empty", null, null, null, null, null, null, null,
                    null, null, null);
        }

        public static Field text(String name, String value) {
            return new Field(name, "text", value, null, null, null, null, null, null,
                    null, null, null);
        }

        public static Field linkedText(String name, String value, List<LinkPart> links) {
            return new Field(name, "linked-text", value, null, null, null,
                    null, null, null, null, null, links);
        }

        public static Field list(String name, List<String> values) {
            return new Field(name, "list", null, values, null, null, null, null, null,
                    null, null, null);
        }

        public static Field link(String name, String label, String url) {
            return new Field(name, "link", null, null, label, url, null, null, null,
                    null, null, null);
        }

        /** {@code url} points at the backend image endpoint that serves bytes. */
        public static Field image(String name, String url) {
            return new Field(name, "image", null, null, null, url, null, null, null,
                    null, null, null);
        }

        /** A collection of images; {@code values} are the per-image endpoint URLs. */
        public static Field images(String name, List<String> urls) {
            return new Field(name, "images", null, urls, null, null, null, null, null,
                    null, null, null);
        }

        public static Field ref(String name, Ref ref) {
            return new Field(name, "ref", null, null, null, null, ref, null, null,
                    null, null, null);
        }

        public static Field refs(String name, List<Ref> refs) {
            return new Field(name, "refs", null, null, null, null, null, refs, null,
                    null, null, null);
        }

        public static Field map(String name, List<MapEntry> entries) {
            return new Field(name, "map", null, null, null, null, null, null, null,
                    null, null, null, null, null, entries, null);
        }

        public static Field inline(String name, List<ViewableView> nodes) {
            return new Field(name, "inline", null, null, null, null, null, null, nodes,
                    null, null, null);
        }
    }
}

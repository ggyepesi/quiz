package domain.curation;

import domain.config.DomainReference;
import domain.runtime.WikidataDynamicObject;

import objectview.Viewable;
import objectview.field.FieldAccess;
import objectview.field.FieldSchema;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Applies the correction overlay to a loaded pool, matching instances by identifier.
 * Replay follows each correction's explicit {@link CorrectionPolicy}. Legacy manual
 * records map to REPLACE and legacy external records to FILL_IF_EMPTY; fresh records can
 * also add to collections while retaining their external provenance. Writes through
 * {@link FieldAccess} (map-held or declared fields alike).
 */
public final class Corrections {

    private Corrections() {}

    public record Target(String type, String identifier, String field) {
        public Target(Viewable member, String field) {
            this(member.identityTypeName(), member.getIdentifier(), field);
        }
    }

    /** Complete accepted value corrections. Additive histories have no single
     * whole-field correction whose provenance can be updated in place. */
    public static Map<Target, Correction> acceptedFieldCorrections(
            Collection<? extends Viewable> pool, CorrectionSource curation, Set<String> fields) {
        if (curation == null || fields.isEmpty()) return Map.of();
        var entries = curation.corrections().stream().filter(entry -> fields.contains(entry.field())).toList();
        if (entries.isEmpty()) return Map.of();
        var index = TypedInstanceIndex.<Viewable>of(pool);
        Map<Target, Correction> corrections = new HashMap<>();
        for (var entry : entries) {
            for (var member : targets(entry, index)) {
                var target = new Target(member, entry.field());
                switch (entry.effectivePolicy()) {
                    case REPLACE, FILL_IF_EMPTY -> corrections.put(target, entry);
                    case ADD_TO_COLLECTION, REMOVE_FROM_COLLECTION, EVIDENCE_ONLY -> corrections.remove(target);
                }
            }
        }
        return corrections;
    }

    /** The instances an authoritative correction reaches, under the same typed lookup as replay. */
    public static Set<Viewable> authoritativeTargets(Collection<? extends Viewable> pool,
            List<Correction> corrections, String field) {
        var index = TypedInstanceIndex.<Viewable>of(pool);
        Set<Viewable> result = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (var correction : corrections) {
            if (correction.authoritative() && field.equals(correction.field())) {
                result.addAll(targets(correction, index));
            }
        }
        return result;
    }

    /** Overlay {@code sources} onto {@code pool}; returns how many values actually changed. */
    public static int apply(Collection<? extends Viewable> pool, List<CorrectionSource> sources) {
        return apply(pool, sources, ignored -> null);
    }

    /** The owning schema identifies external links that address cards outside this pool. */
    public static int apply(Collection<? extends Viewable> pool, List<CorrectionSource> sources,
                            Function<String, FieldSchema> schemas) {
        if (pool == null || sources == null) {
            return 0;
        }
        TypedInstanceIndex<Viewable> index = TypedInstanceIndex.of(pool);
        // EVERY instance per qid, not the first: identity is <typeKey, qid>, so one QID
        // can be pooled under two type keys (the State / Group "France" case). A
        // type-less correction is a statement about the ENTITY, so it must reach all of
        // them — keeping only the first renamed one instance and left the other a bare
        // QID, picked by pool iteration order.
        List<Correction> all = new ArrayList<>();
        for (CorrectionSource source : sources) {
            if (source != null && source.corrections() != null) {
                all.addAll(source.corrections());
            }
        }

        Map<SampleKey, Object> sampleByField = sampleValues(pool, all);
        int applied = 0;
        Set<String> manualKeys = new HashSet<>();

        // A reference correction stores ⟨class, identifier⟩ and resolves against THIS
        // pool, so a curated reference lands on the same instance every other field
        // pointing at that entity already uses.
        REFERENCE_POOL.set(new ReferencePool(index, schemas));
        try {

        // Pass 1 — authoritative reviewed values override or extend the base.
        for (Correction c : all) {
            if (c.effectivePolicy() == CorrectionPolicy.EVIDENCE_ONLY) continue;
            if (!c.authoritative()) {
                continue;
            }
            List<Viewable> targets = targets(c, index);
            if (targets.isEmpty()) {
                continue;
            }
            for (Viewable target : targets) {
                if (applyCorrection(target, c, sampleByField.get(sampleKey(c)))) applied++;
            }
            manualKeys.add(key(c));
        }

        // Pass 2 — rules / external sources only fill a field that's still a GAP: absent,
        // blank, or an empty collection (isValidQuizValue), so a "dbpedia" flag fills an
        // empty flagVersions the same as it fills a null portrait — matching what the
        // coverage view counts as missing. Never clobbers a field that already has data.
        for (Correction c : all) {
            if (c.effectivePolicy() == CorrectionPolicy.EVIDENCE_ONLY) continue;
            if (c.authoritative() || manualKeys.contains(key(c))) {
                continue;
            }
            for (Viewable target : targets(c, index)) {
                if (objectview.ViewableAdapter.isValidQuizValue(
                        FieldAccess.getPath(target, c.field()))) {
                    continue;   // this instance already has a value; the next may not
                }
                if (applyCorrection(target, c, sampleByField.get(sampleKey(c)))) applied++;
            }
        }

        return applied;
        } finally {
            REFERENCE_POOL.remove();
        }
    }

    private static boolean applyCorrection(Viewable target, Correction correction,
                                           Object sample) {
        // The display label is a COMPUTED field — projected from getDisplayName(), with
        // no setter to write through — so renaming an instance cannot go through
        // FieldAccess like an ordinary value. Keyed on the reserved DISPLAY role rather
        // than on a field called "name", so it is a declared contract and not a guess
        // about what a field means from its spelling.
        if (objectview.field.ViewableContractFieldSet.DISPLAY_KEY.equals(correction.field())
                && correction.value() instanceof String label && !label.isBlank()) {
            if (target instanceof WikidataDynamicObject wdo) {
                String before = wdo.getDisplayName();
                wdo.name(label);
                return !java.util.Objects.equals(before, wdo.getDisplayName());
            }
            return false;
        }
        Object before = FieldAccess.getPath(target, correction.field());
        Object reviewed = coerceCorrection(correction, target, sample);
        Object after = correction.changesCollectionMembers()
                ? updateCollection(collection(before), collection(reviewed), correction.effectivePolicy())
                : reviewed;
        FieldAccess.setPath(target, correction.field(), after);
        return !java.util.Objects.deepEquals(before, FieldAccess.getPath(target, correction.field()));
    }

    /** Apply typed reference edits to the supplied collections owned by the caller. */
    public static int applyReferenceCollections(Collection<? extends Viewable> pool,
            Map<Target, List<Viewable>> collections, List<Correction> corrections) {
        if (collections.isEmpty()) return 0;
        var index = TypedInstanceIndex.<Viewable>of(pool);
        Set<Target> authoritative = new HashSet<>();
        int changed = 0;
        for (var edit : corrections.stream().filter(c -> c.effectivePolicy() != CorrectionPolicy.EVIDENCE_ONLY)
                .sorted(java.util.Comparator.comparing(c -> !c.authoritative())).toList()) {
            var target = new Target(edit.type(), edit.qid(), edit.field());
            var before = collections.get(target);
            if (before == null || !Correction.REFERENCE_COLLECTION.equals(edit.valueKind())) continue;
            if (edit.authoritative()) authoritative.add(target);
            else if (!before.isEmpty() || authoritative.contains(target)) continue;
            var reviewed = resolveReferenceCollection(edit, index, null);
            var after = edit.changesCollectionMembers()
                    ? updateCollection(before, reviewed, edit.effectivePolicy()) : reviewed;
            if (!after.equals(before)) {
                collections.put(target, after);
                changed++;
            }
        }
        return changed;
    }

    private static List<Object> collection(Object value) {
        if (value instanceof Collection<?> values) return new ArrayList<>(values);
        return value == null ? List.of() : List.of(value);
    }

    private static <T> List<T> updateCollection(List<T> before, List<T> reviewed, CorrectionPolicy policy) {
        var result = new ArrayList<T>();
        for (var value : before) {
            if (!result.contains(value)) result.add(value);
        }
        if (policy == CorrectionPolicy.REMOVE_FROM_COLLECTION) {
            result.removeAll(reviewed);
        } else {
            for (var value : reviewed) {
                if (!result.contains(value)) result.add(value);
            }
        }
        return result;
    }

    /** A representative existing value per corrected field, so {@link #coerce} can
     *  match its runtime type (the curation stores plain JSON/text values). */
    private static Map<SampleKey, Object> sampleValues(Collection<? extends Viewable> pool,
                                                       List<Correction> corrections) {
        Set<SampleKey> fields = new HashSet<>();
        for (Correction c : corrections) {
            fields.add(sampleKey(c));
        }
        Map<SampleKey, Object> out = new HashMap<>();
        for (Viewable q : pool) {
            if (out.size() == fields.size()) {
                break;
            }
            for (SampleKey f : fields) {
                if ((f.type() == null || TypedInstanceIndex.hasType(q, f.type()))
                        && !out.containsKey(f)) {
                    Object v = FieldAccess.getPath(q, f.field());
                    // A VALID (non-empty) representative — so coerce sees a non-empty
                    // collection and can read its element type (an empty flagVersions
                    // would give coerce nothing to shape a media value from).
                    if (objectview.ViewableAdapter.isValidQuizValue(v)) {
                        out.put(f, v);
                    }
                }
            }
        }
        return out;
    }

    /** Coerce a stored (plain) value to the field's runtime type, matched from an
     *  existing {@code sample} value — Boolean/number/String directly, else a
     *  single-arg {@code int} or {@code String} constructor (e.g. FlexibleDate(year)).
     *  Falls back to the raw value when it can't. Shared with the transform layer
     *  (a projection shaping a referent's value into the target field's type). */
    public static Object coerce(Object value, Object sample) {
        if (value == null || sample == null || sample.getClass().isInstance(value)) {
            return value;
        }
        // MEDIA: a plain URL string filling a media field (single value or a collection
        // of them). Build a same-class MediaValue reflectively — so this layer needs no
        // wikidata.explore import — from the sample's runtime type. Lets a DBpedia image
        // URL become a WikidataMediaValue (a laureate portrait / a state flag) on apply.
        if (value instanceof String url) {
            Object media = mediaFrom(sample, url);
            if (media != null) {
                return media;
            }
        }
        String s = String.valueOf(value).trim();
        try {
            if (sample instanceof Boolean) {
                return Boolean.parseBoolean(s);
            }
            if (sample instanceof Integer) {
                return Integer.valueOf(s);
            }
            if (sample instanceof Long) {
                return Long.valueOf(s);
            }
            if (sample instanceof Double) {
                return Double.valueOf(s);
            }
            if (sample instanceof String) {
                return String.valueOf(value);
            }
            try {
                return sample.getClass().getConstructor(int.class).newInstance(Integer.parseInt(s));
            } catch (ReflectiveOperationException | NumberFormatException ignored) {
                return sample.getClass().getConstructor(String.class).newInstance(String.valueOf(value));
            }
        } catch (Exception e) {
            return value;
        }
    }

    /** The pool a reference correction resolves its QID against. Set for the duration of
     *  one apply, so a curated reference points at the SAME instance every other field
     *  referring to that entity does. */
    private static final ThreadLocal<ReferencePool> REFERENCE_POOL =
            new ThreadLocal<>();

    private static Object coerceCorrection(Correction correction, Viewable target, Object sample) {
        if (Correction.REFERENCE_COLLECTION.equals(correction.valueKind())) {
            var pool = REFERENCE_POOL.get();
            return resolveReferenceCollection(correction, pool.index(), foreignTarget(pool, target, correction));
        }
        if (Correction.REFERENCE.equals(correction.valueKind())) {
            var pool = REFERENCE_POOL.get();
            var foreign = foreignTarget(pool, target, correction);
            String id = correction.referenceIdentifier();
            String label = correction.value() instanceof Map<?, ?> identity ? referenceLabel(identity) : "";
            return resolveReference(pool.index(), foreign, correction.referenceType(), id, label);
        }
        if (Correction.DATE.equals(correction.valueKind()) && correction.value() instanceof String date) {
            return aux.FlexibleDate.parse(date);
        }
        if (Correction.DATE_COLLECTION.equals(correction.valueKind())
                && correction.value() instanceof List<?> dates) {
            return dates.stream().map(String.class::cast).map(aux.FlexibleDate::parse).toList();
        }
        if (Correction.MEDIA_COLLECTION.equals(correction.valueKind())
                && correction.value() instanceof List<?> urls) {
            return urls.stream().map(String.class::cast)
                    .map(url -> new objectview.media.MediaValueData(mediaLabel(url), url, isSvg(url)))
                    .toList();
        }
        if (correction.value() instanceof String url
                && (Correction.MEDIA.equals(correction.valueKind())
                    || Correction.MEDIA_COLLECTION.equals(correction.valueKind()))) {
            Object typed = mediaFrom(sample, url);
            if (typed != null) return typed;
            boolean collection = Correction.MEDIA_COLLECTION.equals(correction.valueKind());
            Object declared = declaredMedia(target, correction.field(), url, collection);
            if (declared != null) {
                return declared;
            }
            objectview.media.MediaValue media = new objectview.media.MediaValueData(
                    mediaLabel(url), url, isSvg(url));
            return collection ? List.of(media) : media;
        }
        return coerce(correction.value(), sample);
    }

    private static DomainReference foreignTarget(ReferencePool pool, Viewable target, Correction correction) {
        var schema = pool.schemas().apply(target.typeName());
        var field = schema == null ? null : schema.field(correction.field());
        return field == null ? null : DomainReference.of(field.targetType()).orElse(null);
    }

    private static List<Viewable> resolveReferenceCollection(Correction correction, TypedInstanceIndex<Viewable> index,
                                                              DomainReference foreign) {
        if (correction.value() instanceof String id) {
            var value = resolveReference(index, foreign, correction.referenceType(), id, "");
            return value == null ? List.of() : List.of(value);
        }
        List<Viewable> values = new ArrayList<>();
        if (correction.value() instanceof List<?> references) {
            for (Object ref : references) {
                if (ref instanceof Map<?, ?> identity
                        && identity.get("type") instanceof String type
                        && identity.get("id") instanceof String id) {
                    var value = resolveReference(index, foreign, type, id, referenceLabel(identity));
                    if (value != null) values.add(value);
                }
            }
        }
        return values;
    }

    private static String referenceLabel(Map<?, ?> identity) {
        return identity.get("label") instanceof String text ? text : "";
    }

    private static Viewable resolveReference(TypedInstanceIndex<Viewable> index,
            DomainReference foreign, String type, String id, String label) {
        if (id.isBlank()) return null;
        var existing = index.get(type, id);
        // An external correction adds an address of the declared type, never a member to this pool.
        if (existing != null || foreign == null || !foreign.qualifiedName().equals(type)) return existing;
        var link = WikidataDynamicObject.domainReference(id, label, foreign);
        index.add(link);
        return link;
    }

    private record ReferencePool(TypedInstanceIndex<Viewable> index, Function<String, FieldSchema> schemas) { }

    /** A URL → a MediaValue matching {@code sample}'s shape: a single value when the
     *  field holds one, or a one-element collection when it holds a list of them; null
     *  when {@code sample} isn't media (so coerce falls through to scalar handling). */
    private static Object mediaFrom(Object sample, String url) {
        if (sample instanceof objectview.media.MediaValue) {
            return buildMediaValue(sample.getClass(), url);
        }
        if (sample instanceof Collection<?> c && !c.isEmpty()
                && c.iterator().next() instanceof objectview.media.MediaValue element) {
            Object mediaValue = buildMediaValue(element.getClass(), url);
            if (mediaValue == null) {
                return null;
            }
            List<Object> out = new ArrayList<>();
            out.add(mediaValue);
            return out;
        }
        return null;
    }

    /** Construct {@code mediaClass}(label, url, svg) reflectively — the ctor shape shared
     *  by the pool's MediaValue types (e.g. WikidataMediaValue). */
    private static Object buildMediaValue(Class<?> mediaClass, String url) {
        try {
            boolean svg = isSvg(url);
            return mediaClass.getConstructor(String.class, String.class, boolean.class)
                    .newInstance(mediaLabel(url), url, svg);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /** The image's file name (decoded, underscores → spaces) as a display label. */
    private static String mediaLabel(String url) {
        int slash = url.lastIndexOf('/');
        String name = slash >= 0 && slash + 1 < url.length() ? url.substring(slash + 1) : url;
        int query = name.indexOf('?');
        if (query >= 0) {
            name = name.substring(0, query);
        }
        try {
            name = java.net.URLDecoder.decode(name, java.nio.charset.StandardCharsets.UTF_8);
        } catch (RuntimeException ignored) {
            // keep the raw name
        }
        return name.replace('_', ' ');
    }

    private static boolean isSvg(String url) {
        int end = url.length();
        int query = url.indexOf('?');
        int fragment = url.indexOf('#');
        if (query >= 0) end = Math.min(end, query);
        if (fragment >= 0) end = Math.min(end, fragment);
        return url.substring(0, end).toLowerCase(java.util.Locale.ROOT).endsWith(".svg");
    }

    private static Object declaredMedia(Viewable target, String path, String url,
                                        boolean collection) {
        try {
            String[] parts = path.split("\\.");
            Object owner = target;
            for (int i = 0; i < parts.length - 1; i++) {
                owner = FieldAccess.getPath(owner, parts[i]);
                if (owner == null) return null;
            }
            java.lang.reflect.Field field =
                    objectview.ViewableAdapter.getField(owner.getClass(), parts[parts.length - 1]);
            if (field == null) return null;
            Class<?> mediaClass = field.getType();
            if (collection && field.getGenericType() instanceof java.lang.reflect.ParameterizedType p
                    && p.getActualTypeArguments()[0] instanceof Class<?> elementClass) {
                mediaClass = elementClass;
            }
            Object media = buildMediaValue(mediaClass, url);
            return media == null ? null : collection ? List.of(media) : media;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * The instances a correction applies to.
     *
     * <p>A typed correction names one instance: ⟨typeKey, qid⟩ IS the identity. An
     * untyped one is a statement about the entity behind the QID — a resolved label
     * belongs to the person, not to whichever class happens to reference her — so it
     * reaches every instance carrying that QID.
     */
    private static List<Viewable> targets(
            Correction correction, TypedInstanceIndex<Viewable> index) {
        if (correction.type() == null) {
            return index.get(correction.qid());
        }
        Viewable typed = index.get(correction.type(), correction.qid());
        return typed == null ? List.of() : List.of(typed);
    }

    private static SampleKey sampleKey(Correction correction) {
        return new SampleKey(correction.type(), correction.field());
    }

    private static String key(Correction c) {
        return String.valueOf(c.type()) + "\u0000" + c.qid() + "\u0000" + c.field();
    }

    private record SampleKey(String type, String field) { }

}

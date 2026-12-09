package domain.config;

import objectview.Viewable;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * A class of another domain that this project's fields link to, named {@code Domain:Class}
 * (for example {@code Languages:Language}). A class name without a colon is this project's own.
 * The colon cannot be confused with the dot of a field path or an owned-part site such as
 * {@code BirthName@Person.birthName}.
 *
 * <p>Unlike a model import, which brings another model's configuration into this project to
 * be used here, a domain reference links to instances saved by the referenced domain. The
 * field that links is ordinary configuration. On load, the referenced class is resolved from
 * the referenced domain's configuration so that it can be shown and typed, read-only and
 * never saved here, together with the classes its fields lead to. Its instances are never
 * acquired by this project: Build stores the identity and label of each linked instance,
 * and opening the link shows the card saved by its owning domain.</p>
 *
 * <p>References may form cycles (Countries → Languages → Countries). Each domain's
 * configuration is read once, and a class of the referencing project is named by its own
 * name, so a cycle ends at the referencing project's own classes.</p>
 */
public record DomainReference(String domainName, String className) {
    /** Separates the owning domain from the class: {@code Languages:Language}. */
    public static final char SEPARATOR = ':';

    @FunctionalInterface
    public interface Repository {
        /** The effective configuration of the named domain, or null when none is saved. */
        GeneratedProjectModel load(String domainName) throws Exception;
    }

    /** The referenced domain and class a class name states, when it names one. */
    public static Optional<DomainReference> of(String qualifiedClassName) {
        if (qualifiedClassName == null) return Optional.empty();
        int dot = qualifiedClassName.indexOf(SEPARATOR);
        if (dot <= 0 || dot == qualifiedClassName.length() - 1) return Optional.empty();
        return Optional.of(new DomainReference(qualifiedClassName.substring(0, dot),
                qualifiedClassName.substring(dot + 1)));
    }

    /** The saved address carried by a link, independent of the Java carrier type. */
    public static Optional<DomainReference> targetOf(Viewable link) {
        return link != null && link.navigationOnly() ? of(link.identityTypeName()) : Optional.empty();
    }

    public String qualifiedName() { return domainName + SEPARATOR + className; }

    /**
     * Adds to {@code project} a read-only copy of every class of another domain that one of
     * its fields names, and of the classes those copies' fields lead to. A domain or class
     * that cannot be found is left out, so the field reports an unknown class.
     */
    public static void resolve(GeneratedProjectModel project, Repository repository) {
        if (project == null || repository == null) return;
        var pending = new ArrayDeque<String>();
        project.classes().forEach(clazz -> enqueue(project, clazz, pending));
        Map<String, Optional<GeneratedProjectModel>> domains = new HashMap<>();
        while (!pending.isEmpty()) {
            String name = pending.removeFirst();
            if (project.findClass(name) != null) continue;
            var reference = of(name).orElseThrow();
            var domain = domains.computeIfAbsent(reference.domainName().toLowerCase(Locale.ROOT),
                    key -> {
                        try {
                            return Optional.ofNullable(repository.load(reference.domainName()));
                        } catch (Exception unavailable) {
                            return Optional.empty();
                        }
                    }).orElse(null);
            var source = domain == null ? null : domain.findClass(reference.className());
            if (source == null) continue;
            var copy = copyOf(source, domain.name(), project.name());
            project.addClass(copy);
            enqueue(project, copy, pending);
        }
        project.reconcileSourceBindingTargets();
    }

    private static void enqueue(GeneratedProjectModel project, GeneratedClassModel clazz,
                                ArrayDeque<String> pending) {
        if (clazz == null) return;
        enqueue(project, clazz.baseClassName(), pending);
        for (var field : clazz.fields()) enqueue(project, field, pending);
    }

    private static void enqueue(GeneratedProjectModel project, GeneratedFieldModel field,
                                ArrayDeque<String> pending) {
        if (field == null) return;
        enqueue(project, field.entityClassName(), pending);
        field.fields().forEach(child -> enqueue(project, child, pending));
    }

    private static void enqueue(GeneratedProjectModel project, String target,
                                ArrayDeque<String> pending) {
        if (of(target).isPresent() && project.findClass(target) == null) pending.add(target);
    }

    /** Only the schema crosses the domain boundary. Build does not interpret the
     * other domain's population, field sources, derivations or validation rules. */
    private static GeneratedClassModel copyOf(GeneratedClassModel source, String domain,
                                              String referencing) {
        var copy = new GeneratedClassModel(domain + SEPARATOR + source.className());
        copy.declarationId(DeclarationIds.legacy(domain, "domain-reference", source.declarationId()));
        copy.referencedFrom(domain);
        copy.alias(source.alias());
        copy.baseClassName(qualify(source.baseClassName(), domain, referencing));
        copy.excludeFromQuiz(true);
        source.fields().stream().map(field -> schemaOf(field, domain, referencing))
                .forEach(copy.fields()::add);
        return copy;
    }

    private static GeneratedFieldModel schemaOf(GeneratedFieldModel source, String domain,
                                                 String referencing) {
        var field = new GeneratedFieldModel();
        field.definition(source.definition());
        field.entityClassName(qualify(source.entityClassName(), domain, referencing));
        field.unit(source.unit());
        source.fields().stream().map(child -> schemaOf(child, domain, referencing))
                .forEach(field.fields()::add);
        return field;
    }

    /** A class name as written in {@code domain}, as the referencing project names it. */
    static String qualify(String name, String domain, String referencing) {
        if (name == null || name.isBlank()) return name;
        var reference = of(name).orElse(null);
        if (reference == null) return domain + SEPARATOR + name;
        return reference.domainName().equalsIgnoreCase(referencing) ? reference.className() : name;
    }
}

package domain.transform.app;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.config.ConstructInventory;
import domain.config.DomainReference;
import domain.config.GeneratedProjectModel;
import domain.persistence.ProjectSaveGuard;
import domain.transform.ui.ProjectBacking;
import objectview.Viewable;
import objectview.group.ViewableGroup;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/** Loads each reachable saved domain once and indexes the cards its tab can open. */
public final class LinkedDomains {

    public record Loaded(DomainModel domain, GeneratedProjectModel model, CardIndex cards) { }

    private record Files(File snapshot, File model) { }

    private final Map<String, Loaded> loaded;
    private final Map<Files, Loaded> byFile;
    private final Map<String, String> failures;

    private LinkedDomains(Map<String, Loaded> loaded, Map<Files, Loaded> byFile,
                          Map<String, String> failures) {
        this.loaded = loaded;
        this.byFile = byFile;
        this.failures = failures;
    }

    public static LinkedDomains none() {
        return new LinkedDomains(Map.of(), Map.of(), Map.of());
    }

    /** The domains {@code project}'s classes link to, by the name each link states. */
    public static Set<String> referencedBy(GeneratedProjectModel project) {
        Set<String> names = new LinkedHashSet<>();
        DomainReference.declaredBy(project).forEach(reference -> names.add(reference.domainName()));
        return names;
    }

    /** Checks saved files and opens changed domains off the Swing thread. */
    public static LinkedDomains load(GeneratedProjectModel project, DomainStorage storage,
                                     LinkedDomains previous, Consumer<String> progress)
            throws InterruptedException {
        Map<String, Loaded> loaded = new LinkedHashMap<>();
        Map<Files, Loaded> byFile = new LinkedHashMap<>();
        Map<DomainModel, Loaded> opened = new IdentityHashMap<>();
        Map<String, String> failures = new LinkedHashMap<>();
        var entries = DomainCatalog.modelBacked(storage, (snapshot, model, location) -> {
            var files = new Files(snapshot.getCanonicalFile(), model.getCanonicalFile());
            Loaded saved = previous.byFile.get(files);
            if (!current(saved)) {
                progress.accept("Loading instances from " + snapshot.getPath());
                DomainModel domain = DomainCatalog.openProject(snapshot, model, location);
                var configuration = domain.capability(ProjectBacking.class).projectModel();
                var roots = ConstructInventory.of(configuration).visibleInstances(domain.memberRoots());
                saved = new Loaded(domain, configuration, new CardIndex(domain, roots));
            }
            byFile.put(files, saved);
            opened.put(saved.domain(), saved);
            return saved.domain();
        });
        Set<String> seen = new LinkedHashSet<>();
        seen.add(key(project.name()));
        var pending = new ArrayDeque<>(referencedBy(project));
        while (!pending.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String name = pending.removeFirst();
            if (!seen.add(key(name))) continue;
            var entry = entries.stream().filter(candidate -> candidate.name().equalsIgnoreCase(name))
                    .findFirst().orElse(null);
            if (entry == null) continue;
            try {
                DomainModel domain = entry.opener().open();
                Loaded saved = opened.get(domain);
                loaded.put(key(name), saved);
                pending.addAll(referencedBy(saved.model()));
            } catch (InterruptedException stopped) {
                throw stopped;
            } catch (Exception unreadable) {
                failures.put(key(name), "Could not load " + entry.name() + " instances: "
                        + unreadable.getMessage());
            }
        }
        return new LinkedDomains(loaded, byFile, failures);
    }

    private static boolean current(Loaded saved) throws IOException {
        if (saved == null) return false;
        try {
            saved.domain().capability(ProjectBacking.class).saveGuard().check();
            return true;
        } catch (ProjectSaveGuard.Conflict changed) {
            return false;
        }
    }

    public List<Loaded> domains() { return List.copyOf(loaded.values()); }

    public Optional<Loaded> domain(String name) {
        return Optional.ofNullable(loaded.get(key(name)));
    }

    public Optional<String> failure(String name) {
        return Optional.ofNullable(failures.get(key(name)));
    }

    public String failureSummary() { return String.join(" · ", failures.values()); }

    public Optional<Viewable> find(DomainReference target, String id) {
        return domain(target.domainName()).flatMap(saved -> saved.cards().find(target.className(), id));
    }

    /** Resolves among cards with the requested identifier, including compatible subclasses. */
    public static final class CardIndex {
        private record GroupTarget(String memberClass, ViewableGroup<?> group) { }

        private final DomainModel domain;
        private final Map<String, List<Viewable>> byId = new HashMap<>();
        private final Map<String, List<GroupTarget>> groupsByDescription = new HashMap<>();

        public CardIndex(DomainModel domain, Collection<? extends Viewable> roots) {
            this.domain = domain;
            for (Viewable root : roots) {
                String id = root.getIdentifier();
                if (id != null && !id.isBlank()) {
                    byId.computeIfAbsent(id, ignored -> new ArrayList<>()).add(root);
                }
            }
            if (domain == null) return;
            for (var binding : ConfiguredGroups.presentationBindings(domain)) {
                for (var target : binding.independentTargets()) {
                    if (target instanceof ViewableGroup<?> group && group.description() != null) {
                        String id = group.description().getIdentifier();
                        if (id != null && !id.isBlank()) {
                            groupsByDescription.computeIfAbsent(id, ignored -> new ArrayList<>())
                                    .add(new GroupTarget(binding.memberClass(), group));
                        }
                    }
                }
            }
        }

        public Optional<Viewable> find(String className, String id) {
            var candidates = byId.getOrDefault(id, List.of());
            Viewable compatible = null;
            boolean ambiguous = false;
            for (Viewable card : candidates) {
                if (className.equals(card.typeName())) return Optional.of(card);
                if (domain == null || !domain.isInstanceOf(card, className)) continue;
                if (compatible == null) compatible = card;
                else if (compatible != card) ambiguous = true;
            }
            if (ambiguous || compatible != null) {
                return ambiguous ? Optional.empty() : Optional.of(compatible);
            }
            // Some statements name a group of the requested class. Follow its
            // exact description identity only when one matching outline node exists.
            var groups = groupsByDescription.getOrDefault(id, List.of()).stream()
                    .filter(target -> className.equals(target.memberClass())
                            || domain.isSubclassOf(target.memberClass(), className))
                    .map(GroupTarget::group).distinct().limit(2).toList();
            return groups.size() == 1 ? Optional.of(groups.getFirst()) : Optional.empty();
        }
    }

    private static String key(String name) { return name.toLowerCase(Locale.ROOT); }
}

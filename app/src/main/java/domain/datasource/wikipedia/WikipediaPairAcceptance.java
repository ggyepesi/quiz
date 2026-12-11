package domain.datasource.wikipedia;

import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Outcome;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Pair;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Result;
import domain.provenance.SourceIdentities;
import domain.transform.EditableGroup;
import domain.transform.ui.TransformController;
import objectview.Viewable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Creates authored groups in the open project from selected, resolved preview rows. */
public final class WikipediaPairAcceptance {
    private WikipediaPairAcceptance() { }

    public record Request(String memberClass, Result preview, List<Pair> selected) { }

    public static List<Pair> accept(TransformController transform, Request request) {
        String memberClass = request.memberClass();
        var domain = transform.domain();
        Set<Viewable> loaded = Collections.newSetFromMap(new IdentityHashMap<>());
        loaded.addAll(domain.instancesOf(memberClass));
        var existing = new HashSet<>(WikipediaPairPreviewQuery.existingPairs(domain, memberClass));
        var root = (EditableGroup) transform.groupRoot(memberClass);
        var names = root.getChildren().stream().map(child -> nameKey(child.groupKey()))
                .collect(Collectors.toCollection(HashSet::new));
        List<Pair> outcomes = new ArrayList<>();
        boolean hasRevision = request.preview().hasRevision();
        for (Pair pair : request.selected()) {
            if (pair.outcome() != Outcome.MISSING) {
                outcomes.add(pair);
                continue;
            }

            Set<String> identities = pair.members().stream().map(SourceIdentities::wikidataQid)
                    .collect(Collectors.toSet());
            String name = pair.caption().strip();
            String problem = null;
            if (!hasRevision) {
                problem = "Wikipedia did not supply the exact revision for this list entry.";
            } else if (pair.members().size() != 2 || identities.size() != 2 || identities.contains(null)
                    || !loaded.containsAll(pair.members())) {
                problem = "Both matched cards must still be loaded in " + memberClass + ".";
            } else if (existing.contains(identities)) {
                problem = "A group with these two members already exists in the open project.";
            } else if (name.isBlank() || names.contains(nameKey(name))) {
                problem = "The group name is empty or already used under " + root.getDisplayName() + ".";
            }

            if (problem != null) {
                outcomes.add(pair.withOutcome(Outcome.REVIEW, problem));
                continue;
            }
            transform.addManualGroup(root, name, pair.members()).setSourceLink(
                    "Wikipedia list entry", WikipediaPairPreviewQuery.sourceUrl(request.preview(), pair));
            existing.add(Set.copyOf(identities));
            names.add(nameKey(name));
            outcomes.add(pair.withOutcome(Outcome.ACCEPTED, "Added to " + memberClass + " groups in Show instances."));
        }
        return List.copyOf(outcomes);
    }

    private static String nameKey(String name) { return name.toLowerCase(Locale.ROOT); }
}

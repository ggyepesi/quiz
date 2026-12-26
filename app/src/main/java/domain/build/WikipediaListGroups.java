package domain.build;

import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.evidence.ContentDigest;
import domain.datasource.wikipedia.WikipediaGroupSource;
import domain.datasource.wikipedia.WikipediaGroupSource.ListEntry;
import domain.membership.CorroboratedMembership.ReviewChoice;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import domain.runtime.TemplateGroupSnapshot.Node;
import domain.runtime.TemplateGroupSnapshot.ReviewCandidate;
import domain.runtime.TemplateGroupSnapshot.ReviewEntry;
import objectview.Viewable;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;

/** Publishes a registered group source's entries and applies the saved reviews to the same evidence. */
final class WikipediaListGroups {
    private WikipediaListGroups() { }

    static TemplateGroupSnapshot apply(GeneratedProjectModel model, GroupTemplate template,
            List<? extends Viewable> instances, List<TemplateGroupSnapshot> previous,
            List<ReviewChoice> choices, QueryContext context) throws Exception {
        var operation = (WikipediaGroupSource) ModelSourceExecutionPlan.resolve(model, template.groupSourceBinding());
        var available = TemplateGroupSnapshot.reviewMembers(model, template, instances);
        var reading = operation.query(template.groupSource(), List.copyOf(available.values())).execute(context);
        var priorNodes = new LinkedHashMap<String, Node>();
        if (previous != null) previous.stream().filter(groups -> groups.templateId().equals(template.id()))
                .flatMap(groups -> groups.nodes().stream()).forEach(node -> priorNodes.put(node.id(), node));
        var nodes = new ArrayList<Node>();
        var pending = new ArrayList<ReviewEntry>();
        for (var group : reading.groups()) {
            String id = group.id();
            var first = group.first();
            String reason = group.reviewReason();
            if (reason.isEmpty()) {
                nodes.add(node(id, first, first.members().stream().map(member -> InstanceRef.of(model, member)).toList()));
                continue;
            }
            var confirmed = group.confirmedMembers();
            var confirmedRefs = confirmed.stream().map(member -> InstanceRef.of(model, member)).toList();
            var candidates = group.matchedMembers().stream().filter(member -> !confirmed.contains(member))
                    .map(card -> new ReviewCandidate(InstanceRef.of(model, card), card.getDisplayName())).distinct().toList();
            String evidenceKey = evidenceKey(model, template, group.entries());
            var review = new ReviewEntry(id, first.caption(), reason, first.source(), group.linkedPages(), candidates,
                    operation.membersPerEntry(template.groupSource()), evidenceKey, first.textFields(), confirmedRefs);
            var choice = review.savedChoice(template.id(), choices, available.keySet());
            if (choice == null) pending.add(review);
            if (choice != null && !choice.members().isEmpty()) {
                nodes.add(review.acceptedNode(choice));
            } else if (!confirmedRefs.isEmpty()) {
                nodes.add(node(id, first, confirmedRefs));
            } else if (priorNodes.containsKey(id)) {
                nodes.add(priorNodes.get(id));
            }
        }
        return new TemplateGroupSnapshot(template.id(), template.name(), "", template.memberClass(model).declarationId(),
                "", template.membersField(), "", "", false, List.copyOf(nodes), List.copyOf(pending));
    }

    private static Node node(String id, ListEntry entry, List<InstanceRef> members) {
        return new Node(id, null, null, entry.caption(), members, List.of(), List.of(), List.of(), entry.source(),
                entry.textFields());
    }

    private static String evidenceKey(GeneratedProjectModel model, GroupTemplate template, List<ListEntry> entries) {
        // A page edit elsewhere doesn't reopen a decision. A changed link, route, count or matched identity does.
        var facts = entries.stream().map(entry -> List.of(entry.caption(), entry.section(),
                new TreeMap<>(entry.identities()).toString(), entry.problems().toString(),
                entry.members().stream().map(member -> InstanceRef.of(model, member))
                        .sorted(Comparator.comparing(InstanceRef::classId).thenComparing(InstanceRef::id)).toList().toString())
                .toString()).distinct().sorted().toList();
        String settings = new TreeMap<>(template.groupSource().parameters()).toString();
        return ContentDigest.sha256(settings + template.memberClass(model).declarationId() + facts).encoded();
    }
}

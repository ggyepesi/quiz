package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.config.GroupTemplate;
import domain.curation.ReviewedAdmission;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Mention;
import domain.provenance.SourceIdentities;
import domain.transform.ui.ProjectBacking;
import objectview.Viewable;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.List;

/** A configured group card and the member class it accepts in the open project. */
record GroupReviewDestination(GroupTemplate template, String groupClass, String declaration, String memberClass) {
    @Override public String toString() { return template.name(); }

    static List<GroupReviewDestination> available(DomainModel model) {
        var backing = model.capability(ProjectBacking.class);
        if (backing == null) return List.of();
        var project = backing.projectModel();
        var destinations = new ArrayList<GroupReviewDestination>();
        for (var template : project.groupTemplates()) {
            if (!template.recordAsCard()) continue;
            var group = project.findClassById(template.sourceClassId());
            if (group == null || group.isImported() || !group.classKind().identityFromSource()) continue;
            var schema = model.fieldSchema(group.className());
            var field = schema == null ? null : schema.field(template.membersField());
            if (field == null || field.targetType().isBlank()) continue;
            destinations.add(new GroupReviewDestination(template, group.className(), group.declarationId(), field.targetType()));
        }
        return List.copyOf(destinations);
    }

    static Viewable findCard(DomainModel model, String className, String qid) {
        if (className == null || !WikidataIds.isQid(qid)) return null;
        return model.instancesOf(className).stream().filter(card -> qid.equals(SourceIdentities.wikidataQid(card)))
                .findFirst().orElse(null);
    }

    List<ReviewedAdmission> groupAdmissions(String qid, List<Mention> mentions) {
        if (!WikidataIds.isQid(qid)) return List.of();
        return mentions.stream().map(mention -> WikipediaMembershipDiscovery.admission(declaration, qid,
                mention.qid(), "member of", mention.evidence())).toList();
    }
}

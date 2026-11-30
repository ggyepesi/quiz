package domain.workbench.execution.ui;

import domain.build.MembershipBuild.Inspection;
import domain.config.CorroboratedMembershipInputs;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.membership.CorroboratedMembership.ChoiceRole;
import domain.membership.CorroboratedMembership.Conflict;
import domain.membership.CorroboratedMembership.Evidence;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Kind;
import objectview.field.LinkedTextSequence;

import java.util.ArrayList;
import java.util.List;

import static objectview.field.LinkedTextSequence.link;
import static objectview.field.LinkedTextSequence.text;

/** Names the human decision without changing the engine's options or their order. */
final class MembershipReviewPresentation {
    private MembershipReviewPresentation() { }

    record Prompt(String question, List<String> options) { }
    record Configuration(GeneratedFieldModel declaration, String fieldPath, String summary) { }

    static Prompt prompt(Inspection row) {
        var assessment = row.assessment();
        String group = row.owner().getDisplayName();
        if (assessment.conflict() == Conflict.MEMBER_NOT_LISTED) {
            var keep = members(assessment, ChoiceRole.KEEP_LIST);
            var add = members(assessment, ChoiceRole.ADD_CLAIMED_MEMBERS);
            var extra = add.stream().filter(member -> !keep.contains(member)).toList();
            var listing = assessment.evidence().stream().filter(source -> source.kind() == Kind.GROUP_LIST)
                    .findFirst().orElseThrow();
            String names = names(row, extra);
            String addLabel = names.length() <= 32 ? names : extra.size() + " cited candidates";
            String subject = names.length() <= 100 ? names : extra.size() + " additional candidates";
            String count = keep.size() + (keep.size() == 1 ? " member" : " members");
            var labels = new ArrayList<String>();
            for (var choice : assessment.choices()) {
                labels.add(choice.role() == ChoiceRole.KEEP_LIST ? "Keep the listed " + count
                        : "Add " + addLabel + " (" + add.size() + " total)");
            }
            return new Prompt("Add " + subject + " to " + group + "?\n\n"
                    + row.sourceName(listing) + " is a group-side list of " + count + ". A member-side claim names "
                    + subject + ", but the list does not include "
                    + (extra.size() == 1 ? "that member." : "those members."),
                    List.copyOf(labels));
        }
        var options = new ArrayList<String>();
        for (var choice : assessment.choices()) {
            var source = assessment.evidence().stream()
                    .filter(item -> item.kind() == Kind.GROUP_LIST && item.members().equals(choice.members()))
                    .findFirst().orElseThrow();
            options.add("Use list " + (options.size() + 1) + " — "
                    + row.sourceName(source) + " (" + choice.members().size() + ")");
        }
        return new Prompt("Which list should " + group + " use?\n\n"
                + "The sources disagree about who belongs. Open evidence to compare the names and citations.",
                List.copyOf(options));
    }

    private static List<Identity> members(domain.membership.CorroboratedMembership.Assessment assessment,
            ChoiceRole role) {
        return assessment.choices().stream().filter(choice -> choice.role() == role)
                .findFirst().orElseThrow().members();
    }

    static String names(Inspection row, List<Identity> members) {
        return String.join(", ", members.stream().map(row::memberName).sorted(String.CASE_INSENSITIVE_ORDER).toList());
    }

    static Configuration configuration(GeneratedProjectModel model, Inspection row) {
        var owner = model.findClass(row.configuredClass());
        String field = row.assessment().site().field();
        var declaration = owner.fields().stream().filter(item -> item.name().equals(field)).findFirst().orElseThrow();
        String path = owner.className() + " → Fields → " + field;
        return new Configuration(declaration, path, "Saved project: " + model.name()
                + "\nConfiguration: " + path
                + "\nTo edit this policy, open the field in project configuration after Build stops."
                + "\n\n" + CorroboratedMembershipInputs.describe(model, owner, declaration));
    }

    static LinkedTextSequence citations(Evidence source) {
        var parts = new ArrayList<LinkedTextSequence.Part>();
        for (int i = 0; i < source.sources().size(); i++) {
            if (i > 0) parts.add(text(", "));
            parts.add(link("Source citation" + (source.sources().size() > 1 ? " " + (i + 1) : ""),
                    source.sources().get(i)));
        }
        for (var skipped : source.setAside()) {
            if (!parts.isEmpty()) parts.add(text("; "));
            parts.add(text("Set aside: "));
            parts.add(link(skipped.label(), skipped.url()));
        }
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }
}

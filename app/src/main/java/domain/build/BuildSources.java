package domain.build;

import domain.config.BuildOperation;
import domain.config.GeneratedProjectModel;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceExecutionPlan;

import java.util.ArrayList;
import java.util.List;

/**
 * Which saved build step runs which configured source binding, and what each does.
 *
 * <p>Read from the stored bindings and each operation's {@link SourceEffect}, so the Build
 * plan, Generate's phase details and the checked-in artifact show one account. Only
 * runnable steps are listed. Build-time links are placed using the executor's schedule.
 * Review-only bindings are listed separately, because they never apply by
 * themselves.</p>
 */
public final class BuildSources {
    private BuildSources() { }

    /** The heading under which review-only bindings are listed. */
    public static final String REVIEW_ONLY = "Not run by Build (Find data review)";

    public record Entry(String step, String target, String operation, SourceEffect effect) { }

    /** Bindings scheduled by this plan, by step, then the review-only ones. */
    public static List<Entry> of(GeneratedProjectModel model, List<ProjectBuild.Step> buildPlan) {
        SourceExecutionPlan plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        List<Entry> entries = new ArrayList<>();
        if (ProjectBuild.orderProblems(model).isEmpty()) {
            var linkSteps = ProjectBuild.wikipediaLinkSteps(model, buildPlan);
            for (int index = 0; index < buildPlan.size(); index++) {
                var planned = buildPlan.get(index);
                if (planned.state() == ProjectBuild.State.CURRENT) continue;
                if (!planned.runs()) break;
                String step = (index + 1) + " · " + planned.description();
                if (planned.operation().kind() == BuildOperation.Kind.GENERATE_PROJECT) {
                    add(entries, plan, step, SourceEffect.Stage.GENERATE);
                }
                if (linkSteps.contains(planned)) {
                    add(entries, plan, step, SourceEffect.Stage.BUILD);
                    for (String target : MembershipBuild.targets(model)) {
                        entries.add(new Entry(step, target, "Corroborated membership", SourceEffect.of(
                                "retained group lists and member claims", List.of(SourceEffect.Stage.BUILD),
                                new SourceEffect.Change(SourceEffect.Kind.REPLACE, List.of()))));
                    }
                }
            }
        }
        for (var step : plan.steps()) {
            var effect = step.effect();
            if (!effect.runsDuring().contains(SourceEffect.Stage.GENERATE)
                    && !effect.runsDuring().contains(SourceEffect.Stage.BUILD)) {
                effect.at(SourceEffect.Stage.FIND_DATA)
                        .ifPresent(review -> entries.add(entry(REVIEW_ONLY, step, review)));
            }
        }
        return List.copyOf(entries);
    }

    private static void add(List<Entry> entries, SourceExecutionPlan plan, String step,
            SourceEffect.Stage stage) {
        for (var planned : plan.steps()) {
            planned.effect().at(stage).ifPresent(effect -> entries.add(entry(step, planned, effect)));
        }
    }

    private static Entry entry(String step, SourceExecutionPlan.Step planned, SourceEffect effect) {
        return new Entry(step, planned.target().description(), planned.operation().displayName(), effect);
    }

    /** The plain-text account the checked-in artifact and logs use. */
    public static String describe(List<Entry> entries) {
        var out = new StringBuilder();
        String step = null;
        for (Entry entry : entries) {
            if (!entry.step().equals(step)) {
                step = entry.step();
                out.append("== ").append(step).append(" ==\n");
            }
            out.append(entry.target()).append(" — ").append(entry.operation()).append('\n')
                    .append("  reads: ").append(entry.effect().reads()).append('\n')
                    .append("  may change: ").append(entry.effect().changesText()).append('\n');
        }
        return out.toString();
    }
}

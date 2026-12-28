package domain.build;

import domain.config.GeneratedProjectModel;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What a run was asked to do — the whole of it, before anything runs.
 *
 * <p>Generate domain, Generate class preview, Sample, Enrich and Remap are named
 * factories over this record. They are not five implementations and they are not a
 * five-valued mode switch: each is a combination of four decisions that already exist in
 * the code, said once instead of re-derived per flow.
 *
 * <table>
 *   <caption>The five flows as combinations</caption>
 *   <tr><th>flow</th><th>input</th><th>scope</th><th>acquisition</th></tr>
 *   <tr><td>Generate domain</td><td>empty</td><td>whole domain</td><td>ALL_REQUIRED</td></tr>
 *   <tr><td>Class preview</td><td>empty</td><td>a production chain</td><td>ALL_REQUIRED</td></tr>
 *   <tr><td>Sample</td><td>empty</td><td>a production chain</td><td>ALL_REQUIRED</td></tr>
 *   <tr><td>Enrich</td><td>final checkpoint</td><td>existing population</td><td>MISSING_ONLY</td></tr>
 *   <tr><td>Remap</td><td>a checkpoint</td><td>existing population</td><td>NONE</td></tr>
 * </table>
 *
 * <p>Preview and Sample differ from Generate domain by scope and limits, and by nothing
 * else. That is the design's invariant, and stating it in the request is what stops it
 * being violated by a flow quietly skipping a phase.
 *
 * <p>This record only says what was asked. Whether a phase can run under it, and what to
 * report when it cannot, is the planner's — Milestone 2.
 */
public record PipelineRequest(
        GeneratedProjectModel model,
        PipelineInput input,
        PipelineScope scope,
        Acquisition acquisition,
        PipelineLimits limits,
        Output output,
        Map<String, List<String>> supplementalPopulations,
        Optional<Map<String, List<String>>> capturedReviewedAdmissions) {

    public PipelineRequest(GeneratedProjectModel model, PipelineInput input, PipelineScope scope,
            Acquisition acquisition, PipelineLimits limits, Output output,
            Map<String, List<String>> supplementalPopulations) {
        this(model, input, scope, acquisition, limits, output, supplementalPopulations, Optional.empty());
    }

    /**
     * Whether external facts may be requested.
     *
     * <p>A permission, not a promise: what is actually fetched follows from the compiled
     * demands and what the checkpoint already covers.
     */
    public enum Acquisition {
        /** Everything the model needs. */
        ALL_REQUIRED,
        /** Only what the input graph does not already answer. */
        MISSING_ONLY,
        /** None. No phase may reach the network. */
        NONE
    }

    /** Whether the result may replace what is open, and when. */
    public enum Output {
        /** Shown, and nothing else. */
        PREVIEW,
        /** Offered for an explicit Apply; it does not apply itself. */
        REPLACEMENT_CANDIDATE
    }

    public PipelineRequest {
        if (model == null) throw new IllegalArgumentException("A run needs a model");
        if (input == null) throw new IllegalArgumentException("A run needs an input");
        if (scope == null) throw new IllegalArgumentException("A run needs a scope");
        if (acquisition == null) {
            throw new IllegalArgumentException("A run needs an acquisition permission");
        }
        limits = limits == null ? PipelineLimits.asConfigured() : limits;
        output = output == null ? Output.PREVIEW : output;
        supplementalPopulations = normalizeIdentities(supplementalPopulations);
        capturedReviewedAdmissions = java.util.Objects.requireNonNull(capturedReviewedAdmissions,
                "The run must say whether reviewed admissions have already been captured")
                .map(PipelineRequest::normalizeIdentities);
        // An empty graph and no permission to fill it can produce nothing at all. Every
        // other combination is a run that does something; this one is a request that
        // cannot be answered, and refusing it here beats explaining it later.
        if (input.isEmpty() && acquisition == Acquisition.NONE) {
            throw new IllegalArgumentException(
                    "A run starting from nothing, forbidden to acquire, has no source");
        }
        if (input.isEmpty() && !scope.discovers()) {
            throw new IllegalArgumentException(
                    "A run starting from nothing has no existing population to scope to");
        }
    }

    private static Map<String, List<String>> normalizeIdentities(Map<String, List<String>> identities) {
        Map<String, List<String>> additions = new LinkedHashMap<>();
        if (identities != null) {
            identities.forEach((className, qids) -> {
                String name = className == null ? "" : className.trim();
                if (name.isBlank()) return;
                LinkedHashSet<String> distinct = new LinkedHashSet<>();
                if (qids != null) qids.stream().filter(java.util.Objects::nonNull)
                        .map(String::trim).filter(value -> !value.isBlank())
                        .forEach(distinct::add);
                if (!distinct.isEmpty()) additions.put(name, List.copyOf(distinct));
            });
        }
        return Map.copyOf(additions);
    }

    public static PipelineRequest generateDomain(GeneratedProjectModel model) {
        return generateDomain(model, Map.of());
    }

    /** Generate the configured populations plus explicit identities discovered by
     * earlier applied operations, without turning those identities into authored
     * class restrictions. */
    public static PipelineRequest generateDomain(GeneratedProjectModel model,
            Map<String, List<String>> supplementalPopulations) {
        return new PipelineRequest(model, PipelineInput.empty(), PipelineScope.wholeDomain(),
                Acquisition.ALL_REQUIRED, PipelineLimits.asConfigured(),
                Output.REPLACEMENT_CANDIDATE, supplementalPopulations);
    }

    /** A Build supplies the reviewed admissions captured in its plan, including an empty set. */
    public static PipelineRequest generateDomain(GeneratedProjectModel model,
            Map<String, List<String>> supplementalPopulations, Map<String, List<String>> reviewedAdmissions) {
        return new PipelineRequest(model, PipelineInput.empty(), PipelineScope.wholeDomain(),
                Acquisition.ALL_REQUIRED, PipelineLimits.asConfigured(), Output.REPLACEMENT_CANDIDATE,
                supplementalPopulations, Optional.of(reviewedAdmissions));
    }

    /** Acquire named members without reading any configured population sources. */
    public static PipelineRequest loadIdentities(GeneratedProjectModel model,
            Map<String, List<String>> identities) {
        return new PipelineRequest(model, PipelineInput.empty(), PipelineScope.explicitPopulation(),
                Acquisition.ALL_REQUIRED, PipelineLimits.asConfigured(), Output.PREVIEW, identities);
    }

    /** One class and what it takes to make it, bounded, shown and not applied. */
    public static PipelineRequest generateClassPreview(
            GeneratedProjectModel model, String className, int depth) {
        return new PipelineRequest(model, PipelineInput.empty(),
                PipelineScope.productionChainOf(className), Acquisition.ALL_REQUIRED,
                new PipelineLimits(PipelineLimits.AS_CONFIGURED, depth), Output.PREVIEW,
                Map.of());
    }

    /** The same as a preview, bounded harder. The difference is the number. */
    public static PipelineRequest sampleClass(
            GeneratedProjectModel model, String className, int members) {
        return new PipelineRequest(model, PipelineInput.empty(),
                PipelineScope.productionChainOf(className), Acquisition.ALL_REQUIRED,
                PipelineLimits.members(members), Output.PREVIEW, Map.of());
    }

    public static PipelineRequest enrich(
            GeneratedProjectModel model, GraphCheckpoint checkpoint) {
        return new PipelineRequest(model, PipelineInput.from(checkpoint),
                PipelineScope.existingPopulation(), Acquisition.MISSING_ONLY,
                PipelineLimits.asConfigured(), Output.REPLACEMENT_CANDIDATE, Map.of());
    }

    /** Local reconstruction from the best checkpoint there is. Reaches no network. */
    public static PipelineRequest remap(
            GeneratedProjectModel model, GraphCheckpoint checkpoint) {
        return new PipelineRequest(model, PipelineInput.from(checkpoint),
                PipelineScope.existingPopulation(), Acquisition.NONE,
                PipelineLimits.asConfigured(),
                Output.REPLACEMENT_CANDIDATE, Map.of());
    }

    public List<String> supplementalPopulation(String className) {
        String name = className == null ? "" : className.trim();
        return supplementalPopulations.getOrDefault(name, List.of());
    }

    /** Whether any phase of this run may reach the network. */
    public boolean mayAcquire() {
        return acquisition != Acquisition.NONE;
    }

    /** The same settled request over the compiler's normalized model snapshot. */
    public PipelineRequest withModel(GeneratedProjectModel snapshot) {
        return new PipelineRequest(snapshot, input, scope, acquisition, limits, output,
                supplementalPopulations, capturedReviewedAdmissions);
    }

    @Override public String toString() {
        return "from " + input + " over " + scope + ", acquiring " + acquisition
                + ", " + limits + ", as " + output;
    }
}

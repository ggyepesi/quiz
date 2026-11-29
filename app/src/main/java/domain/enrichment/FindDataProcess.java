package domain.enrichment;

import domain.enrichment.EnrichmentProposal;

import process.Process;
import process.ProcessContext;
import process.ProcessOutcome;
import process.ProcessPlan;
import process.ProcessStatus;
import process.QuerySubprocess;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reusable Find Data workflow. Providers are isolated subprocesses: one failure or
 * cancellation cannot discard candidates already completed by another provider.
 */
public final class FindDataProcess implements Process<FindDataResult> {
    private final EnrichmentRequest request;
    private final domain.runtime.WikidataDynamicObject articleOwner;
    private final EnrichmentRoute route;
    private final boolean requestReview;
    private final ProcessPlan plan;
    private volatile List<domain.enrichment.SourceYield> terminalSourceYields = List.of();

    public FindDataProcess(
            EnrichmentRequest request,
            List<EnrichmentProvider> providers,
            boolean requestReview) {
        this(request, EnrichmentRoute.all(providers), requestReview);
    }

    public FindDataProcess(
            EnrichmentRequest request,
            EnrichmentRoute route,
            boolean requestReview) {
        this(request, route, requestReview, null);
    }

    public FindDataProcess(EnrichmentRequest request, EnrichmentRoute route,
            boolean requestReview, domain.runtime.WikidataDynamicObject owner) {
        this.request = request;
        this.route = (route == null ? EnrichmentRoute.all(List.of()) : route)
                .applicableTo(request);
        this.requestReview = requestReview;
        this.articleOwner = this.route.allProviders().stream().anyMatch(
                EnrichmentProvider::needsStructuredWikipediaArticle) ? owner : null;
        if (this.route.isEmpty()) {
            throw new IllegalArgumentException("No enrichment provider supports this subject");
        }
        this.plan = new ProcessPlan(
                "Find data — " + request.subject().displayName(),
                "Route, combine and review data without losing completed provider results",
                Map.of("subject", request.subject().displayName(),
                       "field", request.targetField(),
                       "primary", providerNames(this.route.primary()),
                       "fallback", providerNames(this.route.fallback())),
                routePlans(this.route));
    }

    domain.runtime.WikidataDynamicObject articleOwner() { return articleOwner; }

    @Override public ProcessPlan plan() {
        return plan;
    }

    @Override public ProcessOutcome<FindDataResult> execute(ProcessContext context)
            throws Exception {
        EnrichmentRequest sourceRequest = articleOwner == null ? request
                : request.withWikipediaArticle(articleOwner.wikipediaArticle());
        List<EnrichmentProposal.IdentityCandidate> identities = new ArrayList<>();
        List<EnrichmentProposal.FieldCandidate> fields = new ArrayList<>();
        List<EnrichmentProposal.MediaCandidate> media = new ArrayList<>();
        List<EnrichmentProposal.InstanceCandidate> instances = new ArrayList<>();
        Throwable firstProblem = null;
        int completed = 0;
        int attempted = 0;
        Map<String, YieldCounter> yields = new LinkedHashMap<>();
        route.allProviders().forEach(provider ->
                yields.computeIfAbsent(provider.name(), YieldCounter::new));

        // Primary sources retain the old combine-all behaviour: this is important for
        // image discovery, where Wikimedia and an originating record page may each add
        // useful candidates.
        for (EnrichmentProvider provider : route.primary()) {
            if (context.cancellation().isCancelled()) break;
            attempted++;
            long started = System.nanoTime();
            ProcessOutcome<EnrichmentProposal> outcome =
                    context.run(new QuerySubprocess<>(provider.discover(sourceRequest)));
            yields.get(provider.name()).record(outcome, started);
            if (outcome.usefulResult().isPresent()) {
                EnrichmentProposal proposal = outcome.usefulResult().get();
                identities.addAll(proposal.identities());
                fields.addAll(proposal.fields());
                media.addAll(proposal.media());
                instances.addAll(proposal.instances());
            }
            if (outcome.status() == ProcessStatus.SUCCEEDED
                    || outcome.status() == ProcessStatus.PARTIAL) {
                completed++;
            } else if (firstProblem == null) {
                firstProblem = outcome.error();
            }
        }

        // Only gaps proceed to fallback sources. An incompatible or ignored primary value
        // is still a gap, while identity metadata by itself must not suppress field routing.
        EnrichmentProposal routed = proposal(identities, fields, media, instances);
        for (EnrichmentProvider provider : route.fallback()) {
            if (context.cancellation().isCancelled()
                    || routed.hasUsableCandidate(request.targetField())) {
                break;
            }
            attempted++;
            long started = System.nanoTime();
            ProcessOutcome<EnrichmentProposal> outcome =
                    context.run(new QuerySubprocess<>(provider.discover(sourceRequest)));
            yields.get(provider.name()).record(outcome, started);
            if (outcome.usefulResult().isPresent()) {
                EnrichmentProposal discovered = outcome.usefulResult().get();
                identities.addAll(discovered.identities());
                fields.addAll(discovered.fields());
                media.addAll(discovered.media());
                instances.addAll(discovered.instances());
                routed = proposal(identities, fields, media, instances);
            }
            if (outcome.status() == ProcessStatus.SUCCEEDED
                    || outcome.status() == ProcessStatus.PARTIAL) {
                completed++;
            } else if (firstProblem == null) {
                firstProblem = outcome.error();
            }
        }

        EnrichmentProposal proposal = proposal(identities, fields, media, instances);
        route.allProviders().stream().skip(attempted)
                .forEach(provider -> yields.get(provider.name()).skipped++);
        List<domain.enrichment.SourceYield> sourceYields = yields.values().stream()
                .map(YieldCounter::snapshot).toList();
        terminalSourceYields = sourceYields;
        FindDataResult discovered = new FindDataResult(proposal, null, sourceYields);

        if (context.cancellation().isCancelled()) {
            return ProcessOutcome.cancelled(discovered,
                                            summary(proposal, "cancelled; completed results preserved"));
        }
        if (completed == 0 && firstProblem != null) {
            return ProcessOutcome.failed(firstProblem);
        }

        // Discovery returns raw candidates. Review belongs to the workflow host so the
        // Running phase never blocks on UI and every caller follows the same skeleton.
        FindDataResult result = discovered;
        if (firstProblem != null || completed < attempted) {
            return ProcessOutcome.partial(result, firstProblem,
                                          summary(proposal, routeState(attempted, "partial; completed results preserved")));
        }
        return ProcessOutcome.succeeded(result,
                                        summary(proposal, routeState(attempted, "complete")));
    }

    /** Terminal execution diagnostics, available even when every provider failed and
     * therefore no business result could be carried by the failed ProcessOutcome. */
    public List<domain.enrichment.SourceYield> sourceYields() {
        return terminalSourceYields;
    }

    private static boolean hasCandidates(EnrichmentProposal proposal) {
        return !proposal.identities().isEmpty()
                || !proposal.fields().isEmpty()
                || !proposal.media().isEmpty()
                || !proposal.instances().isEmpty();
    }

    private static String summary(EnrichmentProposal proposal, String state) {
        long corroborations = proposal.corroborationCount();
        long count = proposal.nonCorroboratingChangeCount();
        return count + " candidate(s)"
                + (corroborations == 0 ? "" : " and " + corroborations
                        + " corroboration(s) of what is already there")
                + ", " + state;
    }

    private String routeState(int attempted, String state) {
        int skipped = route.allProviders().size() - attempted;
        return state + (skipped <= 0 ? "" : "; " + skipped + " fallback source(s) skipped");
    }

    private EnrichmentProposal proposal(
            List<EnrichmentProposal.IdentityCandidate> identities,
            List<EnrichmentProposal.FieldCandidate> fields,
            List<EnrichmentProposal.MediaCandidate> media,
            List<EnrichmentProposal.InstanceCandidate> instances) {
        return EnrichmentProposals.deduplicate(new EnrichmentProposal(
                request.subject(), identities, fields, media, instances));
    }

    private static String providerNames(List<EnrichmentProvider> providers) {
        return String.join(", ", providers.stream().map(EnrichmentProvider::name).toList());
    }

    private static List<ProcessPlan> routePlans(EnrichmentRoute route) {
        List<ProcessPlan> plans = new ArrayList<>();
        for (EnrichmentProvider provider : route.primary()) {
            plans.add(new ProcessPlan(provider.name(), "Discover primary candidates", Map.of()));
        }
        for (EnrichmentProvider provider : route.fallback()) {
            plans.add(new ProcessPlan(provider.name(),
                                      "Discover only if earlier sources found no usable value", Map.of()));
        }
        return List.copyOf(plans);
    }

    private static final class YieldCounter {
        private final String source;
        private int examined;
        private int failed;
        private int skipped;
        private int candidates;
        private final List<EnrichmentProposal.FieldCandidate> usableFields =
                new ArrayList<>();
        private final List<EnrichmentProposal.MediaCandidate> usableMedia =
                new ArrayList<>();
        private final List<EnrichmentProposal.InstanceCandidate> usableInstances =
                new ArrayList<>();
        private int corroborations;
        private long elapsedMillis;

        private YieldCounter(String source) { this.source = source; }

        private void record(ProcessOutcome<EnrichmentProposal> outcome, long startedNanos) {
            examined++;
            elapsedMillis += Math.max(0L,
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                            System.nanoTime() - startedNanos));
            if (outcome.status() != ProcessStatus.SUCCEEDED
                    && outcome.status() != ProcessStatus.PARTIAL) failed++;
            outcome.usefulResult().ifPresent(proposal -> {
                int corroborating = (int) proposal.corroborationCount();
                corroborations += corroborating;
                // Identities attribute a proposed value to a source record; they are not
                // themselves field yield. Counting the scaffolding identity beside its
                // one field made a provider that found one value report two candidates.
                candidates += proposal.nonCorroboratingChangeCount();
                List<EnrichmentProposal.FieldCandidate> proposalUsableFields =
                        proposal.fields().stream()
                        .filter(EnrichmentProposal.FieldCandidate::compatible)
                        .filter(candidate -> candidate.suggestedAction()
                                != EnrichmentProposal.ReviewAction.IGNORE)
                        .filter(candidate -> candidate.suggestedAction()
                                != EnrichmentProposal.ReviewAction.CORROBORATE)
                        .toList();
                usableFields.addAll(proposalUsableFields);
                usableMedia.addAll(proposal.media());
                proposal.instances().stream().filter(instance -> {
                    boolean paired = proposal.fields().stream().anyMatch(
                            field -> EnrichmentProposal.proposesInstance(field, instance));
                    return !paired || proposalUsableFields.stream().anyMatch(
                            field -> EnrichmentProposal.proposesInstance(field, instance));
                }).forEach(usableInstances::add);
            });
        }

        private domain.enrichment.SourceYield snapshot() {
            return new domain.enrichment.SourceYield(source, examined, failed,
                    skipped, candidates, usableFields, usableMedia, usableInstances,
                    corroborations, elapsedMillis);
        }
    }
}

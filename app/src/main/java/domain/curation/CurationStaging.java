package domain.curation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Process-local transaction buffer for an action that produces several curation records.
 *
 * <p>The important boundary is that pending records live here, not in
 * {@link ManualCuration}. Consequently a save performed by another modeless tool cannot
 * accidentally persist them. Sessions are shared per sidecar, so two open curation panels
 * see one transaction rather than competing private buffers. This is internal machinery:
 * an accepting user action normally stages and applies it before returning.</p>
 */
public final class CurationStaging implements CorrectionSource {

    private static final Map<ManualCuration, CurationStaging> SESSIONS =
            new IdentityHashMap<>();

    private final ManualCuration target;
    private final Map<CorrectionKey, Correction> corrections = new LinkedHashMap<>();
    private final Map<IdentityKey, IdentityLink> identities = new LinkedHashMap<>();
    private final Map<InstanceKey, CuratedInstance> instances = new LinkedHashMap<>();
    private final Map<InstanceKey, Merge> merges = new LinkedHashMap<>();
    private final List<Runnable> listeners = new ArrayList<>();

    private CurationStaging(ManualCuration target) {
        this.target = target;
    }

    public static synchronized CurationStaging forCuration(ManualCuration target) {
        if (target == null) return null;
        return SESSIONS.computeIfAbsent(target, CurationStaging::new);
    }

    /** Pending work for an already-open curation transaction, without creating a
     * transaction merely because another action is checking whether it may save. */
    public static int pendingCount(ManualCuration target) {
        CurationStaging staging;
        synchronized (CurationStaging.class) {
            staging = SESSIONS.get(target);
        }
        return staging == null ? 0 : staging.size();
    }

    public synchronized void stage(Correction correction) {
        if (correction == null) return;
        corrections.entrySet().removeIf(entry ->
                correction.replacesExisting(entry.getValue()));
        corrections.put(key(correction), correction);
        changed();
    }

    private static CorrectionKey key(Correction correction) {
        return new CorrectionKey(
                correction.type(), correction.qid(), correction.field(),
                correction.changesCollectionMembers() ? new AdditiveContribution(
                        correction.value(), correction.valueKind(),
                        correction.referenceType()) : null);
    }

    private static IdentityKey key(IdentityLink link) {
        return new IdentityKey(link.type(), link.targetId(), link.sourceKind());
    }

    private static InstanceKey key(CuratedInstance instance) {
        return new InstanceKey(instance.type(), instance.id());
    }

    public synchronized void stage(IdentityLink link) {
        if (link == null) return;
        identities.put(key(link), link);
        changed();
    }

    public synchronized void stage(CuratedInstance instance) {
        if (instance == null) return;
        instances.put(key(instance), instance);
        changed();
    }

    /** A merge is keyed by its duplicate: a later merge of the same duplicate replaces it. */
    public synchronized void stage(Merge merge) {
        if (merge == null) return;
        merges.put(new InstanceKey(merge.type(), merge.duplicate()), merge);
        changed();
    }

    public synchronized List<Merge> merges() {
        return List.copyOf(merges.values());
    }

    @Override public synchronized List<Correction> corrections() {
        return List.copyOf(corrections.values());
    }

    public synchronized List<IdentityLink> identityLinks() {
        return List.copyOf(identities.values());
    }

    public synchronized List<CuratedInstance> instances() {
        return List.copyOf(instances.values());
    }

    /** Discard only pending identity work, leaving staged field corrections intact. */
    public synchronized void discardIdentityLinks() {
        if (identities.isEmpty()) return;
        identities.clear();
        changed();
        releaseIfUnused();
    }

    public synchronized int size() {
        return corrections.size() + identities.size() + instances.size() + merges.size();
    }

    /** Drop the edits belonging to a project window whose close was confirmed. */
    public synchronized void discard() {
        corrections.clear();
        identities.clear();
        instances.clear();
        merges.clear();
        changed();
        releaseIfUnused();
    }

    public synchronized void addChangeListener(Runnable listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public synchronized void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
        releaseIfUnused();
    }

    /**
     * Merge the pending records into the durable model and save once. If saving fails,
     * restore every affected durable entry exactly, leaving the staging session intact so
     * the user can retry.
     */
    public synchronized void apply() throws IOException {
        commit(new LinkedHashSet<>(corrections.keySet()), new LinkedHashSet<>(identities.keySet()),
                new LinkedHashSet<>(instances.keySet()), new LinkedHashSet<>(merges.keySet()));
    }

    /** Save one reviewed batch independently of any staged work. A write failure
     * leaves the open review and existing staging session available for retry. */
    public synchronized void applyBatch(List<Correction> batchCorrections,
                                        List<IdentityLink> batchIdentities,
                                        List<CuratedInstance> batchInstances) throws IOException {
        List<Correction> acceptedCorrections = nonNullEntries(batchCorrections);
        List<IdentityLink> acceptedIdentities = nonNullEntries(batchIdentities);
        List<CuratedInstance> acceptedInstances = nonNullEntries(batchInstances);
        write(acceptedCorrections, acceptedIdentities, acceptedInstances, List.of());
        corrections.values().removeIf(pending -> acceptedCorrections.stream()
                .anyMatch(accepted -> accepted.replacesExisting(pending)));
        acceptedIdentities.stream().map(CurationStaging::key).forEach(identities::remove);
        acceptedInstances.stream().map(CurationStaging::key).forEach(instances::remove);
        changed();
        releaseIfUnused();
    }

    private static <T> List<T> nonNullEntries(List<T> entries) {
        return entries == null ? List.of() : entries.stream().filter(Objects::nonNull).toList();
    }

    private void commit(Set<CorrectionKey> correctionKeys, Set<IdentityKey> identityKeys,
                        Set<InstanceKey> instanceKeys, Set<InstanceKey> mergeKeys) throws IOException {
        List<Correction> pendingCorrections = correctionKeys.stream()
                .map(corrections::get).toList();
        List<IdentityLink> pendingIdentities = identityKeys.stream()
                .map(identities::get).toList();
        List<CuratedInstance> pendingInstances = instanceKeys.stream()
                .map(instances::get).toList();
        List<Merge> pendingMerges = mergeKeys.stream().map(merges::get).toList();
        write(pendingCorrections, pendingIdentities, pendingInstances, pendingMerges);
        correctionKeys.forEach(corrections::remove);
        identityKeys.forEach(identities::remove);
        instanceKeys.forEach(instances::remove);
        mergeKeys.forEach(merges::remove);
        changed();
        releaseIfUnused();
    }

    private void write(List<Correction> pendingCorrections, List<IdentityLink> pendingIdentities,
                       List<CuratedInstance> pendingInstances, List<Merge> pendingMerges) throws IOException {
        if (pendingCorrections.isEmpty() && pendingIdentities.isEmpty()
                && pendingInstances.isEmpty() && pendingMerges.isEmpty()) return;
        List<Correction> previousCorrections = target.corrections();
        List<IdentityLink> previousIdentities = target.identityLinks();
        List<CuratedInstance> previousInstances = target.instances();
        List<Merge> previousMerges = target.merges();
        try {
            for (Correction correction : pendingCorrections) {
                target.put(correction.type(), correction.qid(), correction.field(),
                        correction.value(), correction.origin(), correction.valueKind(),
                        correction.policy(), correction.source(),
                        correction.referenceType());
            }
            for (IdentityLink link : pendingIdentities) target.putIdentityLink(link);
            for (CuratedInstance instance : pendingInstances) target.putInstance(instance);
            // After identity links: a merge moves the duplicate's identity to the survivor.
            for (Merge merge : pendingMerges) {
                target.putMerge(merge.type(), merge.primary(), merge.duplicate(), merge.fieldSource());
            }
            target.save();
        } catch (IOException | RuntimeException failure) {
            restore(pendingCorrections, pendingIdentities, pendingInstances,
                    previousCorrections, previousIdentities, previousInstances);
            // A merge can change any identity link, so its rollback restores both lists whole.
            if (!pendingMerges.isEmpty()) target.restoreMerges(previousMerges, previousIdentities);
            throw failure;
        }

    }

    /** Persist only pending identity links. An identity review must not commit unrelated
     *  field corrections staged by another modeless curation surface. */
    public synchronized void applyIdentityLinks() throws IOException {
        if (identities.isEmpty()) return;
        List<IdentityLink> previous = target.identityLinks();
        try {
            for (IdentityLink link : identities.values()) target.putIdentityLink(link);
            target.save();
        } catch (IOException | RuntimeException failure) {
            for (IdentityLink pending : identities.values()) {
                target.removeIdentityLink(
                        pending.type(), pending.targetId(), pending.sourceKind());
                previous.stream().filter(old -> sameIdentityKey(old, pending))
                        .forEach(target::putIdentityLink);
            }
            throw failure;
        }
        identities.clear();
        changed();
        releaseIfUnused();
    }

    private void restore(List<Correction> pendingCorrections,
                         List<IdentityLink> pendingIdentities,
                         List<CuratedInstance> pendingInstances,
                         List<Correction> previousCorrections,
                         List<IdentityLink> previousIdentities,
                         List<CuratedInstance> previousInstances) {
        // Only touched keys need rollback; unrelated records may have been added by another
        // tool between staging and Apply and must not be erased.
        for (Correction pending : pendingCorrections) {
            target.remove(pending.type(), pending.qid(), pending.field());
            previousCorrections.stream()
                    .filter(old -> sameCorrectionKey(old, pending))
                    .forEach(target::restore);
        }
        for (IdentityLink pending : pendingIdentities) {
            target.removeIdentityLink(
                    pending.type(), pending.targetId(), pending.sourceKind());
            previousIdentities.stream()
                    .filter(old -> sameIdentityKey(old, pending))
                    .forEach(target::putIdentityLink);
        }
        for (CuratedInstance pending : pendingInstances) {
            target.removeInstance(pending.type(), pending.id());
            previousInstances.stream()
                    .filter(old -> java.util.Objects.equals(old.type(), pending.type())
                            && java.util.Objects.equals(old.id(), pending.id()))
                    .forEach(target::putInstance);
        }
    }

    private void changed() {
        // Copy because a listener may detach itself while responding.
        List.copyOf(listeners).forEach(Runnable::run);
    }

    private void releaseIfUnused() {
        if (!corrections.isEmpty() || !identities.isEmpty() || !instances.isEmpty()
                || !merges.isEmpty() || !listeners.isEmpty()) return;
        synchronized (CurationStaging.class) {
            SESSIONS.remove(target, this);
        }
    }

    private static boolean sameCorrectionKey(Correction a, Correction b) {
        return a.sameTargetField(b);
    }

    private static boolean sameIdentityKey(IdentityLink a, IdentityLink b) {
        return java.util.Objects.equals(a.type(), b.type())
                && java.util.Objects.equals(a.targetId(), b.targetId())
                && java.util.Objects.equals(a.sourceKind(), b.sourceKind());
    }

    private record CorrectionKey(
            String type, String id, String field, AdditiveContribution contribution) { }
    private record AdditiveContribution(Object value, String valueKind,
                                        String referenceType) { }
    private record IdentityKey(String type, String id, String sourceKind) { }
    private record InstanceKey(String type, String id) { }
}

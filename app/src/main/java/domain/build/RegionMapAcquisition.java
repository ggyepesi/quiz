package domain.build;

import domain.datasource.SourceRef;
import dataset.DomainStorage;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.regionmap.RegionMapCatalogue;
import domain.datasource.regionmap.RegionMapDatasourceProvider;
import wikidata.MonolingualTextCodec;

import java.util.TreeSet;

/** Fills selected image fields from a configured region catalogue. */
final class RegionMapAcquisition implements ExternalSourceFamily {
    @Override public String id() { return RegionMapDatasourceProvider.ID; }
    @Override public String displayName() { return "Region maps"; }
    @Override public int summaryOrder() { return 51; }
    @Override public boolean configured(SourceExecutionPlan plan) { return plan != null && plan.acquires(id()); }
    @Override public Outcome empty() { return new Outcome(id(), 0, "", summaryOrder()); }

    @Override public Outcome acquire(Context context) throws Exception {
        var loader = context.services().find(id(), RegionMapCatalogue.Loader.class)
                .orElseGet(() -> new RegionMapCatalogue.Loader(DomainStorage.inDefaultLocation()));
        int count = 0;
        for (var step : context.plan().steps(BindingScope.FIELD_VALUE)) {
            var spec = step.prepared().configuration(RegionMapDatasourceProvider.Spec.class);
            if (spec == null) continue;
            var target = step.target();
            var owner = context.model().findClass(target.className());
            var catalogue = loader.load(spec.catalogue());
            var unmatched = new TreeSet<String>();
            int drawn = 0;
            for (var object : context.pool()) {
                context.cancellation().throwIfCancelled();
                if (!FieldSourceTargeting.applies(context.model(), object, owner, target)) continue;
                String field = target.fieldPath();
                if (target.slot() == SourceBindingSlot.FALLBACK_FIELD_VALUE && object.get(field) != null) continue;
                String code = object.get(spec.codeField()) instanceof String value
                        ? MonolingualTextCodec.text(value).strip() : "";
                var image = catalogue.highlight(code, object.getDisplayName() + " · " + spec.catalogue());
                object.recordFieldAnswer(field, true);
                if (image == null) {
                    object.remove(field);
                    object.recordFieldSource(field, null);
                    unmatched.add(code.isEmpty() ? object.getDisplayName() + " (no region code)" : code);
                } else {
                    object.put(field, image);
                    var boundary = catalogue.region(code);
                    object.recordFieldSource(field, new SourceRef(spec.catalogue(), boundary.id(),
                            boundary.sourceUrl(), catalogue.revision()));
                    drawn++;
                }
            }
            context.log().message(target.className() + "." + target.fieldPath() + " · " + spec.catalogue()
                    + " · drew " + drawn + " map(s)"
                    + (unmatched.isEmpty() ? "" : " · no matching region for " + String.join(", ", unmatched)) + "\n");
            count += drawn;
        }
        return outcome(count);
    }

    private Outcome outcome(int count) {
        return new Outcome(id(), count, count + " highlighted map(s)", summaryOrder());
    }
}

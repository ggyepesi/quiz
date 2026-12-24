package domain.workbench.execution.ui;

import domain.DomainModel;
import domain.config.DatasourceClass;
import domain.config.DatasourceResultViews;
import domain.config.GeneratedProjectModel;
import domain.config.OpenMapBinding;
import domain.datasource.Datasources;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceRuntimeServices;
import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.render.HostedFieldPanel;
import objectview.viewconfig.ViewConfig;

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** Projects named map fields into the instances view. The saved field graph stays unchanged. */
final class OpenMapFields {
    record Request(String title, MapViewOperation method, String argument,
                   DatasourceClass resultClass, ViewConfig resultView, MapViewOperation.Appearance appearance, String extent,
                   List<MapGeometryLayers.Layer> geometryLayers) { }

    private record FieldCall(SourceBinding binding, MapViewOperation method,
            DatasourceClass.Method declaration, ViewConfig resultView) { }

    private OpenMapFields() { }

    static FieldSchema schema(GeneratedProjectModel model, DomainModel domain, String type,
            Supplier<SourceRuntimeServices> services, Function<Viewable, MapViewOperation.LinkedCard> contextTarget) {
        FieldSchema original = domain.fieldSchema(type);
        var clazz = model.findClass(type);
        if (original == null) return null;
        var calls = new java.util.LinkedHashMap<String, FieldCall>();
        var fields = new ArrayList<>(original.fields());
        for (var call : OpenMapBinding.calls(model, clazz)) {
            String name = call.name();
            if (name.isBlank() || original.field(name) != null) continue;
            try {
                var method = OpenMapBinding.resolve(model, call.binding(), Datasources.standard());
                var declaration = OpenMapBinding.declaration(model, call.binding());
                var resultView = DatasourceResultViews.read(declaration.owner(), call.resultView());
                calls.put(name, new FieldCall(call.binding(), method, declaration, resultView));
                fields.add(FieldRef.of(name, FieldKind.TEXT, method.outputSchema().kind().toString(),
                        false, false, false));
            } catch (IllegalArgumentException | IllegalStateException unavailable) {
                continue;
            }
        }
        if (calls.isEmpty()) return original;
        var declared = List.copyOf(fields);
        // Redrawing a card reuses only the disclosure key. The field value and its
        // backing field set belong to the rendering that created them.
        var disclosureKeys = Collections.synchronizedMap(new IdentityHashMap<Viewable, java.util.Map<String, Object>>());
        return new FieldSchema() {
            @Override public List<FieldRef> fields() { return declared; }

            @Override public Object readViewValue(Viewable owner, String field, FieldSet backing) {
                var call = calls.get(field);
                if (call == null) return original.readViewValue(owner, field, backing);
                String argument = OpenMapBinding.argument(call.binding(), call.method(), backing, owner.getIdentifier());
                if (argument.isBlank()) return null;
                var declaration = call.declaration();
                var request = new Request(owner.getDisplayName(), call.method(), argument, declaration.owner(),
                        call.resultView(), OpenMapBinding.appearance(call.binding()),
                        OpenMapBinding.extent(call.binding(), call.method().blindExtents()), declaration.geometryLayers());
                var key = disclosureKeys.computeIfAbsent(owner, ignored -> new java.util.concurrent.ConcurrentHashMap<>())
                        .computeIfAbsent(field, ignored -> new Object());
                return new MapField(key, request, services, call.binding(), backing, contextTarget);
            }
        };
    }

    static MapViewOperation.LinkedCard linkedCard(GeneratedProjectModel model, DomainModel domain,
            String type, Viewable card) {
        var calls = OpenMapBinding.calls(model, model.findClass(type));
        if (calls.isEmpty()) return null;
        var binding = calls.getFirst().binding();
        try {
            var method = OpenMapBinding.resolve(model, binding, Datasources.standard());
            String argument = OpenMapBinding.argument(binding, method,
                    FieldSet.of(card, domain.fieldSchema(type)), card.getIdentifier());
            if (argument.isBlank()) return null;
            var reference = new MapViewOperation.RecordLink(model.name(), type, card.getIdentifier());
            return new MapViewOperation.LinkedCard(reference, card.getDisplayName(), method, argument);
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            return null;
        }
    }

    private record MapField(Object disclosureKey, Request request, Supplier<SourceRuntimeServices> services, SourceBinding binding,
            FieldSet fields, Function<Viewable, MapViewOperation.LinkedCard> contextTarget) implements HostedFieldPanel {
        @Override public JComponent open(boolean thumbnails, Runnable resized) {
            var context = OpenMapBinding.context(binding, request.method(), fields, contextTarget);
            return new CardMapView(request, services, context, thumbnails, resized);
        }

        @Override public String toString() { return ""; }
    }
}

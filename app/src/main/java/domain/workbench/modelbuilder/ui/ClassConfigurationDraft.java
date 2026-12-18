package domain.workbench.modelbuilder.ui;

import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModelStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Reads the shared class editors without changing their controls or the model. */
final class ClassConfigurationDraft {
    private final GeneratedClassModel applied;
    private final List<Section> sections;
    private final GeneratedProjectModelStore store;

    private record Section(Consumer<GeneratedClassModel> write, Projection initial) { }

    record Changes(List<Consumer<GeneratedClassModel>> writers, String refusal) {
        void writeTo(GeneratedClassModel target) {
            writers.forEach(writer -> writer.accept(target));
        }
    }

    private record Projection(GeneratedClassModel value, String refusal) { }

    ClassConfigurationDraft(GeneratedClassModel applied, List<Consumer<GeneratedClassModel>> writers,
            GeneratedProjectModelStore store) {
        this.applied = applied.copy();
        this.store = store;
        sections = writers.stream().map(writer -> new Section(writer, project(writer))).toList();
    }

    Changes changes() {
        var changed = new ArrayList<Consumer<GeneratedClassModel>>();
        for (var section : sections) {
            var current = project(section.write());
            var initial = section.initial();
            if (current.refusal() != null) {
                if (!Objects.equals(current.refusal(), initial.refusal())) {
                    return new Changes(List.of(), current.refusal());
                }
            } else if (initial.refusal() != null
                    || !store.sameConfiguration(initial.value(), current.value())) {
                changed.add(section.write());
            }
        }
        return new Changes(List.copyOf(changed), null);
    }

    // Compare each section with what it showed on entry. Applying an alias, for
    // example, must not rewrite a population or aggregate the user merely inspected.
    private Projection project(Consumer<GeneratedClassModel> writer) {
        var copy = applied.copy();
        try {
            writer.accept(copy);
            return new Projection(copy, null);
        } catch (IllegalArgumentException ex) {
            return new Projection(null, ex.getMessage());
        }
    }
}

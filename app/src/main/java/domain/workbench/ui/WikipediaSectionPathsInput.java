package domain.workbench.ui;

import domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleSectionSpec;
import domain.runtime.WikidataDynamicObject;
import domain.workbench.execution.ui.SwingQueryRunner;

import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.function.Supplier;

/** Edits the fallback order; selecting a row only selects what to move or remove. */
final class WikipediaSectionPathsInput extends JPanel {
    private final String stored;
    private final List<String> storedPaths;
    private final OrderedChoiceList<String> paths =
            new OrderedChoiceList<>(true, UnaryOperator.identity(), path -> path.toLowerCase(Locale.ROOT));

    WikipediaSectionPathsInput(String stored, Supplier<List<WikidataDynamicObject>> instances,
            Supplier<SwingQueryRunner> runner, Runnable changed) {
        super(new BorderLayout());
        this.stored = stored;
        storedPaths = ArticleSectionSpec.parse(stored).paths();
        paths.show(storedPaths, List.of());
        paths.onChange(changed);
        paths.chooseUsing("Add section…", () ->
                WikipediaSectionPicker.choose(this, instances.get(), runner.get(), paths.chosen(), paths::append));
        add(paths, BorderLayout.CENTER);
    }

    String value() {
        var chosen = paths.chosen();
        return chosen.equals(storedPaths) ? stored : new ArticleSectionSpec(chosen).encode();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        paths.setEditingEnabled(enabled);
    }
}

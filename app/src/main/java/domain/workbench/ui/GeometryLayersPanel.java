package domain.workbench.ui;

import domain.datasource.api.MapGeometryLayers.Layer;
import objectview.utils.swing.GridBagUtils;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.GridBagLayout;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** Displays the declared geometry layers in priority order, with navigation supplied by the host. */
public final class GeometryLayersPanel extends JPanel {
    public GeometryLayersPanel() {
        super(new GridBagLayout());
        setBorder(BorderFactory.createTitledBorder("Geometry layers"));
    }

    public void showLayers(List<Layer> layers, Function<Layer, String> tooltip, Consumer<Layer> open) {
        removeAll();
        for (int row = 0; row < layers.size(); row++) {
            var layer = layers.get(row);
            var link = new JButton(layer.name());
            link.setName("datasource.geometry-layer." + layer.resource());
            link.setToolTipText(tooltip.apply(layer));
            link.addActionListener(event -> open.accept(layer));
            GridBagUtils.labeledRow(this, row, "Priority " + layer.priority(), link);
        }
        if (layers.isEmpty()) GridBagUtils.labeledRow(this, 0, "", new JLabel("None declared"));
        revalidate();
        repaint();
    }
}

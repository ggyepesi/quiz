package domain.workbench.ui;

import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.RelationRoute;
import domain.datasource.persistence.RelationRouteJsonCodec;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.datasource.wikidata.WikidataRouteRelation;
import domain.membership.CorroboratedMembership.Kind;
import wikidata.ui.WikidataIdText;
import wikidata.ui.WikidataLinks;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Structural editor for a persisted finite relation-route list. */
final class RelationRoutesInput extends JPanel {
    private final String providerId;
    private final WikidataIdText summary = new WikidataIdText();
    private final JButton configure = new JButton("Edit Wikidata relationships…");
    private List<RelationRoute> routes;
    private final Runnable changed;

    RelationRoutesInput(String providerId, String value, Runnable changed) {
        super(new BorderLayout(6, 0));
        this.providerId = providerId == null ? "" : providerId.trim();
        this.changed = changed == null ? () -> { } : changed;
        this.routes = RelationRouteJsonCodec.parse(value, this.providerId);
        ReadOnlyText.keep(summary);
        configure.addActionListener(event -> edit());
        add(summary, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        actions.add(configure);
        add(actions, BorderLayout.SOUTH);
        refreshSummary();
    }

    String value() { return RelationRouteJsonCodec.write(routes, providerId); }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        configure.setEnabled(enabled);
    }

    private void edit() {
        RouteTableModel model = new RouteTableModel(routes);
        JTable table = new JTable(model);
        table.setFillsViewportHeight(true);
        table.setRowHeight(Math.max(table.getRowHeight(), 24));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getColumnModel().getColumn(2).setCellEditor(new DefaultCellEditor(
                new JComboBox<>(WikidataRouteRelation.Kind.values())));
        table.getColumnModel().getColumn(4).setCellEditor(new DefaultCellEditor(
                new JComboBox<>(GraphTraversalDirection.values())));
        var claim = new JComboBox<>(new String[] {
                claimLabel(null), claimLabel(Kind.GROUP_LIST), claimLabel(Kind.MEMBER_CLAIM)});
        table.getColumnModel().getColumn(RouteTableModel.CLAIM).setCellEditor(new DefaultCellEditor(claim));
        WikidataLinks.installOnColumn(table, 3);
        WikidataLinks.installOnColumn(table, RouteTableModel.ABSENT_QUALIFIER);

        JButton addRoute = new JButton("Add route");
        JButton addStep = new JButton("Add step");
        JButton remove = new JButton("Remove step");
        addRoute.addActionListener(event -> {
            int row = model.addRoute();
            table.getSelectionModel().setSelectionInterval(row, row);
        });
        addStep.addActionListener(event -> {
            int row = model.addStep(table.getSelectedRow());
            table.getSelectionModel().setSelectionInterval(row, row);
        });
        remove.addActionListener(event -> model.remove(table.getSelectedRow()));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        actions.add(addRoute);
        actions.add(addStep);
        actions.add(remove);

        JTextArea preview = new JTextArea(6, 60);
        preview.setEditable(false);
        preview.setLineWrap(true);
        preview.setWrapStyleWord(true);
        Runnable showPreview = () -> preview.setText(preview(model));
        model.addTableModelListener(event -> showPreview.run());
        showPreview.run();
        JPanel south = new JPanel(new BorderLayout(4, 4));
        south.add(actions, BorderLayout.NORTH);
        south.add(new JScrollPane(preview), BorderLayout.CENTER);

        JPanel content = new JPanel(new BorderLayout(6, 6));
        content.add(new JLabel("Rows with the same route name form one ordered path. "
                + "The membership claim belongs to the whole route."), BorderLayout.NORTH);
        content.add(new JScrollPane(table), BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);

        Window owner = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(owner, "Edit Wikidata relationships",
                Dialog.ModalityType.APPLICATION_MODAL);
        JButton apply = new JButton("Use routes");
        JButton cancel = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(cancel);
        buttons.add(apply);
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        root.add(content, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(root);
        cancel.addActionListener(event -> dialog.dispose());
        apply.addActionListener(event -> {
            if (table.isEditing()) table.getCellEditor().stopCellEditing();
            try {
                List<RelationRoute> edited = model.routes();
                if (edited.isEmpty()) {
                    throw new IllegalArgumentException("Add at least one route");
                }
                routes = edited;
                refreshSummary();
                changed.run();
                dialog.dispose();
            } catch (IllegalArgumentException invalid) {
                JOptionPane.showMessageDialog(dialog, invalid.getMessage(),
                        "Routes not applied", JOptionPane.WARNING_MESSAGE);
            }
        });
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setSize(990, 430);
        dialog.setMinimumSize(new Dimension(650, 300));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    /** The exact routes and the requests each step makes, or why they are invalid. */
    static String preview(RouteTableModel model) {
        List<RelationRoute> edited;
        try {
            edited = model.routes();
        } catch (IllegalArgumentException invalid) {
            return "Not valid yet: " + invalid.getMessage();
        }
        if (edited.isEmpty()) return "No routes. Add at least one route.";
        StringBuilder text = new StringBuilder();
        for (RelationRoute route : edited) {
            text.append(route.label());
            if (route.membershipClaimKind() != null) text.append(" — ").append(claimLabel(route.membershipClaimKind()));
            text.append('\n');
            domain.build.WikidataGraphAdjacencyAcquisition
                    .requestEstimate(route)
                    .forEach(line -> text.append("  ").append(line).append('\n'));
        }
        if (WikidataRelationRouteSpec.isDirectIncomingProperty(edited)) {
            text.append("With a published link population, read its outgoing statements in Wikidata entity batches and match them to the owners.\n");
        }
        return text.append("Adjacency an earlier route already read is not requested "
                + "again.").toString();
    }

    private void refreshSummary() {
        summary.setPlainText(routes.isEmpty() ? "None configured"
                : routes.stream().map(RelationRoutesInput::describeRoute).collect(Collectors.joining("\n")));
    }

    private static String describeRoute(RelationRoute route) {
        String header = route.label() + (route.membershipClaimKind() == null ? ""
                : " (" + claimLabel(route.membershipClaimKind()) + ")");
        if (route.steps().size() == 1) return header + ": " + describeStep(route.steps().getFirst());
        var lines = new ArrayList<String>();
        lines.add(header);
        for (int i = 0; i < route.steps().size(); i++) {
            lines.add("Step " + (i + 1) + ": " + describeStep(route.steps().get(i)));
        }
        return String.join("\n", lines);
    }

    private static String describeStep(RelationRoute.Step step) {
        var relation = WikidataRouteRelation.parse(step.relation());
        String property = relation == null ? step.relation().relationId() : switch (relation.kind()) {
            case PROPERTY -> relation.pid();
            case STATEMENT_VALUE -> relation.pid() + " (preferred and normal statements"
                    + (relation.absentQualifier().isEmpty() ? "" : " without " + relation.absentQualifier()) + ")";
            case STATEMENT -> relation.pid() + " statement";
            case QUALIFIER -> relation.pid() + " qualifier";
        };
        return step.direction() == GraphTraversalDirection.INCOMING
                ? "Related record → " + property + " → this record"
                : "This record → " + property + " → related record";
    }

    private static String claimLabel(Kind kind) {
        return kind == null ? "Not set" : switch (kind) {
            case GROUP_LIST -> "Group-side list";
            case MEMBER_CLAIM -> "Member-side claim";
        };
    }

    private static final class Row {
        String routeId;
        String label;
        WikidataRouteRelation.Kind kind;
        String pid;
        String absentQualifier = "";
        GraphTraversalDirection direction;

        Row(String routeId, String label, WikidataRouteRelation.Kind kind, String pid,
                GraphTraversalDirection direction) {
            this.routeId = routeId;
            this.label = label;
            this.kind = kind;
            this.pid = pid;
            this.direction = direction;
        }
    }

    static final class RouteTableModel extends AbstractTableModel {
        private static final String[] COLUMNS = {
                "Route", "Step", "Relation kind", "Property", "Direction", "Membership claim", "Without qualifier"};
        static final int CLAIM = 5;
        static final int ABSENT_QUALIFIER = 6;
        private final List<Row> rows = new ArrayList<>();
        private final Map<String, Kind> membershipKinds = new LinkedHashMap<>();
        private int nextRoute = 1;

        RouteTableModel(List<RelationRoute> routes) {
            for (RelationRoute route : routes) {
                membershipKinds.put(route.id(), route.membershipClaimKind());
                for (RelationRoute.Step step : route.steps()) {
                    rows.add(row(route, step));
                }
                nextRoute++;
            }
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int column) { return COLUMNS[column]; }
        @Override public boolean isCellEditable(int row, int column) {
            return column != 1 && (column != CLAIM || stepNumber(row) == 1)
                    && (column != ABSENT_QUALIFIER
                        || rows.get(row).kind == WikidataRouteRelation.Kind.STATEMENT_VALUE);
        }
        @Override public Class<?> getColumnClass(int column) {
            return column == 1 ? Integer.class
                    : column == 2 ? WikidataRouteRelation.Kind.class
                    : column == 4 ? GraphTraversalDirection.class : String.class;
        }
        @Override public Object getValueAt(int row, int column) {
            Row value = rows.get(row);
            return switch (column) {
                case 0 -> value.label;
                case 1 -> stepNumber(row);
                case 2 -> value.kind;
                case 3 -> value.pid;
                case 4 -> value.direction;
                case CLAIM -> stepNumber(row) == 1 ? claimLabel(membershipKinds.get(value.routeId)) : "";
                case ABSENT_QUALIFIER -> value.absentQualifier;
                default -> "";
            };
        }
        @Override public void setValueAt(Object value, int row, int column) {
            Row current = rows.get(row);
            switch (column) {
                case 0 -> {
                    String label = value == null ? "" : value.toString().trim();
                    for (Row candidate : rows) {
                        if (candidate.routeId.equals(current.routeId)) candidate.label = label;
                    }
                    fireTableDataChanged();
                }
                case 2 -> {
                    current.kind = (WikidataRouteRelation.Kind) value;
                    if (current.kind != WikidataRouteRelation.Kind.STATEMENT_VALUE) current.absentQualifier = "";
                }
                case 3 -> current.pid = value == null ? "" : value.toString().trim().toUpperCase();
                case 4 -> current.direction = (GraphTraversalDirection) value;
                case ABSENT_QUALIFIER -> current.absentQualifier = value == null ? "" : value.toString().strip();
                case CLAIM -> {
                    if (stepNumber(row) != 1) return;
                    membershipKinds.remove(current.routeId);
                    for (Kind kind : Kind.values()) {
                        if (claimLabel(kind).equals(value)) membershipKinds.put(current.routeId, kind);
                    }
                }
                default -> { }
            }
            fireTableRowsUpdated(row, row);
        }

        int addRoute() {
            String id = "route-" + nextRoute++;
            while (containsRoute(id)) id = "route-" + nextRoute++;
            rows.add(new Row(id, "New route", WikidataRouteRelation.Kind.PROPERTY, "P40",
                    GraphTraversalDirection.OUTGOING));
            int index = rows.size() - 1;
            fireTableRowsInserted(index, index);
            return index;
        }

        private boolean containsRoute(String id) {
            for (Row row : rows) if (row.routeId.equals(id)) return true;
            return false;
        }

        int addStep(int selected) {
            if (selected < 0 || selected >= rows.size()) return addRoute();
            Row route = rows.get(selected);
            int at = selected + 1;
            while (at < rows.size() && rows.get(at).routeId.equals(route.routeId)) at++;
            rows.add(at, new Row(route.routeId, route.label, WikidataRouteRelation.Kind.PROPERTY, "P40",
                    GraphTraversalDirection.OUTGOING));
            fireTableRowsInserted(at, at);
            return at;
        }

        void remove(int selected) {
            if (selected < 0 || selected >= rows.size()) return;
            String id = rows.remove(selected).routeId;
            if (!containsRoute(id)) membershipKinds.remove(id);
            fireTableDataChanged();
        }

        List<RelationRoute> routes() {
            LinkedHashMap<String, List<Row>> byRoute = new LinkedHashMap<>();
            rows.forEach(row -> byRoute.computeIfAbsent(row.routeId,
                    ignored -> new ArrayList<>()).add(row));
            List<RelationRoute> result = new ArrayList<>();
            for (Map.Entry<String, List<Row>> entry : byRoute.entrySet()) {
                List<Row> members = entry.getValue();
                String label = members.getFirst().label;
                if (label == null || label.isBlank()) {
                    throw new IllegalArgumentException("Every route needs a name");
                }
                List<RelationRoute.Step> steps = new ArrayList<>();
                for (Row row : members) {
                    steps.add(new RelationRoute.Step(
                            new WikidataRouteRelation(row.kind, row.pid, row.absentQualifier).relation(),
                            row.direction));
                }
                result.add(new RelationRoute(entry.getKey(), label, steps, membershipKinds.get(entry.getKey())));
            }
            // The same typed-walk rules the saved recipe is checked against, so the
            // dialog refuses what configuration would refuse later.
            if (!result.isEmpty()) new domain.datasource.wikidata.WikidataRelationRouteSpec(result);
            return List.copyOf(result);
        }

        private int stepNumber(int row) {
            String route = rows.get(row).routeId;
            int number = 1;
            for (int index = row - 1; index >= 0
                    && rows.get(index).routeId.equals(route); index--) number++;
            return number;
        }

        private static Row row(RelationRoute route, RelationRoute.Step step) {
            WikidataRouteRelation relation = WikidataRouteRelation.parse(step.relation());
            if (relation == null) {
                throw new IllegalArgumentException("Not a Wikidata route relation: "
                        + step.relation().relationId());
            }
            var row = new Row(route.id(), route.label(), relation.kind(), relation.pid(), step.direction());
            row.absentQualifier = relation.absentQualifier();
            return row;
        }
    }
}

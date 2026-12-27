package domain.datasource.wikipedia;

import domain.datasource.evidence.WikipediaArticle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Literal projection of data rows from one configured retained Wikipedia table. */
public final class WikipediaTableRows {
    private WikipediaTableRows() { }

    private static final Pattern TABLE_WHITESPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern LETTERED_ENTRY = Pattern.compile("(?<!\\S)([a-z])\\)\\s+");
    private static final Pattern EMPTY_ENTRY = Pattern.compile("[/—–-]+");

    public record SelectedCell(
            String column,
            String text,
            List<WikipediaArticle.ArticleLink> links,
            List<WikipediaArticle.TableCell> sourceCells) {
        public SelectedCell {
            column = clean(column);
            text = clean(text);
            links = links == null ? List.of() : List.copyOf(links);
            sourceCells = sourceCells == null ? List.of() : List.copyOf(sourceCells);
        }
    }

    public record LinkedEntry(String title, String text) { }

    /** Project the first article link in each line kept by the HTML table reader. */
    public static List<LinkedEntry> linkedEntries(SelectedCell selection) {
        var entries = new ArrayList<LinkedEntry>();
        for (var cell : selection.sourceCells()) {
            int start = cell.start();
            for (String line : cell.value().lines().toList()) {
                int end = start + line.length();
                for (var link : cell.links()) {
                    if (link.start() < start || link.end() > end) continue;
                    entries.add(new LinkedEntry(link.targetTitle(), line));
                    break;
                }
                start = end + 1;
            }
        }
        return List.copyOf(entries);
    }

    public record SelectedRow(
            String sectionPath,
            String table,
            String displayColumn,
            String displayText,
            List<WikipediaArticle.ArticleLink> displayLinks,
            List<SelectedCell> cells,
            int start,
            int end,
            WikipediaArticle.ArticleTable sourceTable) {
        public SelectedRow {
            sectionPath = clean(sectionPath);
            table = clean(table);
            displayColumn = clean(displayColumn);
            displayText = clean(displayText);
            displayLinks = displayLinks == null ? List.of() : List.copyOf(displayLinks);
            cells = cells == null ? List.of() : List.copyOf(cells);
        }
    }

    /** The display cell identifies a row within its table, with a separate occurrence for repeats. */
    public static String rowKey(SelectedRow row) {
        return row.sectionPath() + '\0' + row.table() + '\0' + row.displayColumn() + '\0' + row.displayText();
    }

    public static String instanceId(String ownerType, String ownerId, String field, SelectedRow row, int occurrence) {
        String material = ownerType + '\0' + ownerId + '\0' + field + '\0' + rowKey(row) + '\0' + occurrence;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
            return "wikipedia-table-row:" + HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    /** Returns the cell only when the selected row has exactly one such column. */
    public static SelectedCell cell(SelectedRow row, String column) {
        var cells = row.cells().stream().filter(cell -> same(cell.column(), column)).toList();
        return cells.size() == 1 ? cells.getFirst() : null;
    }

    public record Selection(
            List<SelectedRow> rows,
            int matchingSections,
            int matchingTables) {
        public Selection {
            rows = rows == null ? List.of() : List.copyOf(rows);
        }
    }

    /** Reads the retained hierarchy; it never parses flattened article text. */
    public static Selection select(
            WikipediaArticle article,
            String sectionPath,
            String tableName,
            String displayColumn) {
        return select(article, sectionPath, tableName, displayColumn, "");
    }

    /** Reads each data row, including those without a value in the identifying column. */
    public static Selection selectAll(WikipediaArticle article, String sectionPath, String tableName,
            String displayColumn, List<String> requiredColumns) {
        return select(article, sectionPath, tableName, displayColumn, "", null, requiredColumns);
    }

    public static Selection select(WikipediaArticle article,
            WikipediaDatasourceProvider.ArticleTableRowInstanceSpec spec) {
        return select(article, spec.sectionPath(), spec.table(), spec.displayColumn(), spec.contextColumn());
    }

    /** Selects a column wherever it appears in the article's tables. */
    public static Selection selectColumn(WikipediaArticle article, String column) {
        return select(article, null, "", column, "");
    }

    enum FilterComparison {
        CELL_TEXT("Cell text"),
        EXCLUDE_CELL_TEXT("Exclude cell text"),
        LINKED_ARTICLE("Linked article title");

        final String label;

        FilterComparison(String label) { this.label = label; }

        static FilterComparison configured(String value) {
            if (value.isBlank()) return CELL_TEXT;
            for (var comparison : values()) {
                if (comparison.label.equals(value)) return comparison;
            }
            throw new IllegalArgumentException("Unknown table filter comparison: " + value);
        }
    }

    static Selection selectColumn(WikipediaArticle article, String column,
            String filterColumn, List<String> values, FilterComparison comparison) {
        return select(article, null, "", column, "", new RowFilter(filterColumn, values, comparison));
    }

    private static Selection select(WikipediaArticle article, String sectionPath,
            String tableName, String displayColumn, String contextColumn) {
        return select(article, sectionPath, tableName, displayColumn, contextColumn, null);
    }

    private static Selection select(WikipediaArticle article, String sectionPath,
            String tableName, String displayColumn, String contextColumn, RowFilter filter) {
        return select(article, sectionPath, tableName, displayColumn, contextColumn, filter, null);
    }

    private static Selection select(WikipediaArticle article, String sectionPath,
            String tableName, String displayColumn, String contextColumn, RowFilter filter,
            List<String> requiredColumns) {
        if (article == null || sectionPath != null && clean(sectionPath).isBlank()
                || clean(displayColumn).isBlank()) {
            return new Selection(List.of(), 0, 0);
        }
        Mutable result = new Mutable();
        for (WikipediaArticle.Section section : article.sections()) {
            select(section, "", sectionPath, tableName, displayColumn, contextColumn, filter, requiredColumns, result);
        }
        return new Selection(result.rows, result.sections, result.tables);
    }

    private static void select(
            WikipediaArticle.Section section,
            String parentPath,
            String configuredSection,
            String configuredTable,
            String displayColumn,
            String contextColumn,
            RowFilter filter,
            List<String> requiredColumns,
            Mutable result) {
        String path = parentPath.isBlank()
                ? section.heading() : parentPath + " > " + section.heading();
        if (configuredSection == null || same(path, configuredSection)) {
            result.sections++;
            for (WikipediaArticle.Block block : section.blocks()) {
                WikipediaArticle.ArticleTable table = block.table();
                if (table == null || !matchesTable(table, configuredTable)) continue;
                List<Row> grid = grid(table);
                Header header = header(grid, displayColumn);
                if (header == null || requiredColumns != null && requiredColumns.stream()
                        .anyMatch(column -> columns(header, column).size() != 1)) continue;
                List<Column> filters = filter == null ? List.of() : columns(header, filter.column());
                if (filter != null && filters.isEmpty()) continue;
                if (!contextColumn.isBlank()) {
                    List<Column> names = columns(header, displayColumn);
                    List<Column> contexts = columns(header, contextColumn);
                    // The source repeats the two headers in the same order. A different
                    // number of columns is not a reliable pairing.
                    if (names.size() != contexts.size()) continue;
                    result.tables++;
                    for (int index = header.rowIndex() + 1; index < grid.size(); index++) {
                        var row = grid.get(index);
                        for (int pair = 0; pair < names.size(); pair++) {
                            addEntries(result, path, table, row, names.get(pair), contexts.get(pair));
                        }
                    }
                    continue;
                }
                result.tables++;
                for (int index = header.rowIndex() + 1; index < grid.size(); index++) {
                    Row row = grid.get(index);
                    if (filter != null && !filter.matches(row, filters)) continue;
                    List<SelectedCell> selectedCells = new ArrayList<>();
                    for (Column column : header.columns()) {
                        var cell = selectedCell(dataCells(row, column), column.label());
                        if (cell != null) selectedCells.add(cell);
                    }
                    SelectedCell display = selectedCells.stream()
                            .filter(cell -> same(cell.column(), displayColumn))
                            .findFirst().orElse(null);
                    if (display == null && (requiredColumns == null || selectedCells.isEmpty())) continue;
                    result.rows.add(new SelectedRow(path, tableName(table), display == null ? displayColumn : display.column(),
                            display == null ? "" : display.text(), display == null ? List.of() : display.links(), selectedCells,
                            row.source().start(), row.source().end(), table));
                }
            }
        }
        for (WikipediaArticle.Section child : section.sections()) {
            select(child, path, configuredSection, configuredTable, displayColumn, contextColumn, filter, requiredColumns, result);
        }
    }

    /** Link evidence by authored header, using the same logical grid as selection. */
    public static List<SelectedCell> linkedColumns(WikipediaArticle.ArticleTable table) {
        var rows = grid(table);
        return rows.stream().flatMap(row -> row.cells().stream())
                .filter(PlacedCell::columnHeader).map(placed -> placed.cell().value())
                .filter(label -> !label.isBlank()).distinct().map(label -> {
                    Header header = header(rows, label);
                    var cells = rows.subList(header.rowIndex() + 1, rows.size()).stream()
                            .flatMap(row -> columns(header, label).stream()
                                    .flatMap(column -> dataCells(row, column).stream()))
                            .distinct().toList();
                    return selectedCell(cells, label);
                }).filter(cell -> cell != null && !cell.links().isEmpty()).toList();
    }

    private static List<Column> columns(Header header, String label) {
        return header.columns().stream().filter(column -> same(column.label(), label)).toList();
    }

    private static List<WikipediaArticle.TableCell> dataCells(Row row, Column column) {
        return dataCells(row.cells(), column);
    }

    private static SelectedCell selectedCell(List<WikipediaArticle.TableCell> cells, String label) {
        if (cells.isEmpty()) return null;
        return new SelectedCell(label, cells.stream().map(WikipediaArticle.TableCell::value)
                .filter(value -> !clean(value).isBlank()).collect(Collectors.joining(" ")),
                cells.stream().flatMap(cell -> cell.links().stream()).distinct().toList(), cells);
    }

    private static void addEntries(Mutable result, String path, WikipediaArticle.ArticleTable table,
            Row row, Column name, Column context) {
        var labels = dataCells(row, name);
        var details = dataCells(row, context);
        // A merged cell spanning the label and context is not an authored pair.
        if (labels.size() != 1 || details.size() != 1 || labels.getFirst() == details.getFirst()) return;
        var label = labels.getFirst();
        var detail = selectedCell(details, context.label());
        for (var range : entryRanges(label.value())) {
            String text = label.value().substring(range.start(), range.end()).strip();
            if (text.isEmpty() || EMPTY_ENTRY.matcher(text).matches()) continue;
            int start = label.start() + range.start();
            int end = label.start() + range.end();
            var links = label.links().stream()
                    .filter(link -> link.start() >= start && link.end() <= end).toList();
            // A link within a description is evidence to show, not an identity to resolve.
            var identifying = links.stream().filter(link -> same(text, link.text())).toList();
            result.rows.add(new SelectedRow(path, tableName(table), name.label(), text,
                    identifying, List.of(new SelectedCell(name.label(), text, links, List.of()), detail), start, end, table));
        }
    }

    private record Range(int start, int end) { }

    private static List<Range> entryRanges(String text) {
        var matcher = LETTERED_ENTRY.matcher(text);
        var whole = List.of(new Range(0, text.length()));
        if (!matcher.find() || matcher.start() != 0 || !"a".equals(matcher.group(1))) return whole;
        var ranges = new ArrayList<Range>();
        int start = matcher.end();
        char expected = 'b';
        while (matcher.find()) {
            if (matcher.group(1).charAt(0) != expected++) return whole;
            ranges.add(new Range(start, matcher.start()));
            start = matcher.end();
        }
        ranges.add(new Range(start, text.length()));
        return List.copyOf(ranges);
    }

    private static Header header(List<Row> rows, String displayColumn) {
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            List<Column> columns = rows.get(rowIndex).cells().stream()
                    .filter(PlacedCell::columnHeader)
                    .map(placed -> new Column(placed.startColumn(), placed.endColumn(),
                            placed.cell().value()))
                    .toList();
            if (columns.stream().anyMatch(column -> same(column.label(), displayColumn))) {
                return new Header(rowIndex, columns);
            }
        }
        return null;
    }

    private static List<WikipediaArticle.TableCell> dataCells(List<PlacedCell> row, Column column) {
        return row.stream().filter(placed -> !placed.columnHeader()
                        && placed.startColumn() < column.endColumn() && placed.endColumn() > column.startColumn())
                .map(PlacedCell::cell).toList();
    }

    /** Places cells in their logical columns, including authored row/column spans. */
    private static List<Row> grid(WikipediaArticle.ArticleTable table) {
        ArrayList<Row> rows = new ArrayList<>();
        Map<Integer, SpannedCell> occupied = Map.of();
        for (WikipediaArticle.TableRow source : table.rows()) {
            ArrayList<PlacedCell> placed = new ArrayList<>();
            int column = 0;
            for (WikipediaArticle.TableCell cell : source.cells()) {
                int width = Math.max(1, cell.columnSpan());
                while (!free(occupied, column, width)) column++;
                placed.add(new PlacedCell(column, column + width, cell, source.columnHeader(cell)));
                column += width;
            }
            rows.add(new Row(source, List.copyOf(placed), occupied.values().stream()
                    .map(SpannedCell::cell).distinct().toList()));

            LinkedHashMap<Integer, SpannedCell> next = new LinkedHashMap<>();
            occupied.forEach((index, value) -> {
                if (value.remaining() > 1) next.put(index, new SpannedCell(value.cell(), value.remaining() - 1));
            });
            for (PlacedCell value : placed) {
                int remaining = Math.max(1, value.cell().rowSpan()) - 1;
                if (remaining == 0) continue;
                for (int index = value.startColumn(); index < value.endColumn(); index++) {
                    next.put(index, new SpannedCell(value, remaining));
                }
            }
            occupied = Map.copyOf(next);
        }
        return List.copyOf(rows);
    }

    private static boolean free(Map<Integer, SpannedCell> occupied, int start, int width) {
        for (int index = start; index < start + width; index++) {
            if (occupied.containsKey(index)) return false;
        }
        return true;
    }

    private static boolean matchesTable(
            WikipediaArticle.ArticleTable table, String configured) {
        return clean(configured).isBlank() || same(table.caption(), configured)
                || same(table.getDisplayName(), configured);
    }

    private static String tableName(WikipediaArticle.ArticleTable table) {
        return table.caption().isBlank() ? table.getDisplayName() : table.caption();
    }

    private static boolean same(String left, String right) {
        return comparisonText(left).equalsIgnoreCase(comparisonText(right));
    }

    private static String comparisonText(String value) {
        return TABLE_WHITESPACE.matcher(clean(value)).replaceAll(" ").strip();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private record Header(int rowIndex, List<Column> columns) { }
    private record Column(int startColumn, int endColumn, String label) { }
    private record Row(WikipediaArticle.TableRow source, List<PlacedCell> cells, List<PlacedCell> carried) { }
    private record SpannedCell(PlacedCell cell, int remaining) { }

    private record RowFilter(String column, List<String> values, FilterComparison comparison) {
        boolean matches(Row row, List<Column> columns) {
            // A carried cell can still describe this row. Only the links authored in this
            // row's own display cell are candidates.
            var cells = columns.stream().flatMap(column ->
                    java.util.stream.Stream.concat(
                            dataCells(row, column).stream(),
                            dataCells(row.carried(), column).stream())).toList();
            var candidates = comparison == FilterComparison.LINKED_ARTICLE
                    ? cells.stream().flatMap(cell -> cell.links().stream())
                            .map(WikipediaArticle.ArticleLink::targetTitle)
                    : cells.stream().map(WikipediaArticle.TableCell::value);
            boolean matched = candidates.anyMatch(candidate ->
                    values.stream().anyMatch(value -> same(candidate, value)));
            return comparison == FilterComparison.EXCLUDE_CELL_TEXT
                    ? !cells.isEmpty() && !matched : matched;
        }
    }
    private record PlacedCell(
            int startColumn, int endColumn, WikipediaArticle.TableCell cell, boolean columnHeader) { }

    private static final class Mutable {
        private final List<SelectedRow> rows = new ArrayList<>();
        private int sections;
        private int tables;
    }
}

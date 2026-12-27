package domain.datasource.wikipedia;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import wikidata.WikidataIds;

import java.util.List;
import java.util.Objects;

/** Selects source rows in one pinned table whose columns describe the two ends of a record. */
public record WikipediaPairRecordTable(String article, String revision, String section, String table,
                                       String firstItem, String firstColumn, String secondItem, String secondColumn,
                                       String identityColumn) {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<WikipediaPairRecordTable>> LIST = new TypeReference<>() {};

    public WikipediaPairRecordTable {
        article = required(article, "Article");
        revision = required(revision, "Revision");
        if (!revision.matches("[1-9][0-9]*")) throw new IllegalArgumentException("Enter a numeric article revision.");
        section = required(section, "Section");
        table = clean(table);
        firstItem = required(firstItem, "First item");
        secondItem = required(secondItem, "Second item");
        if (!WikidataIds.isQid(firstItem) || !WikidataIds.isQid(secondItem) || firstItem.equals(secondItem)) {
            throw new IllegalArgumentException("Choose two different items by their Wikidata IDs.");
        }
        firstColumn = required(firstColumn, "First endpoint column");
        secondColumn = required(secondColumn, "Second endpoint column");
        if (firstColumn.equalsIgnoreCase(secondColumn)) {
            throw new IllegalArgumentException("Choose a different column for each endpoint.");
        }
        identityColumn = clean(identityColumn);
    }

    private static String required(String value, String field) {
        String text = clean(value);
        if (text.isBlank()) throw new IllegalArgumentException(field + " is required.");
        return text;
    }

    private static String clean(String value) { return Objects.toString(value, "").strip(); }

    public static List<WikipediaPairRecordTable> read(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return List.copyOf(JSON.readValue(json, LIST));
        } catch (JsonProcessingException bad) {
            throw new IllegalArgumentException("Could not read the record tables: " + bad.getOriginalMessage(), bad);
        }
    }

    public static String write(List<WikipediaPairRecordTable> tables) {
        if (tables.isEmpty()) return "";
        try {
            return JSON.writeValueAsString(tables);
        } catch (JsonProcessingException bad) {
            throw new IllegalArgumentException("Could not write the record tables.", bad);
        }
    }
}

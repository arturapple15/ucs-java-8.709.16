package com.ucs.server.data;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal port of {@code Files/CSV/CSVTable.cs}, {@code CSVRow.cs} and the array semantics of
 * {@code Files/Logic/Data.cs}.
 *
 * <p>The game CSVs use a continuation-row layout: a logical row starts at a physical line whose
 * first cell is non-empty and continues on following lines with an empty first cell; those
 * continuation lines hold the next upgrade levels for list columns. Blank elements inside a list
 * inherit the previous element (as {@code Data.LoadData} does). All rows of a logical entry share
 * the same number of levels.</p>
 */
public final class CsvTable {

    public static final class Row {
        private final CsvTable table;
        private final int start;
        private final int end;

        private Row(CsvTable table, int start, int end) {
            this.table = table;
            this.start = start;
            this.end = end;
        }

        public int index() {
            return table.indexOfRow(this);
        }

        public String scalar(String column) {
            Integer columnIndex = table.headers.get(column);
            if (columnIndex == null) {
                return "";
            }
            List<String> values = table.columns.get(columnIndex);
            return start < values.size() ? values.get(start) : "";
        }

        public String value(String column, int level) {
            Integer columnIndex = table.headers.get(column);
            if (columnIndex == null) {
                return "";
            }
            List<String> values = table.columns.get(columnIndex);
            int position = start + level;
            return position >= start && position < end && position < values.size() ? values.get(position) : "";
        }

        public int intScalar(String column, int defaultValue) {
            return parseInt(scalar(column), defaultValue);
        }

        public long longScalar(String column, long defaultValue) {
            return parseLong(scalar(column), defaultValue);
        }

        public boolean booleanScalar(String column) {
            String value = scalar(column).trim();
            return "true".equalsIgnoreCase(value) || "1".equals(value);
        }

        public List<String> arrayStrings(String column) {
            Integer columnIndex = table.headers.get(column);
            if (columnIndex == null) {
                return com.ucs.server.util.Compat.listOf();
            }
            List<String> values = table.columns.get(columnIndex);
            List<String> result = new ArrayList<>(Math.max(0, end - start));
            String previous = "";
            for (int i = start; i < end && i < values.size(); i++) {
                String value = values.get(i);
                if (value.isEmpty()) {
                    value = i == start ? "" : previous;
                }
                result.add(value);
                previous = value;
            }
            return result;
        }

        public String[] arrayStringArray(String column) {
            return arrayStrings(column).toArray(new String[0]);
        }

        public int[] arrayInts(String column) {
            List<String> values = arrayStrings(column);
            int[] result = new int[values.size()];
            for (int i = 0; i < result.length; i++) {
                result[i] = parseInt(values.get(i), 0);
            }
            return result;
        }

        private static int parseInt(String value, int defaultValue) {
            if (value == null || value.trim().isEmpty()) {
                return defaultValue;
            }
            try {
                return Integer.parseInt(value.trim());
            } catch (NumberFormatException e) {
                try {
                    return (int) Double.parseDouble(value.trim());
                } catch (NumberFormatException ignored) {
                    return defaultValue;
                }
            }
        }

        private static long parseLong(String value, long defaultValue) {
            if (value == null || value.trim().isEmpty()) {
                return defaultValue;
            }
            try {
                return Long.parseLong(value.trim());
            } catch (NumberFormatException e) {
                try {
                    return (long) Double.parseDouble(value.trim());
                } catch (NumberFormatException ignored) {
                    return defaultValue;
                }
            }
        }
    }

    private final Map<String, Integer> headers = new HashMap<>();
    private final List<String> headerNames = new ArrayList<>();
    private final List<List<String>> columns = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final Map<Row, Integer> rowIndices = new HashMap<>();

    private CsvTable() {
    }

    public static CsvTable parse(InputStream input) throws IOException {
        String content = new String(com.ucs.server.util.IoCompat.readAllBytes(input), StandardCharsets.UTF_8);
        if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
            content = content.substring(1);
        }
        String[] lines = content.split("\\r?\\n", -1);

        CsvTable table = new CsvTable();
        if (lines.length == 0) {
            return table;
        }

        String[] headerCells = stripQuotes(lines[0]).replace(" ", "").split(",", -1);
        for (int i = 0; i < headerCells.length; i++) {
            String header = headerCells[i];
            table.headerNames.add(header);
            table.headers.put(header, i);
            table.columns.add(new ArrayList<>());
        }
        // lines[1] is the type row and is intentionally skipped.

        List<Integer> starts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int lineIndex = 2; lineIndex < lines.length; lineIndex++) {
            String line = lines[lineIndex];
            if (line.isEmpty() && lineIndex == lines.length - 1) {
                continue;
            }
            String[] cells = stripQuotes(line).split(",", -1);
            if (cells.length > 0 && !cells[0].isEmpty()) {
                starts.add(table.columns.isEmpty() ? 0 : table.columns.get(0).size());
                names.add(cells[0]);
            }
            int width = table.headerNames.size();
            for (int i = 0; i < width; i++) {
                String value = i < cells.length ? cells[i] : "";
                table.columns.get(i).add(value);
            }
        }

        int totalRows = table.columns.isEmpty() ? 0 : table.columns.get(0).size();
        for (int i = 0; i < starts.size(); i++) {
            int start = starts.get(i);
            int end = i + 1 < starts.size() ? starts.get(i + 1) : totalRows;
            Row row = new Row(table, start, end);
            table.rows.add(row);
            table.rowIndices.put(row, i);
        }
        return table;
    }

    private static String stripQuotes(String line) {
        return line.replace("\"", "");
    }

    private int indexOfRow(Row row) {
        Integer index = rowIndices.get(row);
        return index == null ? -1 : index;
    }

    public int rowCount() {
        return rows.size();
    }

    public Row row(int index) {
        return rows.get(index);
    }

    public Row rowByName(String name) {
        for (int i = 0; i < rows.size(); i++) {
            if (name.equals(rows.get(i).scalar("Name"))) {
                return rows.get(i);
            }
        }
        return null;
    }

    public List<Row> rows() {
        return rows;
    }

    /** Column names in file order (the header row). */
    public List<String> headers() {
        return com.ucs.server.util.Compat.copyList(headerNames);
    }
}

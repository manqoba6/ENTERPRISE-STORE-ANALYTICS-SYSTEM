package com.storeanalytics.reports;

import java.util.List;

/** Builds CSV text. Quotes fields that need it and defuses spreadsheet formula injection. */
final class CsvWriter {

    private final StringBuilder out = new StringBuilder("\uFEFF");   // byte-order mark so Excel opens it as UTF-8

    void row(List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(escape(cells.get(i)));
        }
        out.append("\r\n");
    }

    @Override
    public String toString() {
        return out.toString();
    }

    static String escape(String value) {
        if (value == null) {
            return "";
        }
        String v = value;
        // A cell starting with = + - @ (or a tab or CR) can run as a formula when opened in a spreadsheet.
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) {
            v = "'" + v;
        }
        if (v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }
}

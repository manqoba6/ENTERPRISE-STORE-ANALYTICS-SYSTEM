package com.storeanalytics.reports;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CsvWriterTest {

    @Test
    void plainValuesAreWrittenAsIs() {
        assertThat(CsvWriter.escape("MAIN-000001")).isEqualTo("MAIN-000001");
        assertThat(CsvWriter.escape("")).isEmpty();
        assertThat(CsvWriter.escape(null)).isEmpty();
    }

    @Test
    void valuesWithCommasQuotesOrLineBreaksAreQuoted() {
        assertThat(CsvWriter.escape("Smith, Anna")).isEqualTo("\"Smith, Anna\"");
        assertThat(CsvWriter.escape("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(CsvWriter.escape("two\nlines")).isEqualTo("\"two\nlines\"");
    }

    @Test
    void valuesThatCouldRunAsSpreadsheetFormulasAreDefused() {
        assertThat(CsvWriter.escape("=SUM(A1:A9)")).isEqualTo("'=SUM(A1:A9)");
        assertThat(CsvWriter.escape("+1")).isEqualTo("'+1");
        assertThat(CsvWriter.escape("-1")).isEqualTo("'-1");
        assertThat(CsvWriter.escape("@cmd")).isEqualTo("'@cmd");
        assertThat(CsvWriter.escape("=1,2")).isEqualTo("\"'=1,2\"");   // defused first, then quoted
    }

    @Test
    void rowsEndWithCrLfAndTheFileStartsWithAByteOrderMark() {
        CsvWriter writer = new CsvWriter();
        writer.row(List.of("a", "b,c"));
        writer.row(List.of("1", "2"));
        assertThat(writer.toString()).isEqualTo("\uFEFFa,\"b,c\"\r\n1,2\r\n");
    }
}

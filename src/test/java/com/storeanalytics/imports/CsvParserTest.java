package com.storeanalytics.imports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class CsvParserTest {

    @Test
    void parsesSimpleRowsWithLfAndCrLf() {
        assertThat(CsvParser.parse("a,b,c\n1,2,3\n")).containsExactly(List.of("a", "b", "c"), List.of("1", "2", "3"));
        assertThat(CsvParser.parse("a,b\r\n1,2\r\n")).containsExactly(List.of("a", "b"), List.of("1", "2"));
    }

    @Test
    void lastRowNeedsNoTrailingNewline() {
        assertThat(CsvParser.parse("a,b\n1,2")).containsExactly(List.of("a", "b"), List.of("1", "2"));
    }

    @Test
    void handlesQuotedCommasEscapedQuotesAndLineBreaks() {
        List<List<String>> rows = CsvParser.parse("name,note\n\"Smith, Anna\",\"She said \"\"hi\"\"\"\nx,\"line one\nline two\"\n");
        assertThat(rows).containsExactly(
                List.of("name", "note"),
                List.of("Smith, Anna", "She said \"hi\""),
                List.of("x", "line one\nline two"));
    }

    @Test
    void keepsEmptyFieldsAndStripsTheByteOrderMark() {
        assertThat(CsvParser.parse("\uFEFFa,b,c\n1,,3\n")).containsExactly(List.of("a", "b", "c"), List.of("1", "", "3"));
        assertThat(CsvParser.parse("a,\"\",c\n")).containsExactly(List.of("a", "", "c"));
    }

    @Test
    void blankLinesBecomeSingleEmptyCellRows() {
        assertThat(CsvParser.parse("a\n\nb\n")).containsExactly(List.of("a"), List.of(""), List.of("b"));
    }

    @Test
    void emptyInputHasNoRows() {
        assertThat(CsvParser.parse("")).isEmpty();
    }

    @Test
    void unterminatedQuoteIsAnError() {
        assertThatThrownBy(() -> CsvParser.parse("a,b\n\"oops,2\n")).isInstanceOf(IllegalArgumentException.class);
    }
}

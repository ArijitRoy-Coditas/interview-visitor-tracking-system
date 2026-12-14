package com.coditas.visitortracker.report;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CsvSafeTest {
    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "=HYPERLINK(\"http://x\",\"y\")", "+1", "-2+3", "@SUM(A1)", "\tcmd", "\rcmd"})
    void aCellThatCouldBeAFormulaGetsAQuotePrefix(String cell) {
        assertThat(CsvSafe.cell(cell)).isEqualTo("'" + cell);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Zoë Müller", "O'Brien", "a=b", "x-y", "", "12", "Java Developer", "(=)"})
    void harmlessTextIsUntouched(String cell) {
        assertThat(CsvSafe.cell(cell)).isEqualTo(cell);
    }

    @Test
    void nullBecomesEmptyAndOtherTypesAreStringified() {
        assertThat(CsvSafe.cell(null)).isEmpty();
        assertThat(CsvSafe.cell(42)).isEqualTo("42");
        assertThat(CsvSafe.cell(-5)).isEqualTo("'-5"); // a number passed as an object is text here; the writers pass real numbers straight through
    }
}

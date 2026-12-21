package com.softstream.mcp.expense;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ExpenseDefaultsTest {

  @Test
  void blankOptionalValuesAreNotSent() {
    var d = new ExpenseDefaults(2, "", "  ");
    assertThat(d.initialStatus()).isEqualTo(2);
    assertThat(d.typeSelect()).isNull();
    assertThat(d.periodYearType()).isNull();
  }

  @Test
  void configuredValuesAreParsed() {
    var d = new ExpenseDefaults(1, " 3 ", "2");
    assertThat(d.typeSelect()).isEqualTo(3);
    assertThat(d.periodYearType()).isEqualTo(2);
  }

  @Test
  void invalidValuesAreRejectedAtStartup() {
    assertThatThrownBy(() -> new ExpenseDefaults(9, "", "")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ExpenseDefaults(2, "abc", "")).isInstanceOf(NumberFormatException.class);
  }
}

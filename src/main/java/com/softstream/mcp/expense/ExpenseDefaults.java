package com.softstream.mcp.expense;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Valeurs par défaut des notes créées par l'agent (réglables sans toucher au code). */
@Component
public class ExpenseDefaults {

  private final int initialStatus;
  private final Integer typeSelect;
  private final Integer periodYearType;

  public ExpenseDefaults(
      @Value("${expense.initial-status:2}") int initialStatus,
      @Value("${expense.type-select:}") String typeSelect,
      @Value("${expense.period-year-type:}") String periodYearType) {
    if (initialStatus < 1 || initialStatus > 5) {
      throw new IllegalArgumentException("expense.initial-status doit être compris entre 1 et 5");
    }
    this.initialStatus = initialStatus;
    this.typeSelect = parse(typeSelect);
    this.periodYearType = parse(periodYearType);
  }

  /** statusSelect de la note créée : 2 = en attente de validation (1 = brouillon). */
  public int initialStatus() {
    return initialStatus;
  }

  /** Expense.typeSelect ; null = champ non envoyé. */
  public Integer typeSelect() {
    return typeSelect;
  }

  /** Year.typeSelect imposé pour choisir la période ; null = tous types d'année. */
  public Integer periodYearType() {
    return periodYearType;
  }

  private static Integer parse(String s) {
    return s == null || s.isBlank() ? null : Integer.valueOf(s.trim());
  }
}

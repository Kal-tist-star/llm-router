package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.LlmRouterException;

import java.util.Locale;

public class BudgetExceededException extends LlmRouterException {

    private final String tenant;
    private final double spentUsd;
    private final double budgetUsd;

    public BudgetExceededException(String tenant, double spentUsd, double budgetUsd) {
        super(String.format(Locale.ROOT, "budget exceeded for tenant '%s': spent %.6f USD of %.6f USD",
                tenant, spentUsd, budgetUsd));
        this.tenant = tenant;
        this.spentUsd = spentUsd;
        this.budgetUsd = budgetUsd;
    }

    public String tenant() { return tenant; }
    public double spentUsd() { return spentUsd; }
    public double budgetUsd() { return budgetUsd; }
}
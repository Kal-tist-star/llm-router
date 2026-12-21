package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.TokenUsage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UsageLedgerTest {

    @Test
    void aggregatesUsagePerTenant() {
        UsageLedger ledger = new UsageLedger();
        ledger.record("a", new TokenUsage(10, 5), 0.1);
        ledger.record("a", new TokenUsage(20, 10), 0.2);
        UsageLedger.TenantUsage usage = ledger.usage("a");
        assertEquals(2, usage.requests());
        assertEquals(30, usage.promptTokens());
        assertEquals(15, usage.completionTokens());
        assertEquals(0.3, usage.costUsd(), 1e-9);
        assertEquals(0, ledger.usage("b").requests());
        assertEquals(0.0, ledger.spent("b"));
    }

    @Test
    void alertFiresOnceWhenBudgetIsReached() {
        List<String> alerts = new ArrayList<>();
        UsageLedger ledger = new UsageLedger((tenant, spent, budget) -> alerts.add(tenant + ":" + spent + ":" + budget));
        ledger.setBudget("t", 1.0);
        ledger.record("t", new TokenUsage(1, 1), 0.6);
        assertTrue(alerts.isEmpty());
        assertFalse(ledger.isOverBudget("t"));
        ledger.record("t", new TokenUsage(1, 1), 0.5);
        assertEquals(1, alerts.size());
        assertTrue(ledger.isOverBudget("t"));
        ledger.record("t", new TokenUsage(1, 1), 0.5);
        assertEquals(1, alerts.size());
    }

    @Test
    void withoutBudgetTenantIsNeverOverBudget() {
        UsageLedger ledger = new UsageLedger();
        ledger.record("t", new TokenUsage(1, 1), 1_000.0);
        assertNull(ledger.budget("t"));
        assertFalse(ledger.isOverBudget("t"));
    }

    @Test
    void settingANewBudgetRearmsTheAlert() {
        List<String> alerts = new ArrayList<>();
        UsageLedger ledger = new UsageLedger((tenant, spent, budget) -> alerts.add(tenant));
        ledger.setBudget("t", 1.0);
        ledger.record("t", new TokenUsage(1, 1), 1.5);
        assertEquals(1, alerts.size());
        ledger.setBudget("t", 2.0);
        assertFalse(ledger.isOverBudget("t"));
        ledger.record("t", new TokenUsage(1, 1), 0.6);
        assertEquals(2, alerts.size());
        assertTrue(ledger.isOverBudget("t"));
    }
}
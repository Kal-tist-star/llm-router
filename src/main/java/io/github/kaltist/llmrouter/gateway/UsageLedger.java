package io.github.kaltist.llmrouter.gateway;

import io.github.kaltist.llmrouter.core.TokenUsage;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory per-tenant usage and USD spend, with optional budgets and a one-shot alert per breach. */
public class UsageLedger {

    @FunctionalInterface
    public interface AlertSink {
        void budgetExceeded(String tenant, double spentUsd, double budgetUsd);
    }

    private static final class Bucket {
        int requests;
        long promptTokens;
        long completionTokens;
        double costUsd;
    }

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Double> budgets = new ConcurrentHashMap<>();
    private final Set<String> alerted = ConcurrentHashMap.newKeySet();
    private final AlertSink alertSink;

    public UsageLedger(AlertSink alertSink) {
        this.alertSink = Objects.requireNonNull(alertSink, "alertSink");
    }

    public UsageLedger() {
        this((tenant, spent, budget) -> { });
    }

    public void setBudget(String tenant, double budgetUsd) {
        if (Double.isNaN(budgetUsd) || budgetUsd < 0) {
            throw new IllegalArgumentException("budgetUsd must be non-negative");
        }
        budgets.put(tenant, budgetUsd);
        alerted.remove(tenant);
    }

    /** @return the configured budget, or null when the tenant is unlimited */
    public Double budget(String tenant) {
        return budgets.get(tenant);
    }

    public double spent(String tenant) {
        Bucket bucket = buckets.get(tenant);
        if (bucket == null) {
            return 0.0;
        }
        synchronized (bucket) {
            return bucket.costUsd;
        }
    }

    public boolean isOverBudget(String tenant) {
        Double budget = budgets.get(tenant);
        return budget != null && spent(tenant) >= budget;
    }

    public void record(String tenant, TokenUsage usage, double costUsd) {
        Bucket bucket = buckets.computeIfAbsent(tenant, k -> new Bucket());
        double spent;
        synchronized (bucket) {
            bucket.requests++;
            bucket.promptTokens += usage.promptTokens();
            bucket.completionTokens += usage.completionTokens();
            bucket.costUsd += costUsd;
            spent = bucket.costUsd;
        }
        Double budget = budgets.get(tenant);
        if (budget != null && spent >= budget && alerted.add(tenant)) {
            alertSink.budgetExceeded(tenant, spent, budget);
        }
    }

    public TenantUsage usage(String tenant) {
        Bucket bucket = buckets.get(tenant);
        if (bucket == null) {
            return new TenantUsage(0, 0, 0, 0.0);
        }
        synchronized (bucket) {
            return new TenantUsage(bucket.requests, (int) Math.min(Integer.MAX_VALUE, bucket.promptTokens),
                    (int) Math.min(Integer.MAX_VALUE, bucket.completionTokens), bucket.costUsd);
        }
    }

    public record TenantUsage(int requests, int promptTokens, int completionTokens, double costUsd) {
    }

    public static final class LoggingAlertSink implements AlertSink {
        @Override
        public void budgetExceeded(String tenant, double spentUsd, double budgetUsd) {
            System.out.printf(Locale.ROOT, "[budget alert] tenant=%s spent=%.6f USD budget=%.6f USD%n",
                    tenant, spentUsd, budgetUsd);
        }
    }
}
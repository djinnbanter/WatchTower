package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;

import java.util.Arrays;

/**
 * Rolling measurement of how much server-tick time Watchtower itself costs.
 *
 * <p>Watchtower exists to explain server lag, so it has to be able to see its own overhead.
 * {@code WatchtowerScheduler} feeds every tick here; the live snapshot publishes the result as
 * {@code watchtower_self}, and slow optional work backs off while {@link #isOverBudget()}.
 */
public final class WatchtowerSelfCost {

    /** Sustained per-tick cost Watchtower aims to stay under, in milliseconds. */
    public static final double DEFAULT_BUDGET_MS_PER_TICK = 1.0;
    /** Rolling window length in ticks. At 20 TPS this is about 15 seconds. */
    public static final int WINDOW = 300;

    private static final WatchtowerSelfCost INSTANCE = new WatchtowerSelfCost();

    private final double[] samplesMs = new double[WINDOW];
    private int count;
    private int cursor;
    private double lastMs;
    private double maxMs;
    private double budgetMsPerTick = DEFAULT_BUDGET_MS_PER_TICK;

    private WatchtowerSelfCost() {
    }

    public static WatchtowerSelfCost get() {
        return INSTANCE;
    }

    public synchronized void reset() {
        Arrays.fill(samplesMs, 0.0);
        count = 0;
        cursor = 0;
        lastMs = 0.0;
        maxMs = 0.0;
        budgetMsPerTick = DEFAULT_BUDGET_MS_PER_TICK;
    }

    public synchronized void record(long nanos) {
        double ms = Math.max(0.0, nanos / 1_000_000.0);
        samplesMs[cursor] = ms;
        cursor = (cursor + 1) % WINDOW;
        if (count < WINDOW) {
            count++;
        }
        lastMs = ms;
        if (ms > maxMs) {
            maxMs = ms;
        }
    }

    public synchronized double lastMs() {
        return lastMs;
    }

    public synchronized double maxMs() {
        return maxMs;
    }

    public synchronized double avgMs() {
        if (count == 0) {
            return 0.0;
        }
        double sum = 0.0;
        for (int i = 0; i < count; i++) {
            sum += samplesMs[i];
        }
        return sum / count;
    }

    public synchronized double p95Ms() {
        if (count == 0) {
            return 0.0;
        }
        double[] sorted = Arrays.copyOf(samplesMs, count);
        Arrays.sort(sorted);
        int index = Math.min(sorted.length - 1, (int) Math.ceil(sorted.length * 0.95) - 1);
        return sorted[Math.max(0, index)];
    }

    public synchronized double budgetMsPerTick() {
        return budgetMsPerTick;
    }

    public synchronized void setBudgetMsPerTick(double budget) {
        this.budgetMsPerTick = budget > 0 ? budget : DEFAULT_BUDGET_MS_PER_TICK;
    }

    /** True only once the window is full, so a single spike never triggers back-off. */
    public synchronized boolean isOverBudget() {
        return count >= WINDOW && avgMs() > budgetMsPerTick;
    }

    public synchronized JsonObject toJson() {
        JsonObject out = new JsonObject();
        out.addProperty("last_ms", round2(lastMs));
        out.addProperty("avg_ms", round2(avgMs()));
        out.addProperty("p95_ms", round2(p95Ms()));
        out.addProperty("max_ms", round2(maxMs));
        out.addProperty("budget_ms", round2(budgetMsPerTick));
        out.addProperty("over_budget", isOverBudget());
        out.addProperty("samples", count);
        return out;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}

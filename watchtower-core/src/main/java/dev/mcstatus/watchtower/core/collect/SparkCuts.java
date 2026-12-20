package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

/** The Spark cuts that live in {@code rulebook/limits/spark.yaml}, read once per call from the live limits. */
public record SparkCuts(double ownShare, double ownShareWarn, double tpsCritical, double tpsWarn, double msptCritical,
        double msptWarn, double hitchCriticalMs, double hitchWarnMs, double waitHintPct) {

    public static SparkCuts of(LimitResolver limits) {
        return new SparkCuts(
                limits.value("limit.spark.own_share_pct"),
                limits.value("limit.spark.own_share_warn_pct"),
                limits.value("limit.spark.tick_tps_critical"),
                limits.value("limit.spark.tick_tps_warn"),
                limits.value("limit.spark.tick_mspt_critical"),
                limits.value("limit.spark.tick_mspt_warn"),
                limits.value("limit.spark.tick_hitch_critical_ms"),
                limits.value("limit.spark.tick_hitch_warn_ms"),
                limits.value("limit.spark.wait_hint_pct"));
    }
}

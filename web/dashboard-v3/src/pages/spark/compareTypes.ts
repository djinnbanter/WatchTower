/**
 * Typed response contract for GET /api/spark/compare.
 * Verified against SparkRoutes.java:396-553 (no .shape.json exists in contracts/wire).
 */
export type SparkCompareSnapshot = {
  source_path: string;
  captured_at: string | null;
  mode: string;
  thread_scope: string;
  duration_ms: number;
  tps: number;
  mspt_p95_ms: number;
};

export type SparkCompareMetricDelta = {
  baseline: number;
  target: number;
  delta: number;
};

export type SparkCompareSourceDelta = {
  source_id: string;
  baseline_own_pct: number;
  target_own_pct: number;
  delta_own_pct: number;
};

export type SparkCompareConfigDelta = {
  key: string;
  baseline?: string;
  target?: string;
};

export type WireSparkCompare = {
  compatible: boolean;
  normalization: string;
  warnings: string[];
  baseline: SparkCompareSnapshot;
  target: SparkCompareSnapshot;
  deltas: {
    tps: SparkCompareMetricDelta;
    mspt_p95_ms: SparkCompareMetricDelta;
    players: SparkCompareMetricDelta;
    entities: SparkCompareMetricDelta;
  };
  source_deltas: SparkCompareSourceDelta[];
  config_deltas: SparkCompareConfigDelta[];
};

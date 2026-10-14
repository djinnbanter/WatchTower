export type PollerLayer = 'Ingestion' | 'Analysis' | 'Presentation';
export type PollerStatus = 'active' | 'ready' | 'paused' | 'running';

export interface PollerSource {
  id: string;
  name: string;
  cadenceSeconds: number; // in seconds, or 0 for continuous / on-demand
  cadenceLabel: string;
  lastRunTimestamp: string;
  lastRunRelative: string;
  layer: PollerLayer;
  status: PollerStatus;
  overheadLabel: string;
  description: string;
  details: string;
  targetConfigKey?: string;
  isContinuous?: boolean;
  isOnDemand?: boolean;
}

export const SOURCES_FIXTURES: PollerSource[] = [
  {
    id: 'live',
    name: 'Live Streaming Telemetry',
    cadenceSeconds: 1,
    cadenceLabel: '1 second',
    lastRunTimestamp: '2026-08-20T18:45:30Z',
    lastRunRelative: 'Just now',
    layer: 'Ingestion',
    status: 'active',
    overheadLabel: '< 0.02ms / tick',
    description: 'Captures rolling 1s TPS, MSPT, JVM heap memory, and thread metrics with zero main-thread stall.',
    details: 'Pushes high-resolution vital samples to WebSocket clients and rolling in-memory ring buffers.',
  },
  {
    id: 'ops-cache',
    name: 'Ops Cache Aggregator',
    cadenceSeconds: 5,
    cadenceLabel: '5 seconds',
    lastRunTimestamp: '2026-08-20T18:45:28Z',
    lastRunRelative: '2s ago',
    layer: 'Analysis',
    status: 'active',
    overheadLabel: 'Async Virtual Thread',
    description: 'Compiles background statistics, incident heuristic detections, and reboot readiness indicators.',
    details: 'Periodically flushes compacted state snapshots to server/watchtower/ops-cache.json.',
  },
  {
    id: 'world',
    name: 'World & Dimension Observer',
    cadenceSeconds: 30,
    cadenceLabel: '30 seconds',
    lastRunTimestamp: '2026-08-20T18:45:15Z',
    lastRunRelative: '15s ago',
    layer: 'Ingestion',
    status: 'active',
    overheadLabel: '< 0.04ms / tick',
    description: 'Scans loaded chunks, living entity densities, and dimension region file disk footprints.',
    details: 'Tracks chunk generation rates, tile entity clustering, and world memory allocations.',
  },
  {
    id: 'backups',
    name: 'Backup Directory Scanner',
    cadenceSeconds: 900, // 15m
    cadenceLabel: '15 minutes',
    lastRunTimestamp: '2026-08-20T18:35:00Z',
    lastRunRelative: '10m ago',
    layer: 'Ingestion',
    status: 'active',
    overheadLabel: 'Async File I/O',
    description: 'Discovers archive zip files under tracked backup roots and evaluates freshness windows.',
    details: 'Validates archive existence, zip integrity headers, and calculates freshness decay gauges.',
  },
  {
    id: 'storage',
    name: 'Storage Treemap & Runway Scanner',
    cadenceSeconds: 3600, // 1h
    cadenceLabel: '1 hour',
    lastRunTimestamp: '2026-08-20T18:00:00Z',
    lastRunRelative: '45m ago',
    layer: 'Analysis',
    status: 'active',
    overheadLabel: 'Low-priority I/O',
    description: 'Computes recursive directory byte sizes and daily growth rates for world, backups, and logs.',
    details: 'Generates D3 hierarchical treemap data structures and computes storage fill runway countdowns.',
  },
  {
    id: 'modrinth',
    name: 'Modrinth Version & Hash Checker',
    cadenceSeconds: 21600, // 6h
    cadenceLabel: '6 hours',
    lastRunTimestamp: '2026-08-20T16:00:00Z',
    lastRunRelative: '2h 45m ago',
    layer: 'Analysis',
    status: 'active',
    overheadLabel: 'External HTTPS',
    description: 'Queries Modrinth API using SHA-1/SHA-512 hashes for compatible jar updates and changelogs.',
    details: 'Checks compatible Minecraft 1.21.1 / NeoForge releases without downloading jars to disk.',
  },
  {
    id: 'crashes',
    name: 'Crash Inbox & Deobfuscator',
    cadenceSeconds: 0,
    cadenceLabel: 'Continuous Watcher',
    lastRunTimestamp: '2026-08-20T18:45:00Z',
    lastRunRelative: 'Active listener',
    layer: 'Ingestion',
    status: 'active',
    isContinuous: true,
    overheadLabel: 'Event-driven WatchService',
    description: 'Monitors crash-reports/ directory with official Mojang NeoForge stack trace deobfuscation.',
    details: 'Automatically detects new JVM fatal exceptions and generates 3-tab forensic case files.',
  },
  {
    id: 'spark',
    name: 'Spark Profiler Companion Bridge',
    cadenceSeconds: 0,
    cadenceLabel: 'On Demand',
    lastRunTimestamp: '2026-08-20T14:00:00Z',
    lastRunRelative: 'Standing by',
    layer: 'Presentation',
    status: 'ready',
    isOnDemand: true,
    overheadLabel: 'Zero (until sampled)',
    description: 'Ingests .spark.json profiles and generates recursive hierarchical call trees.',
    details: 'Pairs optionally with spark mod for deep root-cause flamegraphs and bytecode call chains.',
  },
];

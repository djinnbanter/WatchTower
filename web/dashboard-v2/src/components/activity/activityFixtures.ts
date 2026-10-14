import type { PageId } from '../../nav';

export type ActivityCategory =
  | 'ALL'
  | 'CHANGES'
  | 'INCIDENTS'
  | 'BACKUPS'
  | 'SESSIONS'
  | 'COMMANDS';

export type EventCategoryType =
  | 'MOD'
  | 'CONFIG'
  | 'RESTART'
  | 'CRASH'
  | 'INCIDENT'
  | 'BACKUP'
  | 'SESSION'
  | 'COMMAND'
  | 'SYSTEM';

export interface AuditSnapshotVitals {
  mspt?: string;
  tps?: string;
  heap?: string;
  players?: string;
  dimension?: string;
}

export interface ActivityAuditRow {
  id: string;
  timestamp: string;
  relativeTime: string;
  dayGroup: 'Today' | 'Yesterday' | 'Earlier this week';
  category: EventCategoryType;
  severity: 'ok' | 'info' | 'warn' | 'danger';
  title: string;
  summary: string;
  actor: string;
  source: string;
  deepLink?: {
    page: PageId;
    label: string;
  };
  vitals?: AuditSnapshotVitals;
  evidenceSnippet?: string;
  diffSnippet?: {
    oldValue: string;
    newValue: string;
    file: string;
  };
  rawPayload: Record<string, unknown>;
}

export const ACTIVITY_AUDIT_FIXTURES: ActivityAuditRow[] = [
  {
    id: 'act-01',
    timestamp: '2026-08-20T18:45:12Z',
    relativeTime: '25m ago',
    dayGroup: 'Today',
    category: 'SESSION',
    severity: 'ok',
    title: 'Player Joined Server',
    summary: 'DJINNbanter connected from 192.168.1.45 (NeoForge 21.1.65 · Protocol 767).',
    actor: 'DJINNbanter',
    source: 'net.minecraft.server.network.ServerGamePacketListenerImpl',
    deepLink: { page: 'session', label: 'View in Session' },
    vitals: {
      tps: '20.0 TPS',
      mspt: '18.4ms',
      heap: '4.8 GB / 8.0 GB',
      players: '14 Online',
      dimension: 'Overworld (x: 120, y: 72, z: -340)',
    },
    rawPayload: {
      event_type: 'player_join',
      username: 'DJINNbanter',
      uuid: '4a6b2c90-7d3e-4b2a-8f1e-9a2c3d4e5f6a',
      ip: '192.168.1.45',
      client_brand: 'neoforge',
      client_version: '21.1.65',
      protocol_version: 767,
      ping_ms: 12,
      latency_state: 'optimal',
    },
  },
  {
    id: 'act-02',
    timestamp: '2026-08-20T18:42:04Z',
    relativeTime: '28m ago',
    dayGroup: 'Today',
    category: 'RESTART',
    severity: 'ok',
    title: 'Server Boot Cycle Completed',
    summary: 'Dedicated server started successfully in 20.4s with 10 active mods. Zero fatal errors.',
    actor: 'System / WatchTower',
    source: 'WatchTower-Core / BootAudit',
    deepLink: { page: 'startup', label: 'Startup Analysis' },
    vitals: {
      tps: '20.0 TPS',
      mspt: '12.2ms',
      heap: '2.1 GB / 8.0 GB',
      players: '0 Online',
      dimension: 'All dimensions initialized',
    },
    evidenceSnippet: `[18:42:01] [Server thread/INFO] [minecraft/MinecraftServer]: Starting minecraft server version 1.21.1
[18:42:04] [Server thread/INFO] [neoforge/ModLoader]: Initialized 10 active mods in 14.8s
[18:42:04] [Server thread/INFO] [WatchTower-Core]: Boot #42 registered · Startup duration 20.4s`,
    rawPayload: {
      event_type: 'server_boot',
      boot_id: 42,
      duration_seconds: 20.4,
      mods_loaded: 10,
      warnings_count: 0,
      jvm_args: '-Xms8G -Xmx8G -XX:+UseG1GC',
      loader: 'NeoForge 21.1.65',
    },
  },
  {
    id: 'act-03',
    timestamp: '2026-08-20T17:15:30Z',
    relativeTime: '1h 55m ago',
    dayGroup: 'Today',
    category: 'INCIDENT',
    severity: 'warn',
    title: 'G1GC Memory Pressure Threshold Exceeded',
    summary: 'Garbage collection young pause reached 420ms (budget: 150ms). Heap occupancy reached 97.5% capacity.',
    actor: 'WatchTower-Core / Vitals',
    source: 'com.sun.management.GarbageCollectorMXBean',
    deepLink: { page: 'issues', label: 'Triage in Issues' },
    vitals: {
      tps: '16.8 TPS',
      mspt: '58.4ms',
      heap: '7.8 GB / 8.0 GB (97.5%)',
      players: '14 Online',
      dimension: 'Overworld (840 loaded chunks)',
    },
    evidenceSnippet: `[17:15:24] [GC (Allocation Failure) [G1 Evacuation Pause (young): 421.4ms] [Eden: 2048M(2048M)->0B(2048M) Survivors: 128M->128M Heap: 7984M(8192M)->7850M(8192M)]
[17:15:30] [WatchTower-Core/Forensics]: GC pause exceeded critical threshold (420ms > 150ms limit)`,
    rawPayload: {
      event_type: 'gc_pause_spike',
      pause_ms: 421.4,
      limit_ms: 150.0,
      heap_used_mb: 7850,
      heap_max_mb: 8192,
      gc_name: 'G1 Young Generation',
      mitigation: 'RAM expansion to 12GB recommended',
    },
  },
  {
    id: 'act-04',
    timestamp: '2026-08-20T14:10:18Z',
    relativeTime: '5h ago',
    dayGroup: 'Today',
    category: 'MOD',
    severity: 'info',
    title: 'Mod Jar Staged for Reboot',
    summary: 'ModernFix upgraded: modernfix-neoforge-5.18.0.jar → modernfix-neoforge-5.19.0.jar.',
    actor: 'Admin / DJINNbanter',
    source: 'WatchTower-Core / ModsDesk',
    deepLink: { page: 'mods', label: 'Inspect in Mods' },
    diffSnippet: {
      oldValue: 'modernfix-neoforge-5.18.0.jar (1.18 MB)',
      newValue: 'modernfix-neoforge-5.19.0.jar (1.24 MB)',
      file: 'mods/modernfix-neoforge-5.19.0.jar',
    },
    rawPayload: {
      event_type: 'mod_staged',
      mod_id: 'modernfix',
      old_version: '5.18.0',
      new_version: '5.19.0',
      impact: 'safe',
      staged_file: 'mods/modernfix-neoforge-5.19.0.jar.staged',
      action: 'replace_on_next_boot',
    },
  },
  {
    id: 'act-05',
    timestamp: '2026-08-20T12:00:00Z',
    relativeTime: '7h ago',
    dayGroup: 'Today',
    category: 'BACKUP',
    severity: 'ok',
    title: 'Scheduled World Backup Verified Clean',
    summary: 'world-2026-08-20-1200.zip (51.2 GB) passed full checksum and NBT chunk tree inspection in 38.2s.',
    actor: 'WatchTower / BackupWorker',
    source: 'tools.backup.ArchiveVerifier',
    deepLink: { page: 'backups', label: 'View in Backups' },
    evidenceSnippet: `[12:00:01] [WatchTower-Backup]: Starting automated snapshot for dimensions: overworld, the_nether, the_end
[12:00:28] [WatchTower-Backup]: Archive compressed (51.2 GB, ratio 1.42x)
[12:00:38] [WatchTower-Backup]: Checksum verified: SHA-256 e8f4a1c0... PASS`,
    rawPayload: {
      event_type: 'backup_completed',
      archive_id: 'world-2026-08-20-1200.zip',
      size_gb: 51.2,
      duration_seconds: 38.2,
      checksum_status: 'verified',
      retention_tier: 'daily_keep_7',
    },
  },
  {
    id: 'act-06',
    timestamp: '2026-08-20T09:30:15Z',
    relativeTime: '9h ago',
    dayGroup: 'Today',
    category: 'COMMAND',
    severity: 'info',
    title: 'Console Command Executed',
    summary: '/chunky start overworld circle 0 0 5000 executed by Server Console.',
    actor: 'Server Console',
    source: 'net.minecraft.commands.Commands',
    deepLink: { page: 'logs', label: 'Inspect Logs' },
    rawPayload: {
      event_type: 'command_executed',
      command: '/chunky start overworld circle 0 0 5000',
      source: 'CONSOLE',
      permission_level: 4,
      target_dimension: 'minecraft:overworld',
    },
  },
  {
    id: 'act-07',
    timestamp: '2026-08-19T21:15:00Z',
    relativeTime: 'Yesterday 21:15',
    dayGroup: 'Yesterday',
    category: 'SESSION',
    severity: 'ok',
    title: 'Peak Player Concurrency Milestone',
    summary: '18 concurrent players recorded during scheduled community event. Server MSPT remained under 32ms.',
    actor: 'System / ConcurrencyMonitor',
    source: 'WatchTower-Core / SessionTracker',
    deepLink: { page: 'session', label: 'Session Directory' },
    vitals: {
      tps: '19.8 TPS',
      mspt: '31.2ms',
      heap: '6.2 GB / 8.0 GB',
      players: '18 Players Online (Peak)',
      dimension: 'Overworld & Nether',
    },
    rawPayload: {
      event_type: 'peak_concurrency',
      peak_count: 18,
      average_mspt: 31.2,
      tps_min: 19.4,
      session_duration_minutes: 120,
    },
  },
  {
    id: 'act-08',
    timestamp: '2026-08-19T14:22:45Z',
    relativeTime: 'Yesterday 14:22',
    dayGroup: 'Yesterday',
    category: 'CRASH',
    severity: 'danger',
    title: 'Uncaught Exception in Create Contraption Collider',
    summary: 'NullPointerException caught in ContraptionCollider.collideBlocks. Acknowledged with fix guidance to update to Create 0.5.1.j.',
    actor: 'Create Mod / ServerThread',
    source: 'com.simibubi.create.content.contraptions.ContraptionCollider',
    deepLink: { page: 'crashes', label: 'Review in Crashes' },
    evidenceSnippet: `java.lang.NullPointerException: Cannot invoke "net.minecraft.world.level.block.entity.BlockEntity.getBlockPos()" because "be" is null
\tat com.simibubi.create.content.contraptions.ContraptionCollider.collideBlocks(ContraptionCollider.java:142)
\tat com.simibubi.create.content.contraptions.AbstractContraptionEntity.tick(AbstractContraptionEntity.java:312)
\tat net.minecraft.server.level.ServerLevel.tickNonPassenger(ServerLevel.java:654)`,
    rawPayload: {
      event_type: 'server_crash_report',
      crash_id: 'crash-2026-08-19_14.22.45-server.txt',
      exception: 'java.lang.NullPointerException',
      owning_mod: 'create',
      fingerprint: 'create-contraption-collider-npe',
      status: 'acknowledged',
    },
  },
  {
    id: 'act-09',
    timestamp: '2026-08-19T11:05:00Z',
    relativeTime: 'Yesterday 11:05',
    dayGroup: 'Yesterday',
    category: 'CONFIG',
    severity: 'info',
    title: 'Server Configuration File Modified',
    summary: 'config/create-server.toml edited: maxStressCapacity increased from 2048000 to 4096000.',
    actor: 'Admin / DJINNbanter',
    source: 'WatchTower-Core / ConfigEditor',
    deepLink: { page: 'mods', label: 'TOML Editor' },
    diffSnippet: {
      oldValue: 'maxStressCapacity = 2048000',
      newValue: 'maxStressCapacity = 4096000',
      file: 'config/create-server.toml',
    },
    rawPayload: {
      event_type: 'config_file_touched',
      file: 'config/create-server.toml',
      key: 'kinetics.maxStressCapacity',
      backup_file: 'config/create-server.toml.bak',
    },
  },
  {
    id: 'act-10',
    timestamp: '2026-08-17T04:00:00Z',
    relativeTime: 'Aug 17 04:00',
    dayGroup: 'Earlier this week',
    category: 'BACKUP',
    severity: 'ok',
    title: 'Automated Weekly Archive Created',
    summary: 'world-2026-08-17-weekly.zip (50.8 GB) stored in local archive vault. Freshness: 100%.',
    actor: 'WatchTower / BackupWorker',
    source: 'tools.backup.LocalVaultManager',
    deepLink: { page: 'backups', label: 'View in Backups' },
    rawPayload: {
      event_type: 'weekly_backup_snapshot',
      archive_id: 'world-2026-08-17-weekly.zip',
      size_gb: 50.8,
      retention: 'weekly_keep_4',
    },
  },
];

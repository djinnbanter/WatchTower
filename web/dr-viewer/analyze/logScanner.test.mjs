import { test } from 'node:test';
import assert from 'node:assert/strict';
import { scanLogs } from './logScanner.js';

const LOG = '[20Nov2026 10:00:00.000] [Server thread/INFO] [minecraft/DedicatedServer]: Starting minecraft server version 1.21.1\n'
  + '[20Nov2026 10:00:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: Done (4.2s)! For help, type "help"\n';

// The log times are read as local time, so build "now" the same way.
function localIso(text) {
  return new Date(text).toISOString();
}

test('gapUsesPackReportTime', () => {
  const now = localIso('Nov 20 2026 10:20:00');
  const r = scanLogs([{ name: 'logs/latest.log', content: LOG }], { now });
  assert.equal(Math.round(r.health_log_gap_minutes), 20);
});

test('a three day old pack measures its own gap', () => {
  const now = localIso('Nov 23 2026 10:00:00');
  const r = scanLogs([{ name: 'logs/latest.log', content: LOG }], { now });
  assert.equal(Math.round(r.health_log_gap_minutes), 4320);
});

// MN1 B1 item 5: the newest line is redacted once, after the loop, and still before the 300 character cut.
test('the newest line is redacted before the cut and older lines do not matter', () => {
  const pad = 'x'.repeat(240);
  const log = '[20Nov2026 10:00:00.000] [Server thread/INFO] [minecraft/A]: first 203.0.113.9 joined\n'
    + `[20Nov2026 10:00:05.000] [Server thread/INFO] [minecraft/A]: ${pad} 203.0.113.7 lost connection\n`;
  const r = scanLogs([{ name: 'logs/latest.log', content: log }], {});
  assert.equal(r.minecraft.last_log_line_no, 2);
  assert.ok(!r.minecraft.last_log_line.includes('203.0.113.7'), r.minecraft.last_log_line);
  assert.ok(r.minecraft.last_log_line.length <= 300);
});

// LL5 Task 9 (Seam 4): twin of LagLinesTest.cantKeepUpCountIsSeparateFromWatchdogEvidence.
test('only a WARN Can\'t keep up line counts; chat quotes and watchdog lines do not', async () => {
  const { matchesCantKeepUp } = await import('./logScanner.js');
  const log = [
    "[07Aug2026 09:58:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: <Bob> Can't keep up! my pc is slow",
    "[07Aug2026 10:00:00.000] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2400ms or 48 ticks behind",
    '[07Aug2026 10:01:00.000] [Server Watchdog/FATAL] [minecraft/ServerWatchdog]: A single server tick took 60.00 seconds (should be max 0.05)',
    '[07Aug2026 10:01:00.002] [Server Watchdog/ERROR] [minecraft/ServerWatchdog]: java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds',
  ].join('\n');
  const r = scanLogs([{ name: 'logs/latest.log', content: log }], {});
  assert.equal(r.minecraft.cant_keep_up_count, 1);
  assert.equal(matchesCantKeepUp("[10:00:00 WARN]: Can't keep up! Is the server overloaded?"), true);
  assert.equal(matchesCantKeepUp("[12:00:00] [Render thread/WARN]: Can't keep up!"), false);
});

// RFC gap 15 (R16): twin of LagLinesTest.hugeStallIsNotCountedAsCantKeepUp. A line of 300 s or more is a frozen VM.
test('a Can\'t keep up line of 300 seconds or more is not counted', () => {
  const lag = (ms, ticks) => `[07Aug2026 10:00:00.000] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running ${ms}ms or ${ticks} ticks behind`;
  const log = [lag(2400, 48), lag(43999696, 879993), lag(99999999999, 1999999999), lag(299999, 5999)].join('\n');
  const r = scanLogs([{ name: 'logs/latest.log', content: log }], {});
  assert.equal(r.minecraft.cant_keep_up_count, 2);
});

test('the old "Running Nms behind" form of 300 seconds or more is not counted either', () => {
  const log = '[07Aug2026 10:00:00.000] [Server thread/WARN] [minecraft/MinecraftServer]: Can\'t keep up! Running 400000ms behind, skipping 8000 tick(s)';
  const r = scanLogs([{ name: 'logs/latest.log', content: log }], {});
  assert.equal(r.minecraft.cant_keep_up_count, 0);
});

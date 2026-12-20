import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireLive, WireOpsCache, WireRulebookLimits, WireSamples } from '../src/api/wire.gen';
import { buildLiveView, fromZonedInputValue, LIVE_WINDOWS, toZonedInputValue } from '../src/pages/live/view';

const read = (p: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${p}`, import.meta.url), 'utf8'));
const live = read('live.json') as WireLive;
const samples = read('samples.json') as WireSamples;
const ops = read('ops-cache.json') as WireOpsCache;
const limits = read('rulebook-limits.json') as WireRulebookLimits;

const MOCK_NOW_MS = Date.parse('2026-10-31T21:45:30Z');

function allStrings(v: unknown): string[] {
  if (typeof v === 'string') return [v];
  if (Array.isArray(v)) return v.flatMap(allStrings);
  if (v && typeof v === 'object') return Object.values(v).flatMap(allStrings);
  return [];
}

test('LIVE_WINDOWS enables canLive only for 5m, 15m, 1h and uses expected point caps', () => {
  const byId = new Map(LIVE_WINDOWS.map((w) => [w.id, w]));
  assert.deepEqual(
    LIVE_WINDOWS.map((w) => w.id),
    ['5m', '15m', '1h', '6h', '24h', '7d', '30d'],
  );
  for (const id of ['5m', '15m', '1h'] as const) {
    assert.equal(byId.get(id)?.canLive, true, `${id} should enable canLive`);
    assert.equal(byId.get(id)?.maxPoints, 420);
  }
  for (const id of ['6h', '24h', '7d', '30d'] as const) {
    assert.equal(byId.get(id)?.canLive, false, `${id} should disable canLive`);
  }
  assert.equal(byId.get('6h')?.maxPoints, 200);
  assert.equal(byId.get('24h')?.maxPoints, 180);
  assert.equal(byId.get('7d')?.maxPoints, 160);
  assert.equal(byId.get('30d')?.maxPoints, 160);
});

test('full mock builds headline with climbingSince, main chart, server/host grids, world jobs, and takeaways', () => {
  const view = buildLiveView(
    { live, samples, ops, limits, windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
    'UTC',
  );

  assert.equal(view.headline.title, 'Tick time is 52 ms, over the 50 ms budget.');
  assert.equal(view.headline.climbingSince, '21:08'); // the series first passes the 40 ms warn line at 21:08 (F2 T1 board series)
  assert.match(view.headline.subtitle, /It started climbing at 21:08./);
  assert.match(view.headline.subtitle, /TPS is 18\.8, with 27 of 40 players on/); // 18.8 is above the new 18 warn line, so no 'under the 20 target' clause (finding D10)
  assert.match(view.headline.subtitle, /27 of 40 players on/);
  assert.equal(view.headline.tone, 'serious');
  assert.equal(view.headline.flagLabel, 'Over budget');

  assert.ok(view.mainRows.length >= 50);
  assert.equal(view.mainRows[view.mainRows.length - 1]?.mspt, 52);
  assert.equal(view.mainRows[view.mainRows.length - 1]?.players, 27);

  assert.equal(view.serverCards.length, 4);
  const srvById = new Map(view.serverCards.map((c) => [c.id, c]));
  assert.equal(srvById.get('tps')?.nowText, '18.8');
  assert.equal(srvById.get('tps')?.warn, false); // 18.8 is above the new 18 warn line (finding D10)
  assert.equal(srvById.get('heap')?.nowText, '10.4 GB');
  assert.equal(srvById.get('heap')?.flag, '74%');
  assert.equal(srvById.get('heap')?.budget?.value, 14);
  assert.equal(srvById.get('cpu')?.nowText, '44%');
  assert.equal(srvById.get('cpu')?.keyNote, '8 cores');
  assert.equal(srvById.get('memory')?.nowText, '14.2 GB');
  assert.equal(srvById.get('memory')?.budget?.value, 24);

  assert.equal(view.hostCards.length, 4);
  const hostById = new Map(view.hostCards.map((c) => [c.id, c]));
  assert.equal(hostById.get('disk_io')?.series.length, 2);
  assert.equal(hostById.get('network')?.series.length, 2);
  assert.equal(hostById.get('temperature')?.unavailableReason, undefined);
  assert.equal(hostById.get('temperature')?.nowText, '68 / 24 \u00b0C');

  const diskFree = hostById.get('disk_free')!;
  assert.equal(diskFree.label, 'Disk free');
  assert.equal(diskFree.nowText, '387 GB');
  assert.equal(diskFree.unit, 'GB');
  assert.ok(diskFree.rows.length > 0);
  assert.ok(!JSON.stringify(diskFree).includes('runway'));
  assert.ok(!JSON.stringify(diskFree).includes('delta_mb_24h'));

  assert.equal(view.worldJobs.length, 2);
  assert.equal(view.worldJobs[0]?.id, 'chunky');
  assert.equal(view.worldJobs[0]?.where, 'Overworld');
  assert.equal(view.worldJobs[0]?.pct, 43.5);
  assert.equal(view.worldJobs[0]?.cellsTotal, 240);
  assert.equal(view.worldJobs[0]?.cellsDone, 104);
  assert.equal(view.worldJobs[1]?.id, 'dh');
  assert.equal(view.worldJobs[1]?.where, 'LODs');
  assert.equal(view.worldJobs[1]?.pct, 21.8);

  assert.equal(view.takeaways.length, 1);
  assert.equal(view.takeaways[0]?.title, 'Slow ticks from dropped items');
  assert.equal(view.takeaways[0]?.href, '?tab=issues');

  assert.equal(view.storageBanner, null);
});

test('climbingSince is omitted when mspt never crossed msptWarn in samples', () => {
  const alwaysHighSamples: WireSamples = {
    ...samples,
    mspt: samples.mspt.map((p) => ({ ...p, v: 51 })),
  };
  const viewHigh = buildLiveView(
    { live, samples: alwaysHighSamples, ops, limits, windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
    'UTC',
  );
  assert.equal(viewHigh.headline.climbingSince, undefined);

  const calmLive: WireLive = { ...live, latest: { ...live.latest, mspt: 28, tps: 20 } };
  const calmSamples: WireSamples = {
    ...samples,
    mspt: samples.mspt.map((p) => ({ ...p, v: 28 })),
  };
  const viewCalm = buildLiveView(
    { live: calmLive, samples: calmSamples, ops, limits, windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
    'UTC',
  );
  assert.equal(viewCalm.headline.climbingSince, undefined);
  assert.equal(viewCalm.headline.tone, 'good');
});

test('Disk free falls back to Disk use % when disk_total_gb is absent and never reads disk_runway_days', () => {
  const noTotalLatest = { ...live.latest, disk_runway_days: 19 };
  delete noTotalLatest.disk_total_gb;
  delete noTotalLatest.disk_free_gb;
  const noTotalLive: WireLive = {
    ...live,
    latest: noTotalLatest as WireLive['latest'],
  };
  const view = buildLiveView(
    { live: noTotalLive, samples, ops, limits, windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
    'UTC',
  );
  const diskCard = view.hostCards.find((c) => c.id === 'disk_free')!;
  assert.equal(diskCard.label, 'Disk use %');
  assert.equal(diskCard.nowText, '61%');
  assert.equal(diskCard.unit, '%');
  assert.equal(diskCard.series[0]?.key, 'disk_use_pct');
  const serialized = JSON.stringify(view);
  assert.ok(!serialized.includes('19 days'));
  assert.ok(!serialized.includes('runway'));
  assert.ok(!serialized.includes('delta_mb_24h'));
});

test('thermal.available === false produces calm unavailableReason without zeros or NaN', () => {
  const noThermalLive: WireLive = {
    ...live,
    thermal: { available: false, reason: 'no_sensors' },
  };
  const noThermalSamples: WireSamples = {
    ...samples,
    thermal_package: [],
    thermal_ambient: [],
  };
  const view = buildLiveView(
    { live: noThermalLive, samples: noThermalSamples, ops, limits, windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
    'UTC',
  );
  const tempCard = view.hostCards.find((c) => c.id === 'temperature')!;
  assert.ok(tempCard.unavailableReason && tempCard.unavailableReason.length > 0);
  assert.equal(tempCard.rows.length, 0);
  assert.ok(!tempCard.unavailableReason.includes('NaN'));
  assert.ok(!tempCard.unavailableReason.includes('undefined'));
});

test('CustomRange slices samples strictly between startMs and endMs', () => {
  const startMs = Date.parse('2026-10-31T21:00:00Z');
  const endMs = Date.parse('2026-10-31T21:10:00Z');
  const view = buildLiveView(
    {
      live,
      samples,
      ops,
      limits,
      windowId: '1h',
      customRange: { startMs, endMs },
      clockMs: MOCK_NOW_MS,
    },
    'UTC',
  );
  assert.equal(view.mainRows.length, 10);
  assert.equal(view.mainRows[0]?.t, '21:00');
  assert.equal(view.mainRows[view.mainRows.length - 1]?.t, '21:09');
});

test('degraded storage block on live surfaces storageBanner pointing to settings storage', () => {
  const degradedLive = {
    ...live,
    storage: {
      ...live.storage,
      state: 'degraded',
      cause: 'damaged',
      since: '2026-10-31T21:10:00Z',
    },
  } as WireLive;
  const view = buildLiveView(
    { live: degradedLive, samples, ops, limits, windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
    'UTC',
  );
  assert.ok(view.storageBanner);
  assert.equal(view.storageBanner.href, '?tab=settings&panel=storage');
  assert.match(view.storageBanner.text, /21:10/);
});

test('stripped and empty payloads never throw, emit zero NaN/undefined, and zero em/en dashes', () => {
  const view = buildLiveView(
    { windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
    'UTC',
  );
  assert.equal(view.mainRows.length, 0);
  assert.equal(view.worldJobs.length, 0);
  assert.equal(view.takeaways.length, 0);
  assert.equal(view.serverCards.length, 4);
  assert.equal(view.hostCards.length, 3); // no activity on an empty payload, so the Disk slot is the space card and the free card is dropped

  for (const s of allStrings(view)) {
    assert.ok(!s.includes('NaN'), `Found NaN in string: ${s}`);
    assert.ok(!s.includes('undefined'), `Found undefined in string: ${s}`);
    assert.ok(!/[\u2013\u2014]/.test(s), `Found em/en dash in string: ${s}`);
  }
});

test('toZonedInputValue and fromZonedInputValue round-trip zones and guard NaN without timeZone', () => {
  const targetMs = Date.parse('2026-10-31T21:45:00Z');
  assert.equal(toZonedInputValue(targetMs, 'UTC'), '2026-10-31T21:45');
  assert.equal(fromZonedInputValue('2026-10-31T21:45', 'UTC'), targetMs);

  assert.equal(toZonedInputValue(targetMs, 'America/New_York'), '2026-10-31T17:45');
  assert.equal(fromZonedInputValue('2026-10-31T17:45', 'America/New_York'), targetMs);

  assert.equal(toZonedInputValue(Number.NaN, 'UTC'), '');
  assert.equal(fromZonedInputValue('not-a-date', 'UTC'), null);
  assert.equal(fromZonedInputValue('2026-13-45T99:99'), null);
});

function tempCardFor(
  pkgC: number,
  opts: { thermalExtra?: Record<string, number>; limitRows?: 'none' | 'book' } = {},
) {
  const thermalLive = {
    ...live,
    thermal: { available: true, package_c: pkgC, ...(opts.thermalExtra ?? {}) },
  } as unknown as WireLive;
  const rows = limits.limits.filter((l) => !l.name.startsWith('limit.band.thermal_c'));
  const route: WireRulebookLimits =
    opts.limitRows === 'book'
      ? {
          ...limits,
          limits: [
            ...rows,
            { name: 'limit.band.thermal_c.warn', value: 85, source: 'built-in' },
            { name: 'limit.band.thermal_c.danger', value: 95, source: 'built-in' },
          ],
        }
      : { ...limits, limits: rows };
  const view = buildLiveView(
    { live: thermalLive, samples, ops, limits: route, windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
    'UTC',
  );
  return view.hostCards.find((c) => c.id === 'temperature')!;
}

test('temperatureFallsBackToBookDefaults: amber at 85, red at 95, from the route or the fallbacks', () => {
  for (const mode of ['none', 'book'] as const) {
    const calm = tempCardFor(84, { limitRows: mode });
    assert.equal(calm.warn, false, mode);
    assert.ok(!calm.danger, mode);
    assert.equal(calm.budget?.label, 'slows at 85', mode);
    const hot = tempCardFor(86, { limitRows: mode });
    assert.equal(hot.warn, true, mode);
    assert.ok(!hot.danger, mode);
    const tooHot = tempCardFor(96, { limitRows: mode });
    assert.equal(tooHot.warn, true, mode);
    assert.equal(tooHot.danger, true, mode);
  }
});

test('temperature follows the thresholds the live block carries over the route', () => {
  const card = tempCardFor(82, { thermalExtra: { warn_threshold_c: 80, danger_threshold_c: 90 } });
  assert.equal(card.warn, true);
  assert.ok(!card.danger);
  assert.equal(card.budget?.label, 'slows at 80');
});

test('tpsFallsBackToEighteenAndSixteen when the limits route has no TPS keys', () => {
  const route: WireRulebookLimits = {
    ...limits,
    limits: limits.limits.filter((l) => !l.name.startsWith('limit.band.tps.')),
  };
  const build = (tps: number) => {
    const calmLive: WireLive = { ...live, latest: { ...live.latest, mspt: 28, tps } };
    const calmSamples: WireSamples = { ...samples, mspt: samples.mspt.map((p) => ({ ...p, v: 28 })) };
    return buildLiveView(
      { live: calmLive, samples: calmSamples, ops, limits: route, windowId: '1h', customRange: null, clockMs: MOCK_NOW_MS },
      'UTC',
    );
  };
  assert.equal(build(18.5).headline.tone, 'good');
  const dip = build(17.5);
  assert.equal(dip.headline.tone, 'needs');
  assert.equal(dip.headline.flagLabel, 'TPS dipping');
  const low = build(15.5);
  assert.equal(low.headline.tone, 'serious');
  assert.equal(low.headline.flagLabel, 'Low TPS');
});

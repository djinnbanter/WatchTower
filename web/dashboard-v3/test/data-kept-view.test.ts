import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  EMPTY_REMOVAL_TEXT,
  anyCategoryNotDefault,
  categoryDefaultLabel,
  changedCategoryIds,
  effectiveCap,
  effectiveDays,
  formatDataBytes,
  hasTightenedSettings,
  isCategoryAtDefault,
  previewNoticeText,
  resetAllDrafts,
  resetCategoryDraft,
  toDataKeptWritePayload,
  validateDataKeptDrafts,
  type DataKeptCategory,
} from '../src/pages/settings/dataKeptView';

const CATEGORIES: DataKeptCategory[] = [
  {
    id: 'closed_issues',
    label: 'Closed issues',
    description: 'Resolved issues kept for history.',
    unit: 'days',
    supports_until_full: true,
    current_count: 140,
    bytes: 42000,
    editable: true,
    owner_only: false,
    restart_required: false,
    days_key: 'issue_keep_resolved_days',
    days_conf_key: 'ISSUE_KEEP_RESOLVED_DAYS',
    days: 30,
    days_default: 30,
    days_min: 0,
    days_max: 3650,
    cap_key: 'issue_max_rows',
    cap_conf_key: 'ISSUE_MAX_ROWS',
    cap: 500,
    cap_default: 500,
    cap_min: 50,
    cap_max: 5000,
    cap_label: 'rows',
  },
  {
    id: 'mod_history',
    label: 'Mod history',
    description: 'Changes to mods/ detected on disk or performed by WatchTower.',
    unit: 'days',
    supports_until_full: true,
    current_count: 85,
    bytes: 18500,
    editable: true,
    owner_only: false,
    restart_required: false,
    days_key: 'mod_history_days',
    days_conf_key: 'MOD_HISTORY_DAYS',
    days: 0,
    days_min: 0,
    days_max: 3650,
    cap_key: 'mod_history_max_entries',
    cap_conf_key: 'MOD_HISTORY_MAX_ENTRIES',
    cap: 500,
    cap_min: 10,
    cap_max: 5000,
    cap_label: 'entries',
  },
  {
    id: 'live_raw',
    label: 'Full-detail chart window',
    description: 'Managed under Settings -> Storage.',
    unit: 'hours',
    supports_until_full: false,
    current_count: 0,
    bytes: 512 * 1024,
    editable: false,
    owner_only: true,
    restart_required: true,
    days_key: 'live_raw_hours',
    days: 24,
    days_min: 24,
    days_max: 336,
  },
];

test('formatDataBytes uses calm human units', () => {
  assert.equal(formatDataBytes(0), '0 B');
  assert.equal(formatDataBytes(512), '512 B');
  assert.equal(formatDataBytes(4096), '4 KB');
  assert.equal(formatDataBytes(2.5 * 1024 * 1024), '2.5 MB');
  assert.equal(formatDataBytes(1.5 * 1024 * 1024 * 1024), '1.50 GB');
});

test('arbitrary days, keep until full (0), and caps validate against category bounds', () => {
  assert.equal(effectiveDays(CATEGORIES[0]!, { daysText: '45', untilFull: false }), 45);
  assert.equal(effectiveDays(CATEGORIES[0]!, { untilFull: true }), 0);
  assert.equal(effectiveCap(CATEGORIES[0]!, { capText: '300' }), 300);

  assert.deepEqual(validateDataKeptDrafts(CATEGORIES, { closed_issues: { daysText: '45', untilFull: false, capText: '300' } }), {});
  assert.deepEqual(validateDataKeptDrafts(CATEGORIES, { closed_issues: { untilFull: true } }), {});

  const badDays = validateDataKeptDrafts(CATEGORIES, { closed_issues: { untilFull: false, daysText: '0' } });
  assert.match(badDays.closed_issues?.days ?? '', /1 to 3650/);

  const badCap = validateDataKeptDrafts(CATEGORIES, { closed_issues: { capText: '10' } });
  assert.match(badCap.closed_issues?.cap ?? '', /50 to 5000/);

  // non-editable rows are ignored
  assert.deepEqual(validateDataKeptDrafts(CATEGORIES, { live_raw: { daysText: '0' } }), {});
});

test('tightening detection and write payload match SettingsRoutes camelCase keys', () => {
  const unchanged = {};
  assert.deepEqual(changedCategoryIds(CATEGORIES, unchanged), []);
  assert.equal(hasTightenedSettings(CATEGORIES, unchanged), false);

  const raised = { closed_issues: { untilFull: false, daysText: '60' } };
  assert.deepEqual(changedCategoryIds(CATEGORIES, raised), ['closed_issues']);
  assert.equal(hasTightenedSettings(CATEGORIES, raised), false);
  assert.deepEqual(toDataKeptWritePayload(CATEGORIES, raised), { issueKeepResolvedDays: 60 });

  const lowered = { closed_issues: { untilFull: false, daysText: '14', capText: '200' } };
  assert.equal(hasTightenedSettings(CATEGORIES, lowered), true);
  assert.deepEqual(toDataKeptWritePayload(CATEGORIES, lowered), { issueKeepResolvedDays: 14, issueMaxRows: 200 });

  // switching from keep until full (0) to finite days (30) counts as tightening
  const cappedFromForever = { mod_history: { untilFull: false, daysText: '30' } };
  assert.equal(hasTightenedSettings(CATEGORIES, cappedFromForever), true);
  assert.deepEqual(toDataKeptWritePayload(CATEGORIES, cappedFromForever), { modHistoryDays: 30 });
});

test('empty removal message, per-row Reset to default, and Reset all work cleanly', () => {
  assert.equal(previewNoticeText({ total_remove: 0, items: [] }), EMPTY_REMOVAL_TEXT);
  assert.equal(EMPTY_REMOVAL_TEXT, 'Nothing is old enough to be removed yet');
  assert.equal(categoryDefaultLabel(CATEGORIES[0]!), 'Default: 30 days, max 500 rows');
  assert.equal(isCategoryAtDefault(CATEGORIES[0]!, undefined), true);

  const lowered = { closed_issues: { untilFull: false, daysText: '7' } };
  assert.equal(isCategoryAtDefault(CATEGORIES[0]!, lowered.closed_issues), false);
  assert.equal(anyCategoryNotDefault(CATEGORIES, lowered), true);

  const rowReset = resetCategoryDraft(CATEGORIES[0]!);
  assert.equal(isCategoryAtDefault(CATEGORIES[0]!, rowReset), true);

  const customized: DataKeptCategory[] = [
    { ...CATEGORIES[0]!, days: 7, cap: 100 },
    { ...CATEGORIES[1]!, days_default: 90, cap_default: 500 },
    CATEGORIES[2]!,
  ];
  const allReset = resetAllDrafts(customized);
  assert.deepEqual(changedCategoryIds(customized, allReset).sort(), ['closed_issues', 'mod_history']);
  assert.equal(isCategoryAtDefault(customized[0]!, allReset.closed_issues), true);
  assert.equal(isCategoryAtDefault(customized[1]!, allReset.mod_history), true);
});

import { createDebouncer, rowPreviewMessage, removalPopupLines } from '../src/pages/settings/dataKeptView';

test('rowPreviewMessage names the count, or says nothing is old enough', () => {
  const doc = { total_remove: 12, items: [{ id: 'closed_issues', label: 'Closed issues', remove_count: 12, unit: 'rows', message: 'x' }] };
  assert.equal(rowPreviewMessage(doc, 'closed_issues'), 'Would remove 12 closed issues');
  assert.equal(rowPreviewMessage(doc, 'mod_history'), EMPTY_REMOVAL_TEXT);
  assert.equal(rowPreviewMessage({ total_remove: 0, items: [] }, 'closed_issues'), EMPTY_REMOVAL_TEXT);
  assert.equal(rowPreviewMessage(null, 'closed_issues'), null);
});

test('createDebouncer fires once after the last call', async () => {
  let n = 0;
  const d = createDebouncer(() => { n += 1; }, 30);
  d.call(); d.call(); d.call();
  assert.equal(n, 0);
  await new Promise((r) => setTimeout(r, 80));
  assert.equal(n, 1);
  d.call(); d.cancel();
  await new Promise((r) => setTimeout(r, 80));
  assert.equal(n, 1);
});

test("removalPopupLines gives one line per kind, names files for reports and backups, and says how many more", () => {
  const doc = {
    total_remove: 33,
    items: [
      { id: "closed_issues", label: "Closed issues", remove_count: 1, unit: "rows", message: "x" },
      { id: "saved_reports", label: "Saved reports", remove_count: 30, unit: "reports", message: "x", names: ["a.json", "b.json"], names_more: 28 },
      { id: "db_backups", label: "Pre-upgrade database backups", remove_count: 2, unit: "backups", message: "x", names: ["p1.db", "p2.db"], names_more: 0 },
    ],
  };
  const lines = removalPopupLines(doc);
  assert.deepEqual(lines.map((l) => l.text), [
    "1 closed issue",
    "30 saved reports",
    "2 pre-upgrade database backups",
  ]);
  assert.deepEqual(lines[0]!.names, []);
  assert.equal(lines[0]!.more, "");
  assert.deepEqual(lines[1]!.names, ["a.json", "b.json"]);
  assert.equal(lines[1]!.more, "and 28 more");
  assert.equal(lines[2]!.more, "");
});

test("removalPopupLines uses real plural nouns for every kind the server sends, at count 1 and count 2", () => {
  const kinds: Array<[string, string, string, string]> = [
    ["closed_issues", "Closed issues", "closed issue", "closed issues"],
    ["mod_history", "Mod history", "mod history entry", "mod history entries"],
    ["player_history", "Player sessions", "player session", "player sessions"],
    ["saved_reports", "Saved reports", "saved report", "saved reports"],
    ["audit_log", "Audit log", "audit log entry", "audit log entries"],
    ["incidents", "Lag incidents", "lag incident", "lag incidents"],
    ["weekly_digests", "Weekly digests", "weekly digest", "weekly digests"],
    ["db_backups", "Pre-upgrade database backups", "pre-upgrade database backup", "pre-upgrade database backups"],
  ];
  for (const [id, label, one, many] of kinds) {
    const mk = (n: number) => removalPopupLines({ total_remove: n, items: [{ id, label, remove_count: n, unit: "x", message: "x" }] });
    assert.equal(mk(1)[0]!.text, `1 ${one}`, id);
    assert.equal(mk(2)[0]!.text, `2 ${many}`, id);
  }
});

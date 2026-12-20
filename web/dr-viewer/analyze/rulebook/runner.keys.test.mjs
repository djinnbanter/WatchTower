// Twins of the Java engine-key tests (R15b task 2 and 3): result.window on issue rules and
// result.severity.cases. RuleRunnerTest.firstMatchingCaseWins, firstOfSeveralMatchingCasesIsUsed,
// missingFactSkipsCase, windowFilterKeepsLiveAndBothByDefault; FindingsTest.liveScanSkipsReportRules.
import test from 'node:test';
import assert from 'node:assert/strict';
import { run, typeFacts } from './runner.js';

const MSPT = 'mc.tps.overworld.mspt';
const DISK = 'system.disk_use_pct';
const SCOPE = { minecraft: '1.21.1', loader: 'neoforge' };

function bundleOf(...rules) {
  return {
    id: 'test',
    version: '1',
    format: 1,
    limits: {},
    lists: {},
    text: {},
    facts: [
      { name: MSPT, type: 'NUMBER', unit: 'ms', drComputable: false },
      { name: DISK, type: 'NUMBER', unit: '%', drComputable: true },
    ],
    rules: rules.map((rule) => ({ file: `rules/${rule.id}.yaml`, rule })),
  };
}

function ruleOf(id, result, showsOn = 'issues', when = { fact: MSPT, above: 0 }) {
  return {
    id,
    shows_on: showsOn,
    applies_to: { minecraft: ['all versions'], loader: ['all loaders'] },
    priority: 50,
    when,
    result,
    text: { title: 'T', summary: 'S' },
  };
}

function runWith(bundle, facts, opts = {}) {
  return run(bundle, typeFacts(bundle, facts), {}, () => 0n, { scope: SCOPE, ...opts });
}

function severityOf(r) {
  assert.equal(r.findings.length, 1, JSON.stringify(r.findings));
  return String(r.findings[0].result.severity);
}

const ids = (r) => r.findings.map((f) => f.ruleId).sort();

test('first matching case wins', () => {
  const b = bundleOf(ruleOf('issue.test.cases', {
    severity: { cases: [{ when: { fact: MSPT, at_most: 3 }, severity: 'warning' }], else: 'info' },
  }));
  assert.equal(severityOf(runWith(b, { [MSPT]: 2.0 })), 'warning');
  assert.equal(severityOf(runWith(b, { [MSPT]: 5.0 })), 'info');
});

test('first of several matching cases is used', () => {
  const b = bundleOf(ruleOf('issue.test.order', {
    severity: {
      cases: [
        { when: { fact: MSPT, at_most: 10 }, severity: 'critical' },
        { when: { fact: MSPT, at_most: 20 }, severity: 'warning' },
      ],
      else: 'info',
    },
  }));
  assert.equal(severityOf(runWith(b, { [MSPT]: 5.0 })), 'critical');
  assert.equal(severityOf(runWith(b, { [MSPT]: 15.0 })), 'warning');
  assert.equal(severityOf(runWith(b, { [MSPT]: 25.0 })), 'info');
});

test('a case on a missing fact does not match', () => {
  const b = bundleOf(ruleOf('issue.test.missing', {
    severity: { cases: [{ when: { fact: DISK, at_least: 90 }, severity: 'critical' }], else: 'info' },
  }));
  assert.equal(severityOf(runWith(b, { [MSPT]: 60.0 })), 'info', 'a case on an absent fact does not match, so else is used');
  assert.equal(severityOf(runWith(b, { [MSPT]: 60.0, [DISK]: 95 })), 'critical');
});

test('case leaves stay out of the matched evidence', () => {
  const b = bundleOf(ruleOf('issue.test.evidence', {
    severity: { cases: [{ when: { fact: DISK, at_least: 90 }, severity: 'critical' }], else: 'info' },
  }));
  const r = runWith(b, { [MSPT]: 60.0, [DISK]: 95 });
  assert.deepEqual(Object.keys(r.findings[0].matchedFacts), [MSPT]);
});

test('a case fact counts as read: an unknown one skips the rule', () => {
  const b = bundleOf(ruleOf('issue.test.unknown', {
    severity: { cases: [{ when: { fact: 'no.such.fact', at_least: 1 }, severity: 'critical' }], else: 'info' },
  }));
  const r = runWith(b, { [MSPT]: 60.0 });
  assert.deepEqual(r.findings, []);
  assert.equal(r.skipped.length, 1);
  assert.match(r.skipped[0].message, /no\.such\.fact \(rule issue\.test\.unknown was skipped\)\./);
});

test('cases work on insight and advice rules too', () => {
  const cases = { cases: [{ when: { fact: MSPT, at_most: 3 }, severity: 'warning' }], else: 'info' };
  const b = bundleOf(ruleOf('insight.test.cases', { severity: cases }, 'insights'),
    ruleOf('advice.test.cases', { severity: cases }, 'advice'));
  const r = runWith(b, { [MSPT]: 2.0 });
  assert.deepEqual(r.findings.map((f) => f.result.severity), ['warning', 'warning']);
});

const windowRule = (name, word) => ruleOf(`issue.run.${name}`,
  word === null ? { severity: 'warning' } : { severity: 'warning', window: word }, 'issues', { fact: MSPT, above: 50 });

test('the window filter keeps live and both by default', () => {
  const b = bundleOf(windowRule('w-live', null), windowRule('w-report', 'report'),
    windowRule('w-both', 'both'), windowRule('w-live-word', 'live'));
  const r = runWith(b, { [MSPT]: 60 });
  assert.deepEqual(ids(r), ['issue.run.w-both', 'issue.run.w-live', 'issue.run.w-live-word']);
  assert.deepEqual(r.skipped, [], 'a rule outside the window is not listed as skipped');
});

test('the live scan skips report rules, opts.windows picks the pass', () => {
  const b = bundleOf(windowRule('report-only', 'report'), windowRule('plain', null));
  const live = runWith(b, { [MSPT]: 60 });
  assert.deepEqual(ids(live), ['issue.run.plain']);
  assert.ok(live.skipped.every((s) => s.ruleId !== 'issue.run.report-only'));

  const report = runWith(b, { [MSPT]: 60 }, { windows: ['report', 'both'] });
  assert.deepEqual(ids(report), ['issue.run.report-only']);
  assert.ok(report.skipped.every((s) => s.ruleId !== 'issue.run.plain'));

  const liveAndBoth = runWith(b, { [MSPT]: 60 }, { windows: ['live', 'both'] });
  assert.deepEqual(ids(liveAndBoth), ['issue.run.plain']);
});

test('a report rule with an unknown fact is not listed as skipped outside its window', () => {
  const b = bundleOf(ruleOf('issue.run.r-unknown', { severity: 'warning', window: 'report' }, 'issues',
    { fact: 'no.such.fact', above: 1 }));
  assert.deepEqual(runWith(b, { [MSPT]: 60 }).skipped, []);
});

test('only issue rules are filtered by window', () => {
  const b = bundleOf(ruleOf('insight.run.any', { severity: 'info' }, 'insights'));
  assert.deepEqual(ids(runWith(b, { [MSPT]: 60 }, { windows: ['report'] })), ['insight.run.any']);
});

test('result.link stays on the finding', () => {
  const b = bundleOf(ruleOf('issue.run.linked', { severity: 'warning', link: 'backups' }, 'issues',
    { fact: MSPT, above: 50 }));
  const r = runWith(b, { [MSPT]: 60 });
  assert.equal(r.findings[0].result.link, 'backups');
});

// Twin of SuppressIfRaisedTest (LL3 task 10).
test('suppress_if_raised holds a rule back when a listed rule is raised', () => {
  const held = { ...ruleOf('issue.test.held', { severity: 'warning' }), suppress_if_raised: ['issue.test.winner'] };
  const winner = ruleOf('issue.test.winner', { severity: 'warning' });
  assert.deepEqual(ids(runWith(bundleOf(held, winner), { [MSPT]: 5 })), ['issue.test.winner']);
  assert.deepEqual(ids(runWith(bundleOf(winner, held), { [MSPT]: 5 })), ['issue.test.winner']);
  assert.deepEqual(ids(runWith(bundleOf(held), { [MSPT]: 5 })), ['issue.test.held']);
});

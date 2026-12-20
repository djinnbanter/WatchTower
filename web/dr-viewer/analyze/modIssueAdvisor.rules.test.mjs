// R15b task 19: the DR viewer reads the advice.mod.* rules (spec 5.7). Twin of ModIssueAdvisorRulesTest.
// sharedCases reads the same table as the Java test; the DR words stay what the DR viewer said at HEAD.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as advisor from './modIssueAdvisor.js';
import { decideAll } from './rulebook/decide.js';

const here = dirname(fileURLToPath(import.meta.url));
const repo = join(here, '..', '..', '..');
const builtin = JSON.parse(gunzipSync(readFileSync(join(here, '..', 'rulebook', 'builtin.json.gz'))).toString('utf8'));
const shared = JSON.parse(readFileSync(join(repo, 'samples', 'fixtures', 'mod-intelligence', 'advisor-cases.json'), 'utf8'));
const head = JSON.parse(readFileSync(join(repo, 'samples', 'fixtures', 'dr-advice', 'head-advice.json'), 'utf8'));

const clone = (o) => JSON.parse(JSON.stringify(o));
const plain = (o) => JSON.parse(JSON.stringify(o));
const corruptCase = head.find((c) => c.name === 'mod_corrupt-alone');

function withRule(book, id, edit) {
  const copy = clone(book);
  const entry = copy.rules.find((r) => r.rule.id === id);
  assert.ok(entry, `book has no ${id}`);
  edit(entry.rule);
  return copy;
}

function ruleFor(category) {
  return builtin.rules.map((r) => r.rule).find((r) => r.shows_on === 'advice' && r.when?.fact === 'mod.error_category'
    && r.when?.equals === category);
}

test('decideAllPicksTheRuleForTheFamily', () => {
  const out = decideAll(builtin, { 'mod.error_category': 'mod_corrupt' }, ['mod', 'nobody'], (f) => ({ fallback: f }));
  assert.equal(out.mod.ruleId, 'advice.mod.corrupt');
  assert.equal(out.mod.fromFallback, false);
  assert.equal(out.mod.data.why, 'text.dradvice.log_why_corrupt');
  assert.deepEqual(out.nobody, { fallback: 'nobody' });
});

test('decideAllHighestPriorityWins', () => {
  const book = clone(builtin);
  const top = clone(book.rules.find((r) => r.rule.id === 'advice.mod.corrupt'));
  top.rule.id = 'advice.mod.corrupt-local';
  top.rule.priority = 999;
  top.rule.result.data.action = 'update';
  book.rules.push(top);
  const out = decideAll(book, { 'mod.error_category': 'mod_corrupt' }, ['mod'], () => null);
  assert.equal(out.mod.ruleId, 'advice.mod.corrupt-local');
  assert.equal(out.mod.data.action, 'update');
});

test('decideAllWithNoBookUsesTheFallback', () => {
  const out = decideAll(null, { 'mod.error_category': 'mod_corrupt' }, ['mod'], (f) => `fb:${f}`);
  assert.equal(out.mod, 'fb:mod');
});

test('adviceComesFromTheRule', () => {
  const book = withRule(builtin, 'advice.mod.corrupt', (r) => { r.result.data.action = 'update'; });
  const rec = advisor.analyzeModIssues(clone(corruptCase.optional), builtin.text, book).recommendations[0];
  assert.equal(rec.action, 'update');
  const whyBook = withRule(builtin, 'advice.mod.corrupt', (r) => { r.result.data.why = 'text.dradvice.log_step_match'; });
  const rec2 = advisor.analyzeModIssues(clone(corruptCase.optional), builtin.text, whyBook).recommendations[0];
  assert.equal(rec2.why, rec2.fix);
});

test('ruleAnswerMatchesHead', () => {
  for (const c of head) {
    const got = plain(advisor.analyzeModIssues(clone(c.optional), builtin.text, builtin));
    assert.equal(JSON.stringify(got), JSON.stringify(c.result), `${c.name}: rule answer differs from HEAD`);
  }
  for (const c of shared.cases) {
    const ruled = plain(advisor.analyzeModIssues(clone(c.optional), builtin.text, builtin));
    const frozen = plain(advisor.analyzeModIssues(clone(c.optional), builtin.text));
    assert.equal(JSON.stringify(ruled), JSON.stringify(frozen), `${c.name}: rule answer differs from the frozen one`);
  }
});

test('bookWithoutModRulesKeepsHeadWords', () => {
  const book = clone(builtin);
  book.rules = book.rules.filter((r) => !r.rule.id.startsWith('advice.mod.'));
  for (const c of head) {
    const got = plain(advisor.analyzeModIssues(clone(c.optional), builtin.text, book));
    assert.equal(JSON.stringify(got), JSON.stringify(c.result), `${c.name}: fallback differs from HEAD`);
  }
});

// The engine-missing rows come from crash summaries, which only the game advisor reads.
const GAME_ONLY = new Set(['engine-missing-from-crash', 'engine-missing-old-engine']);

test('sharedCases', () => {
  const keeps = advisor.DR_KEEPS;
  assert.ok(keeps, 'modIssueAdvisor.js has no DR_KEEPS');
  let compared = 0;
  for (const c of shared.cases) {
    if (GAME_ONLY.has(c.name)) continue;
    const got = plain(advisor.analyzeModIssues(clone(c.optional), builtin.text, builtin));
    const want = c.expected;
    assert.deepEqual(got.recommendations.map((r) => `${r.mod_id}:${r.category}`),
      want.recommendations.map((r) => `${r.mod_id}:${r.category}`), `${c.name}: rows`);
    // The DR viewer never raised a severe row for a boot-only mod (HEAD); the game does.
    const bootOnly = new Set(want.recommendations.filter((r) => r.boot_only).map((r) => r.mod_id));
    assert.deepEqual(got.severeIssues.map((s) => `${s.modId}:${s.category}`),
      want.severe.filter((s) => !bootOnly.has(s.mod_id)).map((s) => `${s.mod_id}:${s.category}`), `${c.name}: severe rows`);
    got.recommendations.forEach((g, i) => {
      const w = want.recommendations[i];
      const rule = ruleFor(g.category);
      assert.ok(rule, `${c.name}: no rule for ${g.category}`);
      for (const k of ['count', 'action', 'boot_only', 'sample_line', 'demoted']) {
        assert.deepEqual(g[k], w[k], `${c.name}: ${k}`);
      }
      assert.deepEqual(g.by_category, w.by_category, `${c.name}: by_category`);
      const kept = keeps.severity?.[g.category]?.[w.severity];
      assert.equal(g.severity, kept && !g.demoted ? kept : w.severity, `${c.name}: severity`);
      for (const field of ['why', 'fix', 'install_hint']) {
        const id = rule.result.data[field];
        if (typeof id !== 'string' || keeps[field]?.has(id)) continue;
        assert.equal(g[field], w[field], `${c.name}: ${field} (the DR viewer reads the rule's own ${id})`);
        compared++;
      }
    });
  }
  assert.ok(compared >= 15, `only ${compared} sentences compared`);
});

// Fix round 1: as Java AdviceRules.collect, a winner with no severity is accepted (read as info or low);
// only a present word that is not a schema word blocks the family.
test('winnerWithNoSeverityIsAccepted', () => {
  const book = withRule(builtin, 'advice.mod.corrupt', (r) => { delete r.result.severity; });
  const out = decideAll(book, { 'mod.error_category': 'mod_corrupt' }, ['mod'], () => 'FB');
  assert.equal(out.mod.ruleId, 'advice.mod.corrupt');
  const rec = advisor.analyzeModIssues(clone(corruptCase.optional), builtin.text, book).recommendations[0];
  assert.equal(rec.severity, 'info');
  assert.equal(rec.action, undefined);
  const bad = withRule(builtin, 'advice.mod.corrupt', (r) => { r.result.severity = 'bogus'; });
  assert.equal(decideAll(bad, { 'mod.error_category': 'mod_corrupt' }, ['mod'], () => 'FB').mod, 'FB');
});

test('noRelatedModsOnModIssues', () => {
  // One mod whose row has two categories. The old twin listed the category names as "related mods".
  const optional = {
    mod_log_errors: [{
      mod_id: 'examplemod',
      total: 9,
      by_category: { recipe_compat: 5, recipe_missing_item: 4 },
      sample_line: '[Server thread/ERROR] sample line for examplemod',
    }],
  };
  for (const book of [undefined, builtin]) {
    const rec = advisor.analyzeModIssues(clone(optional), builtin.text, book).recommendations[0];
    assert.equal('related_mods' in rec, false);
  }
});

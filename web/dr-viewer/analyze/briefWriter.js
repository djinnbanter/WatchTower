/**
 * Port of BriefWriter (DR subset) — plain-text summary.
 */
const SEVERITY_RANK = { critical: 3, warning: 2, info: 1 };

function rulePriority(i) {
  return typeof i.rule_priority === 'number' ? i.rule_priority : 0;
}

// Same order as Java BriefWriter: severity high to low, then rule_priority high to low (absent = 0).
// Array.prototype.sort is stable, so ties keep stored order.
function sortedForPrint(issues) {
  return [...issues].sort((a, b) =>
    (SEVERITY_RANK[b.severity] ?? 0) - (SEVERITY_RANK[a.severity] ?? 0)
    || rulePriority(b) - rulePriority(a));
}

export function writeBrief(facts) {
  const lines = [];
  const h = facts.health || {};
  lines.push(`Watchtower DR — ${facts.meta?.generated || 'analysis'}`);
  lines.push(`Status: ${(h.status || 'unknown').toUpperCase()}`);
  lines.push('');

  const summaries = facts.optional?.crash_summaries ?? [];
  if (summaries.length) {
    lines.push('Crashes:');
    for (const c of summaries) {
      lines.push(`  • ${c.time || '?'} — ${c.plain_english || c.summary || c.file}`);
      for (const hint of c.fix_hints || []) {
        lines.push(`    → ${hint}`);
      }
    }
    lines.push('');
  }

  const recs = facts.optional?.mod_recommendations ?? [];
  if (recs.length) {
    lines.push('Mod recommendations:');
    for (const r of recs.slice(0, 6)) {
      lines.push(`  • ${r.mod_id}: ${r.fix}`);
    }
    lines.push('');
  }

  const issues = sortedForPrint(facts.issues ?? []);
  if (issues.length) {
    lines.push('Issues:');
    for (const i of issues) {
      lines.push(`  [${i.severity}] ${i.id}: ${i.message}`);
    }
  }

  return lines.join('\n');
}

/**
 * Read-time map for crash rows stored before the rule ids existed. Stored files are never rewritten.
 * Java twin: LegacyKindMap.java. Both are tested against
 * samples/rulebook-conformance/legacy-kind-map.json.
 * @param {string|null|undefined} kind
 * @param {boolean} moreSpecific true when the row names a rule: a non-blank rule_id, or, on an older row, a
 *   non-blank matched_rule_id
 */
export function mapStoredKind(kind, moreSpecific) {
  if (kind === 'oom') return 'host_resource';
  if (kind === 'mod_load') return moreSpecific ? 'unknown' : 'mod_load_dependency';
  return kind;
}

/** Returns the same row when nothing maps, else a shallow copy with the mapped kind. */
export function mapRow(row) {
  if (!row || typeof row !== 'object' || typeof row.failure_kind !== 'string') return row;
  // rule_id, else the key rows saved before rule ids hold the rule under.
  const specific = nonBlank(row.rule_id) || nonBlank(row.matched_rule_id);
  const mapped = mapStoredKind(row.failure_kind, specific);
  return mapped === row.failure_kind ? row : { ...row, failure_kind: mapped };
}

function nonBlank(v) {
  return typeof v === 'string' && v.trim() !== '';
}

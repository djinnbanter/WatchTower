/**
 * Log text reaches the viewer's facts (and from there the screen and the downloadable facts.json). These helpers
 * run each excerpt through redactLine before it is stored, so the page never holds an address, a user folder or a
 * player name. The rules live in redactLine.js; nothing here adds a pattern.
 */
import { redactLine, redactSession } from './redactLine.js';

/** Redact a block of text line by line, keeping line breaks and any PEM block state. */
export function redactText(text) {
  if (text == null || text === '') return text;
  const session = redactSession();
  return String(text).split('\n').map((l) => session.line(l)).join('\n');
}

/** The scan result's excerpt fields, redacted in place. Returns the same object. */
export function redactLogResult(logResult) {
  const mc = logResult?.minecraft;
  if (mc) {
    if (mc.last_log_line) mc.last_log_line = redactLine(mc.last_log_line);
    if (mc.chunk_gen?.last_line) mc.chunk_gen.last_line = redactText(mc.chunk_gen.last_line);
    for (const list of [mc.oom_evidence, mc.tick_lag_evidence]) {
      for (const ev of list || []) if (ev && typeof ev.line === 'string') ev.line = redactLine(ev.line);
    }
  }
  if (logResult?.mapRender?.last_line) logResult.mapRender.last_line = redactText(logResult.mapRender.last_line);
  if (logResult?.chunk_gen?.last_line) logResult.chunk_gen.last_line = redactText(logResult.chunk_gen.last_line);
  for (const row of logResult?.modLogErrors || []) {
    if (row.sample_line) row.sample_line = redactLine(row.sample_line);
    if (Array.isArray(row.sample_lines)) row.sample_lines = row.sample_lines.map((l) => redactLine(String(l)));
  }
  return logResult;
}

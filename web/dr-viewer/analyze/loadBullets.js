/**
 * The loader's own lines that name a failed mod ("- Example Mod (examplemod) has failed to load correctly"), as read from
 * the rulebook list list.log.fatal_lines by logFatalCrash.js. Kept apart so the crash report parser can read them too.
 */
const MAX_LINE = 2000;
let bullets = [];
let weak = [];

export function setBullets(bulletMatchers, weakMatchers) {
  bullets = bulletMatchers;
  weak = weakMatchers;
}

/**
 * The mods the bullets name, in order, each once. Weak bullets count only when no other bullet exists. skip(i) leaves a
 * line out; accept(id) decides whether an id is a mod of this server.
 */
export function bulletMods(lines, from, to, accept = () => true, skip = () => false) {
  const found = [];
  for (let i = from; i < to; i++) {
    const text = String(lines[i] ?? '').slice(0, MAX_LINE);
    let id = null;
    for (const re of bullets) {
      const m = re.exec(text);
      if (!m) continue;
      id = m.slice(1).find((x) => x != null) ?? null;
      break;
    }
    if (id == null || skip(i)) continue;
    id = id.toLowerCase();
    if (!PLATFORM.has(id) && accept(id)) found.push({ at: i, id });
  }
  const strong = [];
  const soft = [];
  found.forEach((b, k) => {
    const end = k + 1 < found.length ? found[k + 1].at : to;
    let isWeak = false;
    for (let i = b.at; i < end && !isWeak; i++) {
      const text = String(lines[i] ?? '').slice(0, MAX_LINE);
      isWeak = weak.some((w) => w.test(text));
    }
    const list = isWeak ? soft : strong;
    if (!list.includes(b.id)) list.push(b.id);
  });
  return strong.length ? strong : soft;
}

/** A line that opens a log entry, such as [main/ERROR] with a time before it. */
const ENTRY = /^(?:\[[^\]]*\]\s*)??\[[^\]/]*\/(?:TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL)\]/i;

/**
 * What the loader says about one mod: each bullet that names it and the lines under it, up to the first frame, cause,
 * suppressed stack, other bullet or log entry. A bullet inside a suppressed stack is not read. Empty when there is none.
 */
export function bulletText(excerpt, id) {
  const out = [];
  let open = false;
  let suppressed = false;
  for (const line of String(excerpt ?? '').split('\n')) {
    const cut = line.slice(0, MAX_LINE);
    const text = cut.trim();
    const entry = ENTRY.test(cut);
    suppressed = !entry && (suppressed || text.startsWith('Suppressed:'));
    let named = null;
    for (const re of bullets) {
      const m = re.exec(cut);
      if (!m) continue;
      named = m.slice(1).find((x) => x != null) ?? null;
      break;
    }
    if (named != null) open = !suppressed && named.toLowerCase() === id;
    else if (entry || text === '' || /^(?:at |Caused by:|Suppressed:|- )/.test(text)) open = false;
    if (open) out.push(cut);
  }
  return out.join('\n');
}

const PLATFORM = new Set(['minecraft', 'neoforge', 'forge', 'fabricloader', 'java', 'mc-bootstrap']);

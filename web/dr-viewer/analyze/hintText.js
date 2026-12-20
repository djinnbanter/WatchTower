/**
 * The words of the crash fix hints. The Java side reads them from the rulebook text map through RulebookText;
 * this is the same, for the browser. makeCrashDecider installs the bundle's text before it senses a crash.
 * A hint whose key is missing shows the key itself, as the Java side does.
 */
import { format } from './rulebook/formatter.js';

let TEXT = {};

/** Makes this text map the live one for the hints. */
export function installHintText(text) {
  TEXT = text || {};
}

/** One fix hint, from the text key text.crash.hint.<name>. */
export function hint(name, values = {}) {
  const id = `text.crash.hint.${name}`;
  return Object.hasOwn(TEXT, id) ? format(TEXT[id], values) : id;
}

/** The text of a full key as written, or null when the book has none. */
export function template(id) {
  return Object.hasOwn(TEXT, id) ? TEXT[id] : null;
}

/** One line of rulebook text by its full key, for words that are not under text.crash.hint. A missing key shows itself. */
export function say(id, values = {}) {
  return Object.hasOwn(TEXT, id) ? format(TEXT[id], values) : id;
}

/**
 * Port of OomLine.java. Which log lines say that the JVM ran out of memory: the exception line of an error record, the JVM's
 * own line, or an error record of the game or the loader that says it. Chat, command output and quoted text never do.
 */
import { isRecordStart, isWarnRecord, streamText } from './logKnownIssues.js';
import { gameMessage } from './modErrorCategory.js';

const WORD = 'OutOfMemoryError';
const LINE_CAP = 4096;
const THROWN = /^\s*(?:Caused by: |Suppressed: )?java\.lang\.OutOfMemoryError(?=:|\s*$)/;
const THREAD = /^(?:Exception in thread "[^"]{0,200}" |Terminating due to )java\.lang\.OutOfMemoryError(?=:|\s*$)/;
const SAID = /^[^"'<>]{0,200}\bjava\.lang\.OutOfMemoryError(?=:|\s*$)/;
const HEAD = /^(?:\[[^\]]{0,120}\] ?){1,3}: ?/;

/** A reader of one log, line by line. */
export function newOomLines() {
  // Null until a record start was seen: a pasted stack has none.
  let error = null;
  return (line) => {
    const start = isRecordStart(line);
    const stream = start ? streamText(line) : null;
    if (start) error = stream != null || isWarnRecord(line);
    if (!line.includes(WORD)) return false;
    const text = line.slice(0, LINE_CAP);
    if (!start) return THREAD.test(text) || (error !== false && THROWN.test(stackText(text)));
    if (!error) return false;
    const message = stream ?? text.replace(HEAD, '');
    if (THROWN.test(message) || THREAD.test(message)) return true;
    const said = stream == null ? gameMessage(text) : null;
    return said != null && SAID.test(said);
  };
}

// A stack line of the error stream starts no record and carries the prefix of one.
function stackText(text) {
  return streamText(text) ?? text;
}

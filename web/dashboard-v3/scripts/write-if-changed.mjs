import fs from 'node:fs';

/**
 * Writes `text` to `target` only when the file holds something else, so an unchanged build keeps the file's
 * modified time. Returns true when it wrote.
 */
export function writeIfChanged(target, text, write = fs.writeFileSync) {
  try {
    if (fs.readFileSync(target, 'utf8') === text) return false;
  } catch {
    // no file yet: write it
  }
  write(target, text);
  return true;
}

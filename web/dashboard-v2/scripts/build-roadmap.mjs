#!/usr/bin/env node
/**
 * Bundle docs/ROADMAP.md into src/roadmap/content.js for the in-app roadmap viewer.
 */
import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const root = path.join(__dirname, '..', '..', '..');
const roadmapMd = path.join(root, 'docs', 'ROADMAP.md');
const out = path.join(__dirname, '..', 'src', 'roadmap', 'content.js');

function parseBoldItems(text) {
  const items = [];
  for (const raw of String(text ?? '').split('\n')) {
    const line = raw.trim();
    const m = line.match(/^-\s+\*\*(.+?)\*\*\s+[—–-]\s+(.*)$/u);
    if (m) items.push({ title: m[1].trim(), body: m[2].trim() });
  }
  return items;
}

function parseMarkdownTable(text) {
  const rows = [];
  const lines = String(text ?? '').split('\n');
  let pastHeader = false;
  for (const raw of lines) {
    const line = raw.trim();
    if (!line.startsWith('|')) continue;
    const cells = line
      .slice(1, line.endsWith('|') ? -1 : line.length)
      .split('|')
      .map((c) => c.trim());
    if (cells.every((c) => /^-+$/.test(c))) {
      pastHeader = true;
      continue;
    }
    if (!pastHeader) {
      pastHeader = true;
      continue;
    }
    if (cells.length >= 2) {
      rows.push({
        section: cells[0].replace(/\*\*/g, '').trim(),
        meaning: cells[1].trim(),
      });
    }
  }
  return rows;
}

function parseNotOurJobTable(text) {
  const rows = [];
  const lines = String(text ?? '').split('\n');
  let pastHeader = false;
  for (const raw of lines) {
    const line = raw.trim();
    if (!line.startsWith('|')) continue;
    const cells = line
      .slice(1, line.endsWith('|') ? -1 : line.length)
      .split('|')
      .map((c) => c.trim());
    if (cells.every((c) => /^-+$/.test(c))) {
      pastHeader = true;
      continue;
    }
    if (!pastHeader) {
      pastHeader = true;
      continue;
    }
    if (cells.length >= 2) {
      rows.push({ weDont: cells[0].trim(), useInstead: cells[1].trim() });
    }
  }
  return rows;
}

function parseComingNext(body) {
  const groups = [];
  const parts = body.split(/^###\s+/m);
  for (const part of parts) {
    const trimmed = part.trim();
    if (!trimmed) continue;
    const nl = trimmed.indexOf('\n');
    const theme = nl >= 0 ? trimmed.slice(0, nl).trim() : trimmed;
    const rest = nl >= 0 ? trimmed.slice(nl + 1) : '';
    const notes = [];
    const nonNoteLines = [];
    for (const raw of rest.split('\n')) {
      const line = raw.trim();
      const noteMatch =
        line.match(/^\*\((.+)\)\*$/u) || line.match(/^\*(.+)\*$/u);
      if (noteMatch) {
        notes.push(noteMatch[1].trim());
      } else {
        nonNoteLines.push(raw);
      }
    }
    const note = notes.length > 0 ? notes.join(' ') : null;
    const items = parseBoldItems(nonNoteLines.join('\n'));
    groups.push({ theme, note, items });
  }
  return groups;
}

function parseLater(body) {
  let laterLead = null;
  let laterBetsLead = null;
  const laterItems = [];
  for (const raw of String(body ?? '').split('\n')) {
    const line = raw.trim();
    if (line === 'Bigger bets:') {
      laterBetsLead = line;
      continue;
    }
    if (line.startsWith('Parked apply')) {
      laterLead = line;
      continue;
    }
    const m = line.match(/^-\s+\*\*(.+?)\*\*\s+[—–-]\s+(.*)$/u);
    if (m) {
      laterItems.push({ title: m[1].trim(), body: m[2].trim() });
    }
  }
  return { laterLead, laterBetsLead, later: laterItems };
}

function parseRoadmap(md) {
  const normalized = String(md ?? '')
    .replace(/^\uFEFF/, '')
    .replace(/\r\n/g, '\n')
    .replace(/\r/g, '\n');

  const sections = {};
  const parts = normalized.split(/^##\s+/m);
  for (const part of parts) {
    const trimmed = part.trim();
    if (!trimmed) continue;
    const nl = trimmed.indexOf('\n');
    const heading = nl >= 0 ? trimmed.slice(0, nl).trim() : trimmed;
    const body = nl >= 0 ? trimmed.slice(nl + 1) : '';
    sections[heading] = body;
  }

  const howToRead = parseMarkdownTable(sections['How to read this'] ?? '');
  const worksToday = parseBoldItems(sections['Works today'] ?? '');
  const comingNext = parseComingNext(sections['Coming next'] ?? '');

  const laterHeading = Object.keys(sections).find((h) => h.startsWith('Later'));
  const laterParsed = parseLater(laterHeading ? sections[laterHeading] : '');

  const notOurJob = parseNotOurJobTable(sections['Not our job'] ?? '');

  const promisesHeading = Object.keys(sections).find(
    (h) => h.startsWith('Promises that don'),
  );
  const promises = parseBoldItems(promisesHeading ? sections[promisesHeading] : '');

  return {
    version: 1,
    howToRead,
    worksToday,
    comingNext,
    laterLead: laterParsed.laterLead,
    laterBetsLead: laterParsed.laterBetsLead,
    later: laterParsed.later,
    notOurJob,
    promises,
  };
}

/** Windows/AV/IDE watchers sometimes lock content.js mid-write — temp + rename with retries. */
function writeFileWithRetry(target, contents, attempts = 8) {
  const dir = path.dirname(target);
  const tmp = path.join(dir, `.${path.basename(target)}.tmp-${process.pid}`);
  let lastErr;
  for (let i = 0; i < attempts; i++) {
    try {
      fs.writeFileSync(tmp, contents, 'utf8');
      try {
        fs.renameSync(tmp, target);
      } catch (renameErr) {
        fs.copyFileSync(tmp, target);
        fs.unlinkSync(tmp);
      }
      return;
    } catch (err) {
      lastErr = err;
      try {
        if (fs.existsSync(tmp)) fs.unlinkSync(tmp);
      } catch {
        // ignore cleanup failures
      }
      const delayMs = 50 * (i + 1) * (i + 1);
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, delayMs);
    }
  }
  throw lastErr;
}

function build() {
  if (!fs.existsSync(roadmapMd)) {
    throw new Error(`Roadmap source not found: ${roadmapMd}`);
  }

  const md = fs.readFileSync(roadmapMd, 'utf8');
  const payload = parseRoadmap(md);

  const esm = `/* Auto-generated by scripts/build-roadmap.mjs — do not edit */\nexport const ROADMAP = ${JSON.stringify(payload, null, 2)};\n`;
  fs.mkdirSync(path.dirname(out), { recursive: true });
  writeFileWithRetry(out, esm);
  console.log(
    `Built ${out} (${payload.worksToday.length} works today, ${payload.comingNext.length} coming-next groups, ${fs.statSync(out).size} bytes)`,
  );
}

build();

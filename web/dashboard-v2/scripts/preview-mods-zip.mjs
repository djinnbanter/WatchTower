/**
 * Read named entries from a zip/jar without extra dependencies.
 */
import { openSync, readSync, closeSync, fstatSync } from 'node:fs';
import { inflateRawSync } from 'node:zlib';

const SIG_EOCD = 0x06054b50;
const SIG_CD = 0x02014b50;
const SIG_LOCAL = 0x04034b50;

function readAt(fd, offset, length) {
  const buf = Buffer.alloc(length);
  const n = readSync(fd, buf, 0, length, offset);
  if (n !== length) return null;
  return buf;
}

function findEocd(fd, size) {
  const maxComment = 65535;
  const scan = Math.min(size, 22 + maxComment);
  const buf = readAt(fd, size - scan, scan);
  if (!buf) return null;
  for (let i = buf.length - 22; i >= 0; i -= 1) {
    if (buf.readUInt32LE(i) !== SIG_EOCD) continue;
    const commentLen = buf.readUInt16LE(i + 20);
    if (i + 22 + commentLen !== buf.length) continue;
    return {
      cdSize: buf.readUInt32LE(i + 12),
      cdOffset: buf.readUInt32LE(i + 16),
    };
  }
  return null;
}

function readCentralDirectory(fd, size) {
  const eocd = findEocd(fd, size);
  if (!eocd || eocd.cdOffset === 0xffffffff) return new Map();
  const cd = readAt(fd, eocd.cdOffset, eocd.cdSize);
  if (!cd) return new Map();
  const index = new Map();
  let p = 0;
  while (p + 46 <= cd.length) {
    if (cd.readUInt32LE(p) !== SIG_CD) break;
    const method = cd.readUInt16LE(p + 10);
    const compSize = cd.readUInt32LE(p + 20);
    const uncompSize = cd.readUInt32LE(p + 24);
    const nameLen = cd.readUInt16LE(p + 28);
    const extraLen = cd.readUInt16LE(p + 30);
    const commentLen = cd.readUInt16LE(p + 32);
    const localOffset = cd.readUInt32LE(p + 42);
    const name = cd.subarray(p + 46, p + 46 + nameLen).toString('utf8').replace(/\\/g, '/');
    index.set(name, { method, compSize, uncompSize, localOffset });
    p += 46 + nameLen + extraLen + commentLen;
  }
  return index;
}

function readLocalPayload(fd, ent) {
  const header = readAt(fd, ent.localOffset, 30);
  if (!header || header.readUInt32LE(0) !== SIG_LOCAL) return null;
  const nameLen = header.readUInt16LE(26);
  const extraLen = header.readUInt16LE(28);
  const dataOffset = ent.localOffset + 30 + nameLen + extraLen;
  if (ent.compSize === 0 && ent.uncompSize === 0) return Buffer.alloc(0);
  const compressed = readAt(fd, dataOffset, ent.compSize);
  if (!compressed) return null;
  if (ent.method === 0) return compressed;
  if (ent.method === 8) {
    try {
      return inflateRawSync(compressed);
    } catch {
      return null;
    }
  }
  return null;
}

function findEocdInBuffer(buf) {
  const maxComment = 65535;
  const scan = Math.min(buf.length, 22 + maxComment);
  const start = buf.length - scan;
  for (let i = buf.length - 22; i >= start; i -= 1) {
    if (buf.readUInt32LE(i) !== SIG_EOCD) continue;
    const commentLen = buf.readUInt16LE(i + 20);
    if (i + 22 + commentLen !== buf.length) continue;
    return {
      cdSize: buf.readUInt32LE(i + 12),
      cdOffset: buf.readUInt32LE(i + 16),
    };
  }
  return null;
}

function indexFromBuffer(buf) {
  const eocd = findEocdInBuffer(buf);
  if (!eocd || eocd.cdOffset === 0xffffffff) return new Map();
  const cd = buf.subarray(eocd.cdOffset, eocd.cdOffset + eocd.cdSize);
  const index = new Map();
  let p = 0;
  while (p + 46 <= cd.length) {
    if (cd.readUInt32LE(p) !== SIG_CD) break;
    const method = cd.readUInt16LE(p + 10);
    const compSize = cd.readUInt32LE(p + 20);
    const nameLen = cd.readUInt16LE(p + 28);
    const extraLen = cd.readUInt16LE(p + 30);
    const commentLen = cd.readUInt16LE(p + 32);
    const localOffset = cd.readUInt32LE(p + 42);
    const name = cd.subarray(p + 46, p + 46 + nameLen).toString('utf8').replace(/\\/g, '/');
    index.set(name, { method, compSize, localOffset });
    p += 46 + nameLen + extraLen + commentLen;
  }
  return index;
}

function payloadFromBuffer(buf, ent) {
  if (buf.readUInt32LE(ent.localOffset) !== SIG_LOCAL) return null;
  const nameLen = buf.readUInt16LE(ent.localOffset + 26);
  const extraLen = buf.readUInt16LE(ent.localOffset + 28);
  const dataOffset = ent.localOffset + 30 + nameLen + extraLen;
  const compressed = buf.subarray(dataOffset, dataOffset + ent.compSize);
  if (ent.method === 0) return compressed;
  if (ent.method === 8) {
    try {
      return inflateRawSync(compressed);
    } catch {
      return null;
    }
  }
  return null;
}

const META_PATHS = [
  'META-INF/neoforge.mods.toml',
  'META-INF/mods.toml',
  'fabric.mod.json',
  'quilt.mod.json',
];

/**
 * @param {Buffer} buf
 * @param {string[]} names
 * @returns {{ name: string, text: string } | null}
 */
export function readZipEntryTextFromBuffer(buf, names) {
  if (!buf?.length || !names?.length) return null;
  const index = indexFromBuffer(buf);
  for (const name of names) {
    const ent = index.get(name);
    if (!ent) continue;
    const payload = payloadFromBuffer(buf, ent);
    if (!payload) continue;
    return { name, text: payload.toString('utf8') };
  }
  return null;
}

/**
 * @param {string} jarPath
 * @returns {{ names: string[], read: (name: string) => Buffer | null, close: () => void } | null}
 */
export function openJarZip(jarPath) {
  if (!jarPath) return null;
  let fd;
  try {
    fd = openSync(jarPath, 'r');
    const size = fstatSync(fd).size;
    const index = readCentralDirectory(fd, size);
    return {
      names: [...index.keys()],
      read(name) {
        const ent = index.get(name);
        if (!ent) return null;
        return readLocalPayload(fd, ent);
      },
      close() {
        closeSync(fd);
      },
    };
  } catch {
    if (fd != null) closeSync(fd);
    return null;
  }
}

/**
 * @param {string} jarPath
 * @param {string[]} names
 * @returns {{ name: string, text: string } | null}
 */
export function readZipEntryText(jarPath, names) {
  const zip = openJarZip(jarPath);
  if (!zip) return null;
  try {
    for (const name of names) {
      const buf = zip.read(name);
      if (!buf) continue;
      return { name, text: buf.toString('utf8') };
    }
    return null;
  } finally {
    zip.close();
  }
}

export { META_PATHS };

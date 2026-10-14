import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { crc32 } from 'node:zlib';
import { parseFabricModJson, parseModsToml } from './preview-mods-toml.mjs';
import { readZipEntryText } from './preview-mods-zip.mjs';
import { loadPreviewModsFromDir, pngSize, readPreviewModIcon } from './preview-mods-dir.mjs';

function png(w, h) {
  const b = Buffer.alloc(33);
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]).copy(b, 0);
  b.writeUInt32BE(13, 8);
  b.write('IHDR', 12, 'latin1');
  b.writeUInt32BE(w, 16);
  b.writeUInt32BE(h, 20);
  return b;
}

describe('parseModsToml', () => {
  it('extracts required NeoForge dependencies', () => {
    const blocks = parseModsToml(`
[[mods]]
modId="mymod"
version="1.0"
displayName="My Mod"
[[dependencies.mymod]]
modId="neoforge"
type="required"
mandatory=true
versionRange="[21.0,)"
`);
    assert.equal(blocks.length, 1);
    assert.equal(blocks[0].modId, 'mymod');
    assert.equal(blocks[0].displayName, 'My Mod');
    assert.equal(blocks[0].dependencies.length, 1);
    assert.equal(blocks[0].dependencies[0].modId, 'neoforge');
    assert.equal(blocks[0].dependencies[0].mandatory, true);
    assert.equal(blocks[0].dependencies[0].versionRange, '[21.0,)');
  });

  it('treats type=optional as optional unless mandatory overrides', () => {
    const blocks = parseModsToml(`
[[mods]]
modId="addon"
[[dependencies.addon]]
modId="jei"
type="optional"
`);
    assert.equal(blocks[0].dependencies[0].mandatory, false);
  });

  it('attaches [[dependencies."quoted"]] tables to the mod', () => {
    const blocks = parseModsToml(`
[[mods]]
modId = "create"
displayName = "Create"
[[dependencies."create"]]
modId = "flywheel"
type = "required"
[[dependencies."create"]]
modId = "sodium"
type = "optional"
`);
    assert.equal(blocks[0].modId, 'create');
    assert.ok(blocks[0].dependencies.some((d) => d.modId === 'flywheel' && d.mandatory));
    assert.ok(blocks[0].dependencies.some((d) => d.modId === 'sodium' && !d.mandatory));
  });

  it('strips inline # comments after quoted values', () => {
    const blocks = parseModsToml(`
[[mods]]
modId = "aeronautics_bundled" #mandatory
displayName = "Aeronautics"
[[dependencies."aeronautics_bundled"]] #optional
modId = "create"
type = "required"
`);
    assert.equal(blocks[0].modId, 'aeronautics_bundled');
    assert.equal(blocks[0].dependencies[0].modId, 'create');
  });

  it('drops incompatible dependency tables', () => {
    const blocks = parseModsToml(`
[[mods]]
modId = "create"
[[dependencies."create"]]
modId = "radium"
type = "incompatible"
mandatory = true
`);
    assert.equal(blocks[0].dependencies.some((d) => d.modId === 'radium'), false);
  });

  it('drops ${file.jarVersion} placeholders', () => {
    const blocks = parseModsToml(`
[[mods]]
modId="create"
version="\${file.jarVersion}"
displayName="Create"
`);
    assert.equal(blocks[0].version, undefined);
  });
});

describe('parseFabricModJson', () => {
  it('maps depends to required edges', () => {
    const fab = parseFabricModJson(
      JSON.stringify({
        id: 'sodium',
        name: 'Sodium',
        version: '0.6.0',
        depends: { minecraft: '>=1.21' },
        recommends: { 'sodium-extra': '*' },
      }),
    );
    assert.equal(fab.modId, 'sodium');
    assert.ok(fab.dependencies.some((d) => d.modId === 'minecraft' && d.mandatory));
    assert.ok(fab.dependencies.some((d) => d.modId === 'sodium-extra' && !d.mandatory));
  });
});

function storedZip(files) {
  const locals = [];
  const cds = [];
  let offset = 0;
  for (const file of files) {
    const name = Buffer.from(file.name, 'utf8');
    const data = Buffer.from(file.data);
    const crc = crc32(data);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(name.length, 26);
    const chunk = Buffer.concat([local, name, data]);
    locals.push(chunk);
    const cd = Buffer.alloc(46);
    cd.writeUInt32LE(0x02014b50, 0);
    cd.writeUInt16LE(20, 4);
    cd.writeUInt16LE(20, 6);
    cd.writeUInt32LE(crc, 16);
    cd.writeUInt32LE(data.length, 20);
    cd.writeUInt32LE(data.length, 24);
    cd.writeUInt16LE(name.length, 28);
    cd.writeUInt32LE(offset, 42);
    cds.push(Buffer.concat([cd, name]));
    offset += chunk.length;
  }
  const cdBuf = Buffer.concat(cds);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(files.length, 8);
  eocd.writeUInt16LE(files.length, 10);
  eocd.writeUInt32LE(cdBuf.length, 12);
  eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, cdBuf, eocd]);
}

describe('readZipEntryText', () => {
  it('reads neoforge.mods.toml from a stored zip', () => {
    const dir = mkdtempSync(join(tmpdir(), 'wt-zip-'));
    const jar = join(dir, 'test.jar');
    try {
      writeFileSync(
        jar,
        storedZip([
          {
            name: 'META-INF/neoforge.mods.toml',
            data: '[[mods]]\nmodId="testmod"\n',
          },
        ]),
      );
      const hit = readZipEntryText(jar, ['META-INF/neoforge.mods.toml']);
      assert.ok(hit);
      assert.match(hit.text, /testmod/);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

describe('parseModsToml logoFile', () => {
  it('reads logoFile from the [[mods]] block', () => {
    const [mod] = parseModsToml('[[mods]]\nmodId="create"\nlogoFile="logo.png"\n');
    assert.equal(mod.logoFile, 'logo.png');
  });

  it('falls back to a top-level logoFile', () => {
    const [mod] = parseModsToml('modLoader="javafml"\nlogoFile="icon.png"\n[[mods]]\nmodId="x"\n');
    assert.equal(mod.logoFile, 'icon.png');
  });
});

describe('preview mod logos', () => {
  it('records logo size and serves the PNG bytes', () => {
    const dir = mkdtempSync(join(tmpdir(), 'wt-logo-'));
    try {
      writeFileSync(
        join(dir, 'create-6.0.0.jar'),
        storedZip([
          { name: 'META-INF/neoforge.mods.toml', data: '[[mods]]\nmodId="create"\nversion="6.0.0"\nlogoFile="/logo.png"\n' },
          { name: 'logo.png', data: png(128, 128) },
        ]),
      );
      const mods = loadPreviewModsFromDir(dir, { nested: false });
      assert.equal(mods[0].logo_path, 'logo.png');
      assert.equal(mods[0].logo_w, 128);
      assert.equal(mods[0].logo_h, 128);
      const buf = readPreviewModIcon(dir, mods, 'create');
      assert.ok(buf);
      assert.deepEqual(pngSize(buf), { w: 128, h: 128 });
      assert.equal(readPreviewModIcon(dir, mods, 'missing'), null);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

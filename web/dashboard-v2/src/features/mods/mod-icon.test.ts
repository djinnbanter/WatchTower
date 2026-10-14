import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { jarIconUrl, modBannerUrl, modIconSources, modLetter } from './mod-icon.ts';

describe('mod icon chain', () => {
  it('tries the square jar logo first, then Modrinth', () => {
    const mod = { id: 'create', logo_path: 'logo.png', logo_w: 128, logo_h: 128, modrinth_icon_url: 'https://cdn/x.png' };
    assert.deepEqual(modIconSources(mod), ['/api/mods/icon?id=create', 'https://cdn/x.png']);
  });

  it('skips wide banners for the tile but offers them to the inspector', () => {
    const mod = { id: 'ae2', logo_path: 'banner.png', logo_w: 400, logo_h: 100 };
    assert.deepEqual(modIconSources(mod), []);
    assert.equal(modBannerUrl(mod), '/api/mods/icon?id=ae2');
  });

  it('falls back to icon_url and then to nothing', () => {
    assert.deepEqual(modIconSources({ id: 'a', icon_url: 'https://cdn/a.png' }), ['https://cdn/a.png']);
    assert.deepEqual(modIconSources({ id: 'a' }), []);
    assert.deepEqual(modIconSources(null), []);
  });

  it('encodes ids and makes a letter', () => {
    assert.equal(jarIconUrl('a b'), '/api/mods/icon?id=a%20b');
    assert.equal(modLetter(' create'), 'C');
    assert.equal(modLetter(''), '?');
  });
});

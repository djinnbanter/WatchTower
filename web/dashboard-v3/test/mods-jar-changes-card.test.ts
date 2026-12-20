import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import test from 'node:test';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { Router } from 'wouter';

// Stylesheet imports are not loadable under node; stub them for this render test.
registerHooks({
  load(url, context, nextLoad) {
    if (url.endsWith('.css')) return { format: 'module', source: '', shortCircuit: true };
    return nextLoad(url, context);
  },
});

test('Mod history card header links to Data kept, with and without rows', async () => {
  const { JarChangesCard } = await import('../src/pages/mods/JarChangesCard');
  const entry = {
    id: 'e1', at: '2026-12-01T10:00:00Z', source: 'manual' as const, action: 'scan', summary: 'x', undoable: false,
    items: [{ kind: 'added' as const, modId: 'a', displayName: 'Alpha', jar: 'alpha.jar', undoable: false }],
  };
  for (const history of [[], [entry]]) {
    const html = renderToStaticMarkup(
      createElement(Router, { ssrPath: '/mods', children: createElement(JarChangesCard, { history, onSelectMod: () => {} }) }),
    );
    assert.match(html, /panel=data_kept/);
    assert.match(html, /Data kept settings/);
    assert.doesNotMatch(html, /Change in Settings/);
  }
});

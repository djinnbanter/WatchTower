import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const pkg = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'));

test('dependencies are exactly the allow-list', () => {
  const expected = [
    'react',
    'react-dom',
    '@tanstack/react-query',
    'recharts',
    'wouter',
    '@number-flow/react',
    'lucide-react',
    '@fontsource-variable/inter',
    '@fontsource-variable/jetbrains-mono',
    '@fontsource-variable/archivo',
    '@fontsource/bungee',
    '@fontsource/atkinson-hyperlegible',
    '@fontsource/opendyslexic',
  ].sort();
  assert.deepEqual(Object.keys(pkg.dependencies).sort(), expected);
});

test('no banned dependency names', () => {
  const banned = /tailwind|shadcn|base-ui|motion|zustand|lucide-animated/;
  const all = [...Object.keys(pkg.dependencies), ...Object.keys(pkg.devDependencies ?? {})];
  assert.deepEqual(all.filter((n) => banned.test(n)), []);
});

test('test script starts with tsx --test', () => {
  assert.ok(pkg.scripts.test.startsWith('tsx --test'));
});

import assert from 'node:assert/strict';
import test from 'node:test';
import { copyText } from '../src/lib/copyText';

test('copyText uses navigator.clipboard when available', async () => {
  let wrote = '';
  let execCalled = false;
  let fallbackCalled = false;

  const outcome = await copyText('hello server', {
    navigator: {
      clipboard: {
        writeText: async (text) => {
          wrote = text;
        },
      },
    },
    document: {
      body: { appendChild: () => {} },
      createElement: () => ({}),
      execCommand: () => {
        execCalled = true;
        return true;
      },
    },
    openFallback: () => {
      fallbackCalled = true;
    },
  });

  assert.equal(outcome, 'copied');
  assert.equal(wrote, 'hello server');
  assert.equal(execCalled, false);
  assert.equal(fallbackCalled, false);
});

test('copyText falls back to hidden textarea + execCommand when navigator.clipboard is missing (plain http)', async () => {
  const appended: unknown[] = [];
  const removed: unknown[] = [];
  let selected = false;
  let range: [number, number] | null = null;
  let cmd = '';
  let fallbackCalled = false;

  const textarea = {
    value: '',
    style: {} as Record<string, string>,
    setAttribute: () => {},
    focus: () => {},
    select: () => {
      selected = true;
    },
    setSelectionRange: (a: number, b: number) => {
      range = [a, b];
    },
    remove: () => {
      removed.push(textarea);
    },
  };

  const outcome = await copyText('support summary', {
    navigator: {},
    document: {
      body: {
        appendChild: (node: unknown) => {
          appended.push(node);
          return node;
        },
      },
      createElement: (tag: string) => {
        assert.equal(tag, 'textarea');
        return textarea;
      },
      execCommand: (commandId: string) => {
        cmd = commandId;
        return true;
      },
    },
    openFallback: () => {
      fallbackCalled = true;
    },
  });

  assert.equal(outcome, 'copied');
  assert.equal(cmd, 'copy');
  assert.equal(textarea.value, 'support summary');
  assert.equal(selected, true);
  assert.deepEqual(range, [0, 'support summary'.length]);
  assert.equal(appended.length, 1);
  assert.equal(removed.length, 1);
  assert.equal(fallbackCalled, false);
});

test('copyText falls back to execCommand when navigator.clipboard rejects, and opens manual box when both fail', async () => {
  let fallbackText = '';
  const textarea = {
    value: '',
    style: {} as Record<string, string>,
    remove: () => {},
  };

  const outcome = await copyText('manual copy me', {
    navigator: {
      clipboard: {
        writeText: async () => {
          throw new Error('NotAllowedError');
        },
      },
    },
    document: {
      body: { appendChild: () => {} },
      createElement: () => textarea,
      execCommand: () => false,
    },
    openFallback: (text) => {
      fallbackText = text;
    },
  });

  assert.equal(outcome, 'fallback');
  assert.equal(fallbackText, 'manual copy me');
});

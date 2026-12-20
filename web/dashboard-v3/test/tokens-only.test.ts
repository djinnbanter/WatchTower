import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readdirSync, readFileSync, statSync } from 'node:fs'
import { join, relative, sep } from 'node:path'

const SRC = join(process.cwd(), 'src')
const ALLOWED = new Set(['styles/tokens.css', 'app/appearance.ts'])

function walk(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name)
    if (statSync(p).isDirectory()) walk(p, out)
    else if (/\.(css|ts|tsx)$/.test(name)) out.push(p)
  }
  return out
}

const HEX = /#[0-9a-fA-F]{3,8}\b/
const RGB = /rgba?\((?!\s*var\()/
const BG_TEXT = /(^|[\s;{])color:\s*var\(--bg\)/
const AMBER_TEXT = /(^|[\s;{])(color|text-decoration-color|outline[a-z-]*|border[a-z-]*)\s*:[^;}]*var\(--amber\)/

test('no literal colours or text-on-fill misuse outside the token file', () => {
  const bad: string[] = []
  for (const file of walk(SRC)) {
    const rel = relative(SRC, file).split(sep).join('/')
    if (ALLOWED.has(rel)) continue
    readFileSync(file, 'utf8').split('\n').forEach((line, i) => {
      const where = `${rel}:${i + 1}: ${line.trim().slice(0, 90)}`
      if (HEX.test(line)) bad.push(`hex ${where}`)
      else if (RGB.test(line)) bad.push(`rgb ${where}`)
      if (BG_TEXT.test(line)) bad.push(`color var(--bg) ${where}`)
      if (AMBER_TEXT.test(line)) bad.push(`amber as text/line ${where}`)
    })
  }
  assert.deepEqual(bad, [], `${bad.length} offending lines:\n${bad.join('\n')}`)
})

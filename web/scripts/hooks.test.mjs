import { execFileSync, spawnSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { afterEach, beforeEach, expect, it } from 'vitest'

let cwd
const env = { PATH: process.env.PATH, GIT_CONFIG_GLOBAL: '/dev/null', GIT_CONFIG_NOSYSTEM: '1' }
const git = (...args) => execFileSync('git', args, { cwd, env, encoding: 'utf8' }).trim()

beforeEach(() => {
  cwd = mkdtempSync(join(tmpdir(), 'hook-test-'))
  git('init', '-q')
  mkdirSync(join(cwd, 'scripts'))
})
afterEach(() => rmSync(cwd, { recursive: true, force: true }))

it.each(['two words.sh', 'перевірка.sh', 'broken.mjs'])('rejects invalid syntax in %s', (name) => {
  const path = 'scripts/' + name
  writeFileSync(join(cwd, path), 'if (')
  git('add', path)
  const hook = resolve('.husky/pre-commit')
  const result = spawnSync(hook, [], { cwd, env })
  expect(result.error).toBeUndefined()
  expect(result.status).toBeGreaterThan(0)
  writeFileSync(join(cwd, path), 'true')
  git('add', path)
  expect(spawnSync(hook, [], { cwd, env }).status).toBe(0)
})

it('installs a hook path that resolves in each worktree', () => {
  const { prepare } = JSON.parse(readFileSync('package.json', 'utf8')).scripts
  execFileSync('sh', ['-ec', prepare], { cwd, env })
  expect(git('config', '--local', 'core.hooksPath')).toBe('web/.husky')
})

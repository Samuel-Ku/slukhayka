import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { copyFileSync, mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'

function fixture(t) {
  const root = mkdtempSync(join(tmpdir(), 'probe-test-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const probe = join(root, 'scripts', 'web-layout-probe.mjs')
  mkdirSync(join(root, 'scripts'))
  copyFileSync(new URL('../web-layout-probe.mjs', import.meta.url), probe)
  const vite = join(root, 'web/node_modules/vite/bin')
  mkdirSync(vite, { recursive: true })
  writeFileSync(join(vite, 'vite.js'), `
    if (process.argv[2] === 'preview') {
      require('node:http').createServer((req, res) => res.end('fixture'))
        .listen(Number(process.argv[process.argv.indexOf('--port') + 1]), '127.0.0.1')
    }
  `)
  writeFileSync(join(root, 'git'), `#!/bin/sh
case "$1" in
  status) case " $* " in *" sources.json "*) echo " M sources.json";; esac ;;
  rev-parse) echo abc123 ;;
  *) exit 1 ;;
esac
`, { mode: 0o700 })
  const chrome = join(root, 'profile-fixture')
  writeFileSync(chrome, `#!/bin/sh
for arg do
  case "$arg" in --user-data-dir=*) mkdir "\${arg#*=}" || exit 1 ;; esac
done
exec sleep 10
`, { mode: 0o700 })
  return {
    root,
    run: (...args) => spawnSync(process.execPath, [probe, '--chrome', chrome, ...args], {
      env: { PATH: root + ':/usr/bin:/bin', HOME: root, TMPDIR: root },
      cwd: root, encoding: 'utf8', timeout: 8000,
    }),
  }
}

test('invalid numeric options fail before building', (t) => {
  const { run } = fixture(t)
  for (const [option, value] of [['--rows', '1x'], ['--height', '0'], ['--timeout', 'NaN'],
    ['--rows', '-1'], ['--height', '1.2'], ['--timeout', '9007199254740992']]) {
    const result = run(option, value)
    assert.equal(result.status, 2, result.stderr)
    assert.match(result.stderr, /positive integer/)
    assert.equal(result.stdout, '')
  }
})

test('external input dirties the label and startup timeout keeps the requested profile', (t) => {
  const { root, run } = fixture(t)
  const result = run('--timeout', '700', '--keep')
  assert.equal(result.status, 2, result.stderr)
  assert.match(result.stderr, /timed out waiting for the browser/)
  assert.match(result.stdout, /worktree@abc123\+dirty/)
  const work = readdirSync(root).find(name => name.startsWith('web-layout-probe-'))
  assert.ok(readdirSync(join(root, work)).some(name => name.startsWith('profile-')))
})

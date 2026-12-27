import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdir, mkdtemp, readFile, realpath, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { parseArgs } from 'node:util'
import { chromium } from 'playwright'

const { values } = parseArgs({ options: {
  repo: { type: 'string' },
  'head-sha': { type: 'string' },
  pr: { type: 'string' },
  scenario: { type: 'string' },
  output: { type: 'string' },
} })
const sha = values['head-sha'] ?? ''
if (!/^[a-f0-9]{40}$/.test(sha) || (values.pr !== undefined && !/^[1-9][0-9]{0,8}$/.test(values.pr))
    || !values.repo || !values.output || values.scenario !== 'catalog-search-focus') {
  throw new Error('Required: --repo PATH --head-sha FULL_SHA [--pr NUMBER] --scenario catalog-search-focus --output NEW_DIRECTORY')
}
const repo = await realpath(values.repo)
const output = resolve(values.output)
const git = (...args) => execFileSync('git', ['-C', repo, ...args], { timeout: 30000 }).toString().trim()
if (git('rev-parse', '--verify', sha + '^{commit}') !== sha) throw new Error('Missing exact Web commit')

await mkdir(output, { mode: 0o700 })
const scratch = await realpath(await mkdtemp(join(tmpdir(), 'factory-web-qa-')))
let browser
let preview
let context
let tracing = false
const report = {
  schema: 1, method: 'playwright-chromium', pr: values.pr === undefined ? null : Number(values.pr), head_sha: sha,
  scenario: values.scenario, status: 'blocked', findings: [], trace: null,
}
try {
  const bundle = join(scratch, 'web.tar')
  git('archive', '--output=' + bundle, sha, 'web', 'sources.json')
  execFileSync('tar', ['-xf', bundle, '-C', scratch], { timeout: 30000 })
  const web = join(scratch, 'web')
  const env = {
    PATH: process.env.PATH,
    HOME: scratch,
    ...(process.env.FACTORY_QA_NPM_CACHE ? { npm_config_cache: process.env.FACTORY_QA_NPM_CACHE } : {}),
  }
  execFileSync('npm', ['ci', '--ignore-scripts', '--no-audit', '--no-fund'], {
    cwd: web, env, timeout: 180000, stdio: ['ignore', 'ignore', 'pipe'],
  })
  const { createServer } = await import(pathToFileURL(join(web, 'node_modules/vite/dist/node/index.js')))
  preview = await createServer({
    root: web, configFile: false, esbuild: { jsx: 'automatic' },
    server: { host: '127.0.0.1', port: 0, strictPort: true, fs: { allow: [scratch] } },
  })
  await preview.listen()
  const origin = 'http://127.0.0.1:' + preview.httpServer.address().port
  browser = await chromium.launch()
  context = await browser.newContext({ locale: 'uk-UA', serviceWorkers: 'block' })
  await context.route('**/*', route => {
    const url = new URL(route.request().url())
    if (url.origin !== origin) return route.abort('blockedbyclient')
    if (url.pathname.startsWith('/api/')) return route.fulfill({ status: 503, body: '' })
    return route.continue()
  })
  await context.tracing.start({ screenshots: true, snapshots: true })
  tracing = true
  const page = await context.newPage()
  await page.goto(origin, { waitUntil: 'domcontentloaded', timeout: 30000 })
  const header = page.locator('.tabheader').filter({ has: page.getByRole('heading', { name: 'Огляд', exact: true }) })
  await header.waitFor({ state: 'visible', timeout: 30000 })
  page.setDefaultTimeout(5000)
  async function check(item, evidence, assertion) {
    try {
      await assertion()
      report.findings.push({ item, status: 'pass', evidence })
    } catch (error) {
      report.findings.push({ item, status: 'fail', evidence: error.message.split('\n')[0].slice(0, 300) })
    }
  }
  const expand = async () => {
    await header.getByRole('button', { name: 'Пошук', exact: true }).click()
  }
  const field = page.getByRole('searchbox')
  const opener = () => header.getByRole('button', { name: 'Пошук', exact: true })
  const restored = async () => {
    try {
      await opener().evaluate(el => {
        if (el !== document.activeElement) throw new Error('Кнопка «Пошук» не отримала фокус')
      })
    } catch {
      throw new Error('Після закриття фокус не повернувся на кнопку «Пошук»')
    }
  }
  await check('AC-1', 'Escape згортає поле й повертає фокус на кнопку «Пошук».', async () => {
    await expand()
    await field.fill('книга')
    await field.press('Escape')
    await field.waitFor({ state: 'hidden' })
    await restored()
  })
  await check('AC-2', 'Кнопка закриття згортає поле й повертає фокус на кнопку «Пошук».', async () => {
    await expand()
    await field.fill('книга')
    await page.getByRole('button', { name: 'Закрити пошук', exact: true }).click()
    await field.waitFor({ state: 'hidden' })
    await restored()
  })
  await check('AC-3', 'Вихід Tab із порожнього поля згортає пошук; фокус залишається поза кнопкою «Пошук».', async () => {
    await expand()
    await field.press('Tab')
    await field.waitFor({ state: 'hidden' })
    if (await opener().evaluate(el => el === document.activeElement)) throw new Error('Blur викрав фокус')
  })
  report.status = report.findings.every(x => x.status === 'pass') ? 'pass' : 'fail'
} catch (error) {
  report.error = (error.stderr?.toString() || error.message).trim().split('\n')[0].slice(0, 300)
} finally {
  try {
    if (tracing) {
      const path = join(output, 'trace.zip')
      await context.tracing.stop({ path })
      report.trace = { path: 'trace.zip', sha256: createHash('sha256').update(await readFile(path)).digest('hex') }
    }
  } catch {
    report.status = 'blocked'
    report.error = 'Could not save the browser trace'
  }
  await Promise.allSettled([browser?.close(), preview?.close()])
  await writeFile(join(output, 'qa-report.json'), JSON.stringify(report, null, 2) + '\n', { mode: 0o600 })
  await rm(scratch, { recursive: true, force: true })
}
process.stdout.write(JSON.stringify(report) + '\n')
process.exitCode = report.status === 'pass' ? 0 : 1

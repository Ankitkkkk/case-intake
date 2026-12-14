import { test } from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, copyFileSync, writeFileSync, rmSync } from 'node:fs'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'

// Runs inside the bundled app's page. No real data or server is needed.
function exerciseReview() {
  const prefix = 'Report line\n'.repeat(100)
  const text = prefix + 'Observed'
  const stamp = 'displayed-revision'
  const catalog = { catalog_version: '1', fields: [
    { id: 'a', label: 'First', type: 'string' }, { id: 'b', label: 'Second', type: 'string' }
  ] }
  const result = { status: 'extracted', value: 'Observed', confidence: 'high',
    provenance: [{ start: prefix.length, end: text.length, quote: 'Observed' }] }
  const reports = ['left', 'right'].map(id => ({ id, title: id, text, reviewRevision: stamp,
    extraction: { catalog_version: '1', cases: [{ case_index: 0, fields: { a: result, b: result } }] } }))
  window.fetch = async (path, options) => {
    if (options.method === 'PATCH') {
      if (options.headers['X-Review-Revision'] !== stamp) throw new Error('Missing revision')
      return Response.json({ error: 'Refresh required' }, { status: 409 })
    }
    if (path === '/api/catalog') return Response.json(catalog)
    if (path === '/api/documents') return Response.json([
      ...reports.map(doc => ({ ...doc, flags: [], caseCount: 1, duplicateIds: [], totalFields: 2, reviewedFields: 0 })),
      { id: 'broken', title: 'Broken', flags: [], caseCount: 1, duplicateIds: [], totalFields: 1,
        reviewedFields: 0, reviewError: 'Cannot read saved decisions in broken.json' }
    ])
    if (path === '/api/documents/broken') {
      return Response.json({ error: 'Cannot read saved decisions in broken.json' }, { status: 500 })
    }
    return Response.json(reports.find(doc => path === '/api/documents/' + doc.id))
  }

  const all = selector => [...document.querySelectorAll(selector)]
  async function until(check, label) {
    for (let i = 0; i < 50; i++) {
      if (check()) return
      await new Promise(done => setTimeout(done, 20))
    }
    throw new Error(label)
  }
  async function refocus(selector, count) {
    const panes = all('.source-text')
    const scrolled = () => panes.length === count && panes.every(el => el.scrollTop > 0 && el.querySelector('mark.active'))
    await until(scrolled, 'Initial evidence scroll')
    for (const pane of panes) pane.scrollTop = 0
    document.querySelector(selector).click()
    await until(scrolled, 'Repeated evidence scroll')
  }
  window.addEventListener('load', async () => {
    try {
      await until(() => all('.field-button').length === 2, 'Review fields')
      await refocus('.field-button', 1)
      document.querySelector('mark.active').click()
      await until(() => all('.chooser button').length === 3, 'Shared quote')
      all('.chooser button')[1].click()
      await until(() => document.querySelector('.selected').textContent.includes('Second'), 'Shared field')
      document.querySelector('.actions .primary').click()
      await until(() => document.querySelector('[role=alert]')?.textContent.includes('Refresh required'), 'Stale save')
      location.hash = 'compare/left/right'
      await until(() => all('.compare-sources pre').length === 2, 'Comparison')
      await refocus('button.compare-row', 2)
      location.hash = ''
      await until(() => all('.row').length === 3 && all('.row')[2].textContent.includes('broken.json'), 'Queue warning')
      all('.row')[2].click()
      await until(() => document.querySelector('[role=alert]')?.textContent.includes('broken.json'), 'Review file error')
      location.hash = 'report/right'
      await until(() => all('.field-button').length === 2, 'Unaffected report')
      document.title = 'PASS'
    } catch (error) { document.title = 'FAIL ' + error.message }
  })
}

test('reselects evidence in review and comparison and reports stale decisions', () => {
  const folder = mkdtempSync('ui/dist/browser-')
  try {
    for (const file of ['main.js', 'main.css']) copyFileSync('ui/dist/site/' + file, join(folder, file))
    const page = join(folder, 'review.html')
    writeFileSync(page, '<!doctype html><link rel="stylesheet" href="main.css"><div id="root"></div>' +
      '<script>(' + exerciseReview.toString() + ')()</script><script src="main.js"></script>')
    const output = execFileSync(process.env.CHROME_BIN || 'google-chrome', [
      '--headless', '--disable-background-networking', '--disable-component-update', '--disable-sync',
      '--no-first-run', '--no-default-browser-check', '--host-resolver-rules=MAP * ~NOTFOUND',
      '--user-data-dir=' + join(process.cwd(), folder, 'profile'), '--window-size=1300,860',
      '--virtual-time-budget=10000', '--dump-dom', pathToFileURL(page).href + '#report/left'
    ], { encoding: 'utf8', timeout: 30000, stdio: ['ignore', 'pipe', 'pipe'] })
    assert.equal(output.match(/<title>(.*?)<\/title>/)?.[1], 'PASS')
  } finally {
    rmSync(folder, { recursive: true, force: true })
  }
})

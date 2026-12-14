import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { FieldCatalog, Report } from '../dist/review.js'

const catalog = {
  catalog_version: 'next',
  sections: [{ id: 'misc', label: 'Additional details' }],
  fields: [{ id: 'added', section: 'misc', label: 'New item', type: 'string_list', guidance: 'List each item.' }]
}

test('the catalog renders new sections and field guidance', () => {
  const html = renderToStaticMarkup(createElement(FieldCatalog, { catalog }))
  assert.match(html, /Additional details/)
  assert.match(html, /New item/)
  assert.match(html, /List each item\./)
})

test('report values follow the catalog and the source stays plain text', () => {
  const fields = { added: { status: 'extracted', value: ['one', 'two'], confidence: 'medium' } }
  const document = { id: 'a', title: 'Report', text: '<b>quoted</b>',
    extraction: { catalog_version: 'next', cases: [{ fields }, { fields }] } }
  const html = renderToStaticMarkup(createElement(Report, { document, catalog }))
  assert.match(html, /&lt;b&gt;quoted&lt;\/b&gt;/)
  assert.match(html, /New item/)
  assert.match(html, /one, two/)
  assert.match(html, /medium confidence/)
  assert.match(html, /Case 2/)
})

test('a scan without text or cases has a specific explanation', () => {
  const document = { id: 'scan', title: 'Scan', text: null,
    extraction: { catalog_version: 'next', flags: ['unsupported_format'], cases: [] } }
  const html = renderToStaticMarkup(createElement(Report, { document, catalog }))
  assert.match(html, /no text layer/)
  assert.match(html, /No cases were extracted/)
})

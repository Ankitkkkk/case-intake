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

test('an unreadable text file explains how to recover without suggesting a PDF', () => {
  const document = { id: 'bad', title: 'Bad text', text: null,
    extraction: { catalog_version: 'next', flags: ['unsupported_format', 'unreadable_text'], cases: [] } }
  const html = renderToStaticMarkup(createElement(Report, { document, catalog }))
  assert.match(html, /UTF-8/)
  assert.doesNotMatch(html, /PDF/)
})

test('field focus highlights every supporting span and marks risky statuses by name', () => {
  const fields = {
    added: { status: 'extracted', confidence: 'medium', value: ['red', 'blue'], provenance: [
      { start: 2, end: 5, quote: 'red' }, { start: 7, end: 11, quote: 'blue' }
    ] },
    missing: { status: 'unknown' },
    conflict: { status: 'conflict', note: 'A or B' }
  }
  const document = { id: 'q', title: 'Sample', text: '🧪 red, blue', extraction: { catalog_version: 'old', cases: [{ fields }] } }
  const expanded = { ...catalog, fields: [...catalog.fields,
    {id:'missing',type:'number'}, {id:'conflict',type:'coded'}] }
  const html = renderToStaticMarkup(createElement(Report, { document, catalog: expanded }))
  for (const text of ['red','blue']) assert.match(html, new RegExp('<mark[^>]*>' + text + '</mark>'))
  for (const text of ['Unknown','Conflict','At risk','./replay.sh','Additional details']) assert.ok(html.includes(text))
  fields.added.provenance[0].quote = 'wrong'
  const invalid = renderToStaticMarkup(createElement(Report, { document, catalog: expanded }))
  assert.match(invalid, /Evidence does not match/)
  assert.match(invalid, /🧪 red, blue/)
})

test('a report without an adverse event explains its empty case list', () => {
  const document = { id: 'z', title: 'Other', text: 'Unopened', extraction: { catalog_version:'next', flags:['no_adverse_event'], cases:[] } }
  assert.match(renderToStaticMarkup(createElement(Report, { document, catalog })), /No adverse event/)
})

test('saved edits stay distinct from original evidence and a conflicting case label is hidden', () => {
  const fields = { added: { status: 'conflict', note: 'Age 45 or 54' } }
  const document = { id: 'a', title: 'Example', text: 'Question',
    decisions: { 0: { added: { action: 'edit', value: ['Confirmed'] } } },
    extraction: { catalog_version:'next', cases:[{case_index:0, label:'Incorrect heading', fields}] } }
  const html = renderToStaticMarkup(createElement(Report, { document, catalog }))
  assert.doesNotMatch(html, /Incorrect heading/)
  for (const text of ['Age 45 or 54', 'Edited', 'Confirmed', '1 of 1 reviewed', 'Accept', 'Reject']) {
    assert.ok(html.includes(text), text)
  }
})

test('editor sends numbers, independent list entries and deliberate empty lists', async () => {
  const { editValue } = await import('../dist/controls.js')
  assert.equal(editValue({ type: 'integer' }, '0'), 0)
  assert.throws(() => editValue({ type:'number' }, ''))
  assert.throws(() => editValue({ type:'integer' }, '3.5'))
  assert.deepEqual(editValue({type:'string_list'}, ['one', ' ', 'two ']), ['one','two'])
  assert.deepEqual(editValue({type:'string_list'}, ['']), [])
  assert.deepEqual(editValue({type:'coded_multi'}, ['a','b']), ['a','b'])
})

test('a rejected conflict keeps a legible note and can be cleared', () => {
  const fields = { added: { status: 'conflict', note: 'A or B' } }
  const document = { id: 'a', title: 'Test', text: 'Two values',
    decisions: { 0: { added: { action: 'reject' } } },
    extraction: { catalog_version:'next', cases:[{case_index:0, fields}] } }
  const html = renderToStaticMarkup(createElement(Report, { document, catalog }))
  assert.ok(html.includes('Clear'))
  assert.doesNotMatch(html, /class="rejected"/)
})

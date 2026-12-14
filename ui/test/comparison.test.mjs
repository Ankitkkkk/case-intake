import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { Comparison, difference } from '../dist/comparison.js'

const result = value => ({ status:'extracted', value, confidence:'high' })
test('comparison distinguishes equal, different, missing and unresolved values', () => {
  assert.equal(difference(result(['d','a']), result(['a','d'])), 'Match')
  assert.equal(difference(result(0), result(1)), 'Different')
  assert.equal(difference(result([]), {status:'unknown'}), 'Missing')
  assert.equal(difference({status:'conflict'}, result('a')), 'Conflict')
  assert.equal(difference(undefined, undefined), 'Missing')
})

test('comparison aligns catalog fields and shows evidence in both reports', () => {
  const catalog = { catalog_version:'1', fields:[{id:'x',type:'string',label:'Finding'}] }
  function doc(id) {
    const x = {...result('shown'), provenance:[{start:0,end:5,quote:'shown'}]}
    return { id, title:'Test ' + id, text:'shown', extraction:{catalog_version:'1',cases:[{case_index:0,fields:{x}}]} }
  }
  const html = renderToStaticMarkup(createElement(Comparison, { catalog, left:doc('A'), right:doc('B') }))
  assert.equal((html.match(/<mark /g) ?? []).length, 2)
  for (const label of ['Finding','Test A','Test B','Match']) assert.ok(html.includes(label), label)
})

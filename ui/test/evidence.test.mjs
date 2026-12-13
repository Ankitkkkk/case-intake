import { test } from 'node:test'
import assert from 'node:assert/strict'
import { evidenceSegments } from '../dist/evidence.js'

test('shared and overlapping quotes use code points and preserve the original text', () => {
  const source = '🧪\r\nDrug 20 mg.'
  const parts = evidenceSegments(source, [
    { fieldId: 'a', start: 3, end: 10, quote: 'Drug 20' },
    { fieldId: 'b', start: 8, end: 13, quote: '20 mg' },
    { fieldId: 'c', start: 8, end: 13, quote: '20 mg' }
  ])
  assert.deepEqual(parts.map(p => [p.text, p.fieldIds]), [
    ['🧪\r\n', []], ['Drug ', ['a']], ['20', ['a', 'b', 'c']], [' mg', ['b', 'c']], ['.', []]
  ])
})

test('an invalid span cannot silently highlight unrelated text', () => {
  for (const [start, end, quote] of [[-1, 2, 'xx'], [1, 10, 'bc'], [0, 3, 'xyz'], [0, 0, ''], [0.5, 1, 'a']]) {
    assert.throws(() => evidenceSegments('abc', [{ fieldId: 'd', start, end, quote }]), RangeError)
  }
})

test('overlapping citations from one field produce a single selection target', () => {
  const segments = evidenceSegments('abcdef', [
    {fieldId: 'a', start: 0, end: 4, quote: 'abcd'},
    {fieldId: 'a', start: 2, end: 6, quote: 'cdef'}
  ])
  assert.equal(segments.map(p => p.text).join(''), 'abcdef')
  for (const segment of segments) assert.deepEqual(segment.fieldIds, ['a'])
})

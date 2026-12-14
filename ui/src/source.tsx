import { useEffect, useRef } from 'react'
import { evidenceSegments, matchesSource, type Citation } from './evidence.js'
import type { Patient } from './model.js'

export function evidenceFor(text: string | null, patient: Patient | undefined) {
  const citations: Citation[] = []
  const invalid = new Set<string>()
  const points = Array.from(text ?? '')
  for (const [fieldId, result] of Object.entries(patient?.fields ?? {})) {
    if (result.status !== 'extracted') continue
    const spans = result.provenance
    if (!spans?.length || spans.some(span => !matchesSource(points, span))) {
      invalid.add(fieldId)
      continue
    }
    for (const span of spans) citations.push({ ...span, fieldId })
  }
  return { invalid, segments: evidenceSegments(text ?? '', citations) }
}

interface Props {
  text: string | null
  evidence: ReturnType<typeof evidenceFor>
  selected?: string
}

export function Source({ text, evidence, selected }: Props) {
  const pane = useRef<HTMLPreElement>(null)
  useEffect(() => {
    const parent = pane.current
    const mark = parent?.querySelector('mark.active')
    if (parent && mark) {
      parent.scrollTop += mark.getBoundingClientRect().top - parent.getBoundingClientRect().top - parent.clientHeight / 3
    }
  }, [selected, text])
  if (text === null) return <div className="notice">This PDF has no text layer.</div>
  return <pre ref={pane} tabIndex={0} className="source-text" aria-label="Source text">
    {evidence.segments.map(({ text, fieldIds }, index) => !fieldIds.length ? text :
      <mark key={index} className={selected && fieldIds.includes(selected) ? 'active' : ''}>{text}</mark>)}
  </pre>
}

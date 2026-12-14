import { useEffect, useRef, useState } from 'react'
import { evidenceSegments, matchesSource, type Citation } from './evidence.js'
import type { Field, Patient } from './model.js'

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

type Selection = Pick<Field, 'id'>

export function useFieldSelection(fields: Field[]) {
  // A repeat click is a new request to reveal the quote even when the ID is unchanged.
  const [choice, setChoice] = useState<Selection>()
  const selected = fields.some(field => field.id === choice?.id) ? choice : fields[0]
  return [selected, (id: string) => setChoice({ id })] as const
}

interface Props {
  text: string | null
  evidence: ReturnType<typeof evidenceFor>
  selected?: Selection
  onChoose?: (id: string) => void
  labels?: Map<string, string>
}

export function Source({ text, evidence, selected, onChoose, labels }: Props) {
  const [choices, setChoices] = useState<string[]>()
  function choose(ids: string[]) {
    if (ids.length > 1) setChoices(ids)
    else {
      setChoices(undefined)
      if (ids[0]) onChoose?.(ids[0])
    }
  }
  const pane = useRef<HTMLPreElement>(null)
  useEffect(() => {
    setChoices(undefined)
    const parent = pane.current
    const mark = parent?.querySelector('mark.active')
    if (parent && mark) {
      parent.scrollTop += mark.getBoundingClientRect().top - parent.getBoundingClientRect().top - parent.clientHeight / 3
    }
  }, [selected, text])
  if (text === null) return <div className="notice">This document has no text layer.</div>
  return <>
    {choices && <div className="chooser" role="group" aria-label="Shared quote">
      <strong>Shared quote</strong>
      {choices.map(id => <button key={id} onClick={() => choose([id])}>{labels?.get(id) ?? id}</button>)}
      <button onClick={() => setChoices(undefined)}>Close</button>
    </div>}
    <pre ref={pane} tabIndex={0} className="source-text" aria-label="Source text">
      {evidence.segments.map(({ text, fieldIds }, index) => {
        if (!fieldIds.length) return text
        const ids = fieldIds.filter(id => labels?.has(id))
        const handlers = onChoose && ids.length ? {
          role: 'button', tabIndex: 0, title: ids.map(id => labels?.get(id)).join(', '),
          onClick: () => choose(ids),
          onKeyDown: (e: React.KeyboardEvent) => {
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault()
              choose(ids)
            }
          }
        } : {}
        return <mark key={index} {...handlers} className={selected && fieldIds.includes(selected.id) ? 'active' : ''}>{text}</mark>
      })}
    </pre>
  </>
}

import { useMemo, useRef, useState } from 'react'
import { display, sectionsOf, type Catalog, type Detail, type FieldResult, type Value } from './model.js'
import { evidenceFor, Source, useFieldSelection } from './source.js'

export function difference(left?: FieldResult, right?: FieldResult) {
  if (left?.status === 'conflict' || right?.status === 'conflict') return 'Conflict'
  if (left?.status !== 'extracted' || right?.status !== 'extracted') return 'Missing'
  const canonical = (value?: Value) => JSON.stringify(Array.isArray(value) ? [...value].sort() : value)
  return canonical(left.value) === canonical(right.value) ? 'Match' : 'Different'
}

interface Props { catalog: Catalog, left: Detail, right: Detail }

export function Comparison({ catalog, left, right }: Props) {
  const docs = [left, right]
  const group = left.duplicates?.find(g => g.document_ids.includes(right.id))
  const [indices, setIndices] = useState(() => docs.map(doc => {
    const matched = group?.case_indices?.[doc.id]
    return Math.max(0, doc.extraction.cases.findIndex(c => c.case_index === matched))
  }))
  const patients = docs.map((doc, i) => doc.extraction.cases[indices[i] ?? 0])
  const labels = new Map(catalog.fields.map(f => [f.id, f.label ?? f.id]))
  const [selected, setSelected] = useFieldSelection(catalog.fields)
  const active = useRef<HTMLButtonElement>(null)
  const first = patients[0], second = patients[1]
  const evidence = [
    useMemo(() => evidenceFor(left.text, first), [left.text, first]),
    useMemo(() => evidenceFor(right.text, second), [right.text, second])
  ]
  const forMatchedCases = group && docs.every((d, i) =>
    group.case_indices?.[d.id] === undefined || group.case_indices[d.id] === patients[i]?.case_index)
  function choose(id: string) {
    setSelected(id)
    requestAnimationFrame(() => active.current?.scrollIntoView({ block: 'nearest' }))
  }
  return <div className="comparison">
    <div className="compare-intro">
      <h1>{forMatchedCases ? 'Possible duplicate' : 'Compare reports'}</h1>
      {forMatchedCases && group.reason && <p>{group.reason}</p>}
      <small>Original extractions · Review decisions are separate.</small>
    </div>
    {docs.some(d => d.extraction.catalog_version !== catalog.catalog_version) &&
      <p className="warning">Catalog versions differ. Run <code>./replay.sh</code> with this catalog, then refresh.</p>}
    <div className="compare-sources">
      {docs.map((doc, i) => {
        const source = evidence[i]!
        return <section key={doc.id}>
          <div className="pane-title">
            <a href={'#report/' + encodeURIComponent(doc.id)}>{doc.id} · {doc.title}</a>
            {doc.extraction.cases.length > 1 && <select aria-label={'Case in ' + doc.id} value={indices[i]}
              onChange={e => setIndices(indices.map((old, j) => j === i ? Number(e.target.value) : old))}>
              {doc.extraction.cases.map((c, k) => <option key={k} value={k}>Case {k + 1} · {c.label}</option>)}
            </select>}
          </div>
          {selected && source.invalid.has(selected.id) && <small role="alert">Evidence does not match this source.</small>}
          <Source key={indices[i]} text={doc.text} evidence={source} selected={selected} labels={labels} onChoose={choose}/>
        </section>
      })}
    </div>
    <section className="compare-grid" aria-label="Aligned field values">
      <div className="compare-row comparison-head">
        <span>Field</span><span>{left.id}</span><span>{right.id}</span><span>Comparison</span>
      </div>
      {sectionsOf(catalog).map(section => <section key={section.id}>
        <h3>{section.label}</h3>
        {section.fields.map(field => {
          const values = patients.map(patient => patient?.fields[field.id])
          const status = difference(values[0], values[1])
          return <button key={field.id} className="compare-row" ref={selected?.id === field.id ? active : null}
            aria-pressed={selected?.id === field.id} onClick={() => choose(field.id)}>
            <span>{field.label ?? field.id}</span>
            {values.map((result, i) => <strong key={i}>
              {result?.value !== undefined ? display(field, result.value) : result?.status ?? 'No case'}
              {result?.status !== 'extracted' && result?.note && <small>{result.note}</small>}
            </strong>)}
            <span className={'badge ' + status.toLowerCase()}>{status}</span>
          </button>
        })}
      </section>)}
    </section>
  </div>
}

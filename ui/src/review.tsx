import { useState } from 'react'

interface Field {
  id: string
  label?: string
  section?: string
  type: string
  guidance?: string
  options?: { code: string, label?: string }[]
}
export interface Catalog {
  catalog_version: string
  sections?: { id: string, label: string }[]
  fields: Field[]
}
export interface Summary { id: string, title: string, caseCount: number, flags: string[] }
interface FieldResult { status: string, value?: string | number | string[], confidence?: string, note?: string }
export interface Detail {
  id: string
  title: string
  text: string | null
  extraction: {
    catalog_version: string
    flags?: string[]
    cases: { label?: string, fields: Record<string, FieldResult> }[]
  }
}

export function FieldCatalog({ catalog }: { catalog: Catalog }) {
  const sections = catalog.sections ?? []
  const groups = sections.map(s => ({ label: s.label, fields: catalog.fields.filter(f => f.section === s.id) }))
  const other = catalog.fields.filter(f => !sections.some(s => s.id === f.section))
  if (other.length) groups.push({ label: 'Other fields', fields: other })
  return <aside className="panel">
    <div className="heading"><h2>Field catalog</h2><span>v{catalog.catalog_version}</span></div>
    <p>{catalog.fields.length} fields. Select a section to see its definitions.</p>
    {groups.map(({ label, fields }) => <details key={label}>
      <summary>{label}<span>{fields.length}</span></summary>
      {fields.map(f => <div className="definition" key={f.id}>
        <strong>{f.label ?? f.id}</strong><small>{f.type.replaceAll('_', ' ')}</small>
        {f.guidance && <p>{f.guidance}</p>}
        {f.options && <p>{f.options.map(o => o.label ?? o.code).join(', ')}</p>}
      </div>)}
    </details>)}
  </aside>
}

export function EmptyTray() {
  return <div className="empty">
    <svg viewBox="0 0 164 116" width="164" aria-hidden="true" fill="none" strokeWidth="2" strokeLinejoin="round">
      <ellipse cx="82" cy="102" rx="73" ry="7" fill="#e0eeec"/>
      <path d="M23 73 37 36h90l14 37v24H23z" fill="#b1dfd4" stroke="#1a5c5b"/>
      <g transform="rotate(-11 80 52)">
        <rect x="52" y="10" width="62" height="78" rx="5" fill="white" stroke="#1a5c5b"/>
        <path d="M62 25h20m-20 11h40m-40 8h40m-40 8h27" stroke="#78aba3" strokeLinecap="round"/>
      </g>
      <path d="M23 69h36l8 12h30l8-12h36v26a5 5 0 0 1-5 5H28a5 5 0 0 1-5-5z" fill="#64ceae" stroke="#1a5c5b"/>
      <path d="M128 12v14m-7-7h14M25 24v10m-5-5h10" stroke="#228f7a" strokeLinecap="round"/>
    </svg>
    <h3>No reports to review</h3>
    <p>Once recordings are available, run <code>./replay.sh</code> and refresh to see the extracted cases.</p>
  </div>
}

export function Report({ document, catalog }: { document: Detail, catalog: Catalog }) {
  const { cases, flags, catalog_version } = document.extraction
  const [index, setIndex] = useState(0)
  const selected = cases[index]
  return <>
    <h1>{document.title}</h1>
    <div className="columns report">
      <section className="panel">
        <div className="heading"><h2>Source document</h2><span>{document.id}</span></div>
        {document.text === null ? <p>This PDF has no text layer.</p> : <pre>{document.text}</pre>}
      </section>
      <section className="panel">
        <div className="heading"><h2>Extraction</h2>
          {cases.length > 1 && <select aria-label="Case" value={index} onChange={e => setIndex(Number(e.target.value))}>
            {cases.map((c, i) => <option key={i} value={i}>{c.label || 'Case ' + (i + 1)}</option>)}
          </select>}
        </div>
        {flags?.map(flag => <p className="flag" key={flag}>{flag.replaceAll('_', ' ')}</p>)}
        {!selected ? <p>No cases were extracted from this report.</p>
          : catalog_version !== catalog.catalog_version ? <p>Reload with the catalog that matches this extraction.</p>
          : <dl>{catalog.fields.map(field => {
            const result = selected.fields[field.id]
            const value = result?.value
            const display = Array.isArray(value) ? value.join(', ') || 'None' : value
            return <div key={field.id}>
              <dt>{field.label ?? field.id}</dt>
              <dd>{display ?? result?.status ?? 'Unavailable'}
                {result?.confidence && <small>{result.confidence} confidence</small>}
                {result?.note && <small>{result.note}</small>}
              </dd>
            </div>
          })}</dl>}
      </section>
    </div>
  </>
}

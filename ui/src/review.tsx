import { useMemo, useState, useEffect, useRef } from 'react'
import { atRisk, display, sectionsOf, type Catalog, type Detail, type Patient, type Decision } from './model.js'
import { Source, evidenceFor, useFieldSelection } from './source.js'
import { DecisionEditor, shortcut, type EditorState } from './decisions.js'

export function FieldCatalog({ catalog }: { catalog: Catalog }) {
  const groups = sectionsOf(catalog)
  return <aside className="panel">
    <div className="heading"><h2>Field catalog</h2><span>v{catalog.catalog_version}</span></div>
    <p>{catalog.fields.length} fields. Select a section to see its definitions.</p>
    {groups.map(({ id, label, fields }) => <details key={id}>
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

interface ReviewProps { document: Detail, catalog: Catalog }

export function Report({ document, catalog }: ReviewProps) {
  const { cases, flags = [], catalog_version } = document.extraction
  const [index, setIndex] = useState(0)
  const patient = cases[index]
  const [decisions, setDecisions] = useState(document.decisions ?? {})
  // A field editor unmounts on navigation, even if its request is still in flight.
  const [editors, setEditors] = useState<Record<string, EditorState>>({})
  const total = cases.reduce((count, c) => count + Object.keys(c.fields).length, 0)
  const reviewed = Object.values(decisions).reduce((count, d) => count + Object.keys(d).length, 0)
  const caseIndex = patient?.case_index ?? index
  function editorFor(id: string) {
    const key = caseIndex + '/' + id
    function update(state?: EditorState) {
      setEditors(previous => {
        const next = { ...previous }
        if (state) next[key] = state
        else delete next[key]
        return next
      })
    }
    return { state: editors[key], update }
  }
  function record(id: string, decision: Decision | null) {
    setDecisions(previous => {
      const fields = { ...previous[caseIndex] }
      if (decision) fields[id] = decision
      else delete fields[id]
      return { ...previous, [caseIndex]: fields }
    })
  }
  return <>
    <div className="case-heading">
      <h1>{document.title}</h1>
      {cases.length > 1 && <select aria-label="Case" value={index} onChange={e => setIndex(Number(e.target.value))}>
        {cases.map((c, i) => <option key={i} value={i}>Case {i + 1}{c.label && ' · ' + c.label}</option>)}
      </select>}
      {total > 0 && <div className="progress" role="status">{reviewed} of {total} reviewed
        <progress value={reviewed} max={total} aria-label="Document progress"/></div>}
    </div>
    {catalog_version !== catalog.catalog_version && <p role="alert" className="warning">
      These values use catalog {catalog_version}. Run <code>./replay.sh</code> with this catalog, then refresh.
    </p>}
    {patient && flags.length > 0 && <div className="flags">{flags.map(f => <span key={f}>{f.replaceAll('_',' ')}</span>)}</div>}
    {Object.entries(editors).map(([key, state]) => state.error &&
      <p key={key} className="warning" role="alert">{state.error}</p>)}
    <ReviewDesk key={index} document={document} catalog={catalog} patient={patient}
      decisions={decisions[caseIndex] ?? {}} record={record} editorFor={editorFor}/>
  </>
}

function NoCase({ flags }: { flags: string[] }) {
  const title = flags.includes('processing_failure') ? 'Extraction failed'
    : flags.includes('unsupported_format') ? 'Unsupported document'
    : flags.includes('no_adverse_event') ? 'No adverse event' : 'No qualifying case'
  return <div className="notice">
    <h3>{title}</h3>
    <p>No cases were extracted from this report.</p>
    {flags.includes('unreadable_text') ?
      <p>Check the text file’s permissions and UTF-8 encoding, then process it again.</p> :
      flags.includes('unsupported_format') && !flags.includes('processing_failure') &&
      <p>Open the original PDF in the documents folder for manual review.</p>}
    {flags.filter(f => f.startsWith('missing_')).map(f => <small key={f}>{f.replaceAll('_',' ')}</small>)}
  </div>
}

interface DeskProps extends ReviewProps {
  patient?: Patient
  decisions: Record<string, Decision>
  editorFor: (id: string) => { state?: EditorState, update: (state?: EditorState) => void }
  record: (id: string, decision: Decision | null) => void
}

function ReviewDesk({ document, catalog, patient, decisions, record, editorFor }: DeskProps) {
  const [riskOnly, setRiskOnly] = useState(false)
  const evidence = useMemo(() => evidenceFor(document.text, patient), [document.text, patient])
  const groups = sectionsOf(catalog)
  const fields = groups.flatMap(g => g.fields)
  const risky = fields.filter(f => atRisk(patient?.fields[f.id]) || evidence.invalid.has(f.id))
  const visible = riskOnly ? risky : fields
  const [selected, setFocus] = useFieldSelection(visible)
  const spans = selected && patient?.fields[selected.id]?.provenance
  const activeRow = useRef<HTMLDivElement>(null)
  function choose(id: string) {
    if (!visible.some(f => f.id === id)) setRiskOnly(false)
    setFocus(id)
    requestAnimationFrame(() => {
      const row = activeRow.current
      const pane = row?.closest('.field-scroll')
      if (!row || !pane) return
      const bounds = pane.getBoundingClientRect()
      const item = row.getBoundingClientRect()
      if (item.bottom > bounds.bottom || item.top < bounds.top + 40) pane.scrollTop += item.top - bounds.top - 42
      row.querySelector('button')?.focus({ preventScroll: true })
    })
  }
  useEffect(() => {
    function onKey(event: KeyboardEvent) {
      const key = shortcut(event)
      if (!selected || !patient || (key !== 'j' && key !== 'k')) return
      event.preventDefault()
      const current = visible.findIndex(field => field.id === selected.id)
      const next = visible[current + (key === 'j' ? 1 : -1)]
      if (next) choose(next.id)
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })
  return <div className="workspace">
    <section className="paper">
      <div className="pane-title">
        <h2>Source document</h2>
        <span>{selected && spans?.length && !evidence.invalid.has(selected.id)
          ? spans.length + (spans.length === 1 ? ' quote' : ' quotes') : document.id}</span>
      </div>
      <Source text={document.text} selected={selected} evidence={evidence}
        labels={new Map(fields.map(f => [f.id, f.label ?? f.id]))} onChoose={choose}/>
    </section>
    <section className="fields">
      <div className="pane-title">
        <h2>Case fields</h2>
        {patient && <div className="filters" role="group" aria-label="Field filter">
          <button aria-pressed={!riskOnly} onClick={() => setRiskOnly(false)}>All {fields.length}</button>
          <button aria-pressed={riskOnly} onClick={() => setRiskOnly(true)}>At risk {risky.length}</button>
        </div>}
      </div>
      {!patient ? <NoCase flags={document.extraction.flags ?? []}/> :
        <div className="field-scroll" key={String(riskOnly)}>
          {!visible.length && <div className="notice">No fields at risk for this patient.</div>}
          {groups.map(group => {
            const shown = group.fields.filter(field => visible.includes(field))
            if (!shown.length) return null
            return <section className="field-group" key={group.id}>
              <h3>{group.label}</h3>
              {shown.map(field => {
                const result = patient.fields[field.id]
                const decision = decisions[field.id]
                const edited = decision?.action === 'edit'
                const open = field.id === selected?.id
                const status = result?.status ?? 'unknown'
                const badge = status === 'extracted' ? result?.confidence ?? 'unrated' : status
                return <div className={'field' + (open ? ' selected' : '')} key={field.id} ref={open ? activeRow : null}>
                  <button className="field-button" aria-expanded={open} onClick={() => choose(field.id)}>
                    <span>{field.label ?? field.id}
                      {decision && <small className={'decision ' + decision.action}>
                        {edited ? 'Edited' : decision.action === 'accept' ? 'Accepted' : 'Rejected'}
                      </small>}
                    </span>
                    <strong className={edited ? 'edited' : decision?.action === 'reject' && status === 'extracted' ? 'rejected' : ''}>
                      {edited ? display(field, decision.value) : result?.value === undefined && result?.note ?
                        <small className="preview">{result.note}</small> : display(field, result?.value)}
                    </strong>
                    <span className={'badge ' + badge}>{status === 'extracted' ? badge + ' confidence' :
                      status === 'conflict' ? 'Conflict' : 'Unknown'}</span>
                  </button>
                  {open && <div className="field-info">
                    {evidence.invalid.has(field.id) && <p role="alert" className="warning">Evidence does not match the source.</p>}
                    {result?.note && <p>{result.note}</p>}
                    {result && <DecisionEditor docId={document.id} revision={document.reviewRevision} index={patient.case_index}
                      {...editorFor(field.id)} field={field} result={result} decision={decision} onSave={d => record(field.id, d)}/>}
                    {field.guidance && <details><summary>Field guidance</summary><p>{field.guidance}</p></details>}
                  </div>}
                </div>
              })}
            </section>
          })}
        </div>}
    </section>
  </div>
}

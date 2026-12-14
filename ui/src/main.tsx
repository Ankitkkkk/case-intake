import { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { EmptyTray, FieldCatalog, Report, type Catalog, type Detail, type Summary } from './review.js'
import './styles.css'

async function read<T>(path: string, signal: AbortSignal): Promise<T> {
  const response = await fetch('/api/' + path, { signal, cache: 'no-store' })
  if (!response.ok) throw new Error('Request failed')
  return response.json()
}

function App() {
  const [data, setData] = useState<{ catalog: Catalog, documents: Summary[] }>()
  const [id, setId] = useState<string>()
  const [detail, setDetail] = useState<Detail>()
  const [error, setError] = useState(false)
  const [revision, refresh] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    setError(false)
    setDetail(undefined)
    async function load() {
      if (id) {
        const result = await read<Detail>('documents/' + encodeURIComponent(id), signal)
        if (!signal.aborted) setDetail(result)
      } else {
        setData(undefined)
        const [catalog, documents] = await Promise.all([read<Catalog>('catalog', signal), read<Summary[]>('documents', signal)])
        if (!signal.aborted) setData({ catalog, documents })
      }
    }
    load().catch(() => { if (!signal.aborted) setError(true) })
    return () => controller.abort()
  }, [id, revision])

  const reload = () => refresh(revision + 1)
  return <>
    <header><div className="wrap">
      <svg width="34" height="34" viewBox="0 0 34 34" fill="none" aria-hidden="true">
        <path d="M4 2h19l7 7v22H4z" fill="#77ddbd"/>
        <path d="M22 2v9h8" fill="#31766c"/>
        <path d="M9 18h5l3-6 3 12 2-6h4" stroke="#123c40" strokeWidth="2.4" strokeLinejoin="round"/>
      </svg>
      Case intake
      <span><svg width="16" height="16" viewBox="0 0 16 16" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.5">
        <rect x="3" y="7" width="10" height="8" rx="2"/><path d="M5 7V5a3 3 0 0 1 6 0v2"/>
      </svg>Read only</span>
    </div></header>
    <main className="wrap">
      {id && <button onClick={() => setId(undefined)}>← All documents</button>}
      {error ? <section role="alert"><p>Couldn’t load the review data. Check that the server is running.</p>
        <button onClick={reload}>Try again</button></section>
      : !data || (id && !detail) ? <p role="status">Loading…</p>
      : id && detail ? <Report document={detail} catalog={data.catalog} />
      : <>
        <div className="heading page"><h1>Document review</h1>
          <button onClick={reload}><svg width="16" height="16" viewBox="0 0 16 16" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.6">
            <path d="M14 2v5H9M14 7a6 6 0 1 0-.4 4"/>
          </svg>Refresh</button>
        </div>
        <div className="columns">
          <section className="panel">
            <div className="heading"><h2>Reports</h2><span>{data.documents.length} total</span></div>
            {data.documents.length === 0 ? <EmptyTray/> : data.documents.map(d =>
              <button className="row" key={d.id} onClick={() => setId(d.id)}>
                <b>{d.id}</b><span>{d.title}{d.flags.map(f => <small key={f}>{f.replaceAll('_', ' ')}</small>)}</span>
                <span>{d.caseCount} {d.caseCount === 1 ? 'case' : 'cases'}</span>
                <span aria-hidden="true">›</span>
              </button>)}
          </section>
          <FieldCatalog catalog={data.catalog}/>
        </div>
      </>}
    </main>
  </>
}

createRoot(document.getElementById('root')!).render(<App/>)

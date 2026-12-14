import { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { EmptyTray, FieldCatalog, Report } from './review.js'
import type { Catalog, Detail, Summary } from './model.js'
import { Comparison } from './comparison.js'
import './styles.css'

class ReviewError extends Error {}

async function read<T>(path: string, signal: AbortSignal): Promise<T> {
  const response = await fetch('/api/' + path, { signal, cache: 'no-store' })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    if (typeof body?.error === 'string' && body.error) throw new ReviewError(body.error)
    throw new Error('Request failed')
  }
  return response.json()
}

function route() {
  const [page, first, second] = location.hash.slice(1).split('/')
  try {
    if (page === 'report' && first) return { id: decodeURIComponent(first) }
    if (page === 'compare' && first && second && first !== second) {
      return { id: decodeURIComponent(first), other: decodeURIComponent(second) }
    }
  } catch { /* Invalid deep link. Return to the queue. */ }
  return {}
}

function compare(id: string, other: string) {
  location.hash = 'compare/' + encodeURIComponent(id) + '/' + encodeURIComponent(other)
}

function navigate(id?: string) {
  location.hash = id ? 'report/' + encodeURIComponent(id) : ''
}

function App() {
  const [data, setData] = useState<{ catalog: Catalog, documents: Summary[] }>()
  const [{ id, other }, setRoute] = useState(route)
  const [peer, setPeer] = useState<Detail>()
  useEffect(() => {
    const changed = () => setRoute(route())
    window.addEventListener('hashchange', changed)
    return () => window.removeEventListener('hashchange', changed)
  }, [])
  const [detail, setDetail] = useState<Detail>()
  const [error, setError] = useState('')
  const [revision, refresh] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    setError('')
    setDetail(undefined)
    async function load() {
      const [catalog, documents, report, comparison] = await Promise.all([
        read<Catalog>('catalog', signal), read<Summary[]>('documents', signal),
        id ? read<Detail>('documents/' + encodeURIComponent(id), signal) : undefined,
        other ? read<Detail>('documents/' + encodeURIComponent(other), signal) : undefined
      ])
      if (!signal.aborted) {
        setData({ catalog, documents })
        setDetail(report)
        setPeer(comparison)
      }
    }
    load().catch(failure => {
      if (!signal.aborted) setError(failure instanceof ReviewError ? failure.message :
        'Couldn’t load the review data. Check that the server is running.')
    })
    return () => controller.abort()
  }, [id, other, revision])

  const reload = () => refresh(revision + 1)
  return <>
    <header><div className="wrap">
      <svg width="34" height="34" viewBox="0 0 34 34" fill="none" aria-hidden="true">
        <path d="M4 2h19l7 7v22H4z" fill="#77ddbd"/>
        <path d="M22 2v9h8" fill="#31766c"/>
        <path d="M9 18h5l3-6 3 12 2-6h4" stroke="#123c40" strokeWidth="2.4" strokeLinejoin="round"/>
      </svg>
      Case intake
      <span>{id && !other ? 'J / K  Navigate   ·   A  Accept   ·   R  Reject' : 'Local review'}</span>
    </div></header>
    <main className={id ? "desk wrap" : "wrap"}>
      {id && <nav className="document-nav" aria-label="Reports">
        <button onClick={() => navigate()}>← Reports</button>
        {other && <button onClick={() => navigate(id)}>Review {id}</button>}
        <select aria-label="Document" value={id} onChange={e => navigate(e.target.value)}>
          {data?.documents.map(d => <option key={d.id} value={d.id}>{d.id} · {d.title}</option>)}
        </select>
        {data?.documents.some(d => d.id !== id) && <select aria-label="Compare with" value={other ?? ''}
          onChange={e => e.target.value ? compare(id, e.target.value) : navigate(id)}>
          <option value="">Compare with…</option>
          {data.documents.filter(d => d.id !== id).map(d => <option key={d.id} value={d.id}>{d.id} · {d.title}</option>)}
        </select>}
        {!other && detail?.id === id && detail.duplicates?.flatMap(g => g.document_ids)
          .filter(peerId => peerId !== id).map(peerId =>
            <button key={peerId} className="primary" onClick={() => compare(id, peerId)}>Compare {peerId}</button>)}
      </nav>}
      {error ? <section role="alert"><p>{error}</p>
        <button onClick={reload}>Try again</button></section>
      : !data || (id && detail?.id !== id) || (other && peer?.id !== other) ? <p role="status">Loading…</p>
      : other && detail && peer ? <Comparison key={JSON.stringify([id, other])} left={detail} right={peer} catalog={data.catalog}/>
      : id && detail ? <Report key={id} document={detail} catalog={data.catalog} />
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
              <button className="row" key={d.id} onClick={() => navigate(d.id)}>
                <b>{d.id}</b><span>{d.title}
                  {d.duplicateIds.length > 0 && <small className="match-link">Possible duplicate of {d.duplicateIds.join(', ')}</small>}{d.flags.map(f => <small key={f}>{f.replaceAll('_', ' ')}</small>)}</span>
                <span>{d.caseCount} {d.caseCount === 1 ? 'case' : 'cases'}
                  {d.reviewError ? <small className="warning">{d.reviewError}</small> :
                    d.totalFields > 0 && <small>{d.reviewedFields} of {d.totalFields} reviewed</small>}</span>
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

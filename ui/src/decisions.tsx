import { useEffect, useState } from 'react'
import { editValue, FieldControl, inputValue, type InputValue } from './controls.js'
import { display, type Decision, type Field, type FieldResult } from './model.js'

export function shortcut(event: KeyboardEvent) {
  if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || event.isComposing) return
  const target = event.target
  if (target instanceof HTMLElement && (target.isContentEditable || target.closest('input,textarea,select'))) return
  return event.key.toLowerCase()
}

interface Props {
  docId: string
  revision: string
  index: number
  field: Field
  result: FieldResult
  decision?: Decision
  onSave: (decision: Decision | null) => void
}

export function DecisionEditor({ docId, revision, index, field, result, decision, onSave }: Props) {
  const [draft, setDraft] = useState<InputValue>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  async function save(action: Decision['action'] | 'clear') {
    if (busy) return
    setBusy(true)
    setError('')
    try {
      const value = action === 'edit' && draft !== undefined ? editValue(field, draft) : undefined
      const response = await fetch('/api/documents/' + encodeURIComponent(docId) + '/cases/' + index +
          '/fields/' + encodeURIComponent(field.id), {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json', 'X-Review-Revision': revision },
        body: JSON.stringify({ action, value })
      })
      const body = await response.json()
      if (!response.ok) throw new Error(body.error || 'Could not save this decision.')
      onSave(body.decision)
      setDraft(undefined)
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Check your connection and try again.')
    } finally {
      setBusy(false)
    }
  }

  useEffect(() => {
    function onKey(event: KeyboardEvent) {
      if (draft !== undefined || event.repeat) return
      const key = shortcut(event)
      if (key === 'a' || key === 'r') {
        event.preventDefault()
        void save(key === 'a' ? 'accept' : 'reject')
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })

  return <>
    {decision?.action === 'edit' && <p className="original">
      Original extraction · {display(field, result.value)}. Evidence refers to the original.
    </p>}
    {draft !== undefined && <div className="edit">
      <FieldControl field={field} value={draft} change={busy ? undefined : setDraft}/>
      {field.type === 'string_list' && <small>One item per line. Clear the list to record none.</small>}
    </div>}
    {error && <p role="alert" className="warning">Not saved. {error}</p>}
    <div className="actions" aria-label="Review actions">
      {draft === undefined ? <>
        <button className="primary" disabled={busy} onClick={() => save('accept')}>Accept</button>
        <button disabled={busy} onClick={() => save('reject')}>Reject</button>
        <button disabled={busy} onClick={() => {
          setDraft(inputValue(field, decision?.value ?? result.value))
          setError('')
        }}>Edit</button>
        {decision && <button disabled={busy} onClick={() => save('clear')}>Clear</button>}
      </> : <>
        <button className="primary" disabled={busy} onClick={() => save('edit')}>Save edit</button>
        <button disabled={busy} onClick={() => { setDraft(undefined); setError('') }}>Cancel</button>
      </>}
      {busy && <small role="status">Saving…</small>}
    </div>
  </>
}

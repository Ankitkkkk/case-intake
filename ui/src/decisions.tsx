import { useEffect } from 'react'
import { editValue, FieldControl, inputValue, type InputValue } from './controls.js'
import { display, type Decision, type Field, type FieldResult } from './model.js'

export function shortcut(event: KeyboardEvent) {
  if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || event.isComposing) return
  const target = event.target
  if (target instanceof HTMLElement && (target.isContentEditable || target.closest('input,textarea,select'))) return
  return event.key.toLowerCase()
}

export interface EditorState {
  draft?: InputValue
  busy?: boolean
  error?: string
}

interface Props {
  docId: string
  revision: string
  index: number
  field: Field
  result: FieldResult
  decision?: Decision
  state?: EditorState
  update: (state?: EditorState) => void
  onSave: (decision: Decision | null) => void
}

export function DecisionEditor({ docId, revision, index, field, result, decision, state, update, onSave }: Props) {
  const { draft, busy } = state ?? {}
  const setDraft = (value: InputValue) => update({ draft: value })
  async function save(action: Decision['action'] | 'clear') {
    if (busy) return
    update({ draft, busy: true })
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
      update()
    } catch (failure) {
      const reason = failure instanceof Error ? failure.message : 'Check your connection and try again.'
      update({ draft, error: `Case ${index + 1} · ${field.label ?? field.id} was not saved. ${reason}` })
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
    <div className="actions" aria-label="Review actions">
      {draft === undefined ? <>
        <button className="primary" disabled={busy} onClick={() => save('accept')}>Accept</button>
        <button disabled={busy} onClick={() => save('reject')}>Reject</button>
        <button disabled={busy} onClick={() => setDraft(inputValue(field, decision?.value ?? result.value))}>Edit</button>
        {decision && <button disabled={busy} onClick={() => save('clear')}>Clear</button>}
      </> : <>
        <button className="primary" disabled={busy} onClick={() => save('edit')}>Save edit</button>
        <button disabled={busy} onClick={() => update()}>Cancel</button>
      </>}
      {busy && <small role="status">Saving…</small>}
    </div>
  </>
}

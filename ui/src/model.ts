export interface Field {
  id: string
  label?: string
  section?: string
  type: string
  validation?: { min?: number, max?: number, pattern?: string }
  guidance?: string
  options?: { code: string, label?: string }[]
}
export interface Catalog {
  catalog_version: string
  sections?: { id: string, label: string }[]
  fields: Field[]
}
export interface Summary {
  id: string
  title: string
  caseCount: number
  flags: string[]
  reviewedFields: number
  totalFields: number
  duplicateIds: string[]
  reviewError?: string | null
}
export type Value = string | number | string[]
export interface FieldResult {
  status: string
  value?: Value
  confidence?: string
  note?: string
  provenance?: { quote: string, start: number, end: number }[]
}
export interface Patient { case_index: number, label?: string, fields: Record<string, FieldResult> }
export interface Decision { action: 'accept' | 'reject' | 'edit', value?: Value }
export type Decisions = Record<number, Record<string, Decision>>
export interface Detail {
  reviewRevision: string
  duplicates?: { document_ids: string[], case_indices?: Record<string, number>, confidence?: string, reason?: string }[]
  decisions?: Decisions
  id: string
  title: string
  text: string | null
  extraction: {
    catalog_version: string
    flags?: string[]
    cases: Patient[]
  }
}

export function sectionsOf(catalog: Catalog) {
  const sections = catalog.sections ?? []
  const groups = sections.map(s => ({ id: s.id, label: s.label, fields: catalog.fields.filter(f => f.section === s.id) }))
  const other = catalog.fields.filter(f => !sections.some(s => s.id === f.section))
  if (other.length) groups.push({ id: '', label: 'Other fields', fields: other })
  return groups.filter(g => g.fields.length)
}

export function atRisk(result?: FieldResult) {
  return result?.status !== 'extracted' || result.confidence !== 'high'
}

export function display(field: Field, value: Value | undefined) {
  const label = (v: string | number) => field.options?.find(o => o.code === v)?.label ?? String(v)
  if (value === undefined) return '—'
  return Array.isArray(value) ? value.map(label).join(', ') || 'None' : label(value)
}

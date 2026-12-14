import type { Field, Value } from './model.js'

export type InputValue = string | string[]

export function inputValue(field: Field, value?: Value): InputValue {
  return ['string_list', 'coded_multi'].includes(field.type)
    ? Array.isArray(value) ? value : [] : String(value ?? '')
}

interface Props {
  field: Field
  value: InputValue
  change?: (value: InputValue) => void
}

export function FieldControl({ field, value, change }: Props) {
  const label = field.label ?? field.id
  const props = { 'aria-label': label, disabled: !change }
  const options = field.options?.map(o => <option key={o.code} value={o.code}>{o.label ?? o.code}</option>)
  switch (field.type) {
    case 'coded':
      return <select {...props} value={value} onChange={e => change?.(e.target.value)}>
        <option value="">Choose an option</option>{options}
      </select>
    case 'coded_multi':
      return <fieldset disabled={!change} className="options"><legend>{label}</legend>
        {field.options?.map(o => <label key={o.code}>
          <input type="checkbox" checked={Array.isArray(value) && value.includes(o.code)}
            onChange={e => {
              const current = Array.isArray(value) ? value : []
              change?.(e.target.checked ? [...current, o.code] : current.filter(code => code !== o.code))
            }}/>
          {o.label ?? o.code}
        </label>)}
      </fieldset>
    case 'string_list':
      return <textarea {...props} rows={3} value={Array.isArray(value) ? value.join('\n') : ''}
        placeholder="One item per line" onChange={e => change?.(e.target.value.split('\n'))}/>
    default: {
      const numeric = field.type === 'integer' || field.type === 'number'
      return <input {...props} type={numeric ? 'number' : field.type === 'date' ? 'date' : 'text'}
        min={field.validation?.min} max={field.validation?.max} step={numeric ? field.type === 'integer' ? 1 : 'any' : undefined}
        value={value} onChange={e => change?.(e.target.value)}/>
    }
  }
}

export function editValue(field: Field, value: InputValue): Value {
  if (Array.isArray(value)) {
    return field.type === 'string_list' ? value.map(item => item.trim()).filter(Boolean) : value
  }
  if (!value.trim()) throw new Error('Enter a value before saving.')
  if (field.type === 'number' || field.type === 'integer') {
    const number = Number(value)
    if (!Number.isFinite(number)) throw new Error('Enter a valid number.')
    if (field.type === 'integer' && !Number.isSafeInteger(number)) throw new Error('Enter a whole number.')
    return number
  }
  return value.trim()
}

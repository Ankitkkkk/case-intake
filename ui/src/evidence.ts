export interface Citation {
  fieldId: string
  start: number
  end: number
  quote: string
}

export interface EvidenceSegment {
  text: string
  fieldIds: string[]
}

export function matchesSource(points: string[], { start, end, quote }: Omit<Citation, 'fieldId'>) {
  return Number.isInteger(start) && Number.isInteger(end) && start >= 0 && end > start &&
    end <= points.length && points.slice(start, end).join('') === quote
}

/** Split once per source using the same code-point offsets as the extraction file. */
export function evidenceSegments(source: string, citations: readonly Citation[]): EvidenceSegment[] {
  const points = Array.from(source)
  const boundaries = new Set([0, points.length])
  for (const { fieldId, start, end, quote } of citations) {
    if (!matchesSource(points, { start, end, quote })) {
      throw new RangeError(`Invalid source citation for ${fieldId}`)
    }
    boundaries.add(start)
    boundaries.add(end)
  }

  const result: EvidenceSegment[] = []
  let cursor = 0
  for (const end of [...boundaries].sort((a, b) => a - b)) {
    if (end === 0) continue
    const fields = citations
      .filter(c => c.start <= cursor && c.end >= end)
      .map(c => c.fieldId)
    result.push({ text: points.slice(cursor, end).join(''), fieldIds: [...new Set(fields)] })
    cursor = end
  }
  return result
}

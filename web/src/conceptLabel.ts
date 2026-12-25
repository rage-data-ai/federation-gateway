import type { OntologyEntity } from './types'

export function conceptDisplayName(concept: OntologyEntity, attributes: OntologyEntity[] = []): string | null {
  const label = cleanLabel(concept.labelZh)
  if (label) {
    return label
  }
  for (const alias of concept.aliases ?? []) {
    const readable = cleanLabel(alias)
    if (readable) {
      return readable
    }
  }
  const fromAttribute = fromAttributes(concept, attributes)
  if (fromAttribute) {
    return fromAttribute
  }
  return cleanLabel(concept.comment)
}

export function cleanLabel(value: string | undefined): string | null {
  if (!value?.trim() || value.includes('/')) {
    return null
  }
  let text = value.trim()
  const cut = text.search(/[：:，,（(]/)
  if (cut > 0) {
    text = text.slice(0, cut).trim()
  }
  text = stripLeadingAscii(text)
  return readable(text) ? text : null
}

export function readable(value: string | undefined): boolean {
  return Boolean(value && /[\u4e00-\u9fff]/.test(value) && !value.includes('/'))
}

function fromAttributes(concept: OntologyEntity, attributes: OntologyEntity[]): string | null {
  let named: string | null = null
  for (const attribute of attributes) {
    if (!belongsTo(concept, attribute)) {
      continue
    }
    const label = cleanLabel(attribute.labelZh)
    if (!label) {
      continue
    }
    if (label.endsWith('名称') && label.length > 2) {
      const object = label.slice(0, -2)
      if (readable(object) && (!named || object.length < named.length)) {
        named = object
      }
    }
  }
  return named
}

function belongsTo(concept: OntologyEntity, attribute: OntologyEntity): boolean {
  const domain = attribute.domain ?? ''
  return domain === concept.iri || domain === concept.name || domain.endsWith(`#${concept.name}`)
}

function stripLeadingAscii(text: string): string {
  const stripped = text.replace(/^[A-Za-z0-9_ .-]+/, '').trim()
  return readable(stripped) ? stripped : text
}

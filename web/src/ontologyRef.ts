import type { OntologyEntity } from './types'

/** 快照里 domain / range / parent / base 是完整 IRI，界面按类名分组和连线。 */
export function conceptIndex(concepts: OntologyEntity[] | undefined) {
  const index = new Map<string, string>()
  for (const concept of concepts || []) {
    if (concept.name) {
      index.set(concept.name, concept.name)
    }
    if (concept.iri) {
      index.set(String(concept.iri), concept.name)
    }
  }
  return index
}

export function conceptName(index: Map<string, string>, key?: string | null) {
  if (!key) {
    return ''
  }
  return index.get(key) || key
}

export function findConcept(concepts: OntologyEntity[] | undefined, key?: string | null) {
  if (!key) {
    return undefined
  }
  return (concepts || []).find((concept) => concept.name === key || concept.iri === key)
}

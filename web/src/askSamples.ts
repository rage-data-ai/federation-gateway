import { cleanLabel as cleanBusinessLabel, conceptDisplayName, readable as readableChinese } from './conceptLabel'
import type { OntologyBundle, OntologyEntity } from './types'

const GENERIC_LABELS = new Set(['创建时间', '更新时间', '变更时间', '刷新时间', '备注', '说明'])
const SKIP_COLUMNS = new Set(['id', 'tenant_id'])

type Catalog = {
  concepts: OntologyEntity[]
  attributes: OntologyEntity[]
  relations: OntologyEntity[]
  codes: OntologyEntity[]
  index: Map<string, OntologyEntity>
}

export function askSamples(bundle: OntologyBundle | null | undefined, limit = 5): string[] {
  if (!bundle?.concepts?.length) {
    return []
  }
  const catalog: Catalog = {
    concepts: [...bundle.concepts].sort((left, right) => compareConcepts(left, right, bundle.attributes ?? [])),
    attributes: bundle.attributes ?? [],
    relations: (bundle.relations ?? []).filter(usefulRelation),
    codes: bundle.codes ?? [],
    index: new Map()
  }
  catalog.index = indexConcepts(catalog.concepts)

  const questions: string[] = []
  const add = (question: string | null) => {
    if (!question || questions.includes(question) || questions.length >= limit) {
      return
    }
    if (/[A-Za-z][A-Za-z0-9]*_[A-Za-z0-9_]+/.test(question) || question.includes('mysql81') || question.includes('tsoc.')) {
      return
    }
    questions.push(question)
  }

  add(unmatchedQuestion(catalog))
  add(recentFailureQuestion(catalog))
  add(rankingQuestion(catalog))
  add(filteredJoinQuestion(catalog))
  add(pendingRefreshQuestion(catalog))

  for (const concept of catalog.concepts) {
    const related = relatedConcept(concept, catalog)
    const name = bestNameAttribute(concept, catalog.attributes)
    const filter = statusFilter(concept, catalog)
    if (related && name) {
      add(
        `${phrase(concept, catalog)}分别对应哪些${phrase(related.concept, catalog)}？请列出${name}，以及${related.name ?? '相关记录'}。`
      )
    } else if (filter && name) {
      add(`${filter}的${phrase(concept, catalog)}有哪些？请列出${name}。`)
    } else if (name) {
      add(`${phrase(concept, catalog)}有哪些？请列出${name}。`)
    }
  }

  return questions
}

function unmatchedQuestion(catalog: Catalog): string | null {
  const ordered = [...catalog.concepts].sort(
    (left, right) => Number(Boolean(namedStatus(right, catalog))) - Number(Boolean(namedStatus(left, catalog)))
  )
  for (const concept of ordered) {
    const filter = namedStatus(concept, catalog) ?? builtinFilter(concept, catalog)
    const name = bestNameAttribute(concept, catalog.attributes)
    const related = relatedConcept(concept, catalog)
    if (!filter || !name || !related) {
      continue
    }
    return `哪些${filter}的${phrase(concept, catalog)}还没有对应的${phrase(related.concept, catalog)}？请列出${name}。`
  }
  return null
}

function recentFailureQuestion(catalog: Catalog): string | null {
  for (const concept of catalog.concepts) {
    if (!concept.timeColumn) {
      continue
    }
    const failure = failureAttribute(concept, catalog.attributes)
    if (!failure) {
      continue
    }
    const detail = bestReadableAttribute(concept, catalog.attributes, /错误|原因|信息/)
    const related = relatedConcept(concept, catalog)
    const parts = [
      `近 30 天 ${phrase(concept, catalog)} 中${failure}的有哪些？`,
      detail ? `请列出${detail}` : '请列出这些记录',
      related?.name ? `，以及对应的${related.name}` : '',
      '。'
    ]
    return parts.join('')
  }
  return null
}

function rankingQuestion(catalog: Catalog): string | null {
  const relations = rankedRelations(catalog).sort((left, right) => rankingScore(right, catalog) - rankingScore(left, catalog))
  for (const relation of relations) {
    const child = resolveConcept(relation.domain, catalog.index)
    const parent = resolveConcept(relation.range, catalog.index)
    if (!child || !parent) {
      continue
    }
    const parentName = bestNameAttribute(parent, catalog.attributes)
    const childName = bestNameAttribute(child, catalog.attributes)
    if (!parentName || !childName) {
      continue
    }
    return `哪些${parentName}对应的${phrase(child, catalog)}最多？请列出${parentName}，并分别统计数量。`
  }
  return null
}

function filteredJoinQuestion(catalog: Catalog): string | null {
  const ordered = [...catalog.concepts].sort((left, right) => {
    const leftParent = relatedConcept(left, catalog)
    const rightParent = relatedConcept(right, catalog)
    return Number(readable(rightParent?.concept.labelZh)) - Number(readable(leftParent?.concept.labelZh))
  })
  for (const concept of ordered) {
    const filter = builtinFilter(concept, catalog) ?? statusFilter(concept, catalog)
    const name = bestNameAttribute(concept, catalog.attributes)
    const related = relatedConcept(concept, catalog)
    if (!filter || !name || !related?.name || !readable(related.concept.labelZh)) {
      continue
    }
    return `${filter}的${phrase(concept, catalog)}有哪些？请列出${name}，以及所属的${related.name}。`
  }
  return null
}

function pendingRefreshQuestion(catalog: Catalog): string | null {
  for (const concept of catalog.concepts) {
    const pending = pendingFilter(concept, catalog)
    const related = relatedConcept(concept, catalog)
    if (!pending || !related) {
      continue
    }
    const next = relatedConcept(related.concept, catalog)
    const names = [related.name, next?.name].filter(Boolean)
    const targets = [phrase(related.concept, catalog), next ? phrase(next.concept, catalog) : '']
      .filter(Boolean)
      .join('和')
    return `${phrase(concept, catalog)}中${pending}的记录，分别对应哪些${targets}？${
      names.length ? `请列出${names.join('和')}。` : ''
    }`
  }
  return null
}

function compareConcepts(left: OntologyEntity, right: OntologyEntity, attributes: OntologyEntity[]): number {
  const ranked = conceptScore(right, attributes) - conceptScore(left, attributes)
  if (ranked !== 0) {
    return ranked
  }
  const shorter = displayName(left, attributes).length - displayName(right, attributes).length
  if (shorter !== 0) {
    return shorter
  }
  return displayName(left, attributes).localeCompare(displayName(right, attributes), 'zh')
}

function conceptScore(concept: OntologyEntity, attributes: OntologyEntity[]): number {
  return (readable(concept.labelZh) ? 4 : 0) + (bestNameAttribute(concept, attributes) ? 2 : 0)
}

function indexConcepts(concepts: OntologyEntity[]): Map<string, OntologyEntity> {
  const index = new Map<string, OntologyEntity>()
  for (const concept of concepts) {
    if (concept.iri) {
      index.set(concept.iri, concept)
    }
    if (concept.name) {
      index.set(concept.name, concept)
    }
  }
  return index
}

function resolveConcept(ref: string | undefined, index: Map<string, OntologyEntity>): OntologyEntity | undefined {
  if (!ref) {
    return undefined
  }
  const direct = index.get(ref)
  if (direct) {
    return direct
  }
  const hash = ref.lastIndexOf('#')
  return hash >= 0 ? index.get(ref.slice(hash + 1)) : undefined
}

function conceptAttributes(concept: OntologyEntity, attributes: OntologyEntity[]): OntologyEntity[] {
  return attributes.filter((attribute) => {
    const domain = attribute.domain ?? ''
    return domain === concept.iri || domain === concept.name || domain.endsWith(`#${concept.name}`)
  })
}

function usefulRelation(relation: OntologyEntity): boolean {
  return Boolean(relation.joinFrom && relation.joinFrom !== 'tenant_id')
}

function rankedRelations(catalog: Catalog): OntologyEntity[] {
  return [...catalog.relations].sort((left, right) => relationScore(right, catalog) - relationScore(left, catalog))
}

function relationScore(relation: OntologyEntity, catalog: Catalog): number {
  const from = resolveConcept(relation.domain, catalog.index)
  const to = resolveConcept(relation.range, catalog.index)
  if (!from || !to || from.name === to.name) {
    return 0
  }
  return (
    (readable(from.labelZh) ? 2 : 0) +
    (readable(to.labelZh) ? 2 : 0) +
    (bestNameAttribute(from, catalog.attributes) ? 2 : 0) +
    (bestNameAttribute(to, catalog.attributes) ? 2 : 0) +
    1
  )
}

function relatedConcept(
  concept: OntologyEntity,
  catalog: Catalog
): { concept: OntologyEntity; name: string | null } | null {
  for (const relation of rankedRelations(catalog)) {
    const from = resolveConcept(relation.domain, catalog.index)
    const to = resolveConcept(relation.range, catalog.index)
    if (!from || !to || from.name !== concept.name || to.name === concept.name) {
      continue
    }
    return { concept: to, name: bestNameAttribute(to, catalog.attributes) }
  }
  return null
}

function bestNameAttribute(concept: OntologyEntity, attributes: OntologyEntity[]): string | null {
  const labels = conceptAttributes(concept, attributes)
    .map((attribute) => cleanLabel(attribute.labelZh))
    .filter((label): label is string => Boolean(label && /名称|名$/.test(label)))
    .sort((left, right) => left.length - right.length)
  return labels[0] ?? null
}

function bestReadableAttribute(
  concept: OntologyEntity,
  attributes: OntologyEntity[],
  prefer?: RegExp
): string | null {
  const ranked = conceptAttributes(concept, attributes)
    .map((attribute) => ({
      label: cleanLabel(attribute.labelZh),
      column: attribute.column ?? ''
    }))
    .filter((item): item is { label: string; column: string } => Boolean(item.label) && usableColumn(item.column))
    .sort((left, right) => {
      if (prefer) {
        const preferred = Number(prefer.test(right.label)) - Number(prefer.test(left.label))
        if (preferred !== 0) {
          return preferred
        }
      }
      return scoreLabel(left.label) - scoreLabel(right.label) || left.label.length - right.label.length
    })
  return ranked[0]?.label ?? null
}

function scoreLabel(label: string): number {
  if (/名称|名$/.test(label)) {
    return 0
  }
  if (/编码|描述|信息|内容/.test(label)) {
    return 1
  }
  return 2
}

function statusFilter(concept: OntologyEntity, catalog: Catalog): string | null {
  return namedStatus(concept, catalog) ?? builtinFilter(concept, catalog)
}

function namedStatus(concept: OntologyEntity, catalog: Catalog): string | null {
  for (const attribute of conceptAttributes(concept, catalog.attributes)) {
    const labels = codeLabels(attribute, catalog.codes)
    const named = labels.find((label) => label !== '是' && label !== '否')
    if (named) {
      return named
    }
  }
  return null
}

function rankingScore(relation: OntologyEntity, catalog: Catalog): number {
  const child = resolveConcept(relation.domain, catalog.index)
  const parent = resolveConcept(relation.range, catalog.index)
  if (!child || !parent) {
    return 0
  }
  const childName = bestNameAttribute(child, catalog.attributes) ?? ''
  return relationScore(relation, catalog) + (/规则/.test(childName) ? 4 : 0) + (readable(parent.labelZh) ? 2 : 0)
}

function builtinFilter(concept: OntologyEntity, catalog: Catalog): string | null {
  for (const attribute of conceptAttributes(concept, catalog.attributes)) {
    const attr = cleanLabel(attribute.labelZh)
    const labels = codeLabels(attribute, catalog.codes)
    if (attr?.startsWith('是否') && labels.includes('是')) {
      return attr.slice(2)
    }
  }
  return null
}

function pendingFilter(concept: OntologyEntity, catalog: Catalog): string | null {
  for (const attribute of conceptAttributes(concept, catalog.attributes)) {
    const attr = cleanLabel(attribute.labelZh)
    const labels = codeLabels(attribute, catalog.codes)
    if (attr?.startsWith('是否已') && labels.includes('否')) {
      return `未${attr.slice(3)}`
    }
  }
  return null
}

function failureAttribute(concept: OntologyEntity, attributes: OntologyEntity[]): string | null {
  const candidates = conceptAttributes(concept, attributes).filter((attribute) => /失败/.test(attribute.labelZh ?? ''))
  const status = candidates.find((attribute) => /结果|状态|成功/.test(attribute.labelZh ?? ''))
  const chosen = status ?? candidates.find((attribute) => !/错误|原因|信息/.test(attribute.labelZh ?? ''))
  if (!chosen) {
    return null
  }
  if (/刷新/.test(chosen.labelZh ?? '')) {
    return '刷新失败'
  }
  const cleaned = cleanLabel(chosen.labelZh)
  return cleaned ? `${cleaned}失败` : '失败'
}

function codeLabels(attribute: OntologyEntity, codes: OntologyEntity[]): string[] {
  if (!attribute.codeList) {
    return []
  }
  return codes
    .filter((code) => code.codeList === attribute.codeList)
    .map((code) => readableCode(code))
    .filter((label): label is string => Boolean(label))
}

function readableCode(code: OntologyEntity): string | null {
  if (!code.labelZh || /[A-Za-z0-9_]/.test(code.labelZh) || code.labelZh.includes('.')) {
    return null
  }
  const label = cleanLabel(code.labelZh)
  if (!label || label === code.value || label.length > 6) {
    return null
  }
  return label
}

function phrase(concept: OntologyEntity, catalog: Catalog): string {
  const label = cleanLabel(concept.labelZh)
  if (label) {
    return label
  }
  return bestNameAttribute(concept, catalog.attributes) ?? conceptDisplayName(concept, catalog.attributes) ?? '业务对象'
}

function displayName(concept: OntologyEntity, attributes: OntologyEntity[] = []): string {
  return conceptDisplayName(concept, attributes) ?? ''
}

function readable(value: string | undefined): boolean {
  return readableChinese(value)
}

function cleanLabel(value: string | undefined): string | null {
  const text = cleanBusinessLabel(value)
  if (!text || text.length > 12 || GENERIC_LABELS.has(text)) {
    return null
  }
  if (/主键|uuid|JSON|dictcode|tenant/i.test(text)) {
    return null
  }
  return text
}

function usableColumn(column: string): boolean {
  if (!column || SKIP_COLUMNS.has(column) || column.endsWith('_uuid') || column.endsWith('uuid')) {
    return false
  }
  return !column.endsWith('_time') && column !== 'createtime' && column !== 'updatetime'
}

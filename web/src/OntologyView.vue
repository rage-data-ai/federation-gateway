<script setup lang="ts">
import { computed, inject, nextTick, onActivated, ref, watch, type Ref } from 'vue'
import {
  createOntologyVersion,
  getOntology,
  getOntologyHealth,
  getOntologyTurtle,
  generateOntologyR2rml,
  getOntologyR2rml,
  getOntologyVersionDiff,
  importOntologyR2rml,
  listOntologyR2rml,
  type OntologyR2rmlFile,
  listCatalogs,
  listMetadata,
  listOntologyVersions,
  llmConfig,
  deleteSubject,
  renameSubject,
  restoreOntologyVersion,
  type OntologyDiffReport,
  type OntologyHealthReport,
  type OntologyVersionInfo
} from './api'
import OntologyGraph from './OntologyGraph.vue'
import { useFocusTrap } from './composables/useFocusTrap'
import { KINDS, OPERATORS, useOntologyEditor, type KindKey } from './composables/useOntologyEditor'
import { conceptIndex, conceptName, findConcept } from './ontologyRef'
import type { CatalogRecord, LlmConfig, MetadataTable, OntologyBundle, OntologyEntity } from './types'
import { emptyOntology, errMessage } from './types'

const props = withDefaults(
  defineProps<{
    /** Stardog 对齐子菜单：全貌 / 类 / 属性 / 关系 / 公理 */
    panel?: 'overview' | 'classes' | 'attributes' | 'relationships' | 'axioms'
  }>(),
  { panel: 'overview' }
)

const panelTitle = computed(() => {
  switch (props.panel) {
    case 'classes':
      return '类'
    case 'attributes':
      return '属性'
    case 'relationships':
      return '关系'
    case 'axioms':
      return '公理'
    default:
      return '本体全貌'
  }
})

const panelKind = computed<KindKey | null>(() => {
  switch (props.panel) {
    case 'classes':
      return 'concept'
    case 'attributes':
      return 'attribute'
    case 'relationships':
      return 'relation'
    case 'axioms':
      return 'defined'
    default:
      return null
  }
})

type TreeAdd = { kind: KindKey; preset?: Record<string, unknown> } | null

type TreeRow = {
  type: 'section' | 'item'
  key: string
  depth: number
  label?: string
  count?: number
  warn?: boolean
  kind?: KindKey | string
  item?: OntologyEntity
  out?: boolean
  toggle?: boolean
  open?: boolean
  add?: TreeAdd
}

type SubjectTab = { name: string; label: string; count: number }
type RenameState = { from: string; to: string; error: string }
type SubjectDeleteCounts = {
  concepts: number
  attributes: number
  codes: number
  relations: number
  defined: number
}
type SubjectDeleteState = {
  name: string
  label: string
  counts: SubjectDeleteCounts
  error: string
  busy: boolean
}

const tables = ref<MetadataTable[]>([])

function qualified(table: Pick<MetadataTable, 'catalog' | 'schema' | 'table'>): string {
  return `${table.catalog}.${table.schema}.${table.table}`
}
const catalogs = ref<CatalogRecord[]>([])

const openLlmSettings = inject<() => void>('openLlmSettings', () => {})
const llmRevision = inject<Ref<number>>('llmRevision', ref(0))
/** 全部主题域的本体。页面上的树、画布和下拉选项都只用当前主题域的 snapshot。 */
const everything = ref<OntologyBundle>(emptyOntology())
/** 当前主题域；空串是"未分主题域" */
const subject = ref('')
const UNASSIGNED = '未分主题域'
const subjectOf = (concept: OntologyEntity) => (concept.subject || '').trim()

/** 只留一个主题域的概念，以及跟随它们的属性、关系、码值和公理。没有归属的实体算在未分主题域里。 */
function scopeTo(data: OntologyBundle, name: string): OntologyBundle {
  const all = new Set(data.concepts.map((c) => c.name))
  const mine = new Set(data.concepts.filter((c) => subjectOf(c) === name).map((c) => c.name))
  const mineIris = new Set(data.concepts.filter((c) => subjectOf(c) === name).map((c) => String(c.iri || c.name)))
  const allIris = new Set(data.concepts.map((c) => String(c.iri || c.name)))
  const owns = (owner: string) => mine.has(owner) || mineIris.has(owner)
  const stray = (owner: string) => name === '' && !all.has(owner) && !allIris.has(owner)
  const attributes = data.attributes.filter((a) => owns(a.domain || '') || stray(a.domain || ''))
  const ownedLists = new Set(
    data.attributes
      .filter((a) => (all.has(a.domain || '') || allIris.has(a.domain || '')) && a.codeList)
      .map((a) => a.codeList as string)
  )
  const lists = new Set(attributes.filter((a) => a.codeList).map((a) => a.codeList as string))
  return {
    concepts: data.concepts.filter((c) => mine.has(c.name)),
    attributes,
    relations: data.relations.filter(
      (r) =>
        (owns(r.domain || '') && owns(r.range || '')) ||
        (name === '' && !all.has(r.domain || '') && !all.has(r.range || '') && !allIris.has(r.domain || '') && !allIris.has(r.range || ''))
    ),
    codes: data.codes.filter((c) => lists.has(c.codeList || '') || (name === '' && !ownedLists.has(c.codeList || ''))),
    axioms: data.axioms.filter((d) => owns(d.base || '') || stray(d.base || ''))
  }
}

const subjects = computed(() => {
  const counts = new Map<string, number>()
  for (const concept of everything.value.concepts) {
    counts.set(subjectOf(concept), (counts.get(subjectOf(concept)) || 0) + 1)
  }
  const named = [...counts.keys()].filter(Boolean).sort((a, b) => a.localeCompare(b, 'zh'))
  const list: SubjectTab[] = named.map((name) => ({ name, label: name, count: counts.get(name) || 0 }))
  const loose = scopeTo(everything.value, '')
  if (counts.has('') || loose.attributes.length || loose.relations.length || loose.codes.length || loose.axioms.length) {
    list.push({ name: '', label: UNASSIGNED, count: counts.get('') || 0 })
  }
  return list
})
const subjectNames = computed(() => subjects.value.map((item) => item.name).filter(Boolean))
const snapshot = computed(() => scopeTo(everything.value, subject.value))

const query = ref('')
const llm = ref<LlmConfig | null>(null)
const fresh = ref<string[]>([])
const renaming = ref<RenameState | null>(null)
const pendingSubjectDelete = ref<SubjectDeleteState | null>(null)
const subjectNotice = ref('')
const turtle = ref('')
const versionsOpen = ref(false)
const versions = ref<OntologyVersionInfo[]>([])
const versionsBusy = ref(false)
const versionsNote = ref('')
const versionDiff = ref<OntologyDiffReport | null>(null)
const healthOpen = ref(false)
const health = ref<OntologyHealthReport | null>(null)
const healthBusy = ref(false)
const healthNote = ref('')
const r2rmlOpen = ref(false)
const r2rmlMode = ref<'generate' | 'import'>('generate')
const r2rmlCatalog = ref('')
const r2rmlSchema = ref('')
const r2rmlTables = ref<string[]>([])
const r2rmlTableQuery = ref('')
const r2rmlText = ref('')
const r2rmlConflict = ref('skip')
const r2rmlSubject = ref('')
const r2rmlBusy = ref(false)
const r2rmlNote = ref('')
const r2rmlDiff = ref<Array<Record<string, unknown>>>([])
const r2rmlOut = ref('')
const r2rmlSavedFile = ref('')
const r2rmlFiles = ref<OntologyR2rmlFile[]>([])
const r2rmlDialog = ref<HTMLElement | null>(null)
const openNodes = ref(new Set<string>())

const deleteDialog = ref<HTMLElement | null>(null)
const renameDialog = ref<HTMLElement | null>(null)
const subjectDeleteDialog = ref<HTMLElement | null>(null)
const versionsDialog = ref<HTMLElement | null>(null)
const healthDialog = ref<HTMLElement | null>(null)
const turtleDialog = ref<HTMLElement | null>(null)

const columnsByTable = computed(() => {
  const map: Record<string, string[]> = {}
  for (const t of tables.value) {
    map[qualified(t).toLowerCase()] = (t.columns || []).map((c) => c.name)
  }
  return map
})
const conceptNames = computed(() => snapshot.value.concepts.map((c) => c.name))
const attributeNames = computed(() => snapshot.value.attributes.map((a) => a.name))

const {
  selected,
  form,
  isNew,
  message,
  error,
  saving,
  pendingDelete,
  fields,
  open,
  createKind,
  options,
  columnsFor,
  save,
  removeNamed,
  confirmDelete,
  remove,
  closeEditor
} = useOntologyEditor({
  everything,
  subject,
  snapshot,
  conceptNames,
  columnsByTable,
  fresh
})

const deleteOpen = computed(() => pendingDelete.value != null)
const renameOpen = computed(() => renaming.value != null)
const subjectDeleteOpen = computed(() => pendingSubjectDelete.value != null)
const turtleOpen = computed(() => !!turtle.value)
useFocusTrap(deleteOpen, deleteDialog, () => {
  pendingDelete.value = null
})
useFocusTrap(renameOpen, renameDialog, () => {
  renaming.value = null
})
useFocusTrap(subjectDeleteOpen, subjectDeleteDialog, () => {
  if (!pendingSubjectDelete.value?.busy) {
    pendingSubjectDelete.value = null
  }
})
useFocusTrap(versionsOpen, versionsDialog, () => {
  closeVersions()
})
useFocusTrap(healthOpen, healthDialog, () => {
  healthOpen.value = false
})
useFocusTrap(turtleOpen, turtleDialog, () => {
  turtle.value = ''
})
useFocusTrap(r2rmlOpen, r2rmlDialog, () => {
  r2rmlOpen.value = false
})

const metadataChoices = computed(() => {
  const catalogs = [...new Set(tables.value.map((item) => item.catalog))].sort()
  const schemas = [
    ...new Set(tables.value.filter((item) => !r2rmlCatalog.value || item.catalog === r2rmlCatalog.value).map((item) => item.schema))
  ].sort()
  const scoped = tables.value.filter(
    (item) =>
      (!r2rmlCatalog.value || item.catalog === r2rmlCatalog.value) &&
      (!r2rmlSchema.value || item.schema === r2rmlSchema.value)
  )
  const names = scoped.map((item) => item.table)
  return { catalogs, schemas, names, tables: scoped }
})

const r2rmlTableChoices = computed(() => {
  const query = r2rmlTableQuery.value.trim().toLowerCase()
  const selected = new Set(r2rmlTables.value)
  return metadataChoices.value.tables
    .filter((item) => !query || item.table.toLowerCase().includes(query))
    .map((item) => ({
      name: item.table,
      columns: item.columns?.length || 0,
      checked: selected.has(item.table)
    }))
})

const r2rmlCanGenerate = computed(
  () =>
    !!r2rmlCatalog.value &&
    !!r2rmlSchema.value &&
    (r2rmlMode.value !== 'generate' || (r2rmlTables.value.length > 0 && !!r2rmlSubject.value.trim()))
)

function selectAllR2rmlTables() {
  const names = new Set(r2rmlTables.value)
  for (const item of r2rmlTableChoices.value) {
    names.add(item.name)
  }
  r2rmlTables.value = [...names]
}

function clearR2rmlTables() {
  r2rmlTables.value = []
}

function toggleR2rmlTable(name: string, checked: boolean) {
  if (checked) {
    if (!r2rmlTables.value.includes(name)) {
      r2rmlTables.value = [...r2rmlTables.value, name]
    }
    return
  }
  r2rmlTables.value = r2rmlTables.value.filter((item) => item !== name)
}

function downloadText(fileName: string, text: string) {
  const blob = new Blob([text], { type: 'text/turtle;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  link.click()
  URL.revokeObjectURL(url)
}

async function refreshR2rmlFiles() {
  try {
    r2rmlFiles.value = await listOntologyR2rml()
  } catch {
    r2rmlFiles.value = []
  }
}

async function downloadSavedR2rml(file: OntologyR2rmlFile) {
  try {
    const text = await getOntologyR2rml(file.id)
    downloadText(file.fileName || `${file.id}.ttl`, text)
  } catch (e) {
    r2rmlNote.value = errMessage(e)
  }
}

function downloadCurrentR2rml() {
  if (!r2rmlOut.value) {
    return
  }
  const stamp = r2rmlSavedFile.value || `${r2rmlCatalog.value || 'mapping'}.${r2rmlSchema.value || 'ttl'}.ttl`
  downloadText(stamp.endsWith('.ttl') ? stamp : `${stamp}.ttl`, r2rmlOut.value)
}

function openR2rml(mode: 'generate' | 'import') {
  r2rmlMode.value = mode
  r2rmlOpen.value = true
  r2rmlNote.value = ''
  r2rmlDiff.value = []
  r2rmlOut.value = ''
  r2rmlSavedFile.value = ''
  r2rmlTableQuery.value = ''
  if (!r2rmlCatalog.value && metadataChoices.value.catalogs.length) {
    r2rmlCatalog.value =
      metadataChoices.value.catalogs.find((name) => name.toLowerCase().includes('mysql')) ||
      metadataChoices.value.catalogs[0]!
  }
  if (!r2rmlSchema.value && metadataChoices.value.schemas.length) {
    r2rmlSchema.value = metadataChoices.value.schemas.includes('tsoc')
      ? 'tsoc'
      : metadataChoices.value.schemas[0]!
  }
  r2rmlTables.value = [...metadataChoices.value.names]
  r2rmlSubject.value = subject.value || r2rmlSchema.value || ''
  void refreshR2rmlFiles()
}

watch([r2rmlCatalog, r2rmlSchema], () => {
  if (!r2rmlOpen.value || r2rmlMode.value !== 'generate') {
    return
  }
  if (r2rmlSchema.value && !metadataChoices.value.schemas.includes(r2rmlSchema.value)) {
    r2rmlSchema.value = metadataChoices.value.schemas.includes('tsoc')
      ? 'tsoc'
      : metadataChoices.value.schemas[0] || ''
  }
  r2rmlTables.value = [...metadataChoices.value.names]
  r2rmlTableQuery.value = ''
})

async function runR2rml(dryRun = false) {
  r2rmlBusy.value = true
  r2rmlNote.value = ''
  r2rmlSavedFile.value = ''
  try {
    const result =
      r2rmlMode.value === 'generate'
        ? await generateOntologyR2rml({
            catalog: r2rmlCatalog.value,
            schema: r2rmlSchema.value,
            tables: r2rmlTables.value,
            onConflict: r2rmlConflict.value,
            dryRun,
            subject: r2rmlSubject.value.trim() || undefined
          })
        : await importOntologyR2rml({
            r2rml: r2rmlText.value,
            catalog: r2rmlCatalog.value,
            schema: r2rmlSchema.value,
            onConflict: r2rmlConflict.value
          })
    r2rmlOut.value = result.r2rml || ''
    r2rmlDiff.value = result.diff?.items || []
    r2rmlSavedFile.value = result.savedFile || ''
    r2rmlNote.value = dryRun
      ? '已生成 R2RML（未写入）'
      : result.savedFile
        ? `已写入 TBox，并保存 ${result.savedFile}`
        : '已写入 TBox 并同步向量'
    if (!dryRun) {
      await Promise.all([load(), refreshR2rmlFiles()])
    }
  } catch (e) {
    r2rmlNote.value = errMessage(e)
  } finally {
    r2rmlBusy.value = false
  }
}

async function load() {
  try {
    everything.value = await getOntology()
    error.value = ''
  } catch (e) {
    error.value = errMessage(e)
  }
}


const subjectReady = ref(false)
watch(
  subjects,
  (list) => {
    if (!list.length) {
      return
    }
    const named = list.find((item) => item.name)
    if (!subjectReady.value) {
      subject.value = named?.name ?? list[0]!.name
      subjectReady.value = true
      return
    }
    if (!list.some((item) => item.name === subject.value)) {
      subject.value = named?.name ?? list[0]!.name
    }
  },
  { immediate: true }
)
watch(subject, () => {
  selected.value = null
  subjectNotice.value = ''
})

function groupBy<T>(items: T[] | undefined, key: (item: T) => string): Map<string, T[]> {
  const map = new Map<string, T[]>()
  for (const item of items || []) {
    const k = key(item)
    if (!map.has(k)) {
      map.set(k, [])
    }
    map.get(k)!.push(item)
  }
  return map
}

function toggleNode(key: string) {
  const next = new Set(openNodes.value)
  if (next.has(key)) {
    next.delete(key)
  } else {
    next.add(key)
  }
  openNodes.value = next
}

/** Stardog List 视图：单类面板只列该类元素（类/属性/关系/公理）。 */
const flatPanelTree = computed((): TreeRow[] => {
  const kind = panelKind.value
  if (!kind) {
    return []
  }
  const def = KINDS.find((item) => item.key === kind)
  if (!def) {
    return []
  }
  const s = snapshot.value
  const q = query.value.trim().toLowerCase()
  const hit = (item: OntologyEntity) =>
    !q ||
    item.name.toLowerCase().includes(q) ||
    (item.labelZh || '').toLowerCase().includes(q) ||
    (item.aliases || []).some((a) => a.toLowerCase().includes(q)) ||
    (item.value != null && String(item.value).toLowerCase() === q)
  const list = ((s as Record<string, OntologyEntity[]>)[def.list] || []).filter(hit)
  const rows: TreeRow[] = [
    {
      type: 'section',
      key: `panel-${kind}`,
      depth: 0,
      label: def.label,
      count: list.length,
      add: { kind }
    }
  ]
  for (const item of list) {
    rows.push({
      type: 'item',
      key: `${kind}:${item.name}`,
      depth: 1,
      kind,
      item,
      label: item.labelZh || item.name
    })
  }
  return rows
})

/** 概念下挂属性、关系、公理和子概念，属性下挂码值；挂不上的放进"未归属"。全貌用。 */
const tree = computed(() => {
  if (panelKind.value) {
    return flatPanelTree.value
  }
  const s = snapshot.value
  const q = query.value.trim().toLowerCase()
  const hit = (item: OntologyEntity) =>
    !q ||
    item.name.toLowerCase().includes(q) ||
    (item.labelZh || '').toLowerCase().includes(q) ||
    (item.aliases || []).some((a) => a.toLowerCase().includes(q)) ||
    (item.value != null && String(item.value).toLowerCase() === q)
  const conceptSet = new Set(s.concepts.map((c) => c.name))
  const index = conceptIndex(s.concepts)
  const owner = (key?: string) => conceptName(index, key)
  const attrsOf = groupBy(s.attributes, (a) => owner(a.domain))
  const codesOf = groupBy(s.codes, (c) => c.codeList || '')
  const outOf = groupBy(s.relations, (r) => owner(r.domain))
  const inOf = groupBy(s.relations, (r) => owner(r.range))
  const definedOf = groupBy(s.axioms, (d) => owner(d.base))
  const childrenOf = groupBy(
    s.concepts.filter((c) => c.parent && conceptSet.has(owner(c.parent))),
    (c) => owner(c.parent)
  )
  const codesFor = (attribute: OntologyEntity) => (attribute.codeList ? codesOf.get(attribute.codeList) || [] : [])
  const isOpen = (key: string) => !!q || openNodes.value.has(key)

  const memo = new Map<string, boolean>()
  const conceptHit = (concept: OntologyEntity): boolean => {
    if (!memo.has(concept.name)) {
      memo.set(concept.name, false)
      memo.set(
        concept.name,
        hit(concept) ||
          (attrsOf.get(concept.name) || []).some((a) => hit(a) || codesFor(a).some(hit)) ||
          (outOf.get(concept.name) || []).some(hit) ||
          (definedOf.get(concept.name) || []).some(hit) ||
          (childrenOf.get(concept.name) || []).some(conceptHit)
      )
    }
    return memo.get(concept.name)!
  }

  const rows: TreeRow[] = []
  const visit = (concept: OntologyEntity, depth: number) => {
    if (q && !conceptHit(concept)) {
      return
    }
    const key = `c:${concept.name}`
    const attrs = attrsOf.get(concept.name) || []
    const relations = [
      ...(outOf.get(concept.name) || []).map((r) => ({ r, out: true })),
      ...(inOf.get(concept.name) || []).filter((r) => owner(r.domain) !== concept.name).map((r) => ({ r, out: false }))
    ]
    const defined = definedOf.get(concept.name) || []
    const children = childrenOf.get(concept.name) || []
    rows.push({ type: 'item', kind: 'concept', key, depth, item: concept, toggle: true, open: isOpen(key) })
    if (!isOpen(key)) {
      return
    }
    const all = !q || hit(concept)
    const shownAttrs = all ? attrs : attrs.filter((a) => hit(a) || codesFor(a).some(hit))
    if (!q || shownAttrs.length) {
      rows.push({
        type: 'section',
        key: `${key}:attrs`,
        depth: depth + 1,
        label: '属性',
        count: attrs.length,
        add: { kind: 'attribute', preset: { domain: concept.name } }
      })
    }
    for (const attribute of shownAttrs) {
      const codes = codesFor(attribute)
      const akey = `a:${attribute.name}`
      const aOpen = codes.length > 0 && (openNodes.value.has(akey) || (!!q && codes.some(hit) && !hit(attribute)))
      rows.push({
        type: 'item',
        kind: 'attribute',
        key: akey,
        depth: depth + 2,
        item: attribute,
        toggle: codes.length > 0,
        open: aOpen,
        count: codes.length,
        add: attribute.codeList ? { kind: 'code', preset: { codeList: attribute.codeList } } : null
      })
      if (aOpen) {
        const shownCodes = all || hit(attribute) ? codes : codes.filter(hit)
        for (const code of shownCodes) {
          rows.push({ type: 'item', kind: 'code', key: `k:${code.name}`, depth: depth + 3, item: code })
        }
      }
    }
    const shownRelations = all ? relations : relations.filter(({ r }) => hit(r))
    if (!q || shownRelations.length) {
      rows.push({
        type: 'section',
        key: `${key}:rels`,
        depth: depth + 1,
        label: '关系',
        count: relations.length,
        add: { kind: 'relation', preset: { domain: concept.name } }
      })
    }
    for (const { r, out } of shownRelations) {
      rows.push({ type: 'item', kind: 'relation', key: `r:${concept.name}:${r.name}`, depth: depth + 2, item: r, out })
    }
    const shownDefined = all ? defined : defined.filter(hit)
    if (shownDefined.length) {
      rows.push({
        type: 'section',
        key: `${key}:defs`,
        depth: depth + 1,
        label: '公理',
        count: defined.length,
        add: { kind: 'defined', preset: { base: concept.name } }
      })
      for (const item of shownDefined) {
        rows.push({ type: 'item', kind: 'defined', key: `d:${item.name}`, depth: depth + 2, item })
      }
    }
    if (children.length) {
      rows.push({
        type: 'section',
        key: `${key}:kids`,
        depth: depth + 1,
        label: '子概念',
        count: children.length,
        add: { kind: 'concept', preset: { parent: concept.name } }
      })
      for (const child of children) {
        visit(child, depth + 2)
      }
    }
  }
  s.concepts.filter((c) => !c.parent || !conceptSet.has(owner(c.parent))).forEach((c) => visit(c, 0))

  const ownedLists = new Set(
    s.attributes.filter((a) => conceptSet.has(owner(a.domain)) && a.codeList).map((a) => a.codeList as string)
  )
  const orphans: Array<{ kind: KindKey; item: OntologyEntity; out?: boolean }> = [
    ...s.attributes.filter((a) => !conceptSet.has(owner(a.domain))).map((item) => ({ kind: 'attribute' as const, item })),
    ...s.relations
      .filter((r) => !conceptSet.has(owner(r.domain)) && !conceptSet.has(owner(r.range)))
      .map((item) => ({ kind: 'relation' as const, item, out: true })),
    ...s.codes.filter((c) => !ownedLists.has(c.codeList || '')).map((item) => ({ kind: 'code' as const, item })),
    ...s.axioms.filter((d) => !conceptSet.has(owner(d.base))).map((item) => ({ kind: 'defined' as const, item }))
  ].filter(({ item }) => hit(item))
  if (orphans.length) {
    rows.push({
      type: 'section',
      key: 'orphans',
      depth: 0,
      label: '未归属（所属概念已不存在）',
      count: orphans.length,
      warn: true
    })
    for (const { kind, item, out } of orphans) {
      rows.push({ type: 'item', kind, key: `o:${kind}:${item.name}`, depth: 1, item, out })
    }
  }
  return rows
})

const KIND_TAG: Record<string, string> = {
  concept: '类',
  attribute: '属性',
  code: '枚举',
  relation: '关系',
  defined: '公理'
}

function rowSub(row: TreeRow) {
  const item = row.item
  if (!item) {
    return ''
  }
  switch (row.kind) {
    case 'concept':
      return item.table || '未映射表'
    case 'attribute':
      return [item.column || '未映射列', item.datatype, item.identifier ? '主键' : ''].filter(Boolean).join('  ')
    case 'code':
      return `取值 ${item.value}`
    case 'relation': {
      const other = row.out ? item.range : item.domain
      const label = findConcept(snapshot.value.concepts, other)?.labelZh || other || '?'
      const join = item.joinFrom && item.joinTo ? `  ${item.joinFrom} = ${item.joinTo}` : ''
      return `${row.out ? '→' : '←'} ${label}${join}`
    }
    default:
      return (
        (item.conditions || []).map((c) => `${c.attribute} ${c.operator} ${c.value}`).join(' 且 ') ||
        item.definitionText ||
        ''
      )
  }
}

function openRow(row: TreeRow) {
  const kind = KINDS.find((k) => k.key === row.kind)
  if (kind && row.item) {
    open(kind, row.item)
  }
}

/** 选中实体时把它在树里的上级都展开。 */
function revealInTree(kindKey: string, item: OntologyEntity) {
  const s = snapshot.value
  const next = new Set(openNodes.value)
  const addConcept = (name?: string) => {
    let current = findConcept(s.concepts, name)
    const seen = new Set<string>()
    while (current && !seen.has(current.name)) {
      seen.add(current.name)
      next.add(`c:${current.name}`)
      current = findConcept(s.concepts, current.parent)
    }
  }
  if (kindKey === 'concept') {
    addConcept(item.parent)
  } else if (kindKey === 'attribute') {
    addConcept(item.domain)
  } else if (kindKey === 'relation') {
    addConcept(item.domain)
  } else if (kindKey === 'defined') {
    addConcept(item.base)
  } else if (kindKey === 'code') {
    const owner = s.attributes.find((a) => a.codeList && a.codeList === item.codeList)
    if (owner) {
      addConcept(owner.domain)
      next.add(`a:${owner.name}`)
    }
  }
  openNodes.value = next
}

watch(llmRevision, refreshLlm)
onActivated(async () => {
  await Promise.all([load(), loadSources(), refreshLlm()])
})

async function refreshLlm() {
  try {
    llm.value = await llmConfig()
  } catch {
    llm.value = null
  }
}

async function loadSources() {
  try {
    const [catalogList, metadata] = await Promise.all([listCatalogs(), listMetadata()])
    catalogs.value = catalogList
    tables.value = metadata
  } catch {
    tables.value = []
  }
}

function onPick(target: { kind: string; name: string }) {
  const kind = KINDS.find((item) => item.key === target.kind)
  const entity = kind && (snapshot.value[kind.list] as OntologyEntity[]).find((item) => item.name === target.name)
  if (kind && entity) {
    open(kind, entity)
  }
}

watch(selected, () => {
  if (selected.value && !isNew.value) {
    const kind = KINDS.find((item) => item.key === selected.value!.kind)
    const entity = kind && (snapshot.value[kind.list] as OntologyEntity[]).find((item) => item.name === form.name)
    if (kind && entity) {
      revealInTree(kind.key, entity)
    }
  }
})

function openRename() {
  renaming.value = { from: subject.value, to: subject.value, error: '' }
}

async function confirmRename() {
  if (!renaming.value) {
    return
  }
  const { from, to } = renaming.value
  const target = to.trim()
  if (!target || target === from) {
    renaming.value = null
    return
  }
  try {
    everything.value = await renameSubject(from, target)
    subject.value = target
    renaming.value = null
  } catch (e) {
    if (renaming.value) {
      renaming.value.error = errMessage(e)
    }
  }
}

function subjectDeleteSummary(counts: SubjectDeleteCounts): string {
  return `将删除 ${counts.concepts} 个类、${counts.attributes} 个属性、${counts.codes} 个码值、${counts.relations} 条关系、${counts.defined} 条公理。`
}

function openDeleteSubject(item: SubjectTab) {
  const scoped = scopeTo(everything.value, item.name)
  subject.value = item.name
  pendingSubjectDelete.value = {
    name: item.name,
    label: item.label,
    counts: {
      concepts: scoped.concepts.length,
      attributes: scoped.attributes.length,
      codes: scoped.codes.length,
      relations: scoped.relations.length,
      defined: scoped.axioms.length
    },
    error: '',
    busy: false
  }
}

async function confirmDeleteSubject() {
  if (!pendingSubjectDelete.value || pendingSubjectDelete.value.busy) {
    return
  }
  const { name, label } = pendingSubjectDelete.value
  pendingSubjectDelete.value.busy = true
  pendingSubjectDelete.value.error = ''
  try {
    everything.value = await deleteSubject(name)
    pendingSubjectDelete.value = null
    selected.value = null
    error.value = ''
    await nextTick()
    subjectNotice.value = `已删除主题域 ${label}`
  } catch (e) {
    if (pendingSubjectDelete.value) {
      pendingSubjectDelete.value.busy = false
      pendingSubjectDelete.value.error = errMessage(e)
    }
  }
}

async function showTurtle() {
  try {
    turtle.value = await getOntologyTurtle()
  } catch (e) {
    error.value = errMessage(e)
  }
}

async function openVersions() {
  versionsOpen.value = true
  versionsNote.value = ''
  versionDiff.value = null
  await refreshVersions()
}

function closeVersions() {
  versionsOpen.value = false
  versionDiff.value = null
}

async function openHealth() {
  healthOpen.value = true
  healthNote.value = ''
  healthBusy.value = true
  try {
    health.value = await getOntologyHealth()
  } catch (e) {
    health.value = null
    healthNote.value = errMessage(e)
  } finally {
    healthBusy.value = false
  }
}

async function refreshVersions() {
  versionsBusy.value = true
  try {
    versions.value = await listOntologyVersions()
  } catch (e) {
    error.value = errMessage(e)
  } finally {
    versionsBusy.value = false
  }
}

async function showVersionDiff(id: string) {
  versionsBusy.value = true
  versionsNote.value = ''
  try {
    versionDiff.value = await getOntologyVersionDiff(id)
    versionsNote.value = `对比 ${id} → 当前`
  } catch (e) {
    versionDiff.value = null
    versionsNote.value = errMessage(e)
  } finally {
    versionsBusy.value = false
  }
}

async function snapshotVersion() {
  versionsBusy.value = true
  versionsNote.value = ''
  try {
    const created = await createOntologyVersion('manual')
    versionsNote.value = `已保存 ${created.id}`
    await refreshVersions()
  } catch (e) {
    versionsNote.value = errMessage(e)
  } finally {
    versionsBusy.value = false
  }
}

async function restoreVersion(id: string) {
  if (!window.confirm(`确认回滚到版本 ${id}？当前本体将被覆盖。`)) {
    return
  }
  versionsBusy.value = true
  versionsNote.value = ''
  try {
    everything.value = await restoreOntologyVersion(id)
    versionsNote.value = `已回滚到 ${id}`
    await refreshVersions()
  } catch (e) {
    versionsNote.value = errMessage(e)
  } finally {
    versionsBusy.value = false
  }
}

function downloadTurtle() {
  const url = URL.createObjectURL(new Blob([turtle.value], { type: 'text/turtle' }))
  const link = document.createElement('a')
  link.href = url
  link.download = 'ontology.ttl'
  link.click()
  URL.revokeObjectURL(url)
}

function ensureConditions() {
  if (!form.conditions) {
    form.conditions = []
  }
  return form.conditions
}
</script>

<template>
  <section class="onto" aria-labelledby="onto-title">
    <header class="module-head">
      <h1 id="onto-title">{{ panelTitle }}</h1>
      <div class="head-side">
        <span class="head-note">
          <template v-if="subjects.length">{{ subject || UNASSIGNED }}：</template>
          概念 {{ snapshot.concepts.length }}，属性 {{ snapshot.attributes.length }}，码值 {{ snapshot.codes.length }}，关系 {{ snapshot.relations.length }}
        </span>
        <button type="button" @click="openHealth">健康检查</button>
        <button type="button" @click="openVersions">版本</button>
        <button type="button" @click="showTurtle">导出 Turtle</button>
        <button type="button" @click="openR2rml('generate')">从元数据生成</button>
        <button type="button" @click="openR2rml('import')">导入 R2RML</button>
        <button v-if="llm && (!llm.configured || !llm.apiKeySet)" type="button" @click="openLlmSettings">配置大模型</button>
        <button
          v-else-if="panel === 'overview'"
          class="primary"
          type="button"
          title="请按类/属性/关系/公理建模"
          @click="createKind(panelKind || 'concept')"
        >
          新建类
        </button>
        <button
          v-else
          class="primary"
          type="button"
          @click="createKind(panelKind || 'concept')"
        >
          新建{{ panelTitle }}
        </button>
      </div>
    </header>

    <nav v-if="subjects.length || subjectNotice" class="subjects" aria-label="主题域">
      <span v-if="subjects.length" class="subjects-title">主题域</span>
      <div
        v-for="item in subjects"
        :key="item.name"
        class="subject-tab"
        :class="{ on: item.name === subject }"
      >
        <button
          type="button"
          class="subject-pick"
          :aria-pressed="item.name === subject"
          @click="subject = item.name"
        >{{ item.label }} <em>{{ item.count }}</em></button>
        <button
          class="icon sm danger ghost subject-delete"
          type="button"
          :title="`删除主题域 ${item.label}`"
          :aria-label="`删除主题域 ${item.label}`"
          @click="openDeleteSubject(item)"
        >✕</button>
      </div>
      <button v-if="subjects.length" class="link" type="button" @click="openRename">{{ subject ? '重命名' : '归入主题域' }}</button>
      <span v-if="subjectNotice" class="ok">{{ subjectNotice }}</span>
      <span v-else-if="subjects.length" class="subjects-note">只有同一主题域里的概念能建立关系、共用码值和公理</span>
    </nav>

    <div class="onto-body" :class="{ editing: !!selected }">
    <aside class="list">
      <div class="list-top">
        <input v-model="query" type="search" placeholder="搜索名称、中文名、别名或码值" />
        <div class="list-actions">
          <button type="button" @click="createKind('concept')">＋ 概念</button>
          <button type="button" @click="createKind('defined')">＋ 公理</button>
        </div>
      </div>
      <p v-if="error && !selected" class="err pad">{{ error }}</p>
      <p v-if="!tree.length" class="hint pad">{{
        query
          ? '没有匹配的实体'
          : subjects.length
            ? '这个主题域还是空的，请新建类/属性/关系/公理'
            : '本体还是空的，请在「类」中新建'
      }}</p>
      <div class="tree">
        <div
          v-for="row in tree"
          :key="row.key"
          class="tree-row"
          :class="[row.type, row.kind, { active: row.type === 'item' && selected && !isNew && form.name === row.item?.name, warn: row.warn }]"
          :style="{ paddingLeft: `${6 + row.depth * 14}px` }"
        >
          <template v-if="row.type === 'section'">
            <span class="caret-gap" />
            <span class="section-label">{{ row.label }} <em>{{ row.count }}</em></span>
            <button
              v-if="row.add"
              class="icon sm"
              type="button"
              :title="`新建${KIND_TAG[row.add.kind]}`"
              @click="createKind(row.add.kind, row.add.preset)"
            >＋</button>
          </template>
          <template v-else>
            <button
              v-if="row.toggle"
              class="caret"
              type="button"
              :aria-expanded="row.open"
              :title="row.open ? '收起' : '展开'"
              @click="toggleNode(row.key)"
            >{{ row.open ? '▾' : '▸' }}</button>
            <span v-else class="caret-gap" />
            <button class="node-btn" type="button" @click="openRow(row)">
              <span class="node-line">
                <i class="tag" :class="row.kind">{{ row.kind ? KIND_TAG[row.kind] : '' }}</i>
                <span class="node-label">{{ row.kind === 'code' ? (row.item?.labelZh || row.item?.value) : (row.item?.labelZh || row.item?.name) }}</span>
                <em v-if="row.item?.certified" class="certified" title="已审定">审</em>
                <em v-if="row.count" class="count">{{ row.count }}</em>
              </span>
              <small>{{ rowSub(row) }}</small>
            </button>
            <button
              v-if="row.add"
              class="icon sm ghost"
              type="button"
              :title="`新建${KIND_TAG[row.add.kind]}`"
              @click="createKind(row.add.kind, row.add.preset)"
            >＋</button>
            <button v-if="row.item" class="icon sm danger ghost" type="button" title="删除" @click="removeNamed(row.item.name)">✕</button>
          </template>
        </div>
      </div>
    </aside>

    <div class="canvas">
      <OntologyGraph
        v-if="panel === 'overview'"
        :snapshot="snapshot"
        :fresh="fresh"
        :active="selected && !isNew ? form.name : ''"
        @pick="onPick"
      />
      <p v-else class="hint pad">List 视图（对齐 Stardog Designer）。全貌画布请切到「全貌」子菜单。</p>
      <div v-if="!snapshot.concepts.length && panel === 'overview'" class="guide">
        <h2>按 Stardog Designer 建模</h2>
        <ol>
          <li>
            <b>类</b>
            <span>在「类」子菜单新建业务类，并映射物理表与主键列。</span>
          </li>
          <li>
            <b>属性 / 关系</b>
            <span>DatatypeProperty 与 ObjectProperty；关系两端填 join 列。</span>
          </li>
          <li>
            <b>公理</b>
            <span>子类、等价限制、属性特性等；问数检索改为嵌入对齐 label/comment。</span>
          </li>
        </ol>
        <p class="hint">按类、属性、关系、公理建模。</p>
        <button class="primary" type="button" @click="createKind('concept')">新建类</button>
      </div>
      <div v-if="fresh.length" class="draft-note">
        最近写入 {{ fresh.length }} 个实体。
        <button class="link" type="button" @click="fresh = []">知道了</button>
      </div>
    </div>
    <form v-if="selected" class="entity" @submit.prevent="save">
        <h3>{{ isNew ? `新建${selected.label}` : `${selected.label}：${form.labelZh || form.name}` }}</h3>
        <template v-for="field in fields" :key="field.key">
          <label v-if="field.type === 'text'">
            {{ field.label }}
            <input v-model="form[field.key]" :disabled="field.key === 'name' && !isNew" :required="field.key === 'name'" />
          </label>
          <label v-else-if="field.type === 'list'">
            {{ field.label }}
            <input v-model="form.aliasText" />
          </label>
          <label v-else-if="field.type === 'textarea'">
            {{ field.label }}
            <textarea v-model="form[field.key]" rows="3" />
          </label>
          <label v-else-if="field.type === 'select'">
            {{ field.label }}
            <select v-model="form[field.key]">
              <option v-if="field.options !== 'datatypes'" value="">（无）</option>
              <option v-for="opt in options(field)" :key="opt" :value="opt">{{ opt }}</option>
            </select>
          </label>
          <label v-else-if="field.type === 'subject'">
            {{ field.label }}
            <input v-model="form[field.key]" list="onto-subjects" placeholder="例如 安全日志；留空为未分主题域" />
          </label>
          <label v-else-if="field.type === 'table'">
            {{ field.label }}
            <input v-model="form[field.key]" list="onto-tables" placeholder="例如 ck81.pangu.alert" />
          </label>
          <label v-else-if="field.type === 'column'">
            {{ field.label }}
            <input v-model="form[field.key]" :list="`cols-${field.key}`" />
            <datalist :id="`cols-${field.key}`">
              <option v-for="col in columnsFor(field)" :key="col" :value="col" />
            </datalist>
          </label>
          <label v-else-if="field.type === 'check'" class="check">
            <input v-model="form[field.key]" type="checkbox" />
            {{ field.label }}
          </label>
          <div v-else-if="field.type === 'conditions'" class="conditions">
            <span class="cond-label">{{ field.label }}</span>
            <div v-for="(cond, cidx) in ensureConditions()" :key="cidx" class="cond">
              <select v-model="cond.attribute">
                <option v-for="name in attributeNames" :key="name" :value="name">{{ name }}</option>
              </select>
              <select v-model="cond.operator">
                <option v-for="op in OPERATORS" :key="op" :value="op">{{ op }}</option>
              </select>
              <input v-model="cond.value" placeholder="值" />
              <button class="icon sm" type="button" title="删除条件" @click="ensureConditions().splice(cidx, 1)">✕</button>
            </div>
            <button class="link" type="button" @click="ensureConditions().push({ attribute: attributeNames[0] || '', operator: '>=', value: '' })">＋ 添加条件</button>
          </div>
        </template>
        <label>
          说明
          <textarea v-model="form.comment" rows="2" />
        </label>
        <p v-if="message" class="ok">{{ message }}</p>
        <p v-if="error" class="err">{{ error }}</p>
        <div class="actions">
          <button v-if="!isNew" class="danger" type="button" @click="remove">删除</button>
          <button type="button" @click="closeEditor">关闭</button>
          <button class="primary" type="submit" :disabled="saving">{{ saving ? '保存中…' : '保存' }}</button>
        </div>
    </form>
    <datalist id="onto-subjects">
      <option v-for="name in subjectNames" :key="name" :value="name" />
    </datalist>
    <datalist id="onto-tables">
      <option v-for="t in tables" :key="qualified(t)" :value="qualified(t)" />
    </datalist>
    </div>

    <div v-if="pendingDelete" class="mask" @click.self="pendingDelete = null">
      <div
        ref="deleteDialog"
        class="dialog confirm"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby="delete-title"
      >
        <h3 id="delete-title">删除 {{ pendingDelete.name }}？</h3>
        <p v-if="pendingDelete.note">{{ pendingDelete.note }}</p>
        <div class="actions">
          <button type="button" @click="pendingDelete = null">取消</button>
          <button class="danger" type="button" @click="confirmDelete">删除</button>
        </div>
      </div>
    </div>

    <div v-if="renaming" class="mask" @click.self="renaming = null">
      <form
        ref="renameDialog"
        class="dialog confirm"
        role="dialog"
        aria-modal="true"
        aria-labelledby="rename-title"
        @submit.prevent="confirmRename"
      >
        <h3 id="rename-title">{{ renaming.from ? '重命名主题域' : '归入主题域' }}</h3>
        <label>
          新名字
          <input v-model="renaming.to" required />
        </label>
        <p class="hint">{{ renaming.from ? '填成另一个已有主题域的名字，两个主题域会合并。' : '未分主题域里的类会全部归入这个名字。' }}</p>
        <p v-if="renaming.error" class="err">{{ renaming.error }}</p>
        <div class="actions">
          <button type="button" @click="renaming = null">取消</button>
          <button class="primary" type="submit">保存</button>
        </div>
      </form>
    </div>

    <div
      v-if="pendingSubjectDelete"
      class="mask"
      @click.self="!pendingSubjectDelete.busy && (pendingSubjectDelete = null)"
    >
      <div
        ref="subjectDeleteDialog"
        class="dialog confirm"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby="subject-delete-title"
      >
        <h3 id="subject-delete-title">删除主题域 {{ pendingSubjectDelete.label }}？</h3>
        <p>{{ subjectDeleteSummary(pendingSubjectDelete.counts) }}删除后不可恢复。</p>
        <p v-if="pendingSubjectDelete.error" class="err">{{ pendingSubjectDelete.error }}</p>
        <div class="actions">
          <button type="button" :disabled="pendingSubjectDelete.busy" @click="pendingSubjectDelete = null">取消</button>
          <button class="danger" type="button" :disabled="pendingSubjectDelete.busy" @click="confirmDeleteSubject">
            {{ pendingSubjectDelete.busy ? '删除中…' : '删除' }}
          </button>
        </div>
      </div>
    </div>


    <div v-if="r2rmlOpen" class="mask" @click.self="r2rmlOpen = false">
      <div
        ref="r2rmlDialog"
        class="dialog preview"
        role="dialog"
        aria-modal="true"
        aria-labelledby="r2rml-title"
      >
        <h3 id="r2rml-title">{{ r2rmlMode === 'generate' ? '从元数据生成 OWL TBox' : '导入 R2RML' }}</h3>
        <p class="hint">直接映射或上传的 R2RML 推出类、属性、同名/同义列关系、码值和公理。写入成功后会保存 R2RML 文件。公理来自标志列、布尔/tinyint 列，以及 type/status/code 这类低基数列。</p>
        <div class="pair">
          <label>
            catalog
            <select v-model="r2rmlCatalog">
              <option value="">请选择</option>
              <option v-for="item in metadataChoices.catalogs" :key="item" :value="item">{{ item }}</option>
            </select>
          </label>
          <label>
            schema
            <select v-model="r2rmlSchema">
              <option value="">请选择</option>
              <option v-for="item in metadataChoices.schemas" :key="item" :value="item">{{ item }}</option>
            </select>
          </label>
        </div>
        <label v-if="r2rmlMode === 'generate'">
          主题域
          <input v-model="r2rmlSubject" list="onto-subjects" placeholder="例如 安全日志" required />
        </label>
        <div v-if="r2rmlMode === 'generate'" class="table-pick">
          <div class="table-pick-head">
            <strong>选择表</strong>
            <span>已选 {{ r2rmlTables.length }} / {{ metadataChoices.names.length }}</span>
          </div>
          <div class="table-pick-tools">
            <input v-model="r2rmlTableQuery" type="search" placeholder="搜索表名" />
            <button type="button" @click="selectAllR2rmlTables">全选当前</button>
            <button type="button" @click="clearR2rmlTables">清空</button>
          </div>
          <div v-if="!r2rmlCatalog || !r2rmlSchema" class="hint pad">先选 catalog 和 schema。</div>
          <div v-else-if="!metadataChoices.names.length" class="hint pad">这个 schema 还没有已采集的表。</div>
          <div v-else-if="!r2rmlTableChoices.length" class="hint pad">没有匹配「{{ r2rmlTableQuery }}」的表。</div>
          <ul v-else class="table-pick-list">
            <li v-for="item in r2rmlTableChoices" :key="item.name">
              <label>
                <input
                  type="checkbox"
                  :checked="item.checked"
                  @change="toggleR2rmlTable(item.name, ($event.target as HTMLInputElement).checked)"
                />
                <span>{{ item.name }}</span>
                <small>{{ item.columns }} 列</small>
              </label>
            </li>
          </ul>
        </div>
        <label v-else>
          R2RML（Turtle）
          <textarea v-model="r2rmlText" rows="10" placeholder="粘贴 R2RML，或选择文件"></textarea>
          <input
            type="file"
            accept=".ttl,.r2rml,.txt"
            @change="
              async (event) => {
                const file = (event.target as HTMLInputElement).files?.[0]
                if (file) r2rmlText = await file.text()
              }
            "
          />
        </label>
        <label>
          冲突策略
          <select v-model="r2rmlConflict">
            <option value="skip">skip</option>
            <option value="overwrite">overwrite</option>
            <option value="fail">fail</option>
          </select>
        </label>
        <p v-if="r2rmlNote" class="hint">{{ r2rmlNote }}</p>
        <ul v-if="r2rmlDiff.length" class="health-list">
          <li v-for="(item, index) in r2rmlDiff" :key="index">
            {{ item.op }} {{ item.table || '' }} {{ item.iri || '' }} {{ item.reason || '' }}
          </li>
        </ul>
        <div v-if="r2rmlOut" class="r2rml-out">
          <div class="table-pick-head">
            <strong>R2RML</strong>
            <button type="button" @click="downloadCurrentR2rml">下载当前结果</button>
          </div>
          <pre class="turtle">{{ r2rmlOut }}</pre>
        </div>
        <div v-if="r2rmlFiles.length" class="r2rml-saved">
          <div class="table-pick-head">
            <strong>已保存的 R2RML</strong>
            <span>{{ r2rmlFiles.length }} 个文件</span>
          </div>
          <ul class="table-pick-list saved">
            <li v-for="file in r2rmlFiles" :key="file.id">
              <span>{{ file.fileName }}</span>
              <button type="button" @click="downloadSavedR2rml(file)">下载</button>
            </li>
          </ul>
        </div>
        <div class="actions">
          <button type="button" @click="r2rmlOpen = false">关闭</button>
          <button
            v-if="r2rmlMode === 'generate'"
            type="button"
            :disabled="r2rmlBusy || !r2rmlCanGenerate"
            @click="runR2rml(true)"
          >
            仅生成 R2RML
          </button>
          <button
            class="primary"
            type="button"
            :disabled="r2rmlBusy || (r2rmlMode === 'generate' ? !r2rmlCanGenerate : !r2rmlText.trim())"
            @click="runR2rml(false)"
          >
            {{ r2rmlMode === 'generate' ? '生成并写入' : '导入并写入' }}
          </button>
        </div>
      </div>
    </div>

    <div v-if="healthOpen" class="mask" @click.self="healthOpen = false">
      <div
        ref="healthDialog"
        class="dialog preview health-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="health-title"
      >
        <h3 id="health-title">本体健康检查</h3>
        <p class="hint">对照元数据检查映射缺口、未审定口径与孤儿实体，便于问数前收口。</p>
        <p v-if="healthNote" class="head-note">{{ healthNote }}</p>
        <div class="actions" style="margin-bottom: 10px">
          <button type="button" :disabled="healthBusy" @click="openHealth">重新检查</button>
          <button class="primary" type="button" @click="healthOpen = false">关闭</button>
        </div>
        <template v-if="health">
          <p class="health-score">
            得分 <strong>{{ health.score }}</strong>
            · 错误 {{ health.summary.errors ?? 0 }}
            · 警告 {{ health.summary.warnings ?? 0 }}
            · 提示 {{ health.summary.infos ?? 0 }}
          </p>
          <ul class="health-list">
            <li v-if="!health.issues.length" class="hint">未发现问题</li>
            <li
              v-for="(item, index) in health.issues"
              :key="`${item.code}-${item.entity}-${index}`"
              class="health-row"
              :data-severity="item.severity"
            >
              <span class="sev">{{ item.severity }}</span>
              <div>
                <strong>{{ item.kind }}/{{ item.entity }}</strong>
                <span>{{ item.message }}</span>
                <span v-if="item.hint" class="hint">{{ item.hint }}</span>
              </div>
            </li>
          </ul>
          <p v-if="health.unmappedTablesSample?.length" class="hint">
            未映射表示例：{{ health.unmappedTablesSample.slice(0, 8).join('、') }}
            <template v-if="health.unmappedTablesSample.length > 8">…</template>
          </p>
        </template>
      </div>
    </div>

    <div v-if="versionsOpen" class="mask" @click.self="closeVersions">
      <div
        ref="versionsDialog"
        class="dialog preview"
        role="dialog"
        aria-modal="true"
        aria-labelledby="versions-title"
      >
        <h3 id="versions-title">本体版本</h3>
        <p class="hint">写入前会自动打 checkpoint；也可手动快照、对比变更或回滚。</p>
        <p v-if="versionsNote" class="head-note">{{ versionsNote }}</p>
        <div class="actions" style="margin-bottom: 10px">
          <button type="button" :disabled="versionsBusy" @click="snapshotVersion">保存快照</button>
          <button type="button" :disabled="versionsBusy" @click="refreshVersions">刷新</button>
          <button class="primary" type="button" @click="closeVersions">关闭</button>
        </div>
        <ul class="version-list">
          <li v-if="!versions.length" class="hint">暂无版本</li>
          <li v-for="item in versions" :key="item.id" class="version-row">
            <div>
              <strong>{{ item.id }}</strong>
              <span class="hint">
                {{ item.note || '' }} · 概念 {{ item.concepts ?? 0 }} / 属性 {{ item.attributes ?? 0 }} / 公理 {{ item.axioms ?? 0 }}
              </span>
            </div>
            <div class="version-actions">
              <button type="button" :disabled="versionsBusy" @click="showVersionDiff(item.id)">对比</button>
              <button type="button" :disabled="versionsBusy" @click="restoreVersion(item.id)">回滚</button>
            </div>
          </li>
        </ul>
        <div v-if="versionDiff" class="diff-panel">
          <p class="hint">
            {{ versionDiff.base }} → {{ versionDiff.head }}：
            新增 {{ versionDiff.counts.added ?? 0 }} /
            删除 {{ versionDiff.counts.removed ?? 0 }} /
            变更 {{ versionDiff.counts.changed ?? 0 }}
          </p>
          <ul class="health-list">
            <li v-if="!versionDiff.changes.length" class="hint">无差异</li>
            <li
              v-for="(change, index) in versionDiff.changes"
              :key="`${change.op}-${change.kind}-${change.name}-${index}`"
              class="health-row"
              :data-op="change.op"
            >
              <span class="sev">{{ change.op }}</span>
              <div>
                <strong>{{ change.kind }}/{{ change.name }}</strong>
                <span v-for="(field, fi) in change.fields || []" :key="fi" class="hint">{{ field }}</span>
              </div>
            </li>
          </ul>
        </div>
      </div>
    </div>

    <div v-if="turtle" class="mask" @click.self="turtle = ''">
      <div
        ref="turtleDialog"
        class="dialog preview"
        role="dialog"
        aria-modal="true"
        aria-labelledby="turtle-title"
      >
        <h3 id="turtle-title">本体 Turtle</h3>
        <pre>{{ turtle }}</pre>
        <div class="actions">
          <button type="button" @click="downloadTurtle">下载 .ttl</button>
          <button class="primary" type="button" @click="turtle = ''">关闭</button>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.onto {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

.version-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 50vh;
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.version-actions {
  display: flex;
  gap: 6px;
  flex-shrink: 0;
}

.health-dialog {
  max-width: 720px;
}

.health-score {
  margin: 0 0 10px;
}

.health-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 45vh;
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.health-row {
  display: grid;
  grid-template-columns: 64px 1fr;
  gap: 8px;
  align-items: start;
  padding: 8px 10px;
  border: 1px solid var(--line, #ddd);
  border-radius: 6px;
}

.health-row .sev {
  font-size: 12px;
  text-transform: uppercase;
  letter-spacing: 0.02em;
}

.health-row[data-severity='error'] .sev,
.health-row[data-op='removed'] .sev {
  color: #b42318;
}

.health-row[data-severity='warn'] .sev,
.health-row[data-op='changed'] .sev {
  color: #b54708;
}

.health-row[data-severity='info'] .sev,
.health-row[data-op='added'] .sev {
  color: #175cd3;
}

.health-row div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.diff-panel {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--line, #ddd);
}

.version-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: 8px;
}

.version-row .hint {
  display: block;
  margin-top: 2px;
}

.onto-body {
  display: grid;
  grid-template-columns: 300px 1fr;
  flex: 1;
  min-height: 0;
}

.onto-body.editing {
  grid-template-columns: 280px 1fr 360px;
}

.subjects {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  padding: 8px 12px;
  border-bottom: 1px solid var(--line);
}

.subjects-title {
  margin-right: 4px;
  color: var(--muted);
  font-size: 12px;
}

.subject-tab {
  display: inline-flex;
  align-items: center;
  gap: 1px;
  padding: 1px 3px 1px 2px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--panel-2);
}

.subject-tab.on {
  border-color: var(--accent);
  background: var(--panel-2);
}

.subject-pick {
  padding: 2px 8px;
  border: 0;
  background: transparent;
  font-size: 13px;
}

.subject-tab.on .subject-pick {
  font-weight: 650;
}

.subject-pick em {
  font-style: normal;
  font-weight: 400;
  color: var(--muted);
  font-size: 11px;
}

.subject-delete {
  opacity: 0.4;
}

.subject-tab:hover .subject-delete,
.subject-tab.on .subject-delete,
.subject-delete:focus-visible {
  opacity: 1;
}

.subjects-note {
  margin-left: auto;
  color: var(--muted);
  font-size: 12px;
}

.canvas {
  position: relative;
  min-width: 0;
  min-height: 0;
}

.guide {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  justify-content: center;
  gap: 16px;
  max-width: 460px;
  margin: 0 auto;
  padding: 24px;
  pointer-events: none;
}

.guide h2 {
  margin: 0;
  font-size: 22px;
  font-weight: 650;
}

.guide ol {
  margin: 0;
  padding: 0 0 0 18px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.guide li {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.guide span {
  color: var(--muted);
  font-size: 13px;
}

.guide button {
  pointer-events: auto;
}

.draft-note {
  position: absolute;
  top: 52px;
  left: 12px;
  right: 12px;
  width: fit-content;
  max-width: calc(100% - 24px);
  padding: 8px 12px;
  border: 1px solid var(--warn);
  border-radius: 8px;
  background: var(--panel);
  font-size: 13px;
}

.list {
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: auto;
  border-right: 1px solid var(--line);
  padding-bottom: 16px;
}

.list-top {
  padding: 10px 12px 6px;
}

.list-top input {
  width: 100%;
}

.pad {
  padding: 0 12px;
}

.section-label em,
.certified {
  flex: none;
  margin-left: 4px;
  padding: 0 4px;
  border-radius: 3px;
  font-size: 10px;
  font-style: normal;
  color: #1f6f4a;
  background: #e6f4ec;
}
.count {
  font-style: normal;
  font-weight: 400;
  color: var(--muted);
  font-size: 11px;
}

.list-actions {
  display: flex;
  gap: 6px;
  margin-top: 8px;
}

.list-actions button {
  flex: 1;
  padding: 4px 6px;
  font-size: 12px;
}

.tree {
  display: flex;
  flex-direction: column;
}

.tree-row {
  display: flex;
  align-items: center;
  min-height: 26px;
  padding-right: 6px;
}

.tree-row:hover {
  background: var(--panel-2);
}

.tree-row.active {
  background: var(--panel-2);
  box-shadow: inset 2px 0 0 var(--accent);
}

.tree-row.section {
  min-height: 24px;
  margin-top: 2px;
}

.tree-row.section:hover {
  background: transparent;
}

.section-label {
  flex: 1;
  font-size: 11px;
  font-weight: 600;
  color: var(--muted);
}

.tree-row.warn .section-label {
  color: var(--warn);
}

.caret,
.caret-gap {
  flex: none;
  width: 18px;
  height: 18px;
}

.caret {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--muted);
  font-size: 11px;
  line-height: 18px;
}

.caret:hover {
  color: var(--text);
}

.node-btn {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 1px;
  flex: 1;
  min-width: 0;
  padding: 4px 4px;
  border: 0;
  border-radius: 0;
  background: transparent;
  text-align: left;
  font-size: 13px;
}

.node-line {
  display: flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
}

.node-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-row.concept .node-label {
  font-weight: 650;
}

.node-btn small {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--muted);
  font-size: 11px;
}

.tag {
  flex: none;
  padding: 0 4px;
  border-radius: 4px;
  border: 1px solid var(--line);
  color: var(--muted);
  font-size: 10px;
  font-style: normal;
  line-height: 15px;
}

.tag.concept {
  border-color: var(--accent-2);
  color: var(--accent-2);
}

.tag.relation {
  border-color: var(--accent-2);
}

.tag.defined {
  border-color: var(--warn);
  color: var(--warn);
}

.tree-row .ghost {
  flex: none;
  visibility: hidden;
}

.tree-row:hover .ghost,
.tree-row.active .ghost {
  visibility: visible;
}

.entity {
  min-height: 0;
  overflow: auto;
  padding: 16px;
  border-left: 1px solid var(--line);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.entity h3 {
  margin: 0;
}

.conditions {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.cond-label {
  font-size: 12px;
  color: var(--muted);
}

.cond {
  display: grid;
  grid-template-columns: 1fr 70px 1fr 26px;
  gap: 6px;
  align-items: center;
}

.conditions .link {
  align-self: flex-start;
}

.warnings {
  margin: 0;
  padding-left: 18px;
  max-height: 20vh;
  overflow: auto;
  color: var(--warn);
  font-size: 12px;
}

.table-pick,
.r2rml-out,
.r2rml-saved {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.table-pick-head,
.table-pick-tools,
.r2rml-saved li {
  display: flex;
  align-items: center;
  gap: 8px;
}

.table-pick-head span,
.table-pick-list small {
  color: var(--muted);
  font-size: 12px;
}

.table-pick-head {
  justify-content: space-between;
}

.table-pick-tools input {
  flex: 1;
  min-width: 0;
}

.table-pick-list {
  margin: 0;
  padding: 0;
  list-style: none;
  max-height: 240px;
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: 8px;
}

.table-pick-list.saved {
  max-height: 140px;
}

.table-pick-list li {
  border-bottom: 1px solid var(--line);
}

.table-pick-list li:last-child {
  border-bottom: 0;
}

.table-pick-list label,
.r2rml-saved li {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  color: var(--text);
  font-size: 13px;
}

.table-pick-list input[type='checkbox'] {
  flex: none;
  width: 14px;
  height: 14px;
  margin: 0;
  padding: 0;
}

.table-pick-list label span {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  text-align: left;
}

.r2rml-saved li span {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
}
</style>

import { computed, nextTick, reactive, ref, type ComputedRef, type Ref } from 'vue'
import { deleteEntity, saveEntity } from '../api'
import type { OntologyBundle, OntologyEntity } from '../types'

/** Stardog Designer 对齐：类 / 属性 / 关系 / 公理；码值并入属性枚举，API 仍用原 list 字段名过渡。 */
export const KINDS = [
  { key: 'concept', list: 'concepts', label: '类' },
  { key: 'attribute', list: 'attributes', label: '属性' },
  { key: 'relation', list: 'relations', label: '关系' },
  { key: 'defined', list: 'definedConcepts', label: '公理' },
  { key: 'code', list: 'codes', label: '枚举值' }
] as const

export type KindKey = (typeof KINDS)[number]['key']
export type KindDef = (typeof KINDS)[number]

export const DATATYPES = ['string', 'integer', 'long', 'decimal', 'double', 'boolean', 'date', 'dateTime']
export const OPERATORS = ['=', '>', '>=', '<', '<=']

export const COMMON = [
  { key: 'name', label: '名称（英文标识，创建后不可改）', type: 'text' },
  { key: 'labelZh', label: '中文名', type: 'text' },
  { key: 'labelEn', label: '英文名', type: 'text' },
  { key: 'aliases', label: '中文别名（逗号分隔）', type: 'list' }
] as const

export type FieldDef = {
  key: string
  label: string
  type: string
  options?: string
  of?: string
}

export const FIELDS: Record<KindKey, FieldDef[]> = {
  concept: [
    { key: 'subject', label: '主题域（只有同类主题域的类能关联）', type: 'subject' },
    { key: 'parent', label: '父类', type: 'select', options: 'concepts' },
    { key: 'table', label: '映射表 catalog.schema.table', type: 'table' },
    { key: 'timeColumn', label: '时间列', type: 'column', of: 'table' },
    { key: 'largeTable', label: '大表（查询必须带时间范围）', type: 'check' },
    { key: 'certified', label: '已审定（问数优先采用）', type: 'check' }
  ],
  attribute: [
    { key: 'domain', label: '所属类', type: 'select', options: 'concepts' },
    { key: 'datatype', label: '数据类型', type: 'select', options: 'datatypes' },
    { key: 'column', label: '映射列', type: 'column', of: 'domain' },
    { key: 'unit', label: '单位', type: 'text' },
    { key: 'codeList', label: '枚举集合名（可选；枚举值在属性下维护）', type: 'text' },
    { key: 'identifier', label: '标识列（主键）', type: 'check' }
  ],
  relation: [
    { key: 'domain', label: '起点类', type: 'select', options: 'concepts' },
    { key: 'range', label: '终点类', type: 'select', options: 'concepts' },
    { key: 'joinFrom', label: '起点表的关联列', type: 'column', of: 'domain' },
    { key: 'joinTo', label: '终点表的关联列', type: 'column', of: 'range' },
    { key: 'inverse', label: '反向关系名（可选）', type: 'text' },
    { key: 'functional', label: '函数性（一个起点最多对应一个终点）', type: 'check' },
    { key: 'transitive', label: '传递性', type: 'check' }
  ],
  code: [
    { key: 'codeList', label: '枚举集合（属性上已声明）', type: 'select', options: 'codeLists' },
    { key: 'value', label: '库中存储的值', type: 'text' }
  ],
  defined: [
    { key: 'base', label: '基础类', type: 'select', options: 'concepts' },
    { key: 'conditions', label: '等价限制条件（全部满足）', type: 'conditions' },
    { key: 'definitionText', label: '公理说明（条件表达不了时填写）', type: 'textarea' },
    { key: 'sqlExpression', label: 'SQL 度量表达式（如 COUNT(*)）', type: 'text' },
    { key: 'certified', label: '已审定（问数优先采用）', type: 'check' }
  ]
}

export type EditorForm = {
  name?: string
  aliasText?: string
  aliases?: string[]
  comment?: string
  table?: string
  conditions?: Array<{ attribute?: string; value?: string; operator?: string; [key: string]: any }>
  [key: string]: any
}

export type OntologyEditorOptions = {
  everything: Ref<OntologyBundle>
  subject: Ref<string>
  snapshot: ComputedRef<OntologyBundle>
  conceptNames: ComputedRef<string[]>
  columnsByTable: ComputedRef<Record<string, string[]>>
  fresh: Ref<string[]>
}

function blank(kind: KindKey): EditorForm {
  const base: EditorForm = { name: '', labelZh: '', labelEn: '', aliases: [], comment: '' }
  const extra: Record<KindKey, EditorForm> = {
    concept: { subject: '', parent: '', table: '', timeColumn: '', largeTable: false, certified: false },
    attribute: { domain: '', datatype: 'string', column: '', unit: '', identifier: false, codeList: '' },
    relation: { domain: '', range: '', joinFrom: '', joinTo: '', inverse: '', transitive: false, functional: false },
    code: { codeList: '', value: '' },
    defined: { base: '', conditions: [], definitionText: '', sqlExpression: '', certified: false }
  }
  return { ...base, ...extra[kind] }
}

function emptyToNull(value: unknown): unknown {
  return typeof value === 'string' && !value.trim() ? null : value
}

/**
 * Entity create/edit form state and save/delete actions.
 */
export function useOntologyEditor({
  everything,
  subject,
  snapshot,
  conceptNames: _conceptNames,
  columnsByTable,
  fresh
}: OntologyEditorOptions) {
  const selected = ref<{ kind: KindKey; label: string } | null>(null)
  const form = reactive<EditorForm>({})
  const isNew = ref(false)
  const message = ref('')
  const error = ref('')
  const saving = ref(false)
  const pendingDelete = ref<{ name: string; note: string } | null>(null)

  const fields = computed(() => (selected.value ? [...COMMON, ...FIELDS[selected.value.kind]] : []))

  function fill(values: EditorForm) {
    for (const key of Object.keys(form)) {
      delete form[key]
    }
    Object.assign(form, JSON.parse(JSON.stringify(values)) as EditorForm)
    form.aliasText = (form.aliases || []).join('，')
    message.value = ''
    error.value = ''
  }

  function open(kind: KindDef, item: OntologyEntity) {
    selected.value = { kind: kind.key, label: kind.label }
    isNew.value = false
    fill({ ...blank(kind.key), ...item })
  }

  function create(kind: KindDef, preset: Record<string, unknown> = {}) {
    selected.value = { kind: kind.key, label: kind.label }
    isNew.value = true
    fill({ ...blank(kind.key), ...(kind.key === 'concept' ? { subject: subject.value } : {}), ...preset })
  }

  function createKind(key: KindKey, preset?: Record<string, unknown>) {
    const kind = KINDS.find((item) => item.key === key)
    if (kind) {
      create(kind, preset)
    }
  }

  function kindOf(name: string) {
    return KINDS.find((kind) =>
      (snapshot.value[kind.list] as OntologyEntity[] | undefined)?.some((item) => item.name === name)
    )
  }

  function options(field: FieldDef) {
    if (field.options === 'datatypes') {
      return DATATYPES
    }
    if (field.options === 'codeLists') {
      const lists = (snapshot.value?.attributes || [])
        .map((attribute) => attribute.codeList)
        .filter((value): value is string => typeof value === 'string' && !!value)
      return [...new Set(lists)].sort()
    }
    const concepts = snapshot.value.concepts || []
    return concepts
      .filter((item) => item.name !== form.name && item.iri !== form.iri)
      .map((item) => String(item.iri || item.name))
  }

  function columnsFor(field: FieldDef) {
    const table =
      field.of === 'table'
        ? form.table
        : snapshot.value.concepts.find((c) => c.name === form[field.of as string] || c.iri === form[field.of as string])
            ?.table
    return table ? columnsByTable.value[String(table).toLowerCase()] || [] : []
  }

  async function save() {
    saving.value = true
    message.value = ''
    error.value = ''
    try {
      const body: Record<string, unknown> = {}
      for (const field of fields.value) {
        if (field.type === 'list') {
          body[field.key] = String(form.aliasText || '')
            .split(/[,，、]/)
            .map((s) => s.trim())
            .filter(Boolean)
        } else if (field.type === 'check') {
          body[field.key] = !!form[field.key]
        } else {
          body[field.key] = emptyToNull(form[field.key])
        }
      }
      body.comment = emptyToNull(form.comment)
      if (form.iri) {
        body.iri = form.iri
      }
      if (selected.value?.kind === 'defined') {
        body.conditions = (form.conditions || []).filter((c) => c.attribute && c.value !== '')
      }
      const kind = selected.value
      if (!kind) {
        return
      }
      const name = String(form.name || '')
      everything.value = await saveEntity(kind.kind, name, body)
      if (kind.kind === 'concept' && String(body.subject || '') !== subject.value) {
        subject.value = String(body.subject || '')
        await nextTick()
        const entity = snapshot.value.concepts.find((item) => item.name === name)
        const conceptKind = KINDS.find((item) => item.key === 'concept')
        if (entity && conceptKind) {
          open(conceptKind, entity)
        }
      }
      isNew.value = false
      message.value = '已保存'
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
    } finally {
      saving.value = false
    }
  }

  function removeNamed(name: string) {
    const kind = kindOf(name)
    const notes: Partial<Record<KindKey, string>> = {
      concept: '它的属性、码值、关系和派生概念会一起删除。',
      attribute: '它独有的码值会一起删除。'
    }
    pendingDelete.value = { name, note: (kind && notes[kind.key]) || '' }
  }

  async function confirmDelete() {
    const name = pendingDelete.value?.name
    if (!name) {
      return
    }
    pendingDelete.value = null
    try {
      const current = [
        ...(everything.value.concepts || []),
        ...(everything.value.attributes || []),
        ...(everything.value.relations || [])
      ].find((item) => item.name === name)
      everything.value = await deleteEntity(name, current?.iri)
      fresh.value = fresh.value.filter((item) => item !== name)
      if (form.name === name) {
        selected.value = null
      }
      error.value = ''
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
    }
  }

  function remove() {
    return removeNamed(String(form.name || ''))
  }

  function closeEditor() {
    selected.value = null
  }

  return {
    selected,
    form,
    isNew,
    message,
    error,
    saving,
    pendingDelete,
    fields,
    open,
    create,
    createKind,
    kindOf,
    options,
    columnsFor,
    save,
    removeNamed,
    confirmDelete,
    remove,
    closeEditor
  }
}

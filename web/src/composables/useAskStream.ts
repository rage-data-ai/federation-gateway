import { nextTick, onUnmounted, ref, type Ref } from 'vue'
import { askStream } from '../api'
import type {
  AskKnowledgeHits,
  AskKnowledgeMatch,
  AskMetadataReport,
  AskOntologyContext,
  AskRating,
  AskRunView,
  AskSqlItem
} from '../types'

export const SAMPLES = [
  '哪些已启用的日志对象还没有配置任何解析规则？各缺几条、对象名称是什么？',
  '近 30 天解析规则变更失败的有哪些？失败原因、涉及的规则名称和所属规则组分别是什么？',
  '哪些解析规则组挂载的规则最多？各组分别有多少条内置规则和自定义规则？',
  '缺少「事件名称」或「威胁等级」字段参数映射的解析规则有哪些？按规则组汇总各缺几条？',
  '标了规则问题说明、或开了预过滤但仍有未刷新成功变更记录的解析规则有哪些？对应哪个日志对象？'
]

export const STAGE_LABEL: Record<string, string> = {
  align: '对齐',
  tbox: 'TBox',
  ontology: '本体',
  ontology_align: '本体对齐',
  check_answerability: '可答性检查',
  resolve_concept_tables: '概念表映射',
  tbox_sparql: 'TBox SPARQL',
  sql_scope: '映射表抽取',
  metadata: '元数据',
  insight: '分析',
  knowledge: '知识',
  agent: 'Agent',
  sql: 'SQL',
  tool: '工具'
}
export const SOURCE_LABEL: Record<string, string> = { ontology: '本体定义', inferred: '推断', user: '用户指定' }
export const SQL_STATUS: Record<string, string> = { executed: '已执行', rejected: '校验拒绝', failed: '执行失败' }

export type AskStage = {
  message?: string
  [key: string]: unknown
}

/** Dify 风格的块参数：输入带 selector，输出带类型与本次取值。 */
export type AskNodeParam = {
  name: string
  type?: string
  selector?: string[]
  value?: unknown
}

/** 单节点一次运行的详情（node_start / node_finish SSE）。 */
export type AskNodeRun = {
  nodeId: string
  title: string
  type: string
  status: 'running' | 'ok' | 'error'
  outcome?: string
  durationMs?: number
  error?: string
  inputs: Record<string, unknown>
  outputs: Record<string, unknown>
  inputParams?: AskNodeParam[]
  outputParams?: AskNodeParam[]
}

export type AskClarify = {
  action: 'select' | 'confirm' | 'revise' | 'legacy'
  message: string
  candidates: Array<{ name: string; label: string }>
  definitions: string[]
}

export type AskDecision = { action: 'select'; name: string } | { action: 'confirm' }

export type AskTurn = {
  /** 原问题与本次决策分别保存，续跑不从界面文案反推请求。 */
  question: string
  resumeRunId: string
  selectedEntities: string[]
  confirm: boolean
  resumed: boolean
  /** 网关给这次问数的记录号；流一开始就下发，评价和建议靠它指回这次问数。 */
  runId: string
  conversationId: string
  rating: AskRating | null
  stages: AskStage[]
  align: Record<string, unknown> | null
  tbox: Record<string, unknown> | null
  agentThoughts: string[]
  knowledge: AskKnowledgeHits | null
  ontology: AskOntologyContext | null
  answerability: Record<string, unknown> | null
  metadata: AskMetadataReport | null
  sqls: AskSqlItem[]
  results: unknown[]
  filterChecks: Record<string, unknown>[]
  answer: Record<string, unknown> | null
  clarify: AskClarify | null
  /** DAG 各步入参/出参证据。 */
  nodeRuns: AskNodeRun[]
  error: string
  done: boolean
  showTrace: boolean
}

export type ChatHistoryItem = { role: 'user' | 'assistant'; content: string }

export function cell(value: unknown): string {
  if (value === null || value === undefined) {
    return 'NULL'
  }
  return typeof value === 'object' ? JSON.stringify(value) : String(value)
}

export function lastStage(
  turn: Partial<
    Pick<AskTurn, 'stages' | 'align' | 'tbox' | 'sqls' | 'answer' | 'clarify' | 'agentThoughts' | 'knowledge'>
  >
): string {
  if (turn.answer) {
    return '已作答'
  }
  if (turn.clarify) {
    return '需要澄清'
  }
  if (turn.sqls?.length) {
    return '执行 SQL…'
  }
  if (turn.agentThoughts?.length) {
    return 'Agent 推理…'
  }
  if (turn.knowledge) {
    return '检索知识…'
  }
  if (turn.tbox) {
    return '扩 TBox…'
  }
  if (turn.align) {
    return '概念对齐…'
  }
  const stages = turn.stages || []
  const stage = stages[stages.length - 1]
  return stage ? String(stage.message ?? '提交中…') : '提交中…'
}

export function emptyTurn(question: string): AskTurn {
  return {
    question,
    resumeRunId: '',
    selectedEntities: [],
    confirm: false,
    resumed: false,
    runId: '',
    conversationId: '',
    rating: null,
    stages: [],
    align: null,
    tbox: null,
    agentThoughts: [],
    knowledge: null,
    ontology: null,
    answerability: null,
    metadata: null,
    sqls: [],
    results: [],
    filterChecks: [],
    answer: null,
    clarify: null,
    nodeRuns: [],
    error: '',
    done: false,
    showTrace: true
  }
}

/** 历史和实时 SSE 共用决策字段；一个回合既可能是上一步的回复，也可能正在等待下一步。 */
function readDecision(turn: AskTurn, data: Record<string, unknown>) {
  turn.resumeRunId = typeof data.resumeRunId === 'string' ? data.resumeRunId : ''
  turn.selectedEntities = strings(data.selectedEntities)
  turn.confirm = data.confirm === true
}

export function userMessage(turn: AskTurn, previous?: AskTurn): string {
  if (!turn.confirm && !turn.selectedEntities.length) {
    return turn.question
  }
  const parent = turn.resumeRunId && previous?.runId === turn.resumeRunId ? previous : undefined
  // 网关返回累积选择；对话里只回显这一步新增的实体。父记录缺失时保留完整上下文。
  const labels = turn.selectedEntities
    .filter((name) => !parent?.selectedEntities.includes(name))
    .map((name) => parent?.clarify?.candidates.find((item) => item.name === name)?.label || name)
  const lines = parent ? [] : [turn.question]
  if (labels.length) {
    lines.push(`已选择：${labels.join('、')}`)
  }
  if (turn.confirm) {
    lines.push('已确认本次口径')
  }
  return lines.join('\n') || turn.question
}

export function turnFromRunView(view: AskRunView): AskTurn {
  const run = view.run
  const evidence = run.evidence || {}
  const turn = emptyTurn(run.question)
  turn.runId = run.id
  turn.conversationId = run.conversationId
  readDecision(turn, evidence)
  turn.resumed = run.status === 'resumed'
  turn.rating = view.rating
  turn.done = true
  turn.showTrace = false
  turn.error = run.error || ''
  if (run.sql) {
    turn.sqls = [{ status: 'executed', sql: run.sql }]
  } else if (Array.isArray(evidence.sqls)) {
    turn.sqls = evidence.sqls as AskSqlItem[]
  }
  if (Array.isArray(evidence.rows) && evidence.rows.length) {
    turn.results = [
      {
        columns: Array.isArray(evidence.columns) ? evidence.columns : [],
        rows: evidence.rows,
        rowCount: typeof evidence.rowCount === 'number' ? evidence.rowCount : evidence.rows.length
      }
    ]
  }
  if (run.status === 'answered' && run.answer) {
    turn.answer = {
      answer: run.answer,
      text: run.answer,
      sql: run.sql ?? undefined,
      caliber: evidence.caliber,
      steps: evidence.steps,
      columns: evidence.columns,
      rowCount: evidence.rowCount,
      rows: evidence.rows
    }
  } else if (run.status === 'clarify' || turn.resumed) {
    turn.clarify = normalizeClarify(evidence.clarify)
  }
  if (Array.isArray(evidence.nodeRuns)) {
    turn.nodeRuns = evidence.nodeRuns.map((item) => {
      const row = asRecord(item)
      const outcome = typeof row.outcome === 'string' ? row.outcome : undefined
      const error = typeof row.error === 'string' ? row.error : undefined
      return {
        nodeId: typeof row.nodeId === 'string' ? row.nodeId : '',
        title: typeof row.title === 'string' ? row.title : String(row.nodeId ?? ''),
        type: typeof row.type === 'string' ? row.type : '',
        status: error || outcome === 'error' ? 'error' : 'ok',
        outcome,
        durationMs: typeof row.durationMs === 'number' ? row.durationMs : undefined,
        error,
        inputs: asRecord(row.inputs),
        outputs: asRecord(row.outputs),
        inputParams: asParams(row.inputParams),
        outputParams: asParams(row.outputParams)
      } satisfies AskNodeRun
    })
  }
  return turn
}

/** 与网关 federation.ask.history-window-turns 对齐的默认窗口（消息条数）。 */
export const DEFAULT_HISTORY_WINDOW = 12

function buildHistory(turns: AskTurn[], window = DEFAULT_HISTORY_WINDOW): ChatHistoryItem[] {
  const items: ChatHistoryItem[] = []
  for (const turn of turns) {
    items.push({ role: 'user', content: turn.question })
    const reply =
      (typeof turn.answer?.answer === 'string' ? turn.answer.answer : undefined) ||
      (typeof turn.answer?.text === 'string' ? turn.answer.text : undefined) ||
      turn.clarify?.message
    if (reply) {
      items.push({ role: 'assistant', content: reply })
    }
  }
  if (window <= 0 || items.length <= window) {
    return items
  }
  return items.slice(items.length - window)
}

function asRecord(data: unknown): Record<string, unknown> {
  return data && typeof data === 'object' ? (data as Record<string, unknown>) : {}
}

function asParams(data: unknown): AskNodeParam[] {
  if (!Array.isArray(data)) {
    return []
  }
  const params: AskNodeParam[] = []
  for (const item of data) {
    const row = asRecord(item)
    const name = typeof row.name === 'string' ? row.name : ''
    if (!name) {
      continue
    }
    params.push({
      name,
      type: typeof row.type === 'string' ? row.type : undefined,
      selector: Array.isArray(row.selector) ? row.selector.map((part) => String(part)) : undefined,
      value: row.value
    })
  }
  return params
}

function strings(value: unknown): string[] {
  return Array.isArray(value) ? value.filter((item): item is string => typeof item === 'string' && !!item.trim()) : []
}

function normalizeClarify(data: unknown): AskClarify {
  const payload = asRecord(data)
  const action = payload.action
  const message =
    (typeof payload.message === 'string' && payload.message) ||
    (typeof payload.question === 'string' && payload.question) ||
    '需要补充信息'
  const legacy = action !== 'select' && action !== 'confirm' && action !== 'revise'
  const raw = payload.candidates ?? (legacy ? payload.options : [])
  const candidates: AskClarify['candidates'] = []
  if (Array.isArray(raw) && (action === 'select' || legacy)) {
    for (const item of raw) {
      const row = asRecord(item)
      const name = typeof row.name === 'string' ? row.name : ''
      // 旧文案只能回看。可提交的实体名必须来自结构化候选，不能解析显示文本。
      if (!name.trim() && !legacy) {
        continue
      }
      const label = typeof item === 'string' ? item : String(row.labelZh || name || row.matchedText || '')
      if (label) {
        const detail = [label !== name && name, row.kind].filter(Boolean).join(' · ')
        candidates.push({ name, label: detail ? `${label}（${detail}）` : label })
      }
    }
  }
  return {
    action: legacy ? 'legacy' : action,
    message,
    candidates,
    definitions: strings(payload.definitions)
  }
}

function normalizeAnswer(payload: Record<string, unknown>): Record<string, unknown> {
  const text =
    (typeof payload.text === 'string' && payload.text) ||
    (typeof payload.answer === 'string' && payload.answer) ||
    ''
  const columns = Array.isArray(payload.columns)
    ? payload.columns.map((col) => {
        if (col && typeof col === 'object' && 'name' in (col as object)) {
          return col
        }
        return { name: String(col) }
      })
    : payload.columns
  return { ...payload, text, answer: text || payload.answer, columns }
}

function knowledgeHits(payload: Record<string, unknown>): AskKnowledgeMatch[] {
  const raw = payload.hits ?? payload.matches
  return Array.isArray(raw) ? (raw as AskKnowledgeMatch[]) : []
}

export function applyEvent(turn: AskTurn, name: string, data: unknown): void {
  const payload = asRecord(data)
  switch (name) {
    case 'run':
      turn.runId = typeof payload.runId === 'string' ? payload.runId : ''
      turn.conversationId = typeof payload.conversationId === 'string' ? payload.conversationId : ''
      readDecision(turn, payload)
      break
    case 'align':
      turn.align = payload
      turn.ontology = {
        status: payload.status as string | undefined,
        confidence: payload.confidence as number | undefined,
        matches: Array.isArray(payload.hits) ? (payload.hits as AskOntologyContext['matches']) : [],
        mode: 'align'
      } as AskOntologyContext
      turn.stages.push({ message: '概念对齐' })
      break
    case 'tbox':
      turn.tbox = payload
      turn.stages.push({ message: 'TBox 邻域' })
      break
    case 'agent':
      if (typeof payload.thought === 'string' && payload.thought) {
        turn.agentThoughts = [...turn.agentThoughts, payload.thought]
      }
      turn.stages.push({
        message:
          typeof payload.tool === 'string'
            ? `工具 ${payload.tool}`
            : typeof payload.thought === 'string'
              ? 'Agent 推理'
              : 'Agent'
      })
      break
    case 'stage':
      turn.stages.push(payload as AskStage)
      break
    case 'knowledge': {
      const matches = knowledgeHits(payload)
      turn.knowledge = { matches }
      break
    }
    case 'ontology':
      turn.ontology = {
        ...asRecord(payload.context),
        mode: payload.mode as string | undefined,
        recovery: payload.recovery as boolean | undefined
      } as AskOntologyContext
      break
    case 'answerability':
      turn.answerability = payload
      break
    case 'metadata':
      turn.metadata = {
        ...asRecord(payload.report),
        recovery: payload.recovery as boolean | undefined
      } as AskMetadataReport
      break
    case 'sql':
      turn.sqls.push(asRecord(data) as AskSqlItem)
      turn.stages.push({ message: '执行 SQL' })
      break
    case 'result':
      turn.results.push(data)
      break
    case 'filter_check':
      turn.filterChecks = turn.filterChecks ?? []
      turn.filterChecks.push(payload)
      break
    case 'answer':
      turn.answer = normalizeAnswer(payload)
      break
    case 'clarify':
      turn.clarify = normalizeClarify(data)
      break
    case 'node_start': {
      const nodeId = typeof payload.nodeId === 'string' ? payload.nodeId : ''
      if (!nodeId) {
        break
      }
      const run: AskNodeRun = {
        nodeId,
        title: typeof payload.title === 'string' ? payload.title : nodeId,
        type: typeof payload.type === 'string' ? payload.type : '',
        status: 'running',
        inputs: asRecord(payload.inputs),
        outputs: {},
        inputParams: asParams(payload.inputParams),
        outputParams: []
      }
      turn.nodeRuns = [...(turn.nodeRuns || []), run]
      turn.stages.push({
        message: typeof payload.title === 'string' ? `${payload.title}…` : `节点 ${nodeId}`
      })
      break
    }
    case 'node_finish': {
      const nodeId = typeof payload.nodeId === 'string' ? payload.nodeId : ''
      if (!nodeId) {
        break
      }
      const outcome = typeof payload.outcome === 'string' ? payload.outcome : 'default'
      const error = typeof payload.error === 'string' ? payload.error : undefined
      const durationMs =
        typeof payload.durationMs === 'number'
          ? payload.durationMs
          : typeof payload.durationMs === 'string'
            ? Number(payload.durationMs)
            : undefined
      const outputs = asRecord(payload.outputs)
      const inputs = asRecord(payload.inputs)
      const runs = [...(turn.nodeRuns || [])]
      const idx = [...runs]
        .map((run, i) => ({ run, i }))
        .reverse()
        .find(({ run }) => run.nodeId === nodeId)?.i
      if (idx != null && idx >= 0) {
        runs[idx] = {
          ...runs[idx],
          status: error || outcome === 'error' ? 'error' : 'ok',
          outcome,
          error,
          durationMs: Number.isFinite(durationMs) ? durationMs : runs[idx].durationMs,
          inputs: Object.keys(inputs).length ? inputs : runs[idx].inputs,
          outputs: Object.keys(outputs).length ? outputs : runs[idx].outputs,
          inputParams: asParams(payload.inputParams).length
            ? asParams(payload.inputParams)
            : runs[idx].inputParams,
          outputParams: asParams(payload.outputParams)
        }
        turn.nodeRuns = runs
      } else {
        turn.nodeRuns = [
          ...(turn.nodeRuns || []),
          {
            nodeId,
            title: typeof payload.title === 'string' ? payload.title : nodeId,
            type: typeof payload.type === 'string' ? payload.type : '',
            status: error || outcome === 'error' ? 'error' : 'ok',
            outcome,
            error,
            durationMs: Number.isFinite(durationMs) ? durationMs : undefined,
            inputs,
            outputs,
            inputParams: asParams(payload.inputParams),
            outputParams: asParams(payload.outputParams)
          }
        ]
      }
      break
    }
    case 'error':
      turn.error = typeof payload.message === 'string' ? payload.message : String(payload.message ?? '')
      break
    default:
      break
  }
}

/**
 * SSE ask flow: turns, draft, busy, send/stop, and scroll.
 */
export function useAskStream(_appId?: Ref<string>) {
  const turns = ref<AskTurn[]>([])
  const draft = ref('')
  const busy = ref(false)
  const scroller = ref<HTMLElement | null>(null)
  let controller: AbortController | null = null

  function scrollDown() {
    nextTick(() => {
      if (scroller.value) {
        scroller.value.scrollTop = scroller.value.scrollHeight
      }
    })
  }

  async function send(text?: string) {
    const question = (text ?? draft.value).trim()
    if (!question || busy.value) {
      return
    }
    const conversationId = turns.value.find((turn) => turn.conversationId)?.conversationId
    draft.value = ''
    await request({ question, history: buildHistory(turns.value), conversationId, selectedEntities: [] })
  }

  function canResume(turn: AskTurn): boolean {
    if (turn !== turns.value.at(-1) || busy.value || !turn.done || turn.resumed || turn.error || turn.answer) {
      return false
    }
    if (!turn.runId || !turn.conversationId || !turn.question.trim()) {
      return false
    }
    const clarify = turn.clarify
    return clarify?.action === 'select'
      ? clarify.candidates.length > 0
      : clarify?.action === 'confirm' && clarify.definitions.length > 0
  }

  async function resolveClarify(turn: AskTurn, choice: AskDecision) {
    if (!canResume(turn) || turn.clarify?.action !== choice.action) {
      return
    }
    if (choice.action === 'select' && !turn.clarify.candidates.some((item) => item.name === choice.name)) {
      return
    }
    await request({
      question: turn.question,
      conversationId: turn.conversationId,
      resumeRunId: turn.runId,
      ...(choice.action === 'select' ? { selectedEntities: [choice.name] } : { confirm: true })
    }, turn)
  }

  async function request(body: { question: string } & Record<string, unknown>, parent?: AskTurn) {
    const turn = emptyTurn(body.question)
    readDecision(turn, body)
    turns.value.push(turn)
    const live = turns.value[turns.value.length - 1]
    busy.value = true
    const current = new AbortController()
    controller = current
    scrollDown()
    try {
      await askStream(body, (name, data) => {
        if (controller !== current) {
          return
        }
        applyEvent(live, name, data)
        if (name === 'run' && parent && live.resumeRunId === parent.runId) {
          parent.resumed = true
        }
        scrollDown()
      }, current.signal)
    } catch (e) {
      live.error = e instanceof Error ? e.message : String(e)
    } finally {
      live.done = true
      if (live.answer || live.clarify) {
        live.showTrace = false
      }
      // 切换历史后，旧请求结束不能解除新一轮的提交锁。
      if (controller === current) {
        busy.value = false
        controller = null
        scrollDown()
      }
    }
  }

  function stop() {
    controller?.abort()
  }

  function clearTurns() {
    controller?.abort()
    busy.value = false
    controller = null
    turns.value = []
  }

  /** 用一段已落库的对话替换当前回合，之后追问会带上同一 conversationId。 */
  function restoreConversation(views: AskRunView[]) {
    clearTurns()
    turns.value = views.map(turnFromRunView)
    scrollDown()
  }

  function onKey(event: KeyboardEvent) {
    if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
      event.preventDefault()
      void send()
    }
  }

  onUnmounted(() => controller?.abort())

  return {
    turns: turns as Ref<AskTurn[]>,
    draft,
    busy,
    scroller,
    send,
    canResume,
    resolveClarify,
    stop,
    clearTurns,
    restoreConversation,
    onKey,
    scrollDown
  }
}

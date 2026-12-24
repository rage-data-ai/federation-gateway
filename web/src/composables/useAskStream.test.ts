import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { askStream, type SseHandler } from '../api'
import type { AskRunView } from '../types'
import {
  SAMPLES,
  applyEvent,
  cell,
  emptyTurn,
  lastStage,
  turnFromRunView,
  userMessage,
  useAskStream
} from './useAskStream'

vi.mock('../api', () => ({ askStream: vi.fn() }))

describe('SAMPLES', () => {
  it('exposes Chinese sample questions about parse rules', () => {
    expect(SAMPLES.length).toBeGreaterThanOrEqual(3)
    expect(SAMPLES.some((item) => item.includes('解析规则'))).toBe(true)
    for (const sample of SAMPLES) {
      expect(typeof sample).toBe('string')
      expect(sample.length).toBeGreaterThan(0)
    }
  })
})

describe('cell', () => {
  it('renders nullish as NULL', () => {
    expect(cell(null)).toBe('NULL')
    expect(cell(undefined)).toBe('NULL')
  })

  it('stringifies primitives', () => {
    expect(cell('ok')).toBe('ok')
    expect(cell(42)).toBe('42')
    expect(cell(true)).toBe('true')
  })

  it('JSON-stringifies objects and arrays', () => {
    expect(cell({ a: 1 })).toBe('{"a":1}')
    expect(cell([1, 2])).toBe('[1,2]')
  })
})

describe('lastStage', () => {
  it('returns fallback when stages are empty', () => {
    expect(lastStage({ stages: [] })).toBe('提交中…')
  })

  it('returns the last stage message', () => {
    expect(
      lastStage({
        stages: [{ message: '本体检索' }, { message: '生成 SQL' }]
      })
    ).toBe('生成 SQL')
  })
})

describe('applyEvent', () => {
  it('keeps the run id and conversation id the gateway hands out', () => {
    const turn = emptyTurn('今天有多少告警？')
    applyEvent(turn, 'run', { runId: 'run-1', conversationId: 'conv-1' })
    expect(turn.runId).toBe('run-1')
    expect(turn.conversationId).toBe('conv-1')
    expect(turn.rating).toBeNull()
  })

  it('leaves the run id empty when the payload is malformed', () => {
    const turn = emptyTurn('q')
    applyEvent(turn, 'run', 'oops')
    expect(turn.runId).toBe('')
    expect(turn.conversationId).toBe('')
  })

  it('stores knowledge matches from the knowledge event', () => {
    const turn = emptyTurn('最近一天高危告警有多少？')
    expect(turn.knowledge).toBeNull()
    applyEvent(turn, 'knowledge', {
      matches: [
        { id: 3, score: 0.91, question: '最近一天高危告警有多少？', answer: '12 条' }
      ]
    })
    expect(turn.knowledge).toEqual({
      matches: [{ id: 3, score: 0.91, question: '最近一天高危告警有多少？', answer: '12 条' }]
    })
  })

  it('treats a knowledge event without matches as an empty list', () => {
    const turn = emptyTurn('q')
    applyEvent(turn, 'knowledge', {})
    expect(turn.knowledge).toEqual({ matches: [] })
  })

  it('tracks align / tbox / agent events for AgentScope stream', () => {
    const turn = emptyTurn('q')
    applyEvent(turn, 'align', { status: 'ok', confidence: 0.9, hits: [{ name: 'Alert' }] })
    expect(turn.align).toMatchObject({ status: 'ok', confidence: 0.9 })
    applyEvent(turn, 'tbox', { concepts: ['Alert'], sparql: 'SELECT ?x WHERE { ?x a :Alert }' })
    expect(turn.tbox?.concepts).toEqual(['Alert'])
    applyEvent(turn, 'agent', { thought: '先核对元数据' })
    expect(turn.agentThoughts).toEqual(['先核对元数据'])
    applyEvent(turn, 'answer', { text: '共 3 条' })
    expect(turn.answer?.answer).toBe('共 3 条')
    expect(turn.answer?.text).toBe('共 3 条')
  })

  it('records DAG node inputs and outputs as evidence', () => {
    const turn = emptyTurn('q')
    applyEvent(turn, 'node_start', {
      nodeId: 'ontology',
      title: '本体',
      type: 'ontology',
      inputs: { query: '高危告警多少' },
      inputParams: [{ name: 'query', type: 'string', selector: ['sys', 'question'], value: '高危告警多少' }]
    })
    expect(turn.nodeRuns).toHaveLength(1)
    expect(turn.nodeRuns[0]).toMatchObject({
      nodeId: 'ontology',
      status: 'running',
      inputs: { query: '高危告警多少' },
      inputParams: [{ name: 'query', selector: ['sys', 'question'], value: '高危告警多少' }]
    })
    applyEvent(turn, 'node_finish', {
      nodeId: 'ontology',
      title: '本体',
      type: 'ontology',
      outcome: 'continue',
      durationMs: 12,
      outputs: { concepts: ['Alert'], tables: ['ck81.pangu.alert'] },
      outputParams: [{ name: 'concepts', type: 'array', value: ['Alert'] }]
    })
    expect(turn.nodeRuns[0]).toMatchObject({
      status: 'ok',
      outcome: 'continue',
      durationMs: 12,
      outputs: { concepts: ['Alert'], tables: ['ck81.pangu.alert'] },
      outputParams: [{ name: 'concepts', type: 'array', value: ['Alert'] }]
    })
  })

  it('keeps legacy options readable without inferring a selectable id from display text', () => {
    const turn = emptyTurn('q')
    const label = 'ParserRule(concept:解析规则)'
    applyEvent(turn, 'clarify', { message: '请明确资产范围', candidates: [label] })
    expect(turn.clarify).toMatchObject({
      action: 'legacy', message: '请明确资产范围', candidates: [{ label, name: '' }]
    })
  })

  it('keeps entity ids when clarify candidates are ontology hits', () => {
    const turn = emptyTurn('q')
    applyEvent(turn, 'clarify', {
      message: '请明确指哪一个',
      candidates: [
        { name: 'ParserRule', kind: 'concept', labelZh: '日志解析规则', matchedText: '解析规则' },
        { name: 'logTypeConf_regular', kind: 'attribute', labelZh: '解析正则表达式', matchedText: '解析规则' }
      ]
    })
    expect(turn.clarify?.candidates.map(item => item.name)).toEqual(['ParserRule', 'logTypeConf_regular'])
    expect(turn.clarify?.candidates[0].label).toContain('日志解析规则')
  })
})

describe('turnFromRunView', () => {
  it('restores answered and clarify turns from stored runs', () => {
    const answered = turnFromRunView({
      run: {
        id: 'run-1',
        conversationId: 'conv-1',
        userName: 'alice',
        question: '订单一共有多少笔',
        history: [],
        status: 'answered',
        answer: '42 笔',
        sql: 'SELECT 1',
        evidence: { rows: [[42]], columns: ['cnt'], rowCount: 1 },
        error: null,
        createdAt: 1,
        elapsedMs: 10
      },
      rating: 'up'
    })
    expect(answered.runId).toBe('run-1')
    expect(answered.conversationId).toBe('conv-1')
    expect(answered.rating).toBe('up')
    expect(answered.answer?.answer).toBe('42 笔')
    expect(answered.sqls[0]?.sql).toBe('SELECT 1')
    expect(answered.done).toBe(true)

    const clarify = turnFromRunView({
      run: {
        id: 'run-2',
        conversationId: 'conv-1',
        userName: 'alice',
        question: '再细一点',
        history: [],
        status: 'clarify',
        answer: null,
        sql: null,
        evidence: { clarify: { question: '要看哪个时间范围？', options: ['今天', '本周'] } },
        error: null,
        createdAt: 2,
        elapsedMs: 5
      },
      rating: null
    })
    expect(clarify.clarify?.message).toBe('要看哪个时间范围？')
    expect(clarify.clarify?.candidates.map(item => item.label)).toEqual(['今天', '本周'])
    expect(clarify.answer).toBeNull()
  })
})

describe('useAskStream conversation', () => {
  const question = '有多少条规则？\n\n只看本周\n（已选本体：原文）'
  const select = {
    action: 'select',
    message: '请选择规则',
    candidates: [
      { name: 'ParserRule', labelZh: '规则', kind: 'concept' },
      { name: 'AuditRule', labelZh: '规则', kind: 'concept' }
    ]
  }
  const confirm = { action: 'confirm', message: '确认口径？', definitions: ['按启用时间统计'] }
  function stored(id: string, status: AskRunView['run']['status'], evidence: Record<string, unknown>): AskRunView {
    return {
      run: {
        id, conversationId: 'conv-saved', question, status, evidence,
        userName: 'alice', history: [], createdAt: 1, elapsedMs: 10
      },
      rating: null
    }
  }

  beforeEach(() => {
    // 组合式函数在组件外调用时 Vue 会对 onUnmounted 告警，与这里要验证的行为无关。
    vi.spyOn(console, 'warn').mockImplementation(() => {})
    let runs = 0
    vi.mocked(askStream).mockImplementation(async (_body: unknown, onEvent: SseHandler) => {
      runs += 1
      onEvent('run', { runId: `run-${runs}`, conversationId: 'conv-1' })
      onEvent('answer', { answer: `回答 ${runs}` })
    })
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.mocked(askStream).mockReset()
  })

  it('sends one stable id per decision and keeps the multiline question through consecutive pauses', async () => {
    const { send, turns, draft, resolveClarify, canResume } = useAskStream()
    const conversationId = 'conv-1'
    vi.mocked(askStream)
      .mockImplementationOnce(async (_, emit) => {
        emit('run', { runId: 'a', conversationId })
        emit('clarify', select)
      })
      .mockImplementationOnce(async (_, emit) => {
        emit('run', { runId: 'b', conversationId, resumeRunId: 'a', selectedEntities: ['AuditRule'] })
        emit('clarify', { ...select, candidates: [{ name: 'Group', labelZh: '分组' }] })
      })
      .mockImplementationOnce(async (_, emit) => {
        emit('run', { runId: 'c', conversationId, resumeRunId: 'b', selectedEntities: ['AuditRule', 'Group'] })
        emit('answer', { answer: '共有 10 条' })
      })
    await send(question)
    const first = turns.value[0]
    expect(first.clarify?.candidates.map(item => item.label)).toEqual([
      '规则（ParserRule · concept）', '规则（AuditRule · concept）'
    ])
    expect(canResume(first)).toBe(true)
    draft.value = '尚未提交的新问题'
    await resolveClarify(first, { action: 'confirm' })
    await resolveClarify(first, { action: 'select', name: '规则' })
    expect(askStream).toHaveBeenCalledTimes(1)
    const pick = () => resolveClarify(first, { action: 'select', name: 'AuditRule' })
    await Promise.all([pick(), pick()])
    expect(first.resumed).toBe(true)
    const second = turns.value[1]
    expect(second.question).toBe(question)
    expect(userMessage(second, first)).toBe('已选择：规则（AuditRule · concept）')
    await pick()
    await resolveClarify(second, { action: 'select', name: 'Group' })
    expect(userMessage(turns.value[2], second)).toBe('已选择：分组（Group）')
    expect(vi.mocked(askStream).mock.calls.slice(1).map(([body]) => body)).toEqual([
      { question, conversationId, resumeRunId: 'a', selectedEntities: ['AuditRule'] },
      { question, conversationId, resumeRunId: 'b', selectedEntities: ['Group'] }
    ])
    expect(draft.value).toBe('尚未提交的新问题')
  })

  it('restores a selection and confirms only the latest pending definitions', async () => {
    const { restoreConversation, turns, resolveClarify, canResume } = useAskStream()
    const parent = stored('a', 'resumed', { clarify: select })
    const child = stored('b', 'clarify', { resumeRunId: 'a', selectedEntities: ['ParserRule'], clarify: confirm })
    restoreConversation([parent, child])
    const [first, second] = turns.value
    expect(first.clarify?.message).toBe(select.message)
    expect(userMessage(second, first)).toContain('ParserRule')
    expect(second.clarify?.definitions).toEqual(confirm.definitions)
    expect(canResume(second)).toBe(true)
    const decision = { resumeRunId: 'b', selectedEntities: ['ParserRule'], confirm: true }
    vi.mocked(askStream).mockImplementationOnce(async (_, emit) => {
      emit('run', { runId: 'c', conversationId: 'conv-saved', ...decision })
      emit('answer', { answer: '共 10 条' })
    })
    await resolveClarify(second, { action: 'select', name: 'ParserRule' })
    await resolveClarify(second, { action: 'confirm' })
    expect(vi.mocked(askStream).mock.calls.map(([body]) => body)).toEqual([
      { question, conversationId: 'conv-saved', resumeRunId: 'b', confirm: true }
    ])
    expect(userMessage(turns.value[2], second)).toBe('已确认本次口径')
    const answer = stored('c', 'answered', decision)
    expect(userMessage(turnFromRunView(answer), second)).toBe('已确认本次口径')
    expect(userMessage(turnFromRunView(answer))).toContain(question)
  })

  it('keeps a restored selection locked while its own stream is active', async () => {
    const { send, busy, restoreConversation, turns, resolveClarify } = useAskStream()
    let finishOld!: () => void
    let finishNew!: () => void
    vi.mocked(askStream)
      .mockImplementationOnce(() => new Promise<void>(resolve => { finishOld = resolve }))
      .mockImplementationOnce(() => new Promise<void>(resolve => { finishNew = resolve }))
    const old = send('先前的问题')
    restoreConversation([stored('a', 'clarify', { clarify: select })])
    const next = resolveClarify(turns.value[0], { action: 'select', name: 'ParserRule' })
    finishOld()
    await old
    expect(busy.value).toBe(true)
    expect(vi.mocked(askStream).mock.calls[1][0]).toEqual({
      question, conversationId: 'conv-saved', resumeRunId: 'a', selectedEntities: ['ParserRule']
    })
    finishNew()
    await next
    expect(busy.value).toBe(false)
  })

  it('never replays a claimed, superseded, malformed, revise or legacy pause', async () => {
    const { restoreConversation, turns, resolveClarify, canResume } = useAskStream()
    const pending = stored('a', 'clarify', { clarify: select })
    restoreConversation([pending, stored('b', 'answered', {})])
    await resolveClarify(turns.value[0], { action: 'select', name: 'ParserRule' })
    for (const view of [
      stored('a', 'resumed', { clarify: select }),
      stored('', 'clarify', { clarify: select }),
      stored('a', 'clarify', { clarify: { ...select, action: 'revise' } }),
      stored('a', 'clarify', { clarify: { ...select, action: undefined } }),
      stored('a', 'clarify', { clarify: { ...select, candidates: ['ParserRule', { labelZh: '规则' }] } }),
      stored('a', 'clarify', { clarify: { ...confirm, definitions: [' '] } })
    ]) {
      restoreConversation([view])
      const [turn] = turns.value
      expect(canResume(turn)).toBe(false)
      await resolveClarify(turn, { action: 'select', name: 'ParserRule' })
      await resolveClarify(turn, { action: 'confirm' })
    }
    expect(askStream).not.toHaveBeenCalled()
  })

  it('sends follow-ups under the conversation of the first run and starts over after clearing', async () => {
    const { turns, send, clearTurns } = useAskStream()

    await send('最近一天高危告警最多的资产')
    await send('只看生产环境')

    const bodies = () => vi.mocked(askStream).mock.calls.map((call) => call[0])
    expect(bodies()[0]).toEqual({
      question: '最近一天高危告警最多的资产',
      history: [],
      conversationId: undefined,
      selectedEntities: []
    })
    expect(bodies()[1]).toEqual({
      question: '只看生产环境',
      history: [
        { role: 'user', content: '最近一天高危告警最多的资产' },
        { role: 'assistant', content: '回答 1' }
      ],
      conversationId: 'conv-1',
      selectedEntities: []
    })
    expect(turns.value.map((turn) => turn.runId)).toEqual(['run-1', 'run-2'])

    clearTurns()
    await send('换个问题')
    expect(bodies()[2]).toEqual({
      question: '换个问题',
      history: [],
      conversationId: undefined,
      selectedEntities: []
    })
  })

  it('restores a saved conversation and continues under its id', async () => {
    const { turns, send, restoreConversation } = useAskStream()
    restoreConversation([
      {
        run: {
          id: 'run-9',
          conversationId: 'conv-saved',
          userName: 'alice',
          question: '历史问题',
          history: [],
          status: 'answered',
          answer: '历史回答',
          sql: null,
          evidence: {},
          error: null,
          createdAt: 1,
          elapsedMs: 1
        },
        rating: null
      }
    ])
    expect(turns.value).toHaveLength(1)
    expect(turns.value[0].conversationId).toBe('conv-saved')

    await send('接着问')
    expect(vi.mocked(askStream).mock.calls.at(-1)?.[0]).toEqual({
      question: '接着问',
      history: [
        { role: 'user', content: '历史问题' },
        { role: 'assistant', content: '历史回答' }
      ],
      conversationId: 'conv-saved',
      selectedEntities: []
    })
  })
})

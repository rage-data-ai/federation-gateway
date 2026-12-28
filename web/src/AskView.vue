<script setup lang="ts">
import { computed, onMounted, onServerPrefetch, ref, watch } from 'vue'
import { getOntology } from './api'
import { askSamples } from './askSamples'
import AskAnswerClarify from './components/ask/AskAnswerClarify.vue'
import AskFeedback from './components/ask/AskFeedback.vue'
import AskHistory from './components/ask/AskHistory.vue'
import AskKnowledge from './components/ask/AskKnowledge.vue'
import AskPrompts from './components/ask/AskPrompts.vue'
import AskSuggestions from './components/ask/AskSuggestions.vue'
import {
  STAGE_LABEL,
  SQL_STATUS,
  lastStage,
  userMessage,
  useAskStream,
  type AskNodeRun
} from './composables/useAskStream'
import { useAskLlmStatus } from './composables/useAskLlmStatus'
import type { AskRunView } from './types'

function nodeStatus(run: AskNodeRun): string {
  if (run.status === 'error') return '失败'
  if (run.status === 'running') return '进行中'
  if (run.outcome === 'clarify') return '需要澄清'
  if (run.outputs.partial === true) return '未执行 SQL'
  if (run.outcome === 'answered') return '已作答'
  return '完成'
}

function nodeSummary(run: AskNodeRun): string {
  const out = run.outputs
  if (run.error) return run.error
  if (typeof out.message === 'string') return out.message
  if (run.status !== 'ok') return ''
  switch (run.nodeId) {
    case 'knowledge':
      if (out.guidance === true) return '这个问题与问数无关，已说明如何提问'
      if (run.outcome === 'answered') return '直接采用已审核的知识库回答'
      if (out.hitCount === 0) return '未命中，继续匹配本体'
      if (typeof out.hitCount === 'number') return `命中 ${out.hitCount} 条，继续匹配本体`
      break
    case 'ontology_align': {
      if (out.guidance === true) return '这个问题与问数无关，已说明如何提问'
      if (out.status === 'ambiguous') return '匹配到多个业务对象，等待用户选择'
      if (out.reviewPending === true) return '初次未匹配，交由模型复核'
      if (Array.isArray(out.concepts) && out.concepts.length) {
        return `已匹配：${out.concepts.slice(0, 3).join('、')}${out.concepts.length > 3 ? '等' : ''}`
      }
      if (run.outcome === 'clarify') return '未能确定业务对象'
      break
    }
    case 'alignment_review':
      if (out.status === 'matched' && Array.isArray(out.concepts)) {
        return `已复核：${out.concepts.join('、')}（仅校验 SQL，未查询数据）`
      }
      if (out.status === 'no_candidate') return '现有映射未提供足够证据'
      if (out.status === 'unverified') return '候选对象的 SQL 未通过校验'
      if (out.status === 'unavailable') return '暂时无法完成模型复核'
      break
    case 'check_answerability':
      if (run.outcome === 'clarify') {
        if (out.answerable === false && typeof out.suggestion === 'string') return out.suggestion
        if (Array.isArray(out.definitions) && out.definitions.length) return '请核对未审定的业务口径'
      }
      break
    case 'metadata':
      if (Array.isArray(out.unmappedConcepts) && out.unmappedConcepts.length) return '存在未映射的概念'
      if (run.outcome === 'clarify') return '表或列未通过核对'
      if (Array.isArray(out.tables)) return `已核对 ${out.tables.length} 张表`
      break
    case 'insight':
      if (typeof out.rowCount === 'number') return `查询返回 ${out.rowCount} 行`
  }
  return ''
}

const { status, statusError, ready, needsKey, openLlmSettings } = useAskLlmStatus()
const {
  turns,
  draft,
  busy,
  scroller,
  send,
  canResume,
  resolveClarify,
  stop,
  clearTurns,
  restoreConversation,
  onKey
} = useAskStream()

const VIEWS = [
  { key: 'chat', label: '对话' },
  { key: 'suggestions', label: '建议' },
  { key: 'prompts', label: '提示词' },
  { key: 'knowledge', label: '知识' }
] as const
const view = ref<(typeof VIEWS)[number]['key']>('chat')
const historyRevision = ref(0)
const samples = ref<string[]>([])
const samplesReady = ref(false)
const activeConversationId = computed(
  () => turns.value.find((turn) => turn.conversationId)?.conversationId || ''
)

watch(busy, (now, was) => {
  if (was && !now && turns.value.some((turn) => turn.runId)) {
    historyRevision.value += 1
  }
})

watch(
  () => turns.value.length,
  (count) => {
    if (count === 0) {
      void loadSamples()
    }
  }
)

async function loadSamples() {
  samplesReady.value = false
  try {
    samples.value = askSamples(await getOntology())
  } catch {
    samples.value = []
  } finally {
    samplesReady.value = true
  }
}

onServerPrefetch(loadSamples)
onMounted(() => {
  void loadSamples()
})

function openConversation(views: AskRunView[]) {
  restoreConversation(views)
}

function startNewConversation() {
  clearTurns()
}

function onConversationDeleted(conversationId: string) {
  if (conversationId && conversationId === activeConversationId.value) {
    clearTurns()
  }
  historyRevision.value += 1
}

function onHistoryCleared() {
  clearTurns()
  historyRevision.value += 1
}
</script>

<template>
  <section class="ask" aria-labelledby="ask-title">
    <header class="module-head">
      <div class="head-main">
        <h1 id="ask-title">智能问数</h1>
        <nav class="views" aria-label="问数视图">
          <button
            v-for="item in VIEWS"
            :key="item.key"
            class="ghost"
            :class="{ active: view === item.key }"
            type="button"
            :aria-current="view === item.key ? 'page' : undefined"
            @click="view = item.key"
          >
            {{ item.label }}
          </button>
        </nav>
      </div>
      <div class="head-side" :class="{ offstage: view !== 'chat' }">
        <button v-if="status && !ready" class="link" type="button" @click="openLlmSettings">{{ needsKey ? '填写 API Key' : '未配置，去设置' }}</button>
        <span v-else-if="status" class="head-note">{{ status.protocol }} · {{ status.model }}</span>
        <button type="button" :disabled="busy || !turns.length" @click="startNewConversation">新对话</button>
      </div>
    </header>
    <AskSuggestions v-if="view === 'suggestions'" />
    <AskPrompts v-else-if="view === 'prompts'" />
    <AskKnowledge v-else-if="view === 'knowledge'" />
    <div v-show="view === 'chat'" class="chat-layout">
      <AskHistory
        :active-id="activeConversationId"
        :revision="historyRevision"
        :busy="busy"
        @select="openConversation"
        @create="startNewConversation"
        @deleted="onConversationDeleted"
        @cleared="onHistoryCleared"
      />
    <div
      ref="scroller"
      class="thread"
      role="log"
      aria-live="polite"
      aria-relevant="additions"
      :aria-busy="busy ? 'true' : undefined"
      aria-label="问数对话记录"
    >
      <div v-if="!turns.length" class="welcome">
        <h2>智能问数</h2>
        <p class="hint">用业务语言提问。遇到歧义或未审定的口径时，会先请你确认。</p>
        <p v-if="statusError" class="err" role="alert">{{ statusError }}</p>
        <div class="samples" role="group" aria-label="默认问题">
          <p class="hint" id="ask-samples-hint">默认问题按当前本体生成</p>
          <p v-if="!samplesReady" class="hint">正在读取当前本体…</p>
          <p v-else-if="!samples.length" class="hint">当前本体里还没有可问的业务对象，请先配置本体后再提问。</p>
          <button
            v-for="item in samples"
            :key="item"
            class="ghost"
            type="button"
            :disabled="busy"
            :aria-describedby="'ask-samples-hint'"
            @click="send(item)"
          >
            {{ item }}
          </button>
        </div>
      </div>

      <article v-for="(turn, idx) in turns" :key="idx" class="turn" :aria-label="`回合 ${idx + 1}`">
        <p class="question">{{ userMessage(turn, turns[idx - 1]) }}</p>

        <div class="reply">
          <div class="trace-head">
            <button
              class="link"
              type="button"
              :aria-expanded="turn.showTrace ? 'true' : 'false'"
              :aria-controls="`ask-trace-${idx}`"
              @click="turn.showTrace = !turn.showTrace"
            >
              {{ turn.showTrace ? '收起过程' : '展开过程' }}
            </button>
            <span v-if="!turn.done" class="live" role="status" aria-live="polite">{{ lastStage(turn) }}</span>
          </div>

          <div v-if="turn.showTrace" :id="`ask-trace-${idx}`" class="trace">
            <section v-if="turn.nodeRuns?.length" class="step">
              <h4>执行步骤</h4>
              <ol class="node-runs">
              <li
                v-for="(run, nidx) in turn.nodeRuns"
                :key="`${run.nodeId}-${nidx}`"
                class="node-run"
              >
                <div class="node-head">
                  <strong>{{ run.title || run.nodeId }}</strong>
                  <span class="node-status" :class="{ failed: run.status === 'error', 'needs-input': run.outcome === 'clarify' }">
                    {{ nodeStatus(run) }}
                  </span>
                  <span v-if="run.durationMs != null" class="node-time">{{ run.durationMs }} ms</span>
                </div>
                <p v-if="nodeSummary(run)" class="node-summary">{{ nodeSummary(run) }}</p>
                <details v-if="Object.keys(run.inputs).length || Object.keys(run.outputs).length">
                  <summary>输入与输出</summary>
                  <pre class="sql">{{ JSON.stringify({ 输入: run.inputs, 输出: run.outputs }, null, 2) }}</pre>
                </details>
              </li>
              </ol>
            </section>

            <!-- 无 nodeRuns 时的旧轨迹回退 -->
            <template v-if="!turn.nodeRuns?.length">
              <section v-if="turn.align || turn.ontology" class="step">
                <h4>
                  <span class="tag">{{ STAGE_LABEL.ontology }}</span>
                  对齐出参（本体步骤）
                  <em v-if="turn.align">status={{ turn.align.status }} · 置信度 {{ turn.align.confidence }}</em>
                </h4>
                <ul class="chips">
                  <li
                    v-for="hit in (turn.align?.hits as Array<Record<string, unknown>> | undefined) || turn.ontology?.matches || []"
                    :key="String(hit.name || hit.matchedText)"
                  >
                    「{{ hit.matchedText || hit.name }}」→ {{ hit.labelZh || hit.name }}
                    <em>{{ hit.kind }} {{ hit.score }}</em>
                  </li>
                </ul>
              </section>
              <section v-if="turn.metadata" class="step">
                <h4><span class="tag">{{ STAGE_LABEL.metadata }}</span>核对映射表</h4>
                <p v-for="t in turn.metadata.tables || []" :key="t.table" class="line">
                  <code>{{ t.table }}</code>（{{ t.concept }}）
                </p>
              </section>
            </template>

            <section v-for="(item, sidx) in turn.sqls" :key="`s${sidx}`" class="step">
              <h4>
                <span class="tag">SQL</span>
                Insight 工具调用
                <em :class="item.status">{{ (item.status && SQL_STATUS[item.status]) || item.status || (item.error ? '失败' : '') }}</em>
              </h4>
              <pre class="sql">{{ item.sql }}</pre>
              <p v-if="item.message || item.error" class="line warn">{{ item.message || item.error }}</p>
            </section>

            <section v-if="turn.agentThoughts?.length" class="step">
              <h4><span class="tag">{{ STAGE_LABEL.agent }}</span>Insight 推理</h4>
              <p v-for="(thought, tidx) in turn.agentThoughts" :key="tidx" class="line">{{ thought }}</p>
            </section>
          </div>

          <p v-if="turn.error" class="err banner" role="alert">{{ turn.error }}</p>

          <AskAnswerClarify
            :clarify="turn.clarify"
            :answer="turn.answer"
            :resumed="turn.resumed"
            :can-reply="canResume(turn)"
            @decide="resolveClarify(turn, $event)"
          />
          <AskFeedback
            v-if="turn.done && turn.runId"
            :run-id="turn.runId"
            :answered="!!turn.answer"
            :rating="turn.rating"
            @rated="turn.rating = $event"
          />
        </div>
      </article>
    </div>
    </div>

    <p v-if="view === 'chat' && status && !ready" id="ask-limit" class="hint limit" role="status">
      {{ needsKey ? `${status.model} 未填写 API Key` : '未配置大模型' }}，仍可提问。当前仅支持本体与元数据检查，不执行 SQL。
    </p>
    <footer v-show="view === 'chat'" class="composer" role="region" aria-label="提问区">
      <label class="sr-only" for="ask-draft">问题输入</label>
      <textarea
        id="ask-draft"
        v-model="draft"
        rows="2"
        placeholder="用业务语言提问。Enter 发送，Shift+Enter 换行"
        aria-label="问题输入"
        :aria-describedby="status && !ready ? 'ask-limit' : undefined"
        @keydown="onKey"
      />
      <div class="composer-actions">
        <button v-if="busy" type="button" aria-label="停止问数" @click="stop">停止</button>
        <button
          v-else
          class="primary"
          type="button"
          :disabled="!draft.trim()"
          aria-label="发送问题"
          @click="send()"
        >
          发送
        </button>
      </div>
    </footer>
  </section>
</template>

<style scoped>
.ask {
  display: flex;
  flex-direction: column;
  min-height: 0;
  flex: 1;
}

.head-main {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px 16px;
}

.app-badge {
  margin: 0;
  font-size: 12px;
  color: var(--muted);
}

.pad {
  margin: 0 16px;
}

/* 切到建议时只是藏起来、仍然占位，标题栏高度不跟着跳。 */
.offstage {
  visibility: hidden;
}

.views {
  display: flex;
  gap: 2px;
}

.views button {
  padding: 4px 12px;
  color: var(--muted);
  font-size: 13px;
}

.views button.active {
  background: var(--panel-2);
  color: var(--text);
  font-weight: 600;
}

.chat-layout {
  display: flex;
  flex: 1;
  min-height: 0;
}

.thread {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow: auto;
  padding: 16px 20px 24px;
}

.welcome {
  max-width: 720px;
  margin: 8vh auto 0;
  text-align: center;
}

.welcome h2 {
  margin: 0 0 8px;
  font-size: 20px;
}

.samples {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 8px;
  margin-top: 20px;
  text-align: left;
}

.samples .hint {
  margin: 0;
}

.samples button {
  border-color: var(--line);
  text-align: left;
  line-height: 1.5;
  white-space: normal;
}

.turn {
  max-width: 980px;
  margin: 0 auto 22px;
}

.question {
  margin: 0 0 10px auto;
  width: fit-content;
  max-width: 80%;
  padding: 9px 14px;
  border-radius: 12px 12px 2px 12px;
  background: var(--accent);
  color: #fff;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.reply {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.trace-head {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 12px;
}

.live {
  color: var(--muted);
}

.live::before {
  content: '';
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 6px;
  border-radius: 50%;
  background: var(--accent);
  animation: pulse 1s ease-in-out infinite;
}

@keyframes pulse {
  50% { opacity: 0.3; }
}

.trace {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-left: 12px;
  border-left: 2px solid var(--line);
}

.step h4 {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin: 0 0 4px;
  font-size: 13px;
  font-weight: 600;
}

.step h4 em,
.chips em {
  font-style: normal;
  font-weight: 400;
  color: var(--muted);
  font-size: 12px;
}

.step h4 em.executed { color: var(--ok); }
.step h4 em.rejected,
.step h4 em.failed { color: var(--err); }

.tag {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--panel-2);
  border: 1px solid var(--line);
  font-size: 11px;
  font-weight: 500;
}

.chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
  font-size: 12px;
}

.chips li {
  padding: 2px 8px;
  border-radius: 10px;
  background: var(--panel-2);
}

.line {
  margin: 2px 0;
  font-size: 12px;
}

.line code {
  margin-right: 6px;
  font-size: 12px;
}

.warn {
  color: var(--warn);
}

.node-runs {
  margin: 0;
  padding-inline-start: 22px;
}

.node-run {
  min-width: 0;
  padding: 6px 0;
  border-bottom: 1px solid var(--line);
  font-size: 13px;
}

.node-run::marker,
.node-time,
.node-summary {
  color: var(--muted);
}

.node-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
}

.node-status,
.node-time,
.node-summary {
  font-size: 12px;
}

.node-status.failed { color: var(--err); }
.node-status.needs-input { color: var(--warn); }

.node-summary {
  margin: 3px 0 0;
  overflow-wrap: anywhere;
}

.node-run summary {
  width: fit-content;
  margin-top: 3px;
  cursor: pointer;
  font-size: 12px;
  color: var(--muted);
}

.node-run pre {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.sql {
  margin: 4px 0;
  font-size: 12px;
}

.limit {
  margin: 0;
  padding: 6px 20px;
  font-size: 13px;
}

.composer {
  display: flex;
  gap: 10px;
  align-items: flex-end;
  padding: 10px 20px 14px;
  border-top: 1px solid var(--line);
  background: var(--panel);
}

.composer textarea {
  flex: 1;
  resize: none;
  font-family: inherit;
  line-height: 1.5;
}

.composer-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}
</style>

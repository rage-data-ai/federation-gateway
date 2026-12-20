<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import AskAnswerClarify from './components/ask/AskAnswerClarify.vue'
import AskFeedback from './components/ask/AskFeedback.vue'
import AskHistory from './components/ask/AskHistory.vue'
import AskKnowledge from './components/ask/AskKnowledge.vue'
import AskPrompts from './components/ask/AskPrompts.vue'
import AskSuggestions from './components/ask/AskSuggestions.vue'
import {
  SAMPLES,
  STAGE_LABEL,
  SQL_STATUS,
  lastStage,
  useAskStream
} from './composables/useAskStream'
import { useAskLlmStatus } from './composables/useAskLlmStatus'
import type { AskRunView } from './types'

function formatParam(value: unknown): string {
  if (value === undefined) {
    return '—'
  }
  if (value === null) {
    return 'null'
  }
  if (typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean') {
    return String(value)
  }
  try {
    return JSON.stringify(value)
  } catch {
    return String(value)
  }
}

const { status, statusError, ready, needsKey, openLlmSettings } = useAskLlmStatus()
const {
  turns,
  draft,
  busy,
  scroller,
  send,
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
const activeConversationId = computed(
  () => turns.value.find((turn) => turn.conversationId)?.conversationId || ''
)

watch(busy, (now, was) => {
  if (was && !now && turns.value.some((turn) => turn.runId)) {
    historyRevision.value += 1
  }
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
        @select="openConversation"
        @create="startNewConversation"
        @deleted="onConversationDeleted"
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
        <p class="hint">用业务语言提问：按 Dify 风格 DAG 逐步执行，每块都有输入/输出参数；口径缺失时会先澄清。</p>
        <p v-if="statusError" class="err" role="alert">{{ statusError }}</p>
        <p v-else-if="needsKey" class="err" role="status">
          已选择 {{ status?.model }}，还差 API Key。
          <button class="link" type="button" @click="openLlmSettings">去填写</button>
        </p>
        <p v-else-if="status && !ready" class="err" role="status">
          还没有配置大模型。
          <button class="link" type="button" @click="openLlmSettings">去配置</button>
        </p>
        <div class="samples" role="group" aria-label="默认问题">
          <p class="hint" id="ask-samples-hint">默认问题</p>
          <button
            v-for="item in SAMPLES"
            :key="item"
            class="ghost"
            type="button"
            :disabled="!ready"
            :aria-describedby="'ask-samples-hint'"
            @click="send(item)"
          >
            {{ item }}
          </button>
        </div>
      </div>

      <article v-for="(turn, idx) in turns" :key="idx" class="turn" :aria-label="`回合 ${idx + 1}`">
        <p class="question">{{ turn.question }}</p>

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
            <!-- 过程只按 DAG 步骤展示；对齐/可答性等都是本体步骤出参，不再单独冒充一步 -->
            <section v-if="turn.nodeRuns?.length" class="step">
              <h4><span class="tag">DAG</span>步骤证据（输入参数 / 输出参数）</h4>
              <div
                v-for="(run, nidx) in turn.nodeRuns"
                :key="`${run.nodeId}-${nidx}`"
                class="line node-run"
                :class="run.status"
              >
                <strong>{{ run.title || run.nodeId }}</strong>
                <em>{{ run.type }}</em>
                <em>{{ run.status }}</em>
                <em v-if="run.outcome">→ {{ run.outcome }}</em>
                <em v-if="run.durationMs != null">{{ run.durationMs }}ms</em>
                <p v-if="run.error" class="warn">{{ run.error }}</p>
                <ul
                  v-if="run.nodeId === 'ontology_align' && Array.isArray(run.outputs?.hits) && run.outputs.hits.length"
                  class="chips"
                >
                  <li
                    v-for="hit in run.outputs.hits as Array<Record<string, unknown>>"
                    :key="String(hit.name || hit.matchedText)"
                  >
                    「{{ hit.matchedText || hit.name }}」→ {{ hit.labelZh || hit.name }}
                    <em>{{ hit.kind }} {{ hit.score }}</em>
                  </li>
                </ul>
                <p
                  v-if="run.nodeId === 'check_answerability' && typeof run.outputs?.suggestion === 'string'"
                  class="line"
                >
                  {{ run.outputs.suggestion }}
                </p>
                <p
                  v-if="run.nodeId === 'resolve_concept_tables' && typeof run.outputs?.howConceptTables === 'string'"
                  class="line"
                >
                  表映射来源：{{ run.outputs.howConceptTables }}
                </p>
                <ul
                  v-if="run.nodeId === 'resolve_concept_tables' && Array.isArray(run.outputs?.conceptTableDerivation)"
                  class="chips"
                >
                  <li
                    v-for="(row, didx) in run.outputs.conceptTableDerivation as Array<Record<string, unknown>>"
                    :key="String(row.concept || didx)"
                  >
                    {{ row.concept }} → <code>{{ row.table || '无映射' }}</code>
                    <em>{{ row.lookup }}</em>
                  </li>
                </ul>
                <ul v-if="run.inputParams?.length" class="params">
                  <li v-for="param in run.inputParams" :key="`in-${run.nodeId}-${param.name}`">
                    <code>{{ param.name }}</code>
                    <em v-if="param.selector?.length">← {{ param.selector.join('.') }}</em>
                    <span>{{ formatParam(param.value) }}</span>
                  </li>
                </ul>
                <ul v-if="run.outputParams?.length" class="params">
                  <li v-for="param in run.outputParams" :key="`out-${run.nodeId}-${param.name}`">
                    <code>{{ param.name }}</code>
                    <em>{{ param.type || 'any' }}</em>
                    <span>{{ formatParam(param.value) }}</span>
                  </li>
                </ul>
                <details v-if="Object.keys(run.inputs || {}).length">
                  <summary>入参 JSON</summary>
                  <pre class="sql">{{ JSON.stringify(run.inputs, null, 2) }}</pre>
                </details>
                <details v-if="Object.keys(run.outputs || {}).length">
                  <summary>出参 JSON</summary>
                  <pre class="sql">{{ JSON.stringify(run.outputs, null, 2) }}</pre>
                </details>
              </div>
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
            :busy="busy"
            :can-reply="idx === turns.length - 1"
            @pick="(opt, idx) => resolveClarify(opt, idx)"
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

    <footer v-show="view === 'chat'" class="composer" role="region" aria-label="提问区">
      <label class="sr-only" for="ask-draft">问题输入</label>
      <textarea
        id="ask-draft"
        v-model="draft"
        rows="2"
        :disabled="!ready && !!status"
        placeholder="用业务语言提问。Enter 发送，Shift+Enter 换行"
        aria-label="问题输入"
        :aria-invalid="status && !ready ? 'true' : undefined"
        @keydown="onKey"
      />
      <div class="composer-actions">
        <button v-if="busy" type="button" aria-label="停止问数" @click="stop">停止</button>
        <button
          v-else
          class="primary"
          type="button"
          :disabled="!draft.trim() || (!ready && !!status)"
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

.node-run {
  padding: 6px 0;
  border-bottom: 1px solid var(--line);
}

.node-run em {
  margin-left: 6px;
  font-style: normal;
  font-size: 11px;
  color: var(--muted);
}

.node-run.error strong {
  color: var(--err);
}

.node-run .params {
  margin: 6px 0 0;
  padding: 0;
  list-style: none;
  font-size: 12px;
}

.node-run .params li {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 2px 0;
}

.node-run .params span {
  color: var(--muted);
  word-break: break-all;
}

.node-run details {
  margin-top: 4px;
}

.node-run summary {
  cursor: pointer;
  font-size: 12px;
  color: var(--muted);
}

.sql {
  margin: 4px 0;
  font-size: 12px;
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

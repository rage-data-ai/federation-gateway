<script setup lang="ts">
import { SOURCE_LABEL, cell, type AskClarify, type AskDecision } from '../../composables/useAskStream'

defineProps<{
  clarify?: AskClarify | null
  answer?: {
    answer?: string
    columns?: Array<{ name: string }>
    rows?: unknown[][]
    rowCount?: number
    caliber?: Array<{ source?: string; item?: string; detail?: string }>
    steps?: string[]
    sql?: string
  } | null
  resumed?: boolean
  canReply?: boolean
}>()

defineEmits<{
  decide: [choice: AskDecision]
}>()
</script>

<template>
  <div v-if="clarify" class="clarify" role="group" :aria-label="clarify.message">
    <p>
      <strong v-if="resumed">已处理</strong>
      <strong v-else-if="clarify.action === 'revise'">需补充</strong>
      <strong v-else-if="!canReply">仅供查看</strong>
      <strong v-else>{{ clarify.action === 'confirm' ? '待确认' : '请选择一项' }}</strong>
      {{ clarify.message }}
    </p>
    <ul v-if="clarify.definitions.length" aria-label="本次口径">
      <li v-for="(definition, idx) in clarify.definitions" :key="idx">{{ definition }}</li>
    </ul>
    <div v-if="canReply && clarify.action === 'select'" class="options">
      <button
        v-for="item in clarify.candidates"
        :key="item.name"
        type="button"
        @click="$emit('decide', { action: 'select', name: item.name })"
      >
        {{ item.label }}
      </button>
    </div>
    <button
      v-else-if="canReply && clarify.action === 'confirm'"
      type="button"
      class="primary"
      @click="$emit('decide', { action: 'confirm' })"
    >
      确认本次口径并继续
    </button>
    <p v-else-if="clarify.candidates.length" class="hint">
      {{ clarify.candidates.map(item => item.label).join('、') }}
    </p>
  </div>

  <div v-if="answer" class="answer" aria-live="polite">
    <p class="conclusion">{{ answer.answer }}</p>
    <div v-if="answer.columns?.length" class="table-wrap">
      <table>
        <thead>
          <tr><th v-for="col in answer.columns" :key="col.name">{{ col.name }}</th></tr>
        </thead>
        <tbody>
          <tr v-for="(row, ridx) in answer.rows" :key="ridx">
            <td v-for="(value, cidx) in row" :key="cidx" :class="{ nulls: value === null }" :title="cell(value)">{{ cell(value) }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-if="(answer.rowCount || 0) > (answer.rows?.length || 0)" class="hint small">
      共 {{ answer.rowCount }} 行，仅展示前 {{ answer.rows?.length || 0 }} 行
    </p>
    <div v-if="answer.steps?.length" class="caliber">
      <h4>推理步骤</h4>
      <ul>
        <li v-for="(step, sidx) in answer.steps" :key="sidx">{{ step }}</li>
      </ul>
    </div>
    <div v-if="answer.caliber?.length" class="caliber">
      <h4>口径来源</h4>
      <ul>
        <li v-for="(c, cidx) in answer.caliber" :key="cidx">
          <span class="source" :class="c.source">{{ SOURCE_LABEL[c.source || ''] || c.source }}</span>
          <b>{{ c.item }}</b> <span class="hint">{{ c.detail }}</span>
        </li>
      </ul>
    </div>
    <details v-if="answer.sql" class="final-sql">
      <summary>最终 SQL</summary>
      <pre class="sql">{{ answer.sql }}</pre>
    </details>
  </div>
</template>

<style scoped>
.clarify,
.answer {
  padding: 12px 14px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--panel);
}

.clarify {
  display: grid;
  justify-items: start;
  gap: 8px;
  font-size: 14px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.clarify p,
.clarify ul {
  margin: 0;
  white-space: pre-wrap;
}

.clarify ul {
  padding-left: 1.4em;
}

.clarify strong,
.clarify .hint {
  color: var(--muted);
  font-size: 13px;
}

.clarify strong {
  margin-right: 6px;
}

.clarify button {
  padding: 5px 10px;
  text-align: left;
  white-space: normal;
  overflow-wrap: anywhere;
}

.options button:hover {
  border-color: var(--accent-2);
}

.options {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.conclusion {
  margin: 0 0 10px;
  line-height: 1.6;
  white-space: pre-wrap;
}

.small {
  margin: 6px 0 0;
  font-size: 12px;
}

.caliber h4 {
  margin: 12px 0 6px;
  font-size: 13px;
}

.caliber ul {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 13px;
}

.caliber code {
  margin-right: 6px;
  font-size: 12px;
}

.source {
  display: inline-block;
  min-width: 56px;
  margin-right: 6px;
  padding: 0 6px;
  border-radius: 4px;
  font-size: 11px;
  text-align: center;
  border: 1px solid var(--line);
}

.source.ontology { color: var(--ok); border-color: var(--ok); }
.source.inferred { color: var(--warn); border-color: var(--warn); }
.source.user { color: var(--accent-2); border-color: var(--accent-2); }

.final-sql {
  margin-top: 10px;
  font-size: 12px;
  color: var(--muted);
}

.sql {
  margin: 4px 0;
  font-size: 12px;
}
</style>

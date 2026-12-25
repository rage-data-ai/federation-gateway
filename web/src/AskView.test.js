import { h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { describe, expect, it, vi } from 'vitest'
import AskView from './AskView.vue'
import AskAnswerClarify from './components/ask/AskAnswerClarify.vue'
import { applyEvent, emptyTurn } from './composables/useAskStream'

vi.mock('./api', () => ({
  getOntology: vi.fn(async () => ({
    concepts: [
      {
        name: 'mysql81/tsoc/dept_type',
        iri: 'https://example.test#mysql81/tsoc/dept_type',
        table: 'mysql81.tsoc.dept_type'
      },
      {
        name: 'mysql81/tsoc/parser_rule',
        iri: 'https://example.test#mysql81/tsoc/parser_rule',
        table: 'mysql81.tsoc.parser_rule'
      }
    ],
    attributes: [
      {
        name: 'mysql81/tsoc/dept_type#isuse',
        domain: 'https://example.test#mysql81/tsoc/dept_type',
        column: 'isuse',
        codeList: 'DeptType_Isuse'
      },
      {
        name: 'mysql81/tsoc/dept_type#log_object_name',
        domain: 'https://example.test#mysql81/tsoc/dept_type',
        column: 'log_object_name',
        labelZh: '数据对象名称'
      },
      {
        name: 'mysql81/tsoc/parser_rule#rule_name',
        domain: 'https://example.test#mysql81/tsoc/parser_rule',
        column: 'rule_name',
        labelZh: '规则名称'
      }
    ],
    relations: [
      {
        name: 'mysql81/tsoc/parser_rule#dept_type',
        domain: 'https://example.test#mysql81/tsoc/parser_rule',
        range: 'https://example.test#mysql81/tsoc/dept_type'
      }
    ]
  }))
}))

vi.mock('./composables/useAskLlmStatus', () => ({
  useAskLlmStatus: () => ({ status: { configured: false }, ready: false })
}))

vi.mock('./composables/useAskStream', async (importOriginal) => {
  const stream = await importOriginal()
  return {
    ...stream,
    useAskStream() {
      const chat = stream.useAskStream()
      chat.draft.value = '核对本体映射'
      return chat
    }
  }
})

function renderClarify(payload, canReply = true) {
  const turn = emptyTurn('有多少条规则？')
  applyEvent(turn, 'clarify', payload)
  return renderToString(h(AskAnswerClarify, { clarify: turn.clarify, canReply, resumed: !canReply }))
}

describe('问数交互', () => {
  it('未配置大模型时保留样例、输入和发送，并说明限制', async () => {
    const html = await renderToString(h(AskView))
    expect(html).toContain('仅支持本体与元数据检查')
    expect(html).toContain('核对本体映射')
    const composer = html.match(/<footer\b.*?<\/footer>/s)?.[0]
    expect(composer).toContain('发送问题')
    expect(composer).not.toContain('disabled')
    const samples = html.match(/<div class="samples".*?<\/div>/s)?.[0]
    expect(samples).toContain('<button')
    expect(samples).not.toContain('disabled')
  })

  it('同名选项显示实体名；已处理回合保留可读内容，不再展示按钮', async () => {
    const select = {
      action: 'select',
      message: '请选择规则',
      candidates: ['ParserRule', 'AuditRule'].map(name => ({ name, labelZh: '规则', kind: 'concept' }))
    }
    const html = await renderClarify(select)
    expect(html.match(/<button/g)).toHaveLength(2)
    expect(html).toContain('规则（ParserRule · concept）')
    expect(html).toContain('规则（AuditRule · concept）')
    const past = await renderClarify(select, false)
    expect(past).toContain('已处理')
    expect(past).toContain('AuditRule')
    expect(past).not.toContain('<button')
  })

  it('确认前列出口径；补充问题不生成按钮', async () => {
    const html = await renderClarify({
      action: 'confirm', message: '请确认', definitions: ['仅统计启用规则', '排除测试组']
    })
    expect(html.match(/<li\b/g)).toHaveLength(2)
    expect(html).toContain('仅统计启用规则')
    expect(html).toContain('排除测试组')
    expect(html.match(/<button/g)).toHaveLength(1)
    expect(html).toContain('确认本次口径并继续')
    const revise = await renderClarify({ action: 'revise', message: '请补充映射' })
    expect(revise).toContain('请补充映射')
    expect(revise).not.toContain('<button')
  })
})

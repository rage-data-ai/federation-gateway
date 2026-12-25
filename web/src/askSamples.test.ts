import { describe, expect, it } from 'vitest'
import { askSamples } from './askSamples'
import { emptyOntology, type OntologyBundle } from './types'

const bundle: OntologyBundle = {
  concepts: [
    {
      name: 'mysql81/tsoc/dept_type',
      iri: 'https://example.test#mysql81/tsoc/dept_type',
      table: 'mysql81.tsoc.dept_type'
    },
    {
      name: 'mysql81/tsoc/parser_change_log',
      iri: 'https://example.test#mysql81/tsoc/parser_change_log',
      labelZh: 'Parser规则变更记录表',
      table: 'mysql81.tsoc.parser_change_log',
      timeColumn: 'change_time'
    },
    {
      name: 'mysql81/tsoc/parser_group',
      iri: 'https://example.test#mysql81/tsoc/parser_group',
      labelZh: '解析器组信息',
      table: 'mysql81.tsoc.parser_group'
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
      name: 'mysql81/tsoc/parser_change_log#is_success',
      domain: 'https://example.test#mysql81/tsoc/parser_change_log',
      column: 'is_success',
      labelZh: '刷新结果：1-成功/0-失败（刷新后才有值）'
    },
    {
      name: 'mysql81/tsoc/parser_change_log#error_msg',
      domain: 'https://example.test#mysql81/tsoc/parser_change_log',
      column: 'error_msg',
      labelZh: '错误信息（失败时记录）'
    },
    {
      name: 'mysql81/tsoc/parser_change_log#is_refreshed',
      domain: 'https://example.test#mysql81/tsoc/parser_change_log',
      column: 'is_refreshed',
      labelZh: '是否已刷新：0-未刷新/1-已刷新',
      codeList: 'ChangeLog_IsRefreshed'
    },
    {
      name: 'mysql81/tsoc/parser_group#group_name',
      domain: 'https://example.test#mysql81/tsoc/parser_group',
      column: 'group_name',
      labelZh: '规则组名称'
    },
    {
      name: 'mysql81/tsoc/parser_rule#rule_name',
      domain: 'https://example.test#mysql81/tsoc/parser_rule',
      column: 'rule_name',
      labelZh: '规则名称'
    },
    {
      name: 'mysql81/tsoc/parser_rule#is_built_in',
      domain: 'https://example.test#mysql81/tsoc/parser_rule',
      column: 'is_built_in',
      labelZh: '是否内置',
      codeList: 'ParserRule_IsBuiltIn'
    }
  ],
  relations: [
    {
      name: 'mysql81/tsoc/dept_type#ref-log_object_code',
      domain: 'https://example.test#mysql81/tsoc/dept_type',
      range: 'https://example.test#mysql81/tsoc/parser_rule',
      joinFrom: 'log_object_code',
      joinTo: 'log_object_code'
    },
    {
      name: 'mysql81/tsoc/parser_change_log#ref-rule_uuid',
      domain: 'https://example.test#mysql81/tsoc/parser_change_log',
      range: 'https://example.test#mysql81/tsoc/parser_rule',
      joinFrom: 'rule_uuid',
      joinTo: 'rule_uuid'
    },
    {
      name: 'mysql81/tsoc/parser_rule#ref-group_uuid',
      domain: 'https://example.test#mysql81/tsoc/parser_rule',
      range: 'https://example.test#mysql81/tsoc/parser_group',
      joinFrom: 'group_uuid',
      joinTo: 'group_uuid'
    },
    {
      name: 'mysql81/tsoc/parser_rule#ref-tenant_id',
      domain: 'https://example.test#mysql81/tsoc/parser_rule',
      range: 'https://example.test#mysql81/tsoc/parser_group',
      joinFrom: 'tenant_id',
      joinTo: 'tenant_id'
    }
  ],
  codes: [
    { name: 'DeptType_Isuse_1', codeList: 'DeptType_Isuse', value: '1', labelZh: '启用' },
    { name: 'ChangeLog_IsRefreshed_0', codeList: 'ChangeLog_IsRefreshed', value: '0', labelZh: '否' },
    { name: 'ParserRule_IsBuiltIn_1', codeList: 'ParserRule_IsBuiltIn', value: '1', labelZh: '是' },
    {
      name: 'Field_1',
      codeList: 'FieldMap',
      value: 'access_right',
      labelZh: 'Venus_ESM_V3.使用者权限'
    }
  ],
  axioms: []
}

describe('askSamples', () => {
  it('builds capability questions from the current ontology', () => {
    const samples = askSamples(bundle)
    const text = samples.join('\n')
    expect(samples.length).toBe(5)
    expect(text).toContain('还没有对应的')
    expect(text).toContain('近 30 天')
    expect(text).toContain('最多')
    expect(text).toContain('请列出')
    expect(text).toContain('规则名称')
    expect(text).toContain('规则组名称')
    expect(text).toContain('数据对象')
    expect(text).toContain('规则变更记录表')
    expect(text).not.toContain('parser_rule')
    expect(text).not.toContain('dept_type')
    expect(text).not.toContain('Parser')
    expect(samples.every((item) => item.length > 12)).toBe(true)
    expect(text).not.toContain('Venus_')
    expect(text).not.toContain('各缺几条')
    expect(text).not.toContain('tenant_id')
    expect(samples.some((item) => item.endsWith('有多少？'))).toBe(false)
  })

  it('returns no samples when the ontology is empty', () => {
    expect(askSamples(emptyOntology())).toEqual([])
    expect(askSamples(null)).toEqual([])
  })
})

/**
 * 大模型配置里的快捷填入项。只是省事，不是白名单：
 * 模型名、协议、接口地址都可以手写任意值。
 */
export type AgentModel = {
  id: string
  label: string
  protocol: string
  baseUrl: string
}

export const AGENT_MODELS: AgentModel[] = [
  {
    id: 'qwen-plus',
    label: '通义千问 Plus（DashScope / AgentScope）',
    protocol: 'dashscope',
    baseUrl: ''
  },
  {
    id: 'qwen-max',
    label: '通义千问 Max（DashScope / AgentScope）',
    protocol: 'dashscope',
    baseUrl: ''
  },
  {
    id: 'grok-4.7',
    label: 'Grok 4.7',
    protocol: 'openai',
    baseUrl: 'https://api.x.ai/v1'
  },
  {
    id: 'grok-4.6',
    label: 'Grok 4.6',
    protocol: 'openai',
    baseUrl: 'https://api.x.ai/v1'
  },
  {
    id: 'grok-4.5',
    label: 'Grok 4.5',
    protocol: 'openai',
    baseUrl: 'https://api.x.ai/v1'
  },
  {
    id: 'gpt-4.1',
    label: 'GPT-4.1',
    protocol: 'openai',
    baseUrl: 'https://api.openai.com/v1'
  },
  {
    id: 'gpt-4o',
    label: 'GPT-4o',
    protocol: 'openai',
    baseUrl: 'https://api.openai.com/v1'
  },
  {
    id: 'claude-sonnet-4-5',
    label: 'Claude Sonnet 4.5',
    protocol: 'anthropic',
    baseUrl: 'https://api.anthropic.com/v1'
  },
  {
    id: 'glm-anthropic',
    label: '智谱 Anthropic',
    protocol: 'anthropic',
    baseUrl: 'https://open.bigmodel.cn/api/anthropic'
  },
  {
    id: 'glm-venus-anthropic',
    label: 'Venus 智谱 Anthropic',
    protocol: 'anthropic',
    baseUrl: 'https://aigateway.venusgroup.com.cn/ai/zhipu/anthropic'
  },
  {
    id: 'qwen-plus-openai-compat',
    label: '通义千问 Plus（OpenAI 兼容网关）',
    protocol: 'openai',
    baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1'
  },
  {
    id: 'deepseek-chat',
    label: 'DeepSeek Chat',
    protocol: 'openai',
    baseUrl: 'https://api.deepseek.com/v1'
  },
  {
    id: 'deepseek-v4-flash-ga-260731',
    label: '火山方舟 DeepSeek V4 Flash',
    protocol: 'openai',
    baseUrl: 'https://ark.cn-beijing.volces.com/api/v3'
  }
]

/** 表单空白时快捷填入用，不强制选用。 */
export const DEFAULT_MODEL = AGENT_MODELS[0]

export function findModel(id: string) {
  return AGENT_MODELS.find((item) => item.id === id)
}

import data from './providers_data.json'
import type { ChainItem, CustomProvider, ModelInfo, Provider } from '../types'

export const CLOUDFLARE_ACCOUNT_PLACEHOLDER = '{account_id}'
export const LOCAL_ONDEVICE_ID = 'local-ondevice'
export const CLOUDFLARE_ACCOUNT_KEY = 'cloudflare_account'

const FREE_NOTES: Record<string, string> = {
  gemini:
    '정확도가 가장 높고 화면 이미지 분석이 됩니다. 무료 한도는 프로젝트마다 다르며 AI Studio에서 확인합니다. 무료 등급 데이터는 Google 서비스 개선에 쓰일 수 있습니다.',
  openrouter:
    '무료(:free) 모델을 여러 개 씁니다. 분당 20회, 하루 50회(10달러를 한 번이라도 충전한 계정은 하루 1,000회). 키를 넣고 새로 불러오면 실제 전체 목록(수백 개)을 볼 수 있습니다.',
  nvidia:
    'build.nvidia.com 무료 키. 분당 약 40회이고 하루 한도는 없다는 보고가 많아 많이 쓰기 좋습니다. 오픈 모델이 많으니 "모델 목록"으로 최신 이름을 확인하세요.',
  groq:
    '응답이 매우 빠릅니다(텍스트 전용). 모델별 분당 30회, 하루 1,000회 수준이며 콘솔의 Limits 페이지에서 확인하세요.',
  mistral: '무료(Free) 모드는 한도가 낮습니다. 콘솔에서 데이터 학습 동의가 필요할 수 있습니다. 한국어가 무난합니다.',
  cerebras: '매우 빠릅니다. 결제수단 등록 후 30일짜리 체험 크레딧 방식으로 운영됩니다.',
  zai: 'Zhipu 의 GLM 시리즈입니다. GLM-4.5-Flash·GLM-4.7-Flash 같은 Flash 모델은 무료로 열려 있습니다.',
  cloudflare:
    "Cloudflare 대시보드에서 'Workers AI 읽기' 권한이 있는 API 토큰을 만들고, Cloudflare 계정 ID(32자리)를 함께 넣어야 동작합니다. 하루 무료 뉴런 한도가 있습니다.",
  openai: 'OpenAI 유료 API 입니다. 크레딧을 충전한 계정의 키가 필요하며 무료 등급은 없습니다.',
  anthropic:
    'Anthropic 의 OpenAI 호환 주소(/v1/chat/completions)로 연결합니다. Claude 는 유료 API 이며 크레딧을 충전한 키가 필요합니다. 긴 문맥과 코드·글쓰기에 강합니다.',
  deepseek:
    '가격이 아주 저렴한 유료 API 입니다. deepseek-chat 은 빠른 일반 대화, deepseek-reasoner 는 깊게 생각하는 추론 모델입니다.',
}

interface RawProvider {
  id: string
  name: string
  kind: 'GEMINI' | 'OPENAI'
  baseUrl: string
  keyUrl: string
  models: ModelInfo[]
}

function headersFor(id: string): Record<string, string> | undefined {
  if (id === 'openrouter') return { 'X-Title': 'NOX', 'HTTP-Referer': 'https://github.com/nexus-agent' }
  if (id === 'anthropic') return { 'anthropic-version': '2023-06-01', 'anthropic-dangerous-direct-browser-access': 'true' }
  return undefined
}

export const PRESET_PROVIDERS: Provider[] = (data as RawProvider[]).map((p) => ({
  id: p.id,
  name: p.name,
  kind: p.kind,
  baseUrl: p.baseUrl,
  keyUrl: p.keyUrl,
  freeNote: FREE_NOTES[p.id] || '',
  models: p.models,
  needsKey: true,
  extraHeaders: headersFor(p.id),
}))

/** 1.0.40 — 브라우저 온디바이스 로컬 AI (WebLLM · WebGPU) 후보 모델 */
export const WEB_LLM_MODELS: ModelInfo[] = [
  { id: 'Qwen2.5-0.5B-Instruct-q4f16_1-MLC', label: 'Qwen2.5 0.5B (가장 가벼움 · ~0.4GB)', context: 4096, note: '빠른 시작 · 짧은 대화' },
  { id: 'Qwen2.5-1.5B-Instruct-q4f16_1-MLC', label: 'Qwen2.5 1.5B (추천 · ~1.0GB)', context: 4096, note: '한국어·일반 대화 균형' },
  { id: 'Llama-3.2-1B-Instruct-q4f16_1-MLC', label: 'Llama 3.2 1B (~0.7GB)', context: 4096, note: '영어 위주 경량 모델' },
  { id: 'gemma-2-2b-it-q4f16_1-MLC', label: 'Gemma 2 2B (~1.4GB)', context: 4096, note: 'Google Gemma 지시 모델' },
  { id: 'Qwen2.5-Coder-1.5B-Instruct-q4f16_1-MLC', label: 'Qwen2.5 Coder 1.5B (~1.0GB)', context: 4096, note: '코딩 특화' },
  { id: 'Qwen2.5-3B-Instruct-q4f16_1-MLC', label: 'Qwen2.5 3B (~2.0GB)', context: 4096, note: '더 똑똑하지만 RAM·저장공간 사용' },
  { id: 'Phi-3.5-mini-instruct-q4f16_1-MLC', label: 'Phi-3.5 mini (~2.3GB)', context: 4096, note: '추론형 경량 모델' },
]

export function localOnDeviceProvider(hasEngine: boolean, modelLabel?: string): Provider {
  return {
    id: LOCAL_ONDEVICE_ID,
    name: '온디바이스 로컬 AI',
    kind: 'OPENAI',
    baseUrl: 'local://ondevice',
    keyUrl: '',
    freeNote:
      '인터넷이나 API 키 없이 브라우저 안에서만 모델을 실행합니다(WebGPU · @mlc-ai/web-llm). 아래에서 모델을 골라 [다운로드 & 불러오기]를 누르면 됩니다. 큰 모델일수록 RAM·저장공간을 많이 쓰고 첫 응답이 느립니다.',
    models: modelLabel ? [{ id: modelLabel, label: modelLabel }] : [],
    needsKey: false,
    custom: false,
    local: 'ondevice',
  }
}

export function customToProvider(c: CustomProvider): Provider {
  return {
    id: c.id,
    name: c.name,
    kind: 'OPENAI',
    baseUrl: c.baseUrl.replace(/\/+$/, ''),
    keyUrl: '',
    freeNote:
      c.kind === 'pc-local'
        ? '같은 네트워크의 PC 로컬 AI 서버(Ollama · LM Studio)입니다. API 키가 필요 없습니다.'
        : '직접 추가한 OpenAI 호환 주소입니다. 키가 필요 없는 서버는 키를 비워 두세요.',
    models: c.models,
    needsKey: false,
    custom: true,
    local: c.kind === 'pc-local' ? 'pc' : undefined,
  }
}

/** 설정된 사용자 제공업체·온디바이스 상태를 반영한 전체 제공업체 목록 */
export function allProviders(customs: CustomProvider[], cfAccount: string, webModelLabel: string, hasWebEngine: boolean): Provider[] {
  const resolved = PRESET_PROVIDERS.map((p) =>
    p.baseUrl.includes(CLOUDFLARE_ACCOUNT_PLACEHOLDER) && cfAccount.trim()
      ? { ...p, baseUrl: p.baseUrl.replace(CLOUDFLARE_ACCOUNT_PLACEHOLDER, cfAccount.trim()) }
      : p,
  )
  return [localOnDeviceProvider(hasWebEngine, webModelLabel), ...resolved, ...customs.map(customToProvider)]
}

export function recommendedChain(): ChainItem[] {
  return [
    { p: 'gemini', m: 'gemini-flash-latest', v: true, on: true },
    { p: 'gemini', m: 'gemini-flash-lite-latest', v: true, on: true },
    { p: 'gemini', m: 'gemini-4-hydrogen', v: true, on: true },
    { p: 'openrouter', m: 'openrouter/free', v: true, on: true },
    { p: 'nvidia', m: 'meta/llama-4-maverick-17b-128e-instruct', v: true, on: true },
    { p: 'groq', m: 'openai/gpt-oss-120b', v: false, on: true },
    { p: 'mistral', m: 'codestral-latest', v: false, on: true },
    { p: 'mistral', m: 'mistral-medium-latest', v: true, on: true },
    { p: 'cerebras', m: 'gpt-oss-120b', v: false, on: true },
    { p: 'nvidia', m: 'openai/gpt-oss-120b', v: false, on: true },
    { p: 'groq', m: 'openai/gpt-oss-20b', v: false, on: true },
  ]
}

/** 이름으로 비전 지원 여부를 추정 (목록 API 가 알려 주지 않을 때) */
export function guessVision(providerId: string, modelId: string): boolean {
  if (providerId === LOCAL_ONDEVICE_ID) return false
  const m = modelId.toLowerCase()
  if (providerId === 'gemini') return m.startsWith('gemini') || m.includes('gemma-3') || m.includes('gemma-4')
  if (m === 'openrouter/free') return true
  const hints = [
    'vision', '-vl', 'vl-', '/vl', 'pixtral', 'llava', 'llama-4', 'llama4', 'scout', 'maverick',
    'gemma-3', 'gemma-4', 'gemma3', 'gemma4', 'mistral-medium', 'mistral-small', 'mistral-large',
    'omni', 'kimi-vl', 'nemotron-nano-vl', 'nemotron-3.5-super-vl', 'internvl', 'phi-4-multimodal',
    '-mm', 'gpt-4o', 'gpt-4.1', 'gpt-5', 'gpt-6', 'o3', 'o4', 'claude', 'glm-4v', 'glm-4.5v', 'glm-4.6v',
    'glm-5', 'gemini-', 'qwen3-vl', 'qwen4', 'qwen3.8', 'muse-', 'inkling', 'cosmos-reason', 'step-5',
    'minimax-m',
  ]
  return hints.some((h) => m.includes(h))
}

export function modelLabelOf(p: Provider | undefined, modelId: string): string {
  if (!p) return modelId
  const m = p.models.find((x) => x.id === modelId)
  return `${m?.label || modelId} · ${p.name}`
}

/** PC 로컬 AI (Ollama · LM Studio) 프리셋 — 1.0.40 LocalAi.kt 이식 */
export const OLLAMA = 'ollama'
export const LMSTUDIO = 'lmstudio'
export const PC_AI_CUSTOM = 'custom'
export const OLLAMA_PORT = 11434
export const LMSTUDIO_PORT = 1234

export interface PcPreset {
  id: string
  label: string
  port: number
  serverName: string
  hint: string
}

export const PC_PRESETS: PcPreset[] = [
  {
    id: OLLAMA,
    label: 'Ollama (11434)',
    port: OLLAMA_PORT,
    serverName: 'PC Ollama',
    hint: 'PC 에서 Ollama 실행 → `OLLAMA_HOST=0.0.0.0` 로 열고 방화벽에서 11434 포트를 허용하세요. CORS(`OLLAMA_ORIGINS=*`)도 켜 주세요. 이 사이트는 HTTPS라서 브라우저가 http:// PC 주소를 막으면 주소창 자물쇠 › 사이트 설정 › 안전하지 않은 콘텐츠 허용을 켜거나 HTTPS 터널(cloudflared 등) 주소를 넣으세요.',
  },
  {
    id: LMSTUDIO,
    label: 'LM Studio (1234)',
    port: LMSTUDIO_PORT,
    serverName: 'PC LM Studio',
    hint: "LM Studio → Developer → Local Server 시작(포트 1234), '네트워크에서 접속 허용(같은 네트워크 기기 허용)'과 CORS 를 켜세요. HTTPS 사이트에서 http:// PC 주소가 막히면 주소창 자물쇠 › 사이트 설정 › 안전하지 않은 콘텐츠 허용을 켜거나 HTTPS 터널 주소를 쓰세요.",
  },
]

export function resolvePcBaseUrl(address: string, preset: string): string {
  let a = address.trim()
  if (!a) return ''
  if (!/^https?:\/\//i.test(a)) a = 'http://' + a
  // http://192.168.0.10  또는 http://192.168.0.10:11434  형태
  try {
    const u = new URL(a)
    if (preset === OLLAMA || preset === LMSTUDIO) {
      const port = String(preset === OLLAMA ? OLLAMA_PORT : LMSTUDIO_PORT)
      if (!u.port) u.port = port
      // 사용자가 /v1 까지 적었으면 유지, 아니면 /v1 붙임
      let path = u.pathname.replace(/\/+$/, '')
      if (!path.endsWith('/v1')) path = path ? path + '/v1' : '/v1'
      return `${u.protocol}//${u.host}${path}`
    }
    let path = u.pathname.replace(/\/+$/, '')
    if (!path.endsWith('/v1')) path = path ? path + '/v1' : '/v1'
    return `${u.protocol}//${u.host}${path}`
  } catch {
    return ''
  }
}

export function pcProviderId(baseUrl: string): string {
  let h = 0
  for (let i = 0; i < baseUrl.length; i++) h = (h * 31 + baseUrl.charCodeAt(i)) | 0
  return 'local_pc_' + Math.abs(h).toString(36)
}

export function pcDisplayName(preset: string, baseUrl: string, existing?: string): string {
  if (existing) return existing
  const base = preset === OLLAMA ? 'PC Ollama' : preset === LMSTUDIO ? 'PC LM Studio' : 'PC 로컬 AI'
  try {
    const u = new URL(baseUrl)
    return `${base} (${u.hostname}${u.port ? ':' + u.port : ''})`.slice(0, 60)
  } catch {
    return base
  }
}

/** /v1/models 응답(OpenAI 호환 data[].id, Ollama models[].name)에서 채팅 모델 ID 추출 */
export function extractModelIds(json: any): string[] {
  const out: string[] = []
  const push = (id: any) => {
    if (typeof id === 'string' && id.trim() && !out.includes(id.trim())) out.push(id.trim())
  }
  if (Array.isArray(json?.data)) json.data.forEach((m: any) => push(m?.id))
  if (Array.isArray(json?.models)) json.models.forEach((m: any) => push(m?.name || m?.model || m?.id))
  return out.filter((id) => !/embed|whisper|tts|dall-e|moderation|rerank/i.test(id))
}

export function pcFailureHint(preset: string): string {
  if (preset === OLLAMA)
    return '연결 실패 — PC 와 이 기기가 같은 Wi-Fi 인지, PC 에서 Ollama 가 `OLLAMA_HOST=0.0.0.0` 으로 실행 중인지, HTTPS 페이지라면 `OLLAMA_ORIGINS=*` 로 CORS 가 열려 있는지 확인하세요.'
  if (preset === LMSTUDIO)
    return "연결 실패 — LM Studio 의 Local Server 가 켜져 있고 '같은 네트워크의 다른 기기에서 접속 허용'과 CORS 가 켜져 있는지 확인하세요."
  return '연결 실패 — 주소가 /v1/chat/completions 형식의 OpenAI 호환 서버인지, 서버가 켜져 있는지 확인하세요.'
}

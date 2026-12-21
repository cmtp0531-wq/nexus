// NOX Web — AI 모델 호출 계층 (Gemini · OpenAI 호환 · PC 로컬 AI)
import type { ModelInfo, Provider } from '../types'
import { extractModelIds } from './providers'

export interface LlmMessage {
  role: 'system' | 'user' | 'assistant'
  content: string
  images?: string[]
}

export class LlmError extends Error {
  code: number
  detail: string
  constructor(message: string, code = 0, detail = '') {
    super(message)
    this.name = 'LlmError'
    this.code = code
    this.detail = detail
  }
}

function dataUrlToInline(dataUrl: string): { mimeType: string; data: string } | null {
  const m = /^data:([^;]+);base64,(.*)$/s.exec(dataUrl)
  if (!m) return null
  return { mimeType: m[1], data: m[2] }
}

function extractErrorMessage(body: string): string {
  try {
    const o = JSON.parse(body)
    const err = o.error
    if (typeof err === 'string') return err
    if (err && typeof err === 'object') return String(err.message || err.detail || err.code || '')
    if (typeof o.message === 'string') return o.message
    if (typeof o.detail === 'string') return o.detail
  } catch {
    /* ignore */
  }
  return ''
}

function cleanModelText(t: string): string {
  return t.replace(/<think>[\s\S]*?<\/think>/gi, '').trim()
}

async function readError(res: Response): Promise<LlmError> {
  let body = ''
  try {
    body = await res.text()
  } catch {
    /* ignore */
  }
  const msg = extractErrorMessage(body) || `HTTP ${res.status}`
  return new LlmError(msg.slice(0, 400), res.status, body.slice(0, 800))
}

function classifyHint(e: LlmError): string {
  const m = e.message.toLowerCase()
  if (e.code === 401 || e.code === 403) return '키가 없거나 권한이 없어요. 설정에서 API 키를 확인해 주세요.'
  if (e.code === 429) {
    if (/quota|limit: 0|exceeded|daily|per day|rpd/.test(m)) return '오늘 무료 한도를 다 썼어요. 다른 모델로 넘어갈게요.'
    return '요청이 몰려 잠시 제한됐어요. 잠시 뒤 다시 시도해 주세요.'
  }
  if (e.code === 404) return '모델을 찾지 못했어요. 모델 목록에서 다시 골라 주세요.'
  if (e.code >= 500) return 'AI 서버가 잠시 응답하지 않아요. 다른 모델로 넘어갈게요.'
  if (m.includes('failed to fetch') || m.includes('networkerror') || m.includes('load failed')) {
    return '네트워크에 연결하지 못했어요. 인터넷 연결 또는 PC 로컬 AI 서버 주소를 확인해 주세요.'
  }
  return e.message || '요청에 실패했어요.'
}

export function friendlyError(e: unknown): string {
  if (e instanceof LlmError) return classifyHint(e)
  const msg = e instanceof Error ? e.message : String(e)
  if (/failed to fetch|networkerror|load failed/i.test(msg)) return '네트워크에 연결하지 못했어요. 인터넷 연결을 확인해 주세요.'
  return msg
}

// ───────── Gemini ─────────

async function callGemini(p: Provider, key: string, model: string, messages: LlmMessage[], signal?: AbortSignal): Promise<string> {
  const system = messages.filter((m) => m.role === 'system').map((m) => m.content).join('\n\n')
  const contents = messages
    .filter((m) => m.role !== 'system')
    .map((m) => {
      const parts: any[] = []
      if (m.content.trim()) parts.push({ text: m.content })
      for (const img of m.images || []) {
        const inl = dataUrlToInline(img)
        if (inl) parts.push({ inline_data: { mime_type: inl.mimeType, data: inl.data } })
      }
      return { role: m.role === 'assistant' ? 'model' : 'user', parts }
    })
  const body: any = { contents, generationConfig: { temperature: 0.7, maxOutputTokens: 8192 } }
  if (system) body.systemInstruction = { parts: [{ text: system }] }
  const url = `${p.baseUrl}/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(key)}`
  let res: Response
  try {
    res = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), signal })
  } catch (e: any) {
    if (e?.name === 'AbortError') throw e
    throw new LlmError('Failed to fetch', 0)
  }
  if (!res.ok) throw await readError(res)
  const j = await res.json()
  const cand = j?.candidates?.[0]
  const parts = cand?.content?.parts || []
  const text = parts.map((x: any) => (x.thought ? '' : x.text || '')).join('')
  if (!text.trim()) {
    const finishReason = cand?.finishReason || j?.promptFeedback?.blockReason || ''
    throw new LlmError(finishReason ? `빈 응답 (${finishReason})` : '빈 응답', 0)
  }
  return cleanModelText(text)
}

// ───────── OpenAI 호환 ─────────

async function callOpenAI(p: Provider, key: string, model: string, messages: LlmMessage[], signal?: AbortSignal): Promise<string> {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' }
  if (key) headers.Authorization = `Bearer ${key}`
  if (p.extraHeaders) Object.assign(headers, p.extraHeaders)
  const buildBody = (withTemp: boolean, mergeSystem: boolean) => {
    let msgs: any[] = messages.map((m) => {
      if (m.images && m.images.length && m.role === 'user') {
        const content: any[] = []
        if (m.content.trim()) content.push({ type: 'text', text: m.content })
        for (const img of m.images) content.push({ type: 'image_url', image_url: { url: img } })
        return { role: 'user', content }
      }
      return { role: m.role, content: m.content }
    })
    if (mergeSystem) {
      // 일부 모델은 system 역할을 싫어한다 — 첫 user 메시지 앞에 합친다
      const sys = msgs.filter((m) => m.role === 'system').map((m) => (typeof m.content === 'string' ? m.content : '')).join('\n\n')
      msgs = msgs.filter((m) => m.role !== 'system')
      if (sys) {
        const firstUser = msgs.findIndex((m) => m.role === 'user')
        if (firstUser >= 0) {
          if (typeof msgs[firstUser].content === 'string') msgs[firstUser] = { ...msgs[firstUser], content: sys + '\n\n' + msgs[firstUser].content }
          else (msgs[firstUser].content as any[]).unshift({ type: 'text', text: sys })
        } else msgs.unshift({ role: 'user', content: sys })
      }
    }
    const body: any = { model, messages: msgs, stream: false }
    if (withTemp) body.temperature = 0.7
    return body
  }
  const doFetch = async (body: any) => {
    try {
      return await fetch(`${p.baseUrl.replace(/\/+$/, '')}/chat/completions`, {
        method: 'POST', headers, body: JSON.stringify(body), signal,
      })
    } catch (e: any) {
      if (e?.name === 'AbortError') throw e
      throw new LlmError('Failed to fetch', 0)
    }
  }
  let res = await doFetch(buildBody(true, false))
  if (!res.ok) {
    const err = await readError(res)
    const lower = (err.message + err.detail).toLowerCase()
    // temperature 미지원 / system 역할 미지원 → 변형 재시도
    if (res.status === 400 && /temperature/.test(lower)) {
      res = await doFetch(buildBody(false, false))
      if (!res.ok) throw await readError(res)
    } else if (res.status === 400 && /system/.test(lower)) {
      res = await doFetch(buildBody(true, true))
      if (!res.ok) throw await readError(res)
    } else {
      throw err
    }
  }
  const j = await res.json()
  const choice = j?.choices?.[0]
  const content = choice?.message?.content
  let text = ''
  if (typeof content === 'string') text = content
  else if (Array.isArray(content)) text = content.map((c: any) => c?.text || '').join('')
  if (!text.trim()) {
    const reason = choice?.finish_reason ? ` (${choice.finish_reason})` : ''
    throw new LlmError(`빈 응답${reason}`, 0)
  }
  return cleanModelText(text)
}

export async function callModel(p: Provider, key: string, model: string, messages: LlmMessage[], signal?: AbortSignal): Promise<string> {
  if (p.kind === 'GEMINI') return callGemini(p, key, model, messages, signal)
  return callOpenAI(p, key, model, messages, signal)
}

export async function listModels(p: Provider, key: string): Promise<ModelInfo[]> {
  if (p.kind === 'GEMINI') {
    const out: ModelInfo[] = []
    let pageToken = ''
    for (let page = 0; page < 5; page++) {
      const url = `${p.baseUrl}/models?pageSize=1000&key=${encodeURIComponent(key)}${pageToken ? `&pageToken=${pageToken}` : ''}`
      const res = await fetch(url)
      if (!res.ok) throw await readError(res)
      const j = await res.json()
      for (const m of j.models || []) {
        const methods: string[] = m.supportedGenerationMethods || []
        if (!methods.includes('generateContent')) continue
        const id = String(m.name || '').replace(/^models\//, '')
        if (!id) continue
        out.push({ id, label: id, vision: /gemini|gemma-3|gemma-4/i.test(id), context: m.inputTokenLimit || 0 })
      }
      pageToken = j.nextPageToken || ''
      if (!pageToken) break
    }
    return out
  }
  const headers: Record<string, string> = {}
  if (key) headers.Authorization = `Bearer ${key}`
  if (p.extraHeaders) Object.assign(headers, p.extraHeaders)
  const res = await fetch(`${p.baseUrl.replace(/\/+$/, '')}/models`, { headers })
  if (!res.ok) throw await readError(res)
  const j = await res.json()
  const ids: string[] = []
  if (Array.isArray(j?.data)) for (const m of j.data) if (m?.id && !ids.includes(m.id)) ids.push(m.id)
  else if (Array.isArray(j?.models)) for (const m of j.models) if (m?.name && !ids.includes(m.name)) ids.push(m.name)
  return ids.map((id) => ({ id, label: id }))
}

/** PC 로컬 AI (Ollama · LM Studio) 연결 테스트 + 모델 목록 조회 */
export async function testPcLocal(baseUrl: string): Promise<{ ok: boolean; models: string[]; status: number; message?: string }> {
  const ctrl = new AbortController()
  const timer = setTimeout(() => ctrl.abort(), 8000)
  try {
    const res = await fetch(`${baseUrl.replace(/\/+$/, '')}/models`, { signal: ctrl.signal })
    if (!res.ok) {
      return { ok: false, models: [], status: res.status, message: `HTTP ${res.status}` }
    }
    const j = await res.json()
    const ids = extractModelIds(j)
    return { ok: true, models: ids, status: res.status }
  } catch (e: any) {
    return { ok: false, models: [], status: 0, message: e?.name === 'AbortError' ? '시간 초과' : e?.message || String(e) }
  } finally {
    clearTimeout(timer)
  }
}

/** Cloudflare 계정 ID 확인 */
export function resolveAccount(provider: Provider, cfAccount: string): Provider {
  if (!provider.baseUrl.includes('{account_id}')) return provider
  return cfAccount.trim() ? { ...provider, baseUrl: provider.baseUrl.replace('{account_id}', cfAccount.trim()) } : provider
}

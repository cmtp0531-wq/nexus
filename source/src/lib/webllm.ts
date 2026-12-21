// NOX Web — 브라우저 온디바이스 로컬 AI (@mlc-ai/web-llm · WebGPU)
import type { LlmMessage } from './llm'

type WebLlmModule = typeof import('@mlc-ai/web-llm')

let mod: WebLlmModule | null = null
let engine: any = null
let loadedModel = ''
let loadingModel = ''

export interface LoadProgress {
  text: string
  progress: number
}

export function webgpuSupported(): boolean {
  return typeof navigator !== 'undefined' && !!(navigator as any).gpu
}

export function webgpuAdvice(): string {
  return '이 브라우저는 WebGPU를 지원하지 않아 온디바이스 로컬 AI를 실행할 수 없어요. 최신 Chrome · Edge(데스크톱/안드로이드) 또는 WebGPU가 켜진 태블릿 브라우저에서 열어 주세요. (chrome://flags 의 WebGPU, 또는 브라우저 업데이트)'
}

export function loadedWebModel(): string {
  return engine ? loadedModel : ''
}

export function isLoadingWebModel(): string {
  return loadingModel
}

export async function loadWebModel(modelId: string, onProgress?: (p: LoadProgress) => void): Promise<void> {
  if (!webgpuSupported()) throw new Error(webgpuAdvice())
  if (engine && loadedModel === modelId) return
  loadingModel = modelId
  try {
    if (!mod) mod = await import('@mlc-ai/web-llm')
    if (engine) {
      try {
        if (loadedModel === modelId) return
        // 다른 모델로 교체 — 기존 엔진 정리
        await engine.unload?.()
      } catch {
        /* ignore */
      }
      engine = null
      loadedModel = ''
    }
    engine = await mod.CreateMLCEngine(modelId, {
      initProgressCallback: (r: any) => {
        onProgress?.({ text: String(r?.text || ''), progress: typeof r?.progress === 'number' ? r.progress : 0 })
      },
    })
    loadedModel = modelId
  } finally {
    loadingModel = ''
  }
}

export async function unloadWebModel(): Promise<void> {
  try {
    await engine?.unload?.()
  } catch {
    /* ignore */
  }
  engine = null
  loadedModel = ''
}

export async function checkWebModelCached(modelId: string): Promise<boolean> {
  try {
    if (!mod) mod = await import('@mlc-ai/web-llm')
    return await mod.hasModelInCache(modelId)
  } catch {
    return false
  }
}

export async function webllmChat(messages: LlmMessage[]): Promise<string> {
  if (!engine) throw new Error('온디바이스 로컬 모델이 아직 로드되지 않았어요. 설정 → AI 모델 & API 키 → 온디바이스 로컬 AI에서 모델을 불러와 주세요.')
  const msgs = messages.map((m) => ({ role: m.role, content: m.content }))
  const reply = await engine.chat.completions.create({ messages: msgs, temperature: 0.7, stream: false })
  const content = reply?.choices?.[0]?.message?.content
  const text = typeof content === 'string' ? content : ''
  if (!text.trim()) throw new Error('온디바이스 모델 응답이 비어 있음')
  return text.replace(/<think>[\s\S]*?<\/think>/gi, '').trim()
}

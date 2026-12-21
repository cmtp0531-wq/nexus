// NOX Web — 이미지 생성 (나노바나나 Gemini → Cloudflare FLUX → Pollinations 자동 폴백)
import type { Keys, Settings } from '../types'

export const IMAGE_ENGINES = [
  { id: 'auto', label: '자동 (나노바나나 → Cloudflare → Pollinations)', note: 'Gemini 키가 없거나 한도(429)면 무료 엔진으로 자동 폴백' },
  { id: 'nano', label: '나노바나나 (Gemini)', note: 'Google Gemini 이미지 모델 — 실패 시 무료 엔진으로 자동 폴백' },
  { id: 'cloudflare', label: 'Cloudflare FLUX (무료 ~170장/일)', note: 'Workers AI flux-1-schnell · 하루 무료 뉴런 한도' },
  { id: 'pollinations', label: 'Pollinations (키 없이 무료)', note: '가입·키 없이 바로 생성' },
] as const

export const IMAGE_RATIOS: Record<string, [number, number]> = {
  '1:1': [1024, 1024],
  '16:9': [1344, 768],
  '9:16': [768, 1344],
  '4:3': [1152, 896],
}

export interface ImageResult {
  url: string
  engine: string
}

export function engineLabel(id: string): string {
  switch (id) {
    case 'nano': return '나노바나나'
    case 'cloudflare': return 'Cloudflare FLUX'
    case 'pollinations': return 'Pollinations'
    default: return '자동'
  }
}

async function nanoBanana(prompt: string, geminiKey: string, ratio: string): Promise<ImageResult> {
  const model = 'gemini-2.5-flash-image'
  const [w, h] = IMAGE_RATIOS[ratio] || IMAGE_RATIOS['1:1']
  const orient = w === h ? '정사각형 1:1 비율' : w > h ? '가로 16:9 비율' : '세로 9:16 비율'
  const url = `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${encodeURIComponent(geminiKey)}`
  const body = {
    contents: [{ role: 'user', parts: [{ text: `${prompt}\n\n이미지 비율: ${orient}` }] }],
    generationConfig: { responseModalities: ['IMAGE'] },
  }
  const res = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })
  if (!res.ok) {
    const t = await res.text().catch(() => '')
    throw new Error(`나노바나나 HTTP ${res.status}: ${t.slice(0, 160)}`)
  }
  const j = await res.json()
  const parts = j?.candidates?.[0]?.content?.parts || []
  for (const p of parts) {
    const inl = p?.inlineData || p?.inline_data
    if (inl?.data) return { url: `data:${inl.mimeType || inl.mime_type || 'image/png'};base64,${inl.data}`, engine: '나노바나나' }
  }
  throw new Error('나노바나나 응답에 이미지가 없어요')
}

async function cloudflareFlux(prompt: string, accountId: string, token: string): Promise<ImageResult> {
  const acc = accountId.trim()
  if (!acc || !token.trim()) throw new Error('Cloudflare 계정 ID와 API 토큰이 필요해요')
  const url = `https://api.cloudflare.com/client/v4/accounts/${encodeURIComponent(acc)}/ai/run/@cf/black-forest-labs/flux-1-schnell`
  const res = await fetch(url, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token.trim()}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ prompt, steps: 4 }),
  })
  if (!res.ok) {
    const t = await res.text().catch(() => '')
    throw new Error(`Cloudflare HTTP ${res.status}: ${t.slice(0, 160)}`)
  }
  const j = await res.json()
  const b64 = j?.result?.image
  if (!b64) throw new Error('Cloudflare 응답에 이미지가 없어요')
  return { url: `data:image/jpeg;base64,${b64}`, engine: 'Cloudflare FLUX' }
}

function pollinations(prompt: string, ratio: string): ImageResult {
  const [w, h] = IMAGE_RATIOS[ratio] || IMAGE_RATIOS['1:1']
  const seed = Math.floor(Math.random() * 1_000_000)
  const url = `https://image.pollinations.ai/prompt/${encodeURIComponent(prompt)}?width=${w}&height=${h}&seed=${seed}&model=flux&nologo=true`
  return { url, engine: 'Pollinations' }
}

export function imagePlan(engine: string, hasGemini: boolean, hasCloudflare: boolean): string[] {
  const e = IMAGE_ENGINES.some((x) => x.id === engine) ? engine : 'auto'
  const steps: string[] = []
  if (e === 'pollinations') return ['pollinations']
  if (e === 'cloudflare') {
    if (hasCloudflare) steps.push('cloudflare')
    steps.push('pollinations')
    return steps
  }
  if (hasGemini) steps.push('nano')
  if (hasCloudflare) steps.push('cloudflare')
  steps.push('pollinations')
  return steps
}

export async function generateImage(prompt: string, ratio: string, settings: Settings, keys: Keys): Promise<ImageResult> {
  const geminiKey = (keys.gemini || '').trim()
  const cfToken = (keys.cloudflare || '').trim()
  const cfAccount = settings.cfAccount.trim()
  const steps = imagePlan(settings.imageEngine, !!geminiKey, !!(cfToken && cfAccount))
  const errors: string[] = []
  for (const step of steps) {
    try {
      if (step === 'nano') return await nanoBanana(prompt, geminiKey, ratio)
      if (step === 'cloudflare') return await cloudflareFlux(prompt, cfAccount, cfToken)
      return pollinations(prompt, ratio)
    } catch (e: any) {
      errors.push(`${engineLabel(step)}: ${e?.message || e}`)
    }
  }
  throw new Error(errors.join(' / ') || '이미지를 만들지 못했어요')
}

export function ratioLabel(r: string): string {
  const [w, h] = IMAGE_RATIOS[r] || IMAGE_RATIOS['1:1']
  return `${r} · ${w}×${h}`
}

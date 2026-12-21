// NOX Web — 음성 (Web Speech TTS · ElevenLabs · Fish Audio · Web Speech 인식)
import type { Keys, Settings } from '../types'

export const ELEVEN_MODELS = [
  { id: 'eleven_flash_v2_5', label: 'Eleven Flash v2.5 (저지연 기본)' },
  { id: 'eleven_multilingual_v2', label: 'Eleven Multilingual v2' },
  { id: 'eleven_turbo_v2_5', label: 'Eleven Turbo v2.5' },
] as const

export const FISH_MODELS = [
  { id: 's3-pro-free', label: 'S3 Pro Free (무료 · 오디오 태그)' },
  { id: 's3-pro', label: 'S3 Pro (오디오 태그)' },
  { id: 's2.1-pro-free', label: 'S2.1 Pro Free (무료)' },
  { id: 's2.1-pro', label: 'S2.1 Pro (오디오 태그)' },
] as const

export const TTS_ENGINES = [
  { id: 'system', label: '브라우저 기본 음성 (무료)' },
  { id: 'elevenlabs', label: 'ElevenLabs' },
  { id: 'fish', label: 'Fish Audio' },
] as const

// ───────── 표시 본문 · 음성 대본 분리 (Speaker.kt 이식) ─────────

const TTS_BLOCK = /\[\s*tts_script\s*\]([\s\S]*?)\[\s*\/\s*tts_script\s*\]/gi
const TTS_OPEN = /\[\s*tts_script\s*\]/i
const MOOD_TAG = /\[\s*mood\s*:[^\]]*\]/gi

export function splitDisplayAndSpeech(raw: string): { display: string; speech: string } {
  const scripts: string[] = []
  let display = raw.replace(TTS_BLOCK, (_m, p1) => {
    scripts.push(String(p1).trim())
    return ''
  })
  const openIdx = display.search(TTS_OPEN)
  if (openIdx >= 0) display = display.slice(0, openIdx)
  display = display.replace(MOOD_TAG, '').trim()
  let speech = scripts.filter(Boolean).join('\n').trim()
  if (!speech) speech = display
  speech = speech.replace(MOOD_TAG, '').replace(/\[[a-zA-Z ]{3,20}\]/g, ' ').replace(/\s+/g, ' ').trim()
  return { display, speech }
}

// ───────── 재생 ─────────

let currentAudio: HTMLAudioElement | null = null
let currentUrl: string | null = null

export function stopSpeaking(): void {
  try {
    window.speechSynthesis?.cancel()
  } catch {
    /* ignore */
  }
  if (currentAudio) {
    try {
      currentAudio.pause()
    } catch {
      /* ignore */
    }
    currentAudio = null
  }
  if (currentUrl) {
    URL.revokeObjectURL(currentUrl)
    currentUrl = null
  }
}

export function speechSupported(): boolean {
  return typeof window !== 'undefined' && 'speechSynthesis' in window
}

export function listVoices(): SpeechSynthesisVoice[] {
  try {
    return window.speechSynthesis.getVoices() || []
  } catch {
    return []
  }
}

function pickBrowserVoice(gender: 'female' | 'male'): SpeechSynthesisVoice | null {
  const voices = listVoices()
  if (!voices.length) return null
  const ko = voices.filter((v) => /^ko([-_]|$)/i.test(v.lang))
  const pool = ko.length ? ko : voices.filter((v) => /^ko/i.test(v.name))
  const femaleHints = /female|woman|여성|sunhi|sun-hi|yuna|heami|hyena|sora|jiyoung|korean 여|google 한국의/i
  const maleHints = /male|man|남성|injoon|in-joon|guk|gwang|tae|yong|minsu|min-su|google uk english male/i
  const re = gender === 'female' ? femaleHints : maleHints
  const match = pool.find((v) => re.test(v.name))
  if (match) return match
  return pool[0] || voices[0] || null
}

function speakBrowser(text: string, settings: Settings, onEnd?: () => void): void {
  if (!speechSupported()) {
    onEnd?.()
    return
  }
  window.speechSynthesis.cancel()
  const u = new SpeechSynthesisUtterance(text.slice(0, 4000))
  const voice = pickBrowserVoice(settings.ttsGender)
  if (voice) {
    u.voice = voice
    u.lang = voice.lang
  } else {
    u.lang = 'ko-KR'
  }
  // 남성/여성 선택에 맞춰 피치를 보정한다 (기본 1.0 + 사용자 조정)
  const genderBase = settings.ttsGender === 'male' ? 0.82 : 1.08
  u.pitch = Math.max(0.1, Math.min(2, genderBase * settings.ttsPitch))
  u.rate = Math.max(0.5, Math.min(2, settings.ttsRate))
  u.onend = () => onEnd?.()
  u.onerror = () => onEnd?.()
  window.speechSynthesis.speak(u)
}

async function playBlob(blob: Blob, onEnd?: () => void): Promise<void> {
  stopSpeaking()
  const url = URL.createObjectURL(blob)
  currentUrl = url
  const audio = new Audio(url)
  currentAudio = audio
  audio.onended = () => {
    if (currentUrl === url) {
      URL.revokeObjectURL(url)
      currentUrl = null
    }
    currentAudio = null
    onEnd?.()
  }
  audio.onerror = () => onEnd?.()
  await audio.play()
}

async function speakEleven(text: string, key: string, voiceId: string, modelId: string, onEnd?: () => void): Promise<void> {
  const vid = voiceId.trim()
  if (!vid) throw new Error('ElevenLabs Voice ID를 먼저 입력해 주세요')
  const model = modelId === 'eleven_multilingual_v2' || modelId === 'eleven_turbo_v2_5' ? modelId : 'eleven_flash_v2_5'
  const url = `https://api.elevenlabs.io/v1/text-to-speech/${encodeURIComponent(vid)}?output_format=mp3_44100_128`
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'xi-api-key': key, 'Content-Type': 'application/json' },
    body: JSON.stringify({ text: text.slice(0, 2500), model_id: model }),
  })
  if (!res.ok) {
    const t = await res.text().catch(() => '')
    throw new Error(`ElevenLabs HTTP ${res.status}${/quota_exceeded/i.test(t) ? ' · 이번 달 크레딧을 다 썼어요' : ''}`)
  }
  await playBlob(await res.blob(), onEnd)
}

async function speakFish(text: string, key: string, voiceId: string, model: string, onEnd?: () => void): Promise<void> {
  const m = FISH_MODELS.some((x) => x.id === model) ? model : 's3-pro-free'
  const body: any = { text: text.slice(0, 2500), format: 'mp3' }
  if (voiceId.trim()) body.reference_id = voiceId.trim()
  const res = await fetch('https://api.fish.audio/v1/tts', {
    method: 'POST',
    headers: { Authorization: `Bearer ${key}`, 'Content-Type': 'application/json', model: m },
    body: JSON.stringify(body),
  })
  if (!res.ok) {
    const t = await res.text().catch(() => '')
    throw new Error(`Fish Audio HTTP ${res.status} ${t.slice(0, 120)}`)
  }
  await playBlob(await res.blob(), onEnd)
}

/** 설정된 엔진으로 읽는다. 클라우드 엔진 실패 시 브라우저 기본 음성으로 자동 폴백. */
export async function speakText(text: string, settings: Settings, keys: Keys, onEnd?: () => void): Promise<void> {
  const clean = text.trim()
  if (!clean) {
    onEnd?.()
    return
  }
  const engine = settings.ttsEngine
  try {
    if (engine === 'elevenlabs' && (keys.elevenlabs || '').trim() && settings.elevenVoiceId.trim()) {
      await speakEleven(clean, keys.elevenlabs.trim(), settings.elevenVoiceId, settings.elevenModelId, onEnd)
      return
    }
    if (engine === 'fish' && (keys.fish_audio || '').trim()) {
      await speakFish(clean, keys.fish_audio.trim(), settings.fishVoiceId, settings.fishModel, onEnd)
      return
    }
  } catch (e) {
    console.warn('[NOX] 클라우드 TTS 실패 — 브라우저 음성으로 폴백:', e)
  }
  speakBrowser(clean, settings, onEnd)
}

// ───────── 음성 인식 (Web Speech API) ─────────

export function recognitionSupported(): boolean {
  return typeof window !== 'undefined' && !!((window as any).SpeechRecognition || (window as any).webkitSpeechRecognition)
}

export interface RecogHandle {
  stop: () => void
}

export function startRecognition(
  onResult: (text: string, isFinal: boolean) => void,
  onError: (message: string) => void,
  onEnd: () => void,
): RecogHandle | null {
  const Ctor = (window as any).SpeechRecognition || (window as any).webkitSpeechRecognition
  if (!Ctor) {
    onError('이 브라우저는 음성 인식을 지원하지 않아요. Chrome · Edge에서 사용해 주세요.')
    return null
  }
  const rec = new Ctor()
  rec.lang = 'ko-KR'
  rec.interimResults = true
  rec.continuous = false
  rec.maxAlternatives = 1
  let stopped = false
  rec.onresult = (ev: any) => {
    let interim = ''
    let finalText = ''
    for (let i = ev.resultIndex; i < ev.results.length; i++) {
      const r = ev.results[i]
      if (r.isFinal) finalText += r[0].transcript
      else interim += r[0].transcript
    }
    if (finalText) onResult(finalText.trim(), true)
    else if (interim) onResult(interim.trim(), false)
  }
  rec.onerror = (ev: any) => {
    if (stopped) return
    const code = ev?.error || ''
    const msg =
      code === 'not-allowed' || code === 'service-not-allowed'
        ? '마이크 권한이 없어요. 주소창의 마이크 아이콘에서 허용해 주세요.'
        : code === 'no-speech'
          ? '소리가 들리지 않았어요. 다시 눌러 말해 주세요.'
          : code === 'network'
            ? '음성 인식 서버에 연결하지 못했어요.'
            : `음성 인식 오류: ${code || '알 수 없음'}`
    onError(msg)
  }
  rec.onend = () => onEnd()
  try {
    rec.start()
  } catch {
    onError('음성 인식을 시작하지 못했어요.')
    return null
  }
  return {
    stop: () => {
      stopped = true
      try {
        rec.stop()
      } catch {
        /* ignore */
      }
    },
  }
}

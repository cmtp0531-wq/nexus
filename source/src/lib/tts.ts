// NOX Web — 음성 (Web Speech TTS · ElevenLabs · Fish Audio · Web Speech 인식)
// 1.0.49 — 실제 재생 위치 기반 음성-타이핑 동기화 · 태그/URL/표/수식 완전 제거 · 1,500자 이하 통째 읽기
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

// ───────── 1.0.49 — 음성으로 절대 넘어가면 안 되는 태그·수식·장식 기호 제거 (Speaker.kt 이식) ─────────

const TTS_SCRIPT_BLOCK = /\[\s*tts_script\s*\][\s\S]*?\[\s*\/\s*tts_script\s*\]/gi
const TTS_SCRIPT_OPEN = /\[\s*tts_script\s*\]/gi
const TTS_SCRIPT_CLOSE = /\[\s*\/\s*tts_script\s*\]/gi
const RICH_TAG_ANY = /\{\s*\/?\s*(?:boxstart|boxend|quiz_mc|quiz_sa|chart|callout|steps|spoiler|widget|sim)(?:\s*:[^}]*)?\}/gi
const MOOD_BLOCK = /<\s*mood[^>]*>[\s\S]*?<\/\s*mood\s*>/gi
const MOOD_TAG_ANY = /[\[(（<]\s*(?:mood|기분)\s*[:=：][^\]）>\n]{0,30}[\])）>]|<\s*\/?\s*mood[^>\n]{0,30}>/gi
const REACT_TAG_ANY = /[\[(（<]\s*(?:react|리액션|반응)\s*[:=：]\s*[^\]）>\s]{1,8}\s*[\])）>]/gi
const MD_LINK = /!?\[([^\]\n]{1,200})\]\(\s*[^)\s]+(?:\s+"[^"]*")?\s*\)/g
const LATEX_BLOCK = /\$\$[\s\S]*?\$\$/g
const LATEX_INLINE = /\\\([\s\S]*?\\\)|\\\[[\s\S]*?\\\]/g
const TABLE_SEP_LINE = /^\s*\|?\s*:?-{2,}:?\s*(?:\|\s*:?-{2,}:?\s*)+\|?\s*$/
const DECOR_SYMBOLS = /[★☆●○■□◆◇▶▷◀◁※~^]/g
const URL_RE = /https?:\/\/\S+/g
const HTML_TAG_RE = /<[^>]+>/g
const CODE_FENCE_BLOCK = /```[\s\S]*?```/g
const CODE_LINE_HINT = /[{};=<>]|=>|\b(function|const|let|var|return|import|class|public|private|def|if\s*\(|for\s*\(|while\s*\(|console\.|document\.|window\.|addEventListener)\b/
const AUDIO_TAG = /\[[ \t]*[a-z_]{3,20}[ \t]*\]/g

function stripSpeechNoise(input: string, urlReplacement: string): string {
  let s = input
  s = s.replace(TTS_SCRIPT_OPEN, ' ')
  s = s.replace(TTS_SCRIPT_CLOSE, ' ')
  s = s.replace(RICH_TAG_ANY, ' ')
  s = s.replace(MOOD_BLOCK, ' ')
  s = s.replace(MOOD_TAG_ANY, ' ')
  s = s.replace(REACT_TAG_ANY, ' ')
  s = s.replace(MD_LINK, (_m, label: string) => label)
  s = s.replace(LATEX_BLOCK, ' ')
  s = s.replace(LATEX_INLINE, ' ')
  s = s.replace(/<!--[\s\S]*?-->/g, ' ')
  s = s.replace(URL_RE, urlReplacement)
  s = s.replace(HTML_TAG_RE, ' ')
  s = s.split('\n')
    .filter((line) => {
      const t = line.trim()
      if (!t) return false
      if (TABLE_SEP_LINE.test(t)) return false
      if ((t.match(/\|/g) || []).length >= 2 && /^[|\-: \t]+$/.test(t)) return false
      return true
    })
    .join('\n')
  s = s.replace(/\|/g, ' ')
  s = s.replace(DECOR_SYMBOLS, ' ')
  s = s.replace(/\\/g, ' ')
  s = s.replace(/[{}]+/g, ' ')
  return s
}

/**
 * 1.0.49 — TTS 직전 코드·태그·표·수식·장식 기호를 완전히 제거한다.
 * `[mood:...]`·`[react:...]`·`{boxstart}` 등 리치 태그·`[tts_script]`·마크다운 링크 URL·
 * LaTeX·표 구분선·파이프·장식 기호를 지우고, 200자를 넘는 정상 문단은 버리지 않는다.
 */
export function stripForSpeech(text: string): string {
  if (!text || !text.trim()) return ''
  let s = text.replace(TTS_SCRIPT_BLOCK, ' ').replace(CODE_FENCE_BLOCK, ' ')
  s = stripSpeechNoise(s, ' ')
  const kept = s.split('\n').filter((line) => {
    const t = line.trim()
    if (!t) return false
    if (CODE_LINE_HINT.test(t) || t.startsWith('/*') || t.startsWith('//') || t.startsWith('*')) return false
    return true
  })
  s = kept.join(' ')
  s = s.replace(/[{|}]+/g, ' ')
  s = s.replace(/[*#`>_]+/g, ' ')
  s = s.replace(AUDIO_TAG, ' ')
  return s.replace(/[ \t]{2,}/g, ' ').replace(/ ?\n ?/g, '\n').replace(/\n{2,}/g, '\n').trim()
}

/** 1.0.49 — 1,500자 이하 답변은 분할 없이 단 1청크(1회 TTS 요청)로 통째로 읽는다. */
export const TTS_SINGLE_MAX_CHARS = 1500

export function splitForTts(text: string, maxChars: number = TTS_SINGLE_MAX_CHARS): string[] {
  const t = text.trim()
  if (!t) return []
  if (t.length <= maxChars) return [t]
  const out: string[] = []
  let rest = t
  const minBoundary = Math.floor(maxChars / 2)
  while (rest.length > maxChars) {
    const window = rest.slice(0, maxChars)
    let cut = -1
    for (let i = window.length - 1; i >= 0; i--) {
      if ('.!?。！？…\n'.includes(window[i])) {
        if (i + 1 >= minBoundary) cut = i + 1
        break
      }
    }
    if (cut < 0) {
      const sp = window.lastIndexOf(' ')
      cut = sp >= minBoundary ? sp : maxChars
    }
    const head = rest.slice(0, cut).trim()
    if (head) out.push(head)
    rest = rest.slice(cut).trim()
  }
  if (rest) out.push(rest)
  return out
}

// ───────── 표시 본문 · 음성 대본 분리 (Speaker.kt 이식) ─────────

export function splitDisplayAndSpeech(raw: string): { display: string; speech: string } {
  const scripts: string[] = []
  let display = raw.replace(TTS_SCRIPT_BLOCK, (_m, p1) => {
    scripts.push(String(p1).trim())
    return ''
  })
  const open = TTS_SCRIPT_OPEN.exec(display)
  TTS_SCRIPT_OPEN.lastIndex = 0
  if (open && open.index >= 0) display = display.slice(0, open.index)
  display = display.replace(MOOD_BLOCK, '').replace(MOOD_TAG_ANY, '').replace(REACT_TAG_ANY, '').trim()
  let speech = scripts.filter(Boolean).join('\n').trim()
  if (!speech) speech = display
  speech = stripForSpeech(speech)
  return { display, speech }
}

// ───────── 1.0.49 — 실제 재생 위치 기반 음성-타이핑 동기화 (LiveSpeech.kt 이식) ─────────

/** 한국어 TTS 평균 말하기 속도 (초당 글자 수) */
export const CHARS_PER_SECOND = 6.5

/** 1.0.49 — 실제 재생 위치 기준으로 '지금까지 말한 글자 수'를 화면 본문 글자 수 기준으로 비율 매핑 */
export function mapSpokenToDisplay(displayText: string, spokenChars: number, totalSpeechChars: number): number {
  if (!displayText || spokenChars <= 0) return 0
  if (totalSpeechChars <= 0) return displayText.length
  if (spokenChars >= totalSpeechChars) return displayText.length
  const ratio = spokenChars / totalSpeechChars
  return Math.max(0, Math.min(displayText.length, Math.floor(displayText.length * ratio)))
}

export interface SpeechProgress {
  speaking: boolean
  messageId: string | null
  spokenChars: number
  totalChars: number
  /** 실제 소리가 재생되기 시작한 시각 (로딩·합성 대기 중에는 0) */
  startedAt: number
  /** 방금 발화가 끝난 메시지 id — 말풍선 타이핑이 이 값을 보고 남은 글자를 채운다 */
  finishedMessageId: string | null
  rate: number
}

const INITIAL_PROGRESS: SpeechProgress = {
  speaking: false, messageId: null, spokenChars: 0, totalChars: 0, startedAt: 0, finishedMessageId: null, rate: 1,
}

let speechProgress: SpeechProgress = { ...INITIAL_PROGRESS }
const speechListeners = new Set<() => void>()

export function getSpeechProgress(): SpeechProgress {
  return speechProgress
}

export function subscribeSpeech(fn: () => void): () => void {
  speechListeners.add(fn)
  return () => { speechListeners.delete(fn) }
}

function setProgress(patch: Partial<SpeechProgress>): void {
  speechProgress = { ...speechProgress, ...patch }
  speechListeners.forEach((fn) => { try { fn() } catch { /* ignore */ } })
}

// ───────── 재생 ─────────

let currentAudio: HTMLAudioElement | null = null
let currentUrl: string | null = null
let playToken = 0
let tickTimer: number | null = null

function stopTick(): void {
  if (tickTimer != null) {
    window.clearInterval(tickTimer)
    tickTimer = null
  }
}

function startTick(fn: () => void): void {
  stopTick()
  tickTimer = window.setInterval(fn, 50)
}

function clearAudio(): void {
  if (currentAudio) {
    try { currentAudio.pause() } catch { /* ignore */ }
    currentAudio = null
  }
  if (currentUrl) {
    try { URL.revokeObjectURL(currentUrl) } catch { /* ignore */ }
    currentUrl = null
  }
}

function cancelPlayback(markFinished: boolean): void {
  playToken++
  stopTick()
  try { window.speechSynthesis?.cancel() } catch { /* ignore */ }
  clearAudio()
  const prevMessageId = speechProgress.messageId
  setProgress({
    speaking: false, messageId: null, spokenChars: 0, totalChars: 0, startedAt: 0,
    finishedMessageId: markFinished ? (prevMessageId ?? speechProgress.finishedMessageId) : speechProgress.finishedMessageId,
  })
}

export function stopSpeaking(): void {
  cancelPlayback(true)
}

export function speechSupported(): boolean {
  return typeof window !== 'undefined' && 'speechSynthesis' in window && !!window.speechSynthesis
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

async function speakBrowserChunks(chunks: string[], settings: Settings, token: number, messageId: string | null): Promise<void> {
  if (!speechSupported() || typeof SpeechSynthesisUtterance === 'undefined') return
  let base = 0
  const rate = Math.max(0.5, Math.min(2, settings.ttsRate || 1))
  for (const chunk of chunks) {
    if (token !== playToken) return
    const spokenBase = base
    await new Promise<void>((resolve) => {
      const u = new SpeechSynthesisUtterance(chunk)
      const voice = pickBrowserVoice(settings.ttsGender)
      if (voice) {
        u.voice = voice
        u.lang = voice.lang
      } else {
        u.lang = 'ko-KR'
      }
      const genderBase = settings.ttsGender === 'male' ? 0.82 : 1.08
      u.pitch = Math.max(0.1, Math.min(2, genderBase * settings.ttsPitch))
      u.rate = rate
      let resolved = false
      let started = false
      const done = () => {
        if (resolved) return
        resolved = true
        stopTick()
        window.clearTimeout(watchdog)
        window.clearTimeout(maxTimer)
        resolve()
      }
      const watchdog = window.setTimeout(() => { if (!started) done() }, 6000)
      const maxTimer = window.setTimeout(done, Math.max(12000, Math.ceil((chunk.length / (CHARS_PER_SECOND * rate)) * 1000 * 2.5) + 4000))
      u.onstart = () => {
        if (token !== playToken) { done(); return }
        started = true
        if (getSpeechProgress().startedAt <= 0) setProgress({ startedAt: Date.now() })
        const startedAt = Date.now()
        startTick(() => {
          if (token !== playToken) { done(); return }
          // onboundary 가 오지 않는 음성은 말하기 속도로 추정해 단조 증가시킨다
          const est = spokenBase + Math.min(chunk.length, Math.floor(((Date.now() - startedAt) / 1000) * CHARS_PER_SECOND * rate))
          if (est > getSpeechProgress().spokenChars) setProgress({ spokenChars: est })
        })
      }
      u.onboundary = (ev: any) => {
        if (token !== playToken) return
        const idx = typeof ev?.charIndex === 'number' ? ev.charIndex + (ev.charLength || 1) : 0
        const pos = spokenBase + Math.max(0, Math.min(chunk.length, idx))
        if (pos > getSpeechProgress().spokenChars) setProgress({ spokenChars: pos })
      }
      u.onend = () => {
        if (token === playToken) {
          const end = spokenBase + chunk.length
          if (end > getSpeechProgress().spokenChars) setProgress({ spokenChars: end })
        }
        done()
      }
      u.onerror = () => done()
      try {
        window.speechSynthesis.speak(u)
      } catch {
        done()
      }
    })
    if (token !== playToken) return
    base += chunk.length
    setProgress({ spokenChars: Math.max(getSpeechProgress().spokenChars, base) })
  }
  void messageId
}

async function playBlobWithProgress(blob: Blob, token: number, chunkLen: number, base: number): Promise<void> {
  const url = URL.createObjectURL(blob)
  currentUrl = url
  const audio = new Audio(url)
  currentAudio = audio
  await new Promise<void>((resolve) => {
    let resolved = false
    let started = false
    const done = () => {
      if (resolved) return
      resolved = true
      stopTick()
      resolve()
    }
    audio.onplaying = () => {
      if (token !== playToken) { done(); return }
      if (!started) {
        started = true
        if (getSpeechProgress().startedAt <= 0) setProgress({ startedAt: Date.now() })
      }
      startTick(() => {
        if (token !== playToken) { done(); return }
        const dur = audio.duration
        if (isFinite(dur) && dur > 0) {
          const pos = base + Math.min(chunkLen, Math.floor((audio.currentTime / dur) * chunkLen))
          if (pos > getSpeechProgress().spokenChars) setProgress({ spokenChars: pos })
        }
      })
    }
    audio.onended = done
    audio.onerror = done
    const watchdog = window.setTimeout(() => { if (!started) done() }, 12000)
    audio.addEventListener('ended', () => window.clearTimeout(watchdog), { once: true })
    audio.play().catch(() => done())
  })
  if (currentUrl === url) {
    try { URL.revokeObjectURL(url) } catch { /* ignore */ }
    currentUrl = null
  }
  if (currentAudio === audio) currentAudio = null
}

async function playCloudChunks(
  chunks: string[],
  token: number,
  fetchBlob: (chunk: string) => Promise<Blob>,
): Promise<void> {
  let base = 0
  for (const chunk of chunks) {
    if (token !== playToken) return
    const blob = await fetchBlob(chunk)
    if (token !== playToken) return
    await playBlobWithProgress(blob, token, chunk.length, base)
    if (token !== playToken) return
    base += chunk.length
    setProgress({ spokenChars: Math.max(getSpeechProgress().spokenChars, base) })
  }
}

async function fetchEleven(chunk: string, key: string, voiceId: string, modelId: string): Promise<Blob> {
  const vid = voiceId.trim()
  if (!vid) throw new Error('ElevenLabs Voice ID를 먼저 입력해 주세요')
  const model = modelId === 'eleven_multilingual_v2' || modelId === 'eleven_turbo_v2_5' ? modelId : 'eleven_flash_v2_5'
  const url = `https://api.elevenlabs.io/v1/text-to-speech/${encodeURIComponent(vid)}?output_format=mp3_44100_128`
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'xi-api-key': key, 'Content-Type': 'application/json' },
    body: JSON.stringify({ text: chunk, model_id: model }),
  })
  if (!res.ok) {
    const t = await res.text().catch(() => '')
    throw new Error(`ElevenLabs HTTP ${res.status}${/quota_exceeded/i.test(t) ? ' · 이번 달 크레딧을 다 썼어요' : ''}`)
  }
  return res.blob()
}

async function fetchFish(chunk: string, key: string, voiceId: string, model: string): Promise<Blob> {
  const m = FISH_MODELS.some((x) => x.id === model) ? model : 's3-pro-free'
  const body: any = { text: chunk, format: 'mp3' }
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
  return res.blob()
}

/**
 * 설정된 엔진으로 읽는다. 1.0.49 — 1,500자 이하 답변은 1회 통째로 요청하고,
 * 실제 재생이 시작된 순간부터 spokenChars 를 갱신해 말풍선 타이핑과 1:1 동기화한다.
 * 클라우드 엔진 실패 시 브라우저 기본 음성으로 자동 폴백.
 */
export async function speakText(
  text: string,
  settings: Settings,
  keys: Keys,
  opts?: { messageId?: string; onEnd?: () => void },
): Promise<void> {
  const clean = (text || '').trim()
  if (!clean) {
    opts?.onEnd?.()
    return
  }
  cancelPlayback(false)
  const token = ++playToken
  const mid = opts?.messageId || null
  setProgress({ speaking: true, messageId: mid, spokenChars: 0, totalChars: clean.length, startedAt: 0, rate: settings.ttsRate || 1 })
  const chunks = splitForTts(clean)
  const engine = settings.ttsEngine
  try {
    if (engine === 'elevenlabs' && (keys.elevenlabs || '').trim() && settings.elevenVoiceId.trim()) {
      await playCloudChunks(chunks, token, (c) => fetchEleven(c, keys.elevenlabs.trim(), settings.elevenVoiceId, settings.elevenModelId))
      if (token === playToken) finishSpeech(mid)
      opts?.onEnd?.()
      return
    }
    if (engine === 'fish' && (keys.fish_audio || '').trim()) {
      await playCloudChunks(chunks, token, (c) => fetchFish(c, keys.fish_audio.trim(), settings.fishVoiceId, settings.fishModel))
      if (token === playToken) finishSpeech(mid)
      opts?.onEnd?.()
      return
    }
  } catch (e) {
    console.warn('[NOX] 클라우드 TTS 실패 — 브라우저 음성으로 폴백:', e)
    if (token !== playToken) return
    setProgress({ startedAt: 0, spokenChars: 0 })
  }
  await speakBrowserChunks(chunks, settings, token, mid)
  if (token === playToken) finishSpeech(mid)
  opts?.onEnd?.()
}

function finishSpeech(messageId: string | null): void {
  stopTick()
  clearAudio()
  setProgress({
    speaking: false, messageId: null, spokenChars: 0, totalChars: 0, startedAt: 0,
    finishedMessageId: messageId ?? speechProgress.finishedMessageId,
  })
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

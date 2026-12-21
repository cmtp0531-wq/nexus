import type {
  ArtifactItem, ChatSession, CustomProvider, Gem, ImageStudioItem, Keys, Settings, TeamSession,
} from '../types'
import { DEFAULT_GEMS } from './gems_preset'
import { recommendedChain } from './providers'

const PREFIX = 'nox_web_v1_'

export const LS = {
  settings: PREFIX + 'settings',
  keys: PREFIX + 'keys',
  sessions: PREFIX + 'sessions',
  artifacts: PREFIX + 'artifacts',
  gems: PREFIX + 'gems',
  team: PREFIX + 'team',
  images: PREFIX + 'images',
  activeSession: PREFIX + 'active_session',
}

export function loadJSON<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key)
    if (!raw) return fallback
    const v = JSON.parse(raw)
    return v == null ? fallback : (v as T)
  } catch {
    return fallback
  }
}

export function saveJSON(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value))
  } catch {
    // 저장 공간이 가득 찬 경우 조용히 무시 (앱이 죽지 않게)
  }
}

export function uid(): string {
  return Date.now().toString(36) + Math.random().toString(36).slice(2, 8)
}

export const DEFAULT_SETTINGS: Settings = {
  themeMode: 'dark',
  routingMode: 'auto',
  singleModelKey: '',
  chain: recommendedChain(),
  customProviders: [],
  agentName: 'NOX',
  fontScale: 1,
  personality: '',
  activeGemId: '',
  ttsEngine: 'system',
  elevenVoiceId: '',
  elevenModelId: 'eleven_flash_v2_5',
  fishVoiceId: '',
  fishModel: 's3-pro-free',
  ttsGender: 'female',
  ttsPitch: 1.0,
  ttsRate: 1.0,
  imageEngine: 'auto',
  cfAccount: '',
  localWebModel: '',
  autoReadReplies: false,
  writingMode: false,
  codingMode: false,
  learningMode: false,
  imageMode: false,
  imageRatio: '1:1',
  promptAssistEnabled: true,
  deepThink: false,
  searchMode: 'off',
  freeTeamRoles: [],
}

export function loadSettings(): Settings {
  const saved = loadJSON<Partial<Settings>>(LS.settings, {})
  const s: Settings = { ...DEFAULT_SETTINGS, ...saved }
  if (!Array.isArray(s.chain) || s.chain.length === 0) s.chain = recommendedChain()
  if (!Array.isArray(s.customProviders)) s.customProviders = []
  s.fontScale = clampFontScale(s.fontScale)
  return s
}

export function clampFontScale(v: number): number {
  if (!isFinite(v)) return 1
  return Math.min(1.45, Math.max(0.85, Math.round(v * 100) / 100))
}

export function loadKeys(): Keys {
  return loadJSON<Keys>(LS.keys, {})
}

export function loadSessions(): ChatSession[] {
  const list = loadJSON<ChatSession[]>(LS.sessions, [])
  return Array.isArray(list) ? list : []
}

export function loadArtifacts(): ArtifactItem[] {
  const list = loadJSON<ArtifactItem[]>(LS.artifacts, [])
  return Array.isArray(list) ? list : []
}

export function loadGems(): Gem[] {
  const list = loadJSON<Gem[]>(LS.gems, [])
  if (!Array.isArray(list) || list.length === 0) return DEFAULT_GEMS.map((g) => ({ ...g, knowledge: g.knowledge.map((k) => ({ ...k })) }))
  return list
}

export function loadTeam(): TeamSession[] {
  const list = loadJSON<TeamSession[]>(LS.team, [])
  if (!Array.isArray(list)) return []
  // 1.0.49 — 이전 버전에서 저장된 '협업 중' 상태 세션은 앱을 다시 열면 실행 중이 아니므로 멈춤으로 표시
  return list.map((t) => (t && t.status === 'running' ? { ...t, status: 'stopped' as const } : t))
}

export function loadImages(): ImageStudioItem[] {
  const list = loadJSON<ImageStudioItem[]>(LS.images, [])
  return Array.isArray(list) ? list : []
}

export function newChatSession(gemId?: string): ChatSession {
  const now = Date.now()
  return { id: uid(), title: '새 대화', createdAt: now, updatedAt: now, messages: [], draft: '', gemId }
}

export function upsertCustomProvider(list: CustomProvider[], cp: CustomProvider): CustomProvider[] {
  return list.some((c) => c.id === cp.id) ? list.map((c) => (c.id === cp.id ? cp : c)) : [...list, cp]
}

export function deleteCustomProvider(list: CustomProvider[], id: string): CustomProvider[] {
  return list.filter((c) => c.id !== id)
}

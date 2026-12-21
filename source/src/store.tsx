import {
  createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode,
} from 'react'
import type {
  ArtifactItem, ChatMessage, ChatSession, CustomProvider, Gem, ImageStudioItem, Keys, ModelInfo, Provider,
  Settings, TeamMessage, TeamRole, TeamSession,
} from './types'
import * as st from './lib/storage'
import {
  LOCAL_ONDEVICE_ID, PC_AI_CUSTOM, allProviders, guessVision, modelLabelOf, pcDisplayName, pcProviderId,
  pcFailureHint, resolvePcBaseUrl,
} from './lib/providers'
import { callModel, friendlyError, listModels, testPcLocal, type LlmMessage } from './lib/llm'
import { loadWebModel, unloadWebModel, webgpuAdvice, webgpuSupported, webllmChat } from './lib/webllm'
import {
  buildSystemPrompt, enrichUserPrompt, extractReacts, purposeGuide, replyContextLine,
} from './lib/prompt'
import {
  PURPOSE_LABEL, abilitiesFromSettings, classifyByRules, classifyPurpose, rankForPurpose,
  type PromptPurpose,
} from './lib/routing'
import { webResearch } from './lib/websearch'
import { extractArtifactsFromText, safeArtifactName, codeExtension } from './lib/artifacts'
import { generateImage } from './lib/image'
import { splitDisplayAndSpeech, speakText, stopSpeaking } from './lib/tts'
import {
  MAX_FREE_ROLES, ROLE_KIND_LABEL, TEAM_PRESETS, newCustomRole, normalizeFreeRoles, rolesForPreset, type TeamPreset,
} from './lib/team'

export type Screen = 'chat' | 'search' | 'automation' | 'image' | 'artifacts' | 'models' | 'agents' | 'voice'

export interface ViewerRequest {
  name: string
  source: string
  startTab: 'preview' | 'code'
}

export interface SendOptions {
  replyTo?: { sender: string; text: string }
  purposeOverride?: PromptPurpose
  abilities?: string[]
  fromArtifact?: boolean
}

export function joinKey(p: string, m: string): string {
  return `${p}::${m}`
}
export function splitKey(k: string): [string, string] {
  const i = (k || '').indexOf('::')
  if (i < 0) return ['', '']
  return [k.slice(0, i), k.slice(i + 2)]
}

interface WebModelState {
  loaded: string
  loading: string
  progress: { text: string; progress: number } | null
  error: string
}

interface StoreValue {
  // 설정
  settings: Settings
  updateSettings: (patch: Partial<Settings>) => void
  keys: Keys
  setKey: (id: string, value: string) => void
  providers: Provider[]
  providerById: (id: string) => Provider | undefined
  hasKeyFor: (p: Provider) => boolean
  keyFor: (p: Provider) => string
  labelForKey: (key: string) => string
  candidates: (gemId?: string) => { p: string; m: string }[]
  refreshModels: (providerId: string) => Promise<{ ok: boolean; count: number; message: string }>
  // PC 로컬 AI
  pcStatus: { preset: string; ok: boolean; message: string; models: string[]; loading: boolean }
  testPc: (preset: string, address: string) => Promise<void>
  savePc: (preset: string, address: string) => void
  // 온디바이스 WebLLM
  webModel: WebModelState
  webgpuOk: boolean
  loadOnDevice: (modelId: string) => Promise<void>
  unloadOnDevice: () => void
  // 세션
  sessions: ChatSession[]
  activeId: string
  activeSession: ChatSession | undefined
  selectSession: (id: string) => void
  newChat: (gemId?: string) => void
  deleteSession: (id: string) => void
  updateDraft: (sessionId: string, text: string) => void
  setSessionGem: (sessionId: string, gemId: string) => void
  sendMessage: (sessionId: string, text: string, images?: string[], opts?: SendOptions) => Promise<void>
  /** 1.0.49 — 방별 실행 중 상태 (다중 방 동시 진행 · 방 전환해도 백그라운드 유지) */
  busySessions: Set<string>
  freshIds: Set<string>
  clearFresh: (id: string) => void
  toggleReaction: (sessionId: string, msgId: string, emoji: string) => void
  // 아티팩트
  artifacts: ArtifactItem[]
  saveArtifact: (name: string, source: string) => string
  deleteArtifact: (id: string) => void
  viewer: ViewerRequest | null
  openViewer: (name: string, source: string, startTab?: 'preview' | 'code') => void
  closeViewer: () => void
  fixArtifactWithAi: (name: string, source: string, errorMsg?: string) => void
  submitArtifactEdit: (name: string, source: string, instruction: string) => void
  // Gem
  gems: Gem[]
  saveGem: (g: Gem) => void
  deleteGem: (id: string) => void
  // 자동화 팀
  teamSessions: TeamSession[]
  teamRunningIds: Set<string>
  teamCurrentRoles: Record<string, string>
  teamActiveRoomId: string | null
  selectTeamRoom: (id: string | null) => void
  startTeam: (goal: string, presetId: string, customRoles?: TeamRole[]) => Promise<string | null>
  stopTeam: (sessionId?: string) => void
  teamInput: (sessionId: string, text: string, replyTo?: { sender: string; text: string }) => Promise<void>
  toggleTeamReaction: (sessionId: string, msgId: string, emoji: string) => void
  deleteTeamSession: (id: string) => void
  setRoleModel: (sessionId: string, roleId: string, modelKey: string) => void
  // 이미지 스튜디오
  images: ImageStudioItem[]
  imageBusy: boolean
  generateStudioImage: (prompt: string, ratio: string) => Promise<void>
  clearImages: () => void
  // UI
  screen: Screen
  setScreen: (s: Screen) => void
  sidebarOpen: boolean
  setSidebarOpen: (v: boolean) => void
  isMobile: boolean
  online: boolean
  toast: string
  showToast: (msg: string) => void
  speakReply: (msg: ChatMessage) => void
  stopSpeakingNow: () => void
}

const Ctx = createContext<StoreValue | null>(null)

export function useStore<T = StoreValue>(selector?: (v: StoreValue) => T): T {
  const v = useContext(Ctx)
  if (!v) throw new Error('useStore must be used inside StoreProvider')
  return selector ? selector(v) : (v as unknown as T)
}

function makeTitle(text: string): string {
  const t = text.replace(/\s+/g, ' ').trim()
  return t.length > 26 ? t.slice(0, 26) + '…' : t || '새 대화'
}

const WEB_LABEL = (id: string) => {
  return id.split('-').slice(0, 2).join(' ').replace('Instruct', '').trim() || id
}

/** 표정·기분 태그가 말풍선에 새어 나오지 않도록 방어적으로 지운다 (1.0.43) */
function stripMoodTags(text: string): string {
  return text
    .replace(/<\s*mood[^>]*>[\s\S]*?<\/\s*mood\s*>/gi, '')
    .replace(/[\[(（<]\s*(?:mood|기분)\s*[:=：][^\]）>\n]{0,30}[\])）>]/gi, '')
    .replace(/<\s*\/?\s*mood[^>\n]{0,30}>/gi, '')
    .trim()
}

export const REACTION_EMOJIS = ['😂', '👍', '❤️', '🔥', '🥹', '😮']

export function StoreProvider({ children }: { children: ReactNode }) {
  const [settings, setSettings] = useState<Settings>(() => st.loadSettings())
  const [keys, setKeys] = useState<Keys>(() => st.loadKeys())
  const [sessions, setSessions] = useState<ChatSession[]>(() => {
    const s = st.loadSessions()
    if (s.length) return s
    return [st.newChatSession()]
  })
  const [activeId, setActiveId] = useState<string>(() => {
    const saved = localStorage.getItem(st.LS.activeSession)
    return saved || ''
  })
  const [artifacts, setArtifacts] = useState<ArtifactItem[]>(() => st.loadArtifacts())
  const [gems, setGems] = useState<Gem[]>(() => st.loadGems())
  const [teamSessions, setTeamSessions] = useState<TeamSession[]>(() => st.loadTeam())
  const [teamActiveRoomId, setTeamActiveRoomId] = useState<string | null>(null)
  const [images, setImages] = useState<ImageStudioItem[]>(() => st.loadImages())
  const [screen, setScreenState] = useState<Screen>('chat')
  const [isMobile, setIsMobile] = useState<boolean>(() => (typeof window !== 'undefined' ? window.matchMedia('(max-width: 860px)').matches : false))
  const [sidebarOpen, setSidebarOpen] = useState<boolean>(() => (typeof window !== 'undefined' ? !window.matchMedia('(max-width: 860px)').matches : true))
  const [online, setOnline] = useState<boolean>(() => (typeof navigator !== 'undefined' ? navigator.onLine : true))
  const [busySessions, setBusySessions] = useState<Set<string>>(new Set())
  const [teamRunningIds, setTeamRunningIds] = useState<Set<string>>(new Set())
  const [teamCurrentRoles, setTeamCurrentRoles] = useState<Record<string, string>>({})
  const [freshIds, setFreshIds] = useState<Set<string>>(new Set())
  const [viewer, setViewer] = useState<ViewerRequest | null>(null)
  const [webModel, setWebModel] = useState<WebModelState>({ loaded: '', loading: '', progress: null, error: '' })
  const [pcStatus, setPcStatus] = useState({ preset: '', ok: false, message: '', models: [] as string[], loading: false })
  const [imageBusy, setImageBusy] = useState(false)
  const [toast, setToast] = useState('')

  // ── 최신 값을 async 함수에서 읽기 위한 ref ──
  const settingsRef = useRef(settings); settingsRef.current = settings
  const keysRef = useRef(keys); keysRef.current = keys
  const sessionsRef = useRef(sessions); sessionsRef.current = sessions
  const activeIdRef = useRef(activeId); activeIdRef.current = activeId
  const gemsRef = useRef(gems); gemsRef.current = gems
  const teamRef = useRef(teamSessions); teamRef.current = teamSessions
  const webModelRef = useRef(webModel); webModelRef.current = webModel
  const busySessionsRef = useRef<Set<string>>(new Set())
  const teamRunningIdsRef = useRef<Set<string>>(new Set())
  const teamCurrentRolesRef = useRef<Record<string, string>>({})
  const teamStopRef = useRef<Map<string, { stop: boolean }>>(new Map())
  const teamPendingRef = useRef<Map<string, { text: string; replyTo?: { sender: string; text: string } }[]>>(new Map())
  const pcTestedRef = useRef<{ preset: string; models: string[] } | null>(null)
  const imageBusyRef = useRef(false)

  // ── 저장 (localStorage) ──
  useEffect(() => { st.saveJSON(st.LS.settings, settings) }, [settings])
  useEffect(() => { st.saveJSON(st.LS.keys, keys) }, [keys])
  useEffect(() => {
    try {
      st.saveJSON(st.LS.sessions, sessions)
    } catch {
      /* ignore */
    }
  }, [sessions])
  useEffect(() => { st.saveJSON(st.LS.artifacts, artifacts) }, [artifacts])
  useEffect(() => { st.saveJSON(st.LS.gems, gems) }, [gems])
  useEffect(() => { st.saveJSON(st.LS.team, teamSessions) }, [teamSessions])
  useEffect(() => { st.saveJSON(st.LS.images, images) }, [images])
  useEffect(() => { if (activeId) localStorage.setItem(st.LS.activeSession, activeId) }, [activeId])

  // 활성 세션 보장
  useEffect(() => {
    if (!sessions.some((s) => s.id === activeId)) {
      const id = sessions[0]?.id || st.newChatSession().id
      if (sessions.length === 0) setSessions([st.newChatSession()])
      setActiveId(id)
    }
  }, [sessions, activeId])

  // ── 화면 크기·온라인 감지 ──
  useEffect(() => {
    const mq = window.matchMedia('(max-width: 860px)')
    const onChange = () => {
      const mob = mq.matches
      setIsMobile(mob)
      setSidebarOpen(!mob)
    }
    mq.addEventListener?.('change', onChange)
    const on = () => setOnline(true)
    const off = () => setOnline(false)
    window.addEventListener('online', on)
    window.addEventListener('offline', off)
    return () => {
      mq.removeEventListener?.('change', onChange)
      window.removeEventListener('online', on)
      window.removeEventListener('offline', off)
    }
  }, [])

  // ── 테마 적용 ──
  useEffect(() => {
    const resolve = () => {
      if (settings.themeMode === 'system') {
        return window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'
      }
      return settings.themeMode
    }
    const apply = () => {
      const theme = resolve()
      document.documentElement.dataset.theme = theme
      document.querySelector('meta[name="theme-color"]')?.setAttribute('content', theme === 'light' ? '#FAF9F6' : '#131316')
    }
    apply()
    document.documentElement.style.setProperty('--font-scale', String(settings.fontScale))
    const mq = window.matchMedia('(prefers-color-scheme: light)')
    mq.addEventListener?.('change', apply)
    return () => mq.removeEventListener?.('change', apply)
  }, [settings.themeMode, settings.fontScale])

  const showToast = useCallback((msg: string) => {
    setToast(msg)
    window.setTimeout(() => setToast((cur) => (cur === msg ? '' : cur)), 2400)
  }, [])

  const updateSettings = useCallback((patch: Partial<Settings>) => {
    setSettings((prev) => ({ ...prev, ...patch }))
  }, [])

  const setKey = useCallback((id: string, value: string) => {
    setKeys((prev) => {
      const next = { ...prev }
      if (!value.trim()) delete next[id]
      else next[id] = value.trim()
      return next
    })
  }, [])

  // ──방별 busy / 팀 running 헬퍼 ──
  const markBusy = useCallback((id: string, on: boolean) => {
    if (on) busySessionsRef.current.add(id)
    else busySessionsRef.current.delete(id)
    setBusySessions(new Set(busySessionsRef.current))
  }, [])

  const markTeamRunning = useCallback((id: string, on: boolean) => {
    if (on) teamRunningIdsRef.current.add(id)
    else teamRunningIdsRef.current.delete(id)
    setTeamRunningIds(new Set(teamRunningIdsRef.current))
  }, [])

  const setTeamRole = useCallback((sessionId: string, name: string) => {
    const next = { ...teamCurrentRolesRef.current }
    if (name) next[sessionId] = name
    else delete next[sessionId]
    teamCurrentRolesRef.current = next
    setTeamCurrentRoles(next)
  }, [])

  // ── 제공업체 목록 ──
  const providers = useMemo<Provider[]>(() => {
    const cfAccount = settings.cfAccount || keys.cloudflare_account || ''
    const base = allProviders(settings.customProviders, cfAccount, settings.localWebModel ? WEB_LABEL(settings.localWebModel) : '', !!webModel.loaded)
    return base.map((p) => {
      const cached = settings.modelCache?.[p.id]
      if (cached && cached.length) return { ...p, models: cached }
      if (p.id === LOCAL_ONDEVICE_ID && webModel.loaded) {
        return { ...p, models: [{ id: webModel.loaded, label: settings.webModelLabel || WEB_LABEL(webModel.loaded) }] }
      }
      return p
    })
  }, [settings.customProviders, settings.cfAccount, settings.modelCache, settings.localWebModel, webModel.loaded, keys.cloudflare_account])

  const providersRef = useRef(providers); providersRef.current = providers

  const providerById = useCallback((id: string) => providersRef.current.find((p) => p.id === id), [])

  const keyFor = useCallback((p: Provider) => {
    return (keysRef.current[p.id] || '').trim()
  }, [])

  const hasKeyFor = useCallback((p: Provider) => {
    if (p.id === LOCAL_ONDEVICE_ID) {
      const wm = webModelRef.current
      return !!wm.loaded && wm.loaded === settingsRef.current.localWebModel
    }
    if (p.local === 'pc' || p.custom) return true
    if (p.id === 'cloudflare') return !!keysRef.current.cloudflare && !!settingsRef.current.cfAccount.trim()
    return !p.needsKey || !!keysRef.current[p.id]
  }, [])

  const labelForKey = useCallback((key: string) => {
    const [p, m] = splitKey(key)
    const prov = providersRef.current.find((x) => x.id === p)
    if (!prov) return m || key
    return modelLabelOf(prov, m)
  }, [])

  const candidates = useCallback((gemId?: string): { p: string; m: string }[] => {
    const s = settingsRef.current
    const k = keysRef.current
    const avail = (pid: string) => {
      const p = providersRef.current.find((x) => x.id === pid)
      if (!p) return false
      if (pid === LOCAL_ONDEVICE_ID) return !!webModelRef.current.loaded && webModelRef.current.loaded === s.localWebModel
      if (p.local === 'pc' || p.custom) return true
      if (pid === 'cloudflare') return !!k.cloudflare && !!s.cfAccount.trim()
      return !p.needsKey || !!k[pid]
    }
    const off = typeof navigator !== 'undefined' && !navigator.onLine
    const isLocal = (pid: string) => {
      const p = providersRef.current.find((x) => x.id === pid)
      return p?.local === 'pc' || p?.local === 'ondevice'
    }
    const gem = gemsRef.current.find((g) => g.id === gemId)
    if (gem?.preferredModelKey) {
      const [p, m] = splitKey(gem.preferredModelKey)
      if (p && m && avail(p) && (!off || isLocal(p))) return [{ p, m }]
    }
    let list: { p: string; m: string }[] = []
    if (s.routingMode === 'single') {
      const [p, m] = splitKey(s.singleModelKey)
      if (p && m) list = [{ p, m }]
    } else {
      list = s.chain
        .filter((c) => c.on)
        .map((c) => ({ p: c.p, m: c.p === LOCAL_ONDEVICE_ID ? (s.localWebModel || c.m) : c.m }))
    }
    list = list.filter((c) => avail(c.p) && (!off || isLocal(c.p)))
    return list
  }, [])

  const refreshModels = useCallback(async (providerId: string): Promise<{ ok: boolean; count: number; message: string }> => {
    const prov = providersRef.current.find((x) => x.id === providerId)
    if (!prov) return { ok: false, count: 0, message: '알 수 없는 제공업체예요' }
    if (providerId === LOCAL_ONDEVICE_ID) return { ok: true, count: 0, message: '온디바이스 모델은 아래에서 선택합니다.' }
    if (prov.baseUrl.includes('{account_id}')) return { ok: false, count: 0, message: 'Cloudflare 계정 ID를 먼저 입력해야 최신 목록을 불러올 수 있어요' }
    try {
      const key = prov.id === 'cloudflare' ? (keysRef.current.cloudflare || '') : (keysRef.current[prov.id] || '')
      const fetched = await listModels(prov, key)
      const merged: ModelInfo[] = [...prov.models.filter((d) => !fetched.some((f) => f.id === d.id)), ...fetched]
      if (merged.length === 0) return { ok: false, count: 0, message: '받은 모델이 없어요' }
      if (prov.custom) {
        setSettings((prev) => ({
          ...prev,
          customProviders: prev.customProviders.map((c) =>
            c.id === prov.id ? { ...c, models: merged.map((m) => ({ ...m, vision: m.vision ?? guessVision(prov.id, m.id) })) } : c,
          ),
        }))
      } else {
        setSettings((prev) => ({ ...prev, modelCache: { ...(prev.modelCache || {}), [prov.id]: merged } }))
      }
      return { ok: true, count: merged.length, message: `모델 ${merged.length}개를 불러왔어요` }
    } catch (e: any) {
      return { ok: false, count: 0, message: friendlyError(e) }
    }
  }, [])

  // ── PC 로컬 AI (Ollama · LM Studio) ──
  const registerPcProvider = useCallback((preset: string, base: string, ids: string[], labelOverride?: string) => {
    const id = pcProviderId(base)
    setSettings((prev) => {
      const existing = prev.customProviders.find((c) => c.id === id)
      const models: ModelInfo[] = ids.length
        ? ids.map((mid) => ({ id: mid, label: mid, vision: guessVision(id, mid) }))
        : existing?.models || []
      const cp: CustomProvider = {
        id,
        name: labelOverride || pcDisplayName(preset, base, existing?.name),
        baseUrl: base,
        models,
        kind: 'pc-local',
      }
      const list = st.upsertCustomProvider(prev.customProviders, cp)
      let chain = prev.chain
      for (const mid of ids) {
        if (!chain.some((c) => c.p === id && c.m === mid)) chain = [...chain, { p: id, m: mid, v: guessVision(id, mid), on: true }]
      }
      return { ...prev, customProviders: list, chain }
    })
  }, [])

  const testPc = useCallback(async (preset: string, address: string) => {
    const base = resolvePcBaseUrl(address, preset)
    if (!base) {
      setPcStatus({ preset, ok: false, message: 'PC 주소를 먼저 입력해 주세요 (예: 192.168.0.10)', models: [], loading: false })
      return
    }
    setPcStatus({ preset, ok: false, message: '연결 확인 중…', models: [], loading: true })
    const res = await testPcLocal(base)
    if (res.ok) {
      pcTestedRef.current = { preset, models: res.models }
      registerPcProvider(preset, base, res.models)
      const preview = res.models.slice(0, 5).join(', ') + (res.models.length > 5 ? ' …' : '')
      setPcStatus({
        preset, ok: true, models: res.models, loading: false,
        message: res.models.length
          ? `연결 성공 · 모델 ${res.models.length}개 자동 등록됨: ${preview} — [저장]을 눌러 주세요`
          : '연결 성공 · 다만 모델 목록이 비어 있어요. PC 에서 모델을 먼저 내려받아 주세요.',
      })
    } else {
      setPcStatus({ preset, ok: false, models: [], loading: false, message: `${pcFailureHint(preset)} (${res.message || '연결 실패'})` })
    }
  }, [registerPcProvider])

  const savePc = useCallback((preset: string, address: string) => {
    const base = resolvePcBaseUrl(address, preset)
    if (!base) return
    const tested = pcTestedRef.current
    registerPcProvider(preset, base, tested && tested.preset === preset ? tested.models : [])
    showToast('저장됐어요')
  }, [registerPcProvider, showToast])

  // ── 온디바이스 로컬 AI (WebLLM) ──
  const webgpuOk = useMemo(() => webgpuSupported(), [])

  const loadOnDevice = useCallback(async (modelId: string) => {
    if (!webgpuSupported()) {
      setWebModel({ loaded: '', loading: '', progress: null, error: webgpuAdvice() })
      return
    }
    if (webModelRef.current.loaded === modelId) {
      showToast('이 모델은 이미 로드되어 있어요')
      return
    }
    setWebModel((p) => ({ loaded: p.loaded, loading: modelId, progress: { text: '모델을 준비하는 중…', progress: 0 }, error: '' }))
    try {
      await loadWebModel(modelId, (p) => {
        setWebModel((prev) => (prev.loading === modelId ? { ...prev, progress: p } : prev))
      })
      setWebModel({ loaded: modelId, loading: '', progress: null, error: '' })
      setSettings((prev) => {
        const label = WEB_LABEL(modelId)
        let chain = prev.chain.filter((c) => c.p !== LOCAL_ONDEVICE_ID)
        chain = [...chain, { p: LOCAL_ONDEVICE_ID, m: modelId, on: true }]
        return { ...prev, localWebModel: modelId, webModelLabel: label, chain }
      })
      showToast('온디바이스 모델을 불러왔어요 · 완전 오프라인으로 대화할 수 있어요')
    } catch (e: any) {
      setWebModel({ loaded: '', loading: '', progress: null, error: e?.message || String(e) })
    }
  }, [showToast])

  const unloadOnDevice = useCallback(() => {
    unloadWebModel()
    setWebModel({ loaded: '', loading: '', progress: null, error: '' })
    showToast('온디바이스 모델을 내렸어요')
  }, [showToast])

  // ── 세션 (동시 작업에서도 최신 상태를 즉시 반영하는 동기 ref + state) ──
  const mutateSessions = useCallback((fn: (prev: ChatSession[]) => ChatSession[]) => {
    const next = fn(sessionsRef.current)
    sessionsRef.current = next
    setSessions(next)
  }, [])

  const mutateSession = useCallback((id: string, fn: (s: ChatSession) => ChatSession) => {
    mutateSessions((prev) => prev.map((s) => (s.id === id ? fn(s) : s)))
  }, [mutateSessions])

  const markFresh = useCallback((id: string) => {
    setFreshIds((prev) => {
      const n = new Set(prev)
      n.add(id)
      return n
    })
  }, [])
  const clearFresh = useCallback((id: string) => {
    setFreshIds((prev) => {
      if (!prev.has(id)) return prev
      const n = new Set(prev)
      n.delete(id)
      return n
    })
  }, [])

  const selectSession = useCallback((id: string) => {
    setActiveId(id)
    setScreenState('chat')
    if (window.matchMedia('(max-width: 860px)').matches) setSidebarOpen(false)
  }, [])

  const newChat = useCallback((gemId?: string) => {
    const cur = sessionsRef.current.find((s) => s.id === activeIdRef.current)
    if (cur && cur.messages.length === 0 && !gemId) {
      setScreenState('chat')
      if (window.matchMedia('(max-width: 860px)').matches) setSidebarOpen(false)
      return
    }
    const s = st.newChatSession(gemId)
    mutateSessions((prev) => [s, ...prev])
    setActiveId(s.id)
    setScreenState('chat')
    if (window.matchMedia('(max-width: 860px)').matches) setSidebarOpen(false)
  }, [mutateSessions])

  const deleteSession = useCallback((id: string) => {
    mutateSessions((prev) => {
      const next = prev.filter((s) => s.id !== id)
      if (next.length === 0) {
        const ns = st.newChatSession()
        setActiveId(ns.id)
        return [ns]
      }
      if (id === activeIdRef.current) setActiveId(next[0].id)
      return next
    })
  }, [mutateSessions])

  const updateDraft = useCallback((sessionId: string, text: string) => {
    mutateSession(sessionId, (s) => ({ ...s, draft: text }))
  }, [mutateSession])

  const setSessionGem = useCallback((sessionId: string, gemId: string) => {
    mutateSession(sessionId, (s) => ({ ...s, gemId: gemId || undefined }))
  }, [mutateSession])

  const saveArtifact = useCallback((rawName: string, source: string): string => {
    const ext = (rawName.split('.').pop() || 'html').toLowerCase()
    const name = safeArtifactName(rawName, ext === rawName ? 'html' : ext)
    setArtifacts((prev) => {
      const ex = prev.find((a) => a.name === name)
      if (ex) {
        if (ex.source === source) return prev
        return prev.map((a) => (a.id === ex.id ? { ...a, source, createdAt: Date.now() } : a))
      }
      return [{ id: st.uid(), name, source, ext: (name.split('.').pop() || 'txt').toLowerCase(), createdAt: Date.now() }, ...prev].slice(0, 80)
    })
    return name
  }, [])

  const deleteArtifact = useCallback((id: string) => {
    setArtifacts((prev) => prev.filter((a) => a.id !== id))
  }, [])

  const openViewer = useCallback((name: string, source: string, startTab: 'preview' | 'code' = 'preview') => {
    setViewer({ name, source, startTab })
  }, [])
  const closeViewer = useCallback(() => setViewer(null), [])

  const appendAssistant = useCallback((sessionId: string, msg: ChatMessage) => {
    mutateSession(sessionId, (s) => ({ ...s, updatedAt: Date.now(), messages: [...s.messages, msg] }))
  }, [mutateSession])

  // ───────── 챗 전송 (다중 방 동시 진행 · 2단계 라우팅 · 프롬프트 보조 · 백그라운드 유지) ─────────
  const sendMessage = useCallback(async (sessionId: string, rawText: string, images?: string[], opts?: SendOptions) => {
    const text = rawText.trim()
    if (!text) return
    if (busySessionsRef.current.has(sessionId)) {
      showToast('이 대화방은 아직 답변을 만들고 있어요')
      return
    }
    const userMsg: ChatMessage = { id: st.uid(), role: 'user', text, time: Date.now(), images, replyTo: opts?.replyTo }
    mutateSession(sessionId, (s) => ({
      ...s,
      title: s.messages.length === 0 ? makeTitle(text) : s.title,
      updatedAt: Date.now(),
      draft: '',
      messages: [...s.messages, userMsg],
    }))
    const curSession = sessionsRef.current.find((s) => s.id === sessionId)
    const prior: LlmMessage[] = (curSession?.messages || [])
      .filter((m) => m.id !== userMsg.id)
      .slice(-24)
      .map((m) => ({ role: m.role as 'user' | 'assistant', content: m.text, images: m.images }))

    markBusy(sessionId, true)
    let replied = false
    try {
      const s = settingsRef.current
      // 이미지 만들기 능력: 대화형으로 이미지를 바로 생성한다 (목적 강제 호출이 아닐 때)
      if (s.imageMode && !opts?.purposeOverride) {
        try {
          const res = await generateImage(text, s.imageRatio || '1:1', s, keysRef.current)
          appendAssistant(sessionId, {
            id: st.uid(), role: 'assistant', time: Date.now(), text: '',
            generated: [{ prompt: text, url: res.url, engine: res.engine, ratio: s.imageRatio || '1:1' }],
            modelLabel: res.engine, modelKey: 'image',
          })
        } catch (e: any) {
          appendAssistant(sessionId, { id: st.uid(), role: 'assistant', time: Date.now(), text: `이미지를 만들지 못했어요.\n${e?.message || e}`, error: 'image' })
        }
        replied = true
        return
      }

      const gemId = curSession?.gemId || s.activeGemId || ''
      const gem = gemsRef.current.find((g) => g.id === gemId) || null

      // 1.0.49 — 2단계 초고속 판별 (규칙 기반 0ms): 목적별 프롬프트·모델 선택이 확실히 달라진다
      const abilities = opts?.abilities ?? abilitiesFromSettings(s)
      const intent = classifyByRules(text)
      const purpose: PromptPurpose = opts?.purposeOverride ?? classifyPurpose(text, abilities, intent)

      const modeExtra: string[] = []
      if (s.writingMode && purpose !== 'writing') modeExtra.push('# 글쓰기 모드\n독후감·에세이·보고서·기사·대본·메일 등은 반드시 `{boxstart:제목}` ... `{boxend}` 안에 완성된 글로 쓴다. 요청한 분량과 구조를 끝까지 채운다.')
      if (s.codingMode && purpose !== 'coding') modeExtra.push('# 코딩 모드\n요구사항 → 설계 → 코드 → 자체 검수 순서로 완전히 실행되는 전체 코드를 하나의 코드 펜스에 담는다. 생략·TODO 금지.')
      if (s.learningMode && purpose !== 'learning') modeExtra.push('# 학습 모드 (Guided Learning)\n정답을 바로 주지 말고 2~3단계 로드맵과 유도 질문 1개로 시작한다. 막히면 1단계(방향) → 2단계(식·개념) 힌트. 맞히면 칭찬하고 미니 퀴즈나 확인 문제로 점검한다.')
      if (s.deepThink && purpose !== 'research') modeExtra.push('# 깊게 생각하기\n여러 AI의 분석을 종합해 가장 정확하고 깊이 있는 최종 답을 완성한다.')
      if (s.searchMode === 'search') modeExtra.push('# 검색\n제공된 웹 검색 자료를 우선 근거로 삼고, 답의 출처에 [1][2] 번호와 링크를 밝힌다.')
      if (s.searchMode === 'deep') modeExtra.push('# 심층리서치\n제공된 웹 검색 자료를 바탕으로 다각도로 분석한 구조화된 리서치 보고서를 작성한다.')
      const sys = buildSystemPrompt({ agentName: s.agentName, gem, personality: s.personality, purpose, extra: modeExtra.join('\n\n') })

      // 검색·심층리서치·자료조사 목적: 가벼운 웹 자료 수집 (실패해도 조용히 진행)
      let sources: ChatMessage['sources'] = undefined
      let sourceBlock = ''
      const wantSearch = s.searchMode === 'search' || s.searchMode === 'deep' || purpose === 'research'
      const isOnline = typeof navigator === 'undefined' ? true : navigator.onLine
      if (wantSearch && isOnline && !opts?.fromArtifact) {
        const deep = s.searchMode === 'deep' || (purpose === 'research' && s.searchMode !== 'search')
        try {
          const r = await webResearch(text, deep)
          if (r.sources.length) {
            sources = r.sources
            sourceBlock = r.block
          }
        } catch {
          /* ignore */
        }
      }

      // 1.0.49 — ✨ 프롬프트 보조: 화면 말풍선·기록에는 사용자 원문 그대로, AI 요청만 목적에 맞게 구조화·보강
      let userContent = s.promptAssistEnabled !== false ? enrichUserPrompt(text, intent, abilities) : text
      if (opts?.replyTo) userContent = replyContextLine(opts.replyTo.sender, opts.replyTo.text) + '\n' + userContent
      if (sourceBlock) userContent = sourceBlock + '\n\n' + userContent
      const llmMsgs: LlmMessage[] = [{ role: 'system', content: sys }, ...prior, { role: 'user', content: userContent, images }]

      const baseList = candidates(gemId)
      if (baseList.length === 0) {
        const offline = typeof navigator !== 'undefined' && !navigator.onLine
        appendAssistant(sessionId, {
          id: st.uid(), role: 'assistant', time: Date.now(), error: 'no-model',
          text: offline
            ? '지금 오프라인 상태예요. 인터넷에 연결하거나, 설정 → AI 모델 & API 키에서 온디바이스 로컬 AI(또는 PC 로컬 AI)를 준비해 주세요.'
            : 'API 키를 넣은 모델이 없어요. 사이드바 › AI 모델 & API 키에서 Gemini·OpenRouter 같은 제공업체의 키를 넣거나, PC 로컬 AI(Ollama/LM Studio)를 연결해 주세요.',
        })
        replied = true
        return
      }
      // 2단계 전문 AI 협업 라우팅: 목적에 맞는 전문 모델을 맨 앞으로
      const list = rankForPurpose(baseList, purpose)

      const callOne = async (c: { p: string; m: string }, msgs: LlmMessage[]): Promise<{ text: string; label: string; key: string }> => {
        const prov = providersRef.current.find((x) => x.id === c.p)
        if (!prov) throw new Error('제공업체를 찾을 수 없어요')
        const label = modelLabelOf(prov, c.m) + (prov.id === LOCAL_ONDEVICE_ID ? ' (온디바이스)' : '')
        const out = prov.id === LOCAL_ONDEVICE_ID
          ? await webllmChat(msgs)
          : await callModel(prov, prov.id === 'cloudflare' ? (keysRef.current.cloudflare || '') : (keysRef.current[prov.id] || ''), c.m, msgs)
        return { text: out, label, key: joinKey(c.p, c.m) }
      }

      const skipped: { label: string; text: string }[] = []
      let deepNotes: { label: string; text: string }[] = []
      let rawReply = ''
      let used: { text: string; label: string; key: string } | null = null
      let lastErr: unknown = null

      // 깊게 생각하기: 여러 AI가 병렬로 분석 → 하나로 종합 (자료조사 목적은 검색+보고서 파이프라인 우선)
      const useDeep = !!s.deepThink && purpose !== 'research' && !opts?.fromArtifact && list.length >= 2
      if (useDeep) {
        const picks = list.slice(0, Math.min(4, list.length))
        const settled = await Promise.allSettled(picks.map((c) => callOne(c, llmMsgs)))
        const okOnes: { label: string; text: string; key: string }[] = []
        settled.forEach((r, i) => {
          const prov = providersRef.current.find((x) => x.id === picks[i].p)
          const lab = prov ? modelLabelOf(prov, picks[i].m) : picks[i].m
          if (r.status === 'fulfilled' && r.value.text.trim()) okOnes.push(r.value)
          else if (r.status === 'rejected') skipped.push({ label: lab, text: friendlyError(r.reason) })
        })
        if (okOnes.length > 0) {
          const notes = okOnes.map((o) => ({ label: o.label, text: o.text }))
          deepNotes = notes
          const synthMsgs: LlmMessage[] = [
            {
              role: 'system',
              content: sys + '\n\n# 여러 AI 분석 종합\n아래 여러 AI의 분석을 비판적으로 검토해 빠진 점·틀린 점을 바로잡고, 가장 정확하고 깊이 있는 최종 답변 하나를 완성하라. 최종 답변만 쓴다.',
            },
            ...prior.slice(-8),
            {
              role: 'user',
              content: (sourceBlock ? sourceBlock + '\n\n' : '') + `# 사용자 요청\n${text}\n\n# 참여 AI 분석 (${notes.length}건)\n` +
                notes.map((n, i) => `## [${i + 1}] ${n.label}\n${n.text.slice(0, 4500)}`).join('\n\n'),
            },
          ]
          try {
            used = await callOne(list[0], synthMsgs)
            rawReply = used.text
          } catch (e) {
            skipped.push({ label: okOnes[0].label, text: friendlyError(e) })
            used = okOnes[0]
            rawReply = okOnes[0].text
          }
        }
      } else {
        for (const c of list) {
          const prov = providersRef.current.find((x) => x.id === c.p)
          if (!prov) continue
          try {
            used = await callOne(c, llmMsgs)
            rawReply = used.text
            break
          } catch (e) {
            lastErr = e
            skipped.push({ label: modelLabelOf(prov, c.m), text: friendlyError(e) })
          }
        }
      }
      if (!rawReply || !used) {
        appendAssistant(sessionId, {
          id: st.uid(), role: 'assistant', time: Date.now(), error: 'all-failed',
          text: `응답을 받지 못했어요.\n${friendlyError(lastErr)}\n\n설정 › AI 모델 & API 키에서 키나 모델을 확인해 주세요.`,
          notes: skipped.length ? skipped : undefined,
        })
        replied = true
        return
      }

      // [react:😂] 리액션 추출 → 사용자 말풍선에 부착, [mood]·리치 태그는 화면 본문과 음성 대본을 분리
      const { clean, reacts } = extractReacts(rawReply)
      const { display, speech } = splitDisplayAndSpeech(clean)
      const finalText = display || clean
      const msg: ChatMessage = {
        id: st.uid(), role: 'assistant', text: finalText, time: Date.now(),
        modelKey: used.key, modelLabel: used.label,
        purposeKey: purpose, purposeLabel: PURPOSE_LABEL[purpose],
        notes: [...deepNotes, ...skipped].length ? [...deepNotes, ...skipped] : undefined,
        sources,
      }
      appendAssistant(sessionId, msg)
      replied = true
      if (reacts.length) {
        mutateSession(sessionId, (s0) => ({
          ...s0,
          messages: s0.messages.map((m) => m.id === userMsg.id
            ? { ...m, reactions: Array.from(new Set([...(m.reactions || []), ...reacts])).slice(0, 6) }
            : m),
        }))
      }
      markFresh(msg.id)
      // 코드 결과물은 아티팩트 보관함에도 자동 저장
      for (const a of extractArtifactsFromText(finalText)) saveArtifact(a.name, a.source)
      if (settingsRef.current.autoReadReplies && speech) {
        speakText(speech, settingsRef.current, keysRef.current, { messageId: msg.id }).catch(() => undefined)
      }
    } catch (e) {
      if (!replied) {
        appendAssistant(sessionId, {
          id: st.uid(), role: 'assistant', time: Date.now(), error: 'exception',
          text: `응답을 받지 못했어요. 다시 시도해 주세요.\n${friendlyError(e)}`,
        })
      }
    } finally {
      markBusy(sessionId, false)
    }
  }, [appendAssistant, candidates, markBusy, markFresh, mutateSession, saveArtifact, showToast])

  const toggleReaction = useCallback((sessionId: string, msgId: string, emoji: string) => {
    mutateSession(sessionId, (s) => ({
      ...s,
      messages: s.messages.map((m) => {
        if (m.id !== msgId) return m
        const cur = m.reactions || []
        const next = cur.includes(emoji) ? cur.filter((x) => x !== emoji) : [...cur, emoji].slice(-6)
        return { ...m, reactions: next }
      }),
    }))
  }, [mutateSession])

  const speakReply = useCallback((msg: ChatMessage) => {
    const { speech } = splitDisplayAndSpeech(msg.text)
    stopSpeaking()
    speakText(speech, settingsRef.current, keysRef.current, { messageId: msg.id }).catch(() => undefined)
  }, [])

  const stopSpeakingNow = useCallback(() => stopSpeaking(), [])

  // ── Gem ──
  const saveGem = useCallback((g: Gem) => {
    setGems((prev) => (prev.some((x) => x.id === g.id) ? prev.map((x) => (x.id === g.id ? g : x)) : [g, ...prev]))
  }, [])
  const deleteGem = useCallback((id: string) => {
    setGems((prev) => prev.filter((g) => g.id !== id))
    setSettings((prev) => (prev.activeGemId === id ? { ...prev, activeGemId: '' } : prev))
  }, [])

  // ── 화면 ──
  const setScreen = useCallback((s: Screen) => {
    setScreenState(s)
    if (window.matchMedia('(max-width: 860px)').matches) setSidebarOpen(false)
  }, [])

  // ── 자동화 협업실 (1.0.49 — 방별 작업 · 다중 방 동시 진행 · 방 전환해도 백그라운드 유지) ──
  const mutateTeam = useCallback((fn: (prev: TeamSession[]) => TeamSession[]) => {
    const next = fn(teamRef.current)
    teamRef.current = next
    setTeamSessions(next)
  }, [])

  const updateTeam = useCallback((sessionId: string, fn: (s: TeamSession) => TeamSession) => {
    mutateTeam((prev) => prev.map((s) => (s.id === sessionId ? fn(s) : s)))
  }, [mutateTeam])

  const appendTeamMsg = useCallback((sessionId: string, m: Omit<TeamMessage, 'id' | 'time'>) => {
    const full: TeamMessage = { ...m, id: st.uid(), time: Date.now() }
    mutateTeam((prev) => prev.map((s) => (s.id === sessionId ? { ...s, updatedAt: Date.now(), messages: [...s.messages, full] } : s)))
    return full
  }, [mutateTeam])

  const callTeamRole = useCallback(async (modelKey: string, llmMsgs: LlmMessage[]): Promise<{ text: string; label: string }> => {
    const list: { p: string; m: string }[] = []
    const [fp, fm] = splitKey(modelKey)
    if (fp && fm) list.push({ p: fp, m: fm })
    for (const c of candidates('')) {
      if (!list.some((x) => x.p === c.p && x.m === c.m)) list.push(c)
    }
    let lastErr: unknown = null
    for (const c of list) {
      const prov = providersRef.current.find((x) => x.id === c.p)
      if (!prov) continue
      try {
        const text = prov.id === LOCAL_ONDEVICE_ID
          ? await webllmChat(llmMsgs)
          : await callModel(prov, prov.id === 'cloudflare' ? (keysRef.current.cloudflare || '') : (keysRef.current[prov.id] || ''), c.m, llmMsgs)
        return { text, label: modelLabelOf(prov, c.m) }
      } catch (e) {
        lastErr = e
      }
    }
    throw lastErr instanceof Error ? lastErr : new Error('사용할 수 있는 AI 모델이 없어요')
  }, [candidates])

  const teamTranscript = (sessionId: string): string => {
    const s = teamRef.current.find((x) => x.id === sessionId)
    return (s?.messages || [])
      .filter((m) => m.kind !== 'status' && m.kind !== 'error')
      .map((m) => `[${m.from} → ${m.to}] ${m.content}`)
      .join('\n\n')
      .slice(-9000)
  }

  const takeTeamPending = (sid: string) => {
    const q = teamPendingRef.current.get(sid) || []
    teamPendingRef.current.delete(sid)
    return q
  }
  const hasTeamPending = (sid: string) => (teamPendingRef.current.get(sid)?.length || 0) > 0

  const runTeam = useCallback(async (session: TeamSession, roles: TeamRole[], preset: TeamPreset) => {
    const sid = session.id
    const goal = session.goal
    const stopToken = { stop: false }
    teamStopRef.current.set(sid, stopToken)
    markTeamRunning(sid, true)
    const check = () => { if (stopToken.stop) throw new Error('__stopped__') }
    const roleOf = (kind: string) => roles.find((r) => r.kind === kind) || roles[0]
    const planner = roleOf('planner')
    const researcher = roles.find((r) => r.kind === 'researcher')
    const creators = roles.filter((r) => r.kind === 'creator')
    const critic = roles.find((r) => r.kind === 'critic')
    const roleSystem = (r: TeamRole, extra: string) =>
      `너는 NOX Web 자동화 협업실의 '${r.name}' 역할이다. ${r.duty}\n` +
      (r.persona ? `성향·지시: ${r.persona}\n` : '') +
      `팀 목표: ${goal}\n항상 한국어로, 다른 역할에게 바로 넘길 수 있는 실질적인 결과만 쓴다. 같은 팀의 다른 AI들이 이어서 작업한다.\n${extra}`
    const add = (m: Omit<TeamMessage, 'id' | 'time'>) => appendTeamMsg(sid, m)

    const askRole = async (r: TeamRole, instr: string, round: number, msgKind: TeamMessage['kind'], to: string, extraUser = '') => {
      check()
      setTeamRole(sid, r.name)
      const llm: LlmMessage[] = [
        { role: 'system', content: roleSystem(r, instr) },
        { role: 'user', content: `목표: ${goal}\n\n지금까지 협업 내용:\n${teamTranscript(sid) || '(아직 없음)'}${extraUser ? '\n\n' + extraUser : ''}\n\n이제 ${r.name}로서 해야 할 일을 수행해라.` },
      ]
      const { text, label } = await callTeamRole(r.modelKey, llm)
      check()
      const content = stripMoodTags(text)
      add({ from: r.name, fromKind: r.kind, to, content, kind: msgKind, round, modelLabel: label })
      return content
    }

    const runFreeDiscussion = async (round: number, skipName = '') => {
      let idx = 0
      for (const r of roles) {
        idx++
        check()
        if (round === 1 && roles.length > 1 && r.name === skipName) continue
        setTeamRole(sid, r.name)
        const llm: LlmMessage[] = [
          {
            role: 'system',
            content: roleSystem(r, '자유 단톡방 규칙: 정해진 순서가 없다. 지금까지의 대화를 읽고 자기 역할에서 지금 할 말이 있으면 실질적인 발언을, 할 말이 없으면 정확히 [PASS] 만 출력하라. 발언은 간결하게 300자 내외. 필요하면 @다른역할이름 으로 질문할 수 있다.'),
          },
          { role: 'user', content: `목표: ${goal}\n\n지금까지 단톡방 대화:\n${teamTranscript(sid) || '(아직 없음)'}\n\n이제 ${r.name} 차례다. (${idx}/${roles.length})` },
        ]
        try {
          const { text, label } = await callTeamRole(r.modelKey, llm)
          check()
          const cleaned = text.replace(/^\s*\[?\s*PASS\s*\]?\s*$/i, '').trim()
          if (!cleaned) continue
          add({ from: r.name, fromKind: r.kind, to: '전체', content: stripMoodTags(cleaned), kind: 'talk', round, modelLabel: label })
        } catch (e: any) {
          if (e?.message === '__stopped__') throw e
          add({ from: '시스템', fromKind: null, to: '전체', content: `${r.name} 응답 실패: ${friendlyError(e)}`, kind: 'error', round })
        }
      }
    }

    const runFreeFinal = async (host: TeamRole, round: number) => {
      check()
      setTeamRole(sid, host.name)
      const llm: LlmMessage[] = [
        { role: 'system', content: roleSystem(host, '이제 자유 토론을 마무리하고 사용자에게 최종 결과를 정리해 보고하라. 핵심 결론·결과물(필요하면 전체 코드·문서)·다음 단계를 빠짐없이 제시하라.') },
        { role: 'user', content: `목표: ${goal}\n\n지금까지 대화:\n${teamTranscript(sid)}\n\n최종 종합을 작성하라.` },
      ]
      const { text, label } = await callTeamRole(host.modelKey, llm)
      check()
      add({ from: host.name, fromKind: host.kind, to: '사용자', content: stripMoodTags(text), kind: 'final', round, modelLabel: label })
    }

    try {
      add({
        from: planner.name, fromKind: planner.kind, to: '전체',
        content: `역할 배정\n${roles.map((r) => `• ${r.name} (${ROLE_KIND_LABEL[r.kind]})${r.persona ? ` — ${r.persona.slice(0, 80)}` : ` — ${r.duty}`}`).join('\n')}\n\n모델 배정\n${roles.map((r) => `• ${r.name}: ${labelForKey(r.modelKey)}`).join('\n')}`,
        kind: 'plan', round: 0, modelLabel: labelForKey(planner.modelKey),
      })

      if (preset.id === 'free') {
        const host = planner
        add({
          from: host.name, fromKind: host.kind, to: '전체',
          content: `오늘 목표는 '${goal}' 입니다. 참여자는 ${roles.map((r) => r.name).join(', ')} — 정해진 순서 없이 사람들이 모인 단톡방처럼, 자기 역할에서 할 말이 있거나 도움이 필요할 때 자유롭게 끼어들어 주세요. 필요하면 @이름 으로 특정 역할을 부를 수 있고, 할 말이 없으면 [PASS] 로 넘어가면 됩니다.`,
          kind: 'directive', round: 0, modelLabel: labelForKey(host.modelKey),
        })
        await runFreeDiscussion(1, host.name)
        await runFreeFinal(host, 1)
        let tail = 0
        while (hasTeamPending(sid) && tail < 2) {
          tail++
          takeTeamPending(sid)
          await runFreeDiscussion(1 + tail)
          await runFreeFinal(host, 1 + tail)
        }
        if (!stopToken.stop) updateTeam(sid, (s) => ({ ...s, status: 'done' }))
        return
      }

      // 1) 기획
      await askRole(planner, '목표를 분석해 3~5단계 실행 계획을 세우고, 각 역할이 무엇을 만들지 구체적으로 적어라. (500자 내외)', 1, 'plan', '전체')
      // 2) 조사
      if (researcher) {
        await askRole(researcher, '목표에 필요한 핵심 사실·수치·사례·비교를 조사원 관점에서 정리해 작성자에게 넘겨라. 출처가 불확실한 내용은 "확인 필요"로 표시하고, 지어내지 마라. 표·목록으로 구조화해라.', 2, 'draft', creators[0]?.name || planner.name)
      }
      // 3) 작성/개발 (역할이 여럿이면 설계 → 구현 순)
      for (let i = 0; i < creators.length; i++) {
        const c = creators[i]
        const instr = creators.length > 1 && i === 0
          ? '기능 목록·화면 구조·데이터 흐름을 간결한 설계로 정리해 다음 작성자에게 넘겨라.'
          : '기획과 조사 내용을 바탕으로 목표에 맞는 완성 결과물을 작성해 검증 비평가에게 넘겨라. 요청이 코드/앱이면 실행되는 전체 코드를 ```언어 펜스 하나에 담아라. 빠짐없이 충실하게 써라.'
        await askRole(c, instr, 3, 'draft', critic?.name || planner.name)
      }
      // 4) 비평
      if (critic) {
        await askRole(critic, '결과물의 사실 오류·빠진 내용·논리·문체·실행 오류를 구체적으로 검토해 고칠 점을 번호 목록으로 지적하라. 칭찬은 짧게, 개선점 위주로.', 4, 'critic', creators[creators.length - 1]?.name || planner.name)
      }
      // 5) 수정
      const leadCreator = creators[creators.length - 1]
      if (leadCreator) {
        await askRole(leadCreator, '비평가의 지적을 모두 반영해 결과물을 최종본으로 고쳐 완성해라. 최종본 전체를 빠짐없이 다시 출력해라.', 5, 'revision', '전체')
      }
      // 6) 기획자 마무리
      await askRole(planner, '팀 작업 전체를 3~5줄로 요약해 사용자에게 최종 보고하라. 핵심 결과와 한계·다음 단계만 간결하게.', 6, 'final', '사용자')

      // 최종 호출 도중에 사용자 지시가 들어왔으면 한 번 더 반영
      let tail = 0
      while (hasTeamPending(sid) && tail < 2) {
        tail++
        takeTeamPending(sid)
        if (leadCreator) {
          await askRole(leadCreator, '사용자가 협업 도중 보낸 피드백을 모두 반영해 결과물을 수정하라. 수정된 전체 결과물을 다시 출력해라.', 6 + tail, 'revision', '전체')
        }
        await askRole(planner, '사용자 피드백 반영 후 최종 결과를 다시 간결하게 보고하라.', 6 + tail, 'final', '사용자')
      }
      if (!stopToken.stop) updateTeam(sid, (s) => ({ ...s, status: 'done' }))
    } catch (e: any) {
      if (e?.message === '__stopped__' || stopToken.stop) {
        add({ from: '시스템', fromKind: null, to: '전체', content: '⏹ 사용자가 중지를 눌러 협업을 멈췄어요.', kind: 'status', round: 9 })
        updateTeam(sid, (s) => ({ ...s, status: 'stopped' }))
      } else {
        add({ from: '시스템', fromKind: null, to: '전체', content: `협업 중 오류: ${friendlyError(e)}`, kind: 'error', round: 9 })
        updateTeam(sid, (s) => ({ ...s, status: 'error' }))
      }
    } finally {
      teamStopRef.current.delete(sid)
      markTeamRunning(sid, false)
      setTeamRole(sid, '')
    }
  }, [appendTeamMsg, callTeamRole, labelForKey, markTeamRunning, setTeamRole, updateTeam])

  const startTeam = useCallback(async (goalRaw: string, presetId: string, customRoles?: TeamRole[]): Promise<string | null> => {
    const goal = goalRaw.trim()
    if (!goal) return null
    const cands = candidates('')
    const preset = TEAM_PRESETS.find((p) => p.id === presetId) || TEAM_PRESETS[0]
    const now = Date.now()
    let baseRoles: TeamRole[]
    if (presetId === 'free') {
      const source = customRoles && customRoles.length ? customRoles : (settingsRef.current.freeTeamRoles || [])
      baseRoles = normalizeFreeRoles(source).slice(0, MAX_FREE_ROLES) as TeamRole[]
    } else {
      baseRoles = rolesForPreset(presetId).map((r, i) => ({ ...r, id: `${r.id}-${i}`, modelKey: '' }))
    }
    const purposeForPreset: PromptPurpose = presetId === 'build' ? 'coding' : presetId === 'writing' ? 'writing' : presetId === 'research' ? 'research' : 'chat'
    const ranked = rankForPurpose(cands, purposeForPreset)
    const roles: TeamRole[] = baseRoles.map((r, i) => {
      if (r.modelKey) return { ...r }
      const c = ranked.length ? ranked[i % ranked.length] : null
      return { ...r, modelKey: c ? joinKey(c.p, c.m) : '' }
    })
    const session: TeamSession = {
      id: st.uid(), goal, presetId, roles, customRoles: presetId === 'free' ? roles : undefined,
      messages: [], status: 'running', createdAt: now, updatedAt: now,
    }
    mutateTeam((prev) => [session, ...prev].slice(0, 30))
    setTeamActiveRoomId(session.id)
    if (cands.length === 0) {
      appendTeamMsg(session.id, { from: '시스템', fromKind: null, to: '전체', content: '사용할 수 있는 AI 모델이 없어요. 설정 › AI 모델 & API 키에서 키를 넣어 주세요.', kind: 'status', round: 0 })
      updateTeam(session.id, (s) => ({ ...s, status: 'error' }))
      return session.id
    }
    // 백그라운드로 실행 — 다른 방으로 전환하거나 새 팀을 동시에 돌려도 계속 진행된다
    void runTeam(session, roles, preset)
    return session.id
  }, [appendTeamMsg, candidates, mutateTeam, runTeam, updateTeam])

  const stopTeam = useCallback((sessionId?: string) => {
    if (sessionId) {
      teamStopRef.current.get(sessionId)!.stop = true
      return
    }
    teamStopRef.current.forEach((t) => { t.stop = true })
  }, [])

  const runTeamFollowUp = useCallback(async (sessionId: string) => {
    const cur = teamRef.current.find((x) => x.id === sessionId)
    if (!cur) return
    if (teamRunningIdsRef.current.has(sessionId)) return
    const roles = cur.roles
    const goal = cur.goal
    const stopToken = { stop: false }
    teamStopRef.current.set(sessionId, stopToken)
    markTeamRunning(sessionId, true)
    const check = () => { if (stopToken.stop) throw new Error('__stopped__') }
    const roleSystem = (r: TeamRole, extra: string) =>
      `너는 NOX Web 자동화 협업실의 '${r.name}' 역할이다. ${r.duty}\n` +
      (r.persona ? `성향·지시: ${r.persona}\n` : '') +
      `팀 목표: ${goal}\n항상 한국어로, 다른 역할에게 바로 넘길 수 있는 실질적인 결과만 쓴다.\n${extra}`
    const add = (m: Omit<TeamMessage, 'id' | 'time'>) => appendTeamMsg(sessionId, m)
    const round = Math.max(90, (cur.messages.reduce((mx, m) => Math.max(mx, m.round < 90 ? m.round : 0), 0) || 0) + 1)
    try {
      takeTeamPending(sessionId)
      if (cur.presetId === 'free') {
        const host = roles.find((r) => r.kind === 'planner') || roles[0]
        for (const r of roles) {
          check()
          setTeamRole(sessionId, r.name)
          const llm: LlmMessage[] = [
            { role: 'system', content: roleSystem(r, '자유 단톡방 규칙: 사용자가 방금 끼어들었다. 지금까지 대화를 읽고 자기 역할에서 할 말이 있으면 실질적으로 발언하고, 없으면 정확히 [PASS] 만 출력하라.') },
            { role: 'user', content: `목표: ${goal}\n\n지금까지 단톡방 대화:\n${teamTranscript(sessionId)}\n\n이제 ${r.name} 차례다.` },
          ]
          try {
            const { text, label } = await callTeamRole(r.modelKey, llm)
            check()
            const cleaned = text.replace(/^\s*\[?\s*PASS\s*\]?\s*$/i, '').trim()
            if (cleaned) add({ from: r.name, fromKind: r.kind, to: '전체', content: stripMoodTags(cleaned), kind: 'talk', round, modelLabel: label })
          } catch (e: any) {
            if (e?.message === '__stopped__') throw e
          }
        }
        check()
        setTeamRole(sessionId, host.name)
        const fin: LlmMessage[] = [
          { role: 'system', content: roleSystem(host, '사용자 피드백을 반영해 최종 결과를 정리해 보고하라.') },
          { role: 'user', content: `목표: ${goal}\n\n지금까지 대화:\n${teamTranscript(sessionId)}\n\n최종 종합을 작성하라.` },
        ]
        const { text, label } = await callTeamRole(host.modelKey, fin)
        check()
        add({ from: host.name, fromKind: host.kind, to: '사용자', content: stripMoodTags(text), kind: 'final', round, modelLabel: label })
      } else {
        const planner = roles.find((r) => r.kind === 'planner') || roles[0]
        const creator = [...roles].reverse().find((r) => r.kind === 'creator') || planner
        check()
        setTeamRole(sessionId, creator.name)
        const t1 = await callTeamRole(creator.modelKey, [
          { role: 'system', content: roleSystem(creator, '사용자가 협업 도중 피드백을 보냈다. 피드백을 반영해 결과물을 수정하거나 다음 작업을 구체적으로 수행하라. 필요하면 수정된 결과물 전체를 포함하라.') },
          { role: 'user', content: `목표: ${goal}\n\n지금까지 협업 내용:\n${teamTranscript(sessionId)}\n\n사용자 피드백에 맞춰 작업하라.` },
        ])
        check()
        add({ from: creator.name, fromKind: creator.kind, to: planner.name, content: stripMoodTags(t1.text), kind: 'revision', round, modelLabel: t1.label })
        if (creator.id !== planner.id) {
          check()
          setTeamRole(sessionId, planner.name)
          const t2 = await callTeamRole(planner.modelKey, [
            { role: 'system', content: roleSystem(planner, '수정 결과를 사용자에게 최종 보고하라. 핵심 변화와 결과를 간결하게 정리하라.') },
            { role: 'user', content: `목표: ${goal}\n\n지금까지 협업 내용:\n${teamTranscript(sessionId)}\n\n최종 보고를 작성하라.` },
          ])
          check()
          add({ from: planner.name, fromKind: planner.kind, to: '사용자', content: stripMoodTags(t2.text), kind: 'final', round, modelLabel: t2.label })
        }
      }
      if (!stopToken.stop) updateTeam(sessionId, (s) => ({ ...s, status: 'done' }))
    } catch (e: any) {
      if (e?.message === '__stopped__' || stopToken.stop) {
        add({ from: '시스템', fromKind: null, to: '전체', content: '⏹ 사용자가 중지를 눌러 협업을 멈췄어요.', kind: 'status', round: 99 })
        updateTeam(sessionId, (s) => ({ ...s, status: 'stopped' }))
      } else {
        add({ from: '시스템', fromKind: null, to: '전체', content: `오류: ${friendlyError(e)}`, kind: 'error', round: 99 })
        updateTeam(sessionId, (s) => ({ ...s, status: 'error' }))
      }
    } finally {
      teamStopRef.current.delete(sessionId)
      markTeamRunning(sessionId, false)
      setTeamRole(sessionId, '')
    }
  }, [appendTeamMsg, callTeamRole, markTeamRunning, setTeamRole, updateTeam])

  const teamInput = useCallback(async (sessionId: string, raw: string, replyTo?: { sender: string; text: string }) => {
    const text = raw.trim()
    if (!text) return
    const s = teamRef.current.find((x) => x.id === sessionId)
    if (!s) return
    appendTeamMsg(sessionId, {
      from: '나', fromKind: null, to: '전체', content: text, kind: 'user', round: 99,
      replyToSender: replyTo?.sender || '', replyToText: replyTo?.text || '',
    })
    const q = teamPendingRef.current.get(sessionId) || []
    q.push({ text, replyTo })
    teamPendingRef.current.set(sessionId, q)
    if (teamRunningIdsRef.current.has(sessionId)) return
    // 1.0.49 — 실행 중이 아닌 방에는 곧바로 후속 작업 시작 (await 하지 않아 UI·다른 방을 막지 않는다)
    void runTeamFollowUp(sessionId)
  }, [appendTeamMsg, runTeamFollowUp])

  const toggleTeamReaction = useCallback((sessionId: string, msgId: string, emoji: string) => {
    updateTeam(sessionId, (s) => ({
      ...s,
      messages: s.messages.map((m) => {
        if (m.id !== msgId) return m
        const cur = m.reactions || []
        const next = cur.includes(emoji) ? cur.filter((x) => x !== emoji) : [...cur, emoji].slice(-6)
        return { ...m, reactions: next }
      }),
    }))
  }, [updateTeam])

  const deleteTeamSession = useCallback((id: string) => {
    const token = teamStopRef.current.get(id)
    if (token) token.stop = true
    mutateTeam((prev) => prev.filter((s) => s.id !== id))
    setTeamActiveRoomId((cur) => (cur === id ? null : cur))
  }, [mutateTeam])

  const setRoleModel = useCallback((sessionId: string, roleId: string, modelKey: string) => {
    updateTeam(sessionId, (s) => ({
      ...s,
      roles: s.roles.map((r) => (r.id === roleId ? { ...r, modelKey } : r)),
      customRoles: s.customRoles ? s.customRoles.map((r) => (r.id === roleId ? { ...r, modelKey } : r)) : undefined,
    }))
  }, [updateTeam])

  const selectTeamRoom = useCallback((id: string | null) => setTeamActiveRoomId(id), [])

  // ── 아티팩트 뷰어 → AI 즉시 수정 ──
  const pickTargetSession = useCallback((): string => {
    const active = sessionsRef.current.find((x) => x.id === activeIdRef.current)
    if (active && !busySessionsRef.current.has(active.id)) return active.id
    const free = sessionsRef.current.find((x) => !busySessionsRef.current.has(x.id) && x.messages.length === 0)
    if (free) {
      activeIdRef.current = free.id
      setActiveId(free.id)
      setScreenState('chat')
      return free.id
    }
    const ns = st.newChatSession()
    mutateSessions((prev) => [ns, ...prev])
    activeIdRef.current = ns.id
    setActiveId(ns.id)
    setScreenState('chat')
    return ns.id
  }, [mutateSessions])

  const fixArtifactWithAi = useCallback((name: string, source: string, errorMsg?: string) => {
    const lang = codeExtension('', source)
    const fence = lang === 'txt' ? '' : lang
    const prompt = errorMsg
      ? `아래 아티팩트에서 오류가 발생했어. 원인을 찾아 고치고, 같은 오류가 다시 나지 않도록 전체 코드를 완성해서 다시 줘.\n\n파일명: ${name}\n오류 메시지: ${errorMsg}\n\n\`\`\`${fence}\n${source}\n\`\`\``
      : `아래 아티팩트를 점검해 실행 오류를 고치고 전체 코드를 완성해서 다시 줘.\n\n파일명: ${name}\n\n\`\`\`${fence}\n${source}\n\`\`\``
    const sid = pickTargetSession()
    void sendMessage(sid, prompt, undefined, { purposeOverride: 'coding', abilities: ['coding'], fromArtifact: true })
  }, [pickTargetSession, sendMessage])

  const submitArtifactEdit = useCallback((name: string, source: string, instruction: string) => {
    const ins = instruction.trim()
    if (!ins) return
    const lang = codeExtension('', source)
    const fence = lang === 'txt' ? '' : lang
    const prompt = `아래 아티팩트를 아래 지시대로 수정해 전체 코드를 다시 완성해 줘. 수정한 전체 코드를 코드 블록 하나에 빠짐없이 담아라.\n\n파일명: ${name}\n수정 지시: ${ins}\n\n\`\`\`${fence}\n${source}\n\`\`\``
    const sid = pickTargetSession()
    void sendMessage(sid, prompt, undefined, { purposeOverride: 'coding', abilities: ['coding'], fromArtifact: true })
  }, [pickTargetSession, sendMessage])

  // ── 이미지 스튜디오 ──
  const generateStudioImage = useCallback(async (promptRaw: string, ratio: string) => {
    const prompt = promptRaw.trim()
    if (!prompt || imageBusyRef.current) return
    const userItem: ImageStudioItem = { id: st.uid(), role: 'user', text: prompt, time: Date.now() }
    setImages((prev) => [...prev, userItem].slice(-60))
    setImageBusy(true)
    imageBusyRef.current = true
    try {
      const res = await generateImage(prompt, ratio, settingsRef.current, keysRef.current)
      const item: ImageStudioItem = { id: st.uid(), role: 'assistant', text: prompt, image: res.url, engine: res.engine, ratio, time: Date.now() }
      setImages((prev) => [...prev, item].slice(-60))
    } catch (e: any) {
      const errItem: ImageStudioItem = { id: st.uid(), role: 'assistant', text: `이미지를 만들지 못했어요.\n${e?.message || e}`, time: Date.now() }
      setImages((prev) => [...prev, errItem].slice(-60))
    } finally {
      imageBusyRef.current = false
      setImageBusy(false)
    }
  }, [])

  const clearImages = useCallback(() => setImages([]), [])

  const value: StoreValue = {
    settings, updateSettings, keys, setKey, providers, providerById, hasKeyFor, keyFor, labelForKey, candidates, refreshModels,
    pcStatus, testPc, savePc,
    webModel, webgpuOk, loadOnDevice, unloadOnDevice,
    sessions, activeId, activeSession: sessions.find((s) => s.id === activeId), selectSession, newChat, deleteSession,
    updateDraft, setSessionGem, sendMessage, busySessions, freshIds, clearFresh, toggleReaction,
    artifacts, saveArtifact, deleteArtifact, viewer, openViewer, closeViewer, fixArtifactWithAi, submitArtifactEdit,
    gems, saveGem, deleteGem,
    teamSessions, teamRunningIds, teamCurrentRoles, teamActiveRoomId, selectTeamRoom,
    startTeam, stopTeam, teamInput, toggleTeamReaction, deleteTeamSession, setRoleModel,
    images, imageBusy, generateStudioImage, clearImages,
    screen, setScreen, sidebarOpen, setSidebarOpen, isMobile, online, toast, showToast, speakReply, stopSpeakingNow,
  }

  return <Ctx.Provider value={value}>{children}</Ctx.Provider>
}

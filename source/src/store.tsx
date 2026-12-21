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
import { buildSystemPrompt } from './lib/prompt'
import { extractArtifactsFromText, safeArtifactName } from './lib/artifacts'
import { generateImage } from './lib/image'
import { splitDisplayAndSpeech, speakText, stopSpeaking } from './lib/tts'
import { TEAM_PRESETS, rolesForPreset, type TeamPreset } from './lib/team'

export type Screen = 'chat' | 'search' | 'automation' | 'image' | 'artifacts' | 'models' | 'agents' | 'voice'

export interface ViewerRequest {
  name: string
  source: string
  startTab: 'preview' | 'code'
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
  sendMessage: (sessionId: string, text: string, images?: string[]) => Promise<void>
  busySession: string | null
  freshIds: Set<string>
  clearFresh: (id: string) => void
  // 아티팩트
  artifacts: ArtifactItem[]
  saveArtifact: (name: string, source: string) => string
  deleteArtifact: (id: string) => void
  viewer: ViewerRequest | null
  openViewer: (name: string, source: string, startTab?: 'preview' | 'code') => void
  closeViewer: () => void
  // Gem
  gems: Gem[]
  saveGem: (g: Gem) => void
  deleteGem: (id: string) => void
  // 자동화 팀
  teamSessions: TeamSession[]
  teamRunningId: string | null
  teamCurrentRole: string
  startTeam: (goal: string, presetId: string) => Promise<void>
  stopTeam: () => void
  teamInput: (sessionId: string, text: string) => Promise<void>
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
  // 'Qwen2.5-1.5B-Instruct-q4f16_1-MLC' → 'Qwen2.5 1.5B'
  return id.split('-').slice(0, 2).join(' ').replace('Instruct', '').trim() || id
}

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
  const [images, setImages] = useState<ImageStudioItem[]>(() => st.loadImages())
  const [screen, setScreenState] = useState<Screen>('chat')
  const [isMobile, setIsMobile] = useState<boolean>(() => (typeof window !== 'undefined' ? window.matchMedia('(max-width: 860px)').matches : false))
  const [sidebarOpen, setSidebarOpen] = useState<boolean>(() => (typeof window !== 'undefined' ? !window.matchMedia('(max-width: 860px)').matches : true))
  const [online, setOnline] = useState<boolean>(() => (typeof navigator !== 'undefined' ? navigator.onLine : true))
  const [busySession, setBusySession] = useState<string | null>(null)
  const [freshIds, setFreshIds] = useState<Set<string>>(new Set())
  const [viewer, setViewer] = useState<ViewerRequest | null>(null)
  const [webModel, setWebModel] = useState<WebModelState>({ loaded: '', loading: '', progress: null, error: '' })
  const [pcStatus, setPcStatus] = useState({ preset: '', ok: false, message: '', models: [] as string[], loading: false })
  const [teamRunningId, setTeamRunningId] = useState<string | null>(null)
  const [teamCurrentRole, setTeamCurrentRole] = useState('')
  const [imageBusy, setImageBusy] = useState(false)
  const [toast, setToast] = useState('')

  // ── 최신 값을 async 함수에서 읽기 위한 ref ──
  const settingsRef = useRef(settings); settingsRef.current = settings
  const keysRef = useRef(keys); keysRef.current = keys
  const sessionsRef = useRef(sessions); sessionsRef.current = sessions
  const gemsRef = useRef(gems); gemsRef.current = gems
  const teamRef = useRef(teamSessions); teamRef.current = teamSessions
  const webModelRef = useRef(webModel); webModelRef.current = webModel
  const teamStopRef = useRef<{ stop: boolean } | null>(null)
  const busySessionRef = useRef<string | null>(null)
  const pcTestedRef = useRef<{ preset: string; models: string[] } | null>(null)
  const imageBusyRef = useRef(false)

  // ── 저장 (localStorage) ──
  useEffect(() => { st.saveJSON(st.LS.settings, settings) }, [settings])
  useEffect(() => { st.saveJSON(st.LS.keys, keys) }, [keys])
  useEffect(() => {
    // 아주 긴 이미지 URL 이 localStorage 한도를 넘지 않도록 최근 200개 메시지 세션만 저장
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
    // Gem 전용 모델이 지정돼 있으면 그것만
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
      showToast('이미 이 모델이 로드되어 있어요')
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

  // ── 세션 ──
  const mutateSession = useCallback((id: string, fn: (s: ChatSession) => ChatSession) => {
    setSessions((prev) => prev.map((s) => (s.id === id ? fn(s) : s)))
  }, [])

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
    const cur = sessionsRef.current.find((s) => s.id === activeId)
    if (cur && cur.messages.length === 0 && !gemId) {
      setScreenState('chat')
      if (window.matchMedia('(max-width: 860px)').matches) setSidebarOpen(false)
      return
    }
    const s = st.newChatSession(gemId)
    setSessions((prev) => [s, ...prev])
    setActiveId(s.id)
    setScreenState('chat')
    if (window.matchMedia('(max-width: 860px)').matches) setSidebarOpen(false)
  }, [activeId])

  const deleteSession = useCallback((id: string) => {
    setSessions((prev) => {
      const next = prev.filter((s) => s.id !== id)
      if (next.length === 0) {
        const ns = st.newChatSession()
        setActiveId(ns.id)
        return [ns]
      }
      if (id === activeId) setActiveId(next[0].id)
      return next
    })
  }, [activeId])

  const updateDraft = useCallback((sessionId: string, text: string) => {
    setSessions((prev) => prev.map((s) => (s.id === sessionId ? { ...s, draft: text } : s)))
  }, [])

  const setSessionGem = useCallback((sessionId: string, gemId: string) => {
    setSessions((prev) => prev.map((s) => (s.id === sessionId ? { ...s, gemId: gemId || undefined } : s)))
  }, [])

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

  const sendMessage = useCallback(async (sessionId: string, rawText: string, images?: string[]) => {
    const text = rawText.trim()
    if (!text) return
    if (busySessionRef.current) {
      showToast('아직 답변을 만들고 있어요')
      return
    }
    const userMsg: ChatMessage = { id: st.uid(), role: 'user', text, time: Date.now(), images }
    setSessions((prev) =>
      prev.map((s) => {
        if (s.id !== sessionId) return s
        const first = s.messages.length === 0
        return {
          ...s,
          title: first ? makeTitle(text) : s.title,
          updatedAt: Date.now(),
          draft: '',
          messages: [...s.messages, userMsg],
        }
      }),
    )
    // sessionsRef 는 다음 렌더에 갱신되므로 지금 세션의 히스토리를 직접 계산한다
    const curSession = sessionsRef.current.find((s) => s.id === sessionId)
    const history: LlmMessage[] = [
      ...(curSession?.messages || []).slice(-24).map((m) => ({ role: m.role as 'user' | 'assistant', content: m.text, images: m.images })),
      { role: 'user' as const, content: text, images },
    ]
    setBusySession(sessionId)
    busySessionRef.current = sessionId
    try {
      const s = settingsRef.current
      // 이미지 만들기 모드: 대화형으로 이미지를 바로 생성한다
      if (s.imageMode) {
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
        return
      }
      const gemId = curSession?.gemId || s.activeGemId || ''
      const gem = gemsRef.current.find((g) => g.id === gemId) || null
      const modeExtra: string[] = []
      if (s.writingMode) modeExtra.push('# 글쓰기 모드\n독후감·에세이·보고서·기사·대본·메일 등은 반드시 `{boxstart:제목}` ... `{boxend}` 안에 완성된 글로 쓴다. 요청한 분량과 구조를 끝까지 채운다.')
      if (s.codingMode) modeExtra.push('# 코딩 모드\n요구사항 → 설계 → 코드 → 자체 검수 순서로 완전히 실행되는 전체 코드를 하나의 코드 펜스에 담는다. 생략·TODO 금지.')
      if (s.learningMode) modeExtra.push('# 학습 모드 (Guided Learning)\n정답을 바로 주지 말고 2~3단계 로드맵과 유도 질문 1개로 시작한다. 막히면 1단계(방향) → 2단계(식·개념) 힌트. 맞히면 칭찬하고 미니 퀴즈나 확인 문제로 점검한다.')
      const sys = buildSystemPrompt({ agentName: s.agentName, gem, personality: s.personality, extra: modeExtra.join('\n\n') })
      const llmMsgs: LlmMessage[] = [{ role: 'system', content: sys }, ...history]
      const list = candidates(gemId)
      if (list.length === 0) {
        const offline = typeof navigator !== 'undefined' && !navigator.onLine
        appendAssistant(sessionId, {
          id: st.uid(), role: 'assistant', time: Date.now(), error: 'no-model',
          text: offline
            ? '지금 오프라인 상태예요. 인터넷에 연결하거나, 설정 → AI 모델 & API 키에서 온디바이스 로컬 AI(또는 PC 로컬 AI)를 준비해 주세요.'
            : 'API 키를 넣은 모델이 없어요. 사이드바 › AI 모델 & API 키에서 Gemini·OpenRouter 같은 제공업체의 키를 넣거나, PC 로컬 AI(Ollama/LM Studio)를 연결해 주세요.',
        })
        return
      }
      const skipped: { label: string; text: string }[] = []
      let lastErr: unknown = null
      for (const c of list) {
        const prov = providersRef.current.find((x) => x.id === c.p)
        if (!prov) continue
        const label = modelLabelOf(prov, c.m) + (prov.id === LOCAL_ONDEVICE_ID ? ' (온디바이스)' : '')
        try {
          const reply = prov.id === LOCAL_ONDEVICE_ID
            ? await webllmChat(llmMsgs)
            : await callModel(prov, prov.id === 'cloudflare' ? (keysRef.current.cloudflare || '') : (keysRef.current[prov.id] || ''), c.m, llmMsgs)
          const { display, speech } = splitDisplayAndSpeech(reply)
          const finalText = display || reply
          const msg: ChatMessage = {
            id: st.uid(), role: 'assistant', text: finalText, time: Date.now(),
            modelKey: joinKey(c.p, c.m), modelLabel: label,
            notes: skipped.length ? skipped : undefined,
          }
          appendAssistant(sessionId, msg)
          markFresh(msg.id)
          // 코드 결과물은 아티팩트 보관함에도 자동 저장
          for (const a of extractArtifactsFromText(finalText)) saveArtifact(a.name, a.source)
          if (settingsRef.current.autoReadReplies) speakText(speech, settingsRef.current, keysRef.current)
          return
        } catch (e) {
          lastErr = e
          skipped.push({ label, text: friendlyError(e) })
        }
      }
      appendAssistant(sessionId, {
        id: st.uid(), role: 'assistant', time: Date.now(), error: 'all-failed',
        text: `응답을 받지 못했어요.\n${friendlyError(lastErr)}\n\n설정 › AI 모델 & API 키에서 키나 모델을 확인해 주세요.`,
        notes: skipped.length ? skipped : undefined,
      })
    } finally {
      busySessionRef.current = null
      setBusySession(null)
    }
  }, [candidates, markFresh, saveArtifact, showToast])

  const appendAssistant = useCallback((sessionId: string, msg: ChatMessage) => {
    setSessions((prev) =>
      prev.map((s) => (s.id === sessionId ? { ...s, updatedAt: Date.now(), messages: [...s.messages, msg] } : s)),
    )
  }, [])

  const speakReply = useCallback((msg: ChatMessage) => {
    const { speech } = splitDisplayAndSpeech(msg.text)
    stopSpeaking()
    speakText(speech, settingsRef.current, keysRef.current).catch(() => undefined)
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

  // ── 자동화 협업실 ──
  const setScreen = useCallback((s: Screen) => {
    setScreenState(s)
    if (window.matchMedia('(max-width: 860px)').matches) setSidebarOpen(false)
  }, [])

  const appendTeamMsg = useCallback((sessionId: string, msg: TeamMessage) => {
    setTeamSessions((prev) => prev.map((s) => (s.id === sessionId ? { ...s, updatedAt: Date.now(), messages: [...s.messages, msg] } : s)))
  }, [])

  const updateTeam = useCallback((sessionId: string, fn: (s: TeamSession) => TeamSession) => {
    setTeamSessions((prev) => prev.map((s) => (s.id === sessionId ? fn(s) : s)))
  }, [])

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

  const startTeam = useCallback(async (goalRaw: string, presetId: string) => {
    const goal = goalRaw.trim()
    if (!goal || teamRunningId) return
    const cands = candidates('')
    const preset = TEAM_PRESETS.find((p) => p.id === presetId) || TEAM_PRESETS[0]
    const now = Date.now()
    const roles: TeamRole[] = rolesForPreset(presetId).map((r, i) => {
      const c = cands.length ? cands[i % cands.length] : null
      return { ...r, modelKey: c ? joinKey(c.p, c.m) : '' }
    })
    const session: TeamSession = {
      id: st.uid(), goal, presetId, roles, messages: [], status: 'running', createdAt: now, updatedAt: now,
    }
    setTeamSessions((prev) => [session, ...prev].slice(0, 30))
    if (cands.length === 0) {
      appendTeamMsg(session.id, { id: st.uid(), from: '시스템', to: '전체', content: '사용할 수 있는 AI 모델이 없어요. 설정 › AI 모델 & API 키에서 키를 넣어 주세요.', kind: 'status', round: 0, time: Date.now() })
      updateTeam(session.id, (s) => ({ ...s, status: 'error' }))
      return
    }
    const stopToken = { stop: false }
    teamStopRef.current = stopToken
    setTeamRunningId(session.id)
    const add = (m: Omit<TeamMessage, 'id' | 'time' | 'round'>, round: number) =>
      appendTeamMsg(session.id, { ...m, id: st.uid(), time: Date.now(), round })

    const roleOf = (kind: string) => roles.find((r) => r.kind === kind) || roles[0]
    const planner = roleOf('planner')
    const researcher = roleOf('researcher')
    const creator = roleOf('creator')
    const critic = roleOf('critic')
    const transcript = () => {
      const s = teamRef.current.find((x) => x.id === session.id)
      return (s?.messages || []).filter((m) => m.kind !== 'status').map((m) => `[${m.from} → ${m.to}] ${m.content}`).join('\n\n').slice(-9000)
    }
    const roleSystem = (r: TeamRole, extra: string) =>
      `너는 NOX Web 자동화 협업실의 '${r.name}' 역할이다. ${r.duty}\n팀 목표: ${goal}\n항상 한국어로, 다른 역할에게 바로 넘길 수 있는 실질적인 결과만 쓴다. 같은 팀의 다른 AI들이 이어서 작업한다.\n${extra}`

    const runStep = async (r: TeamRole, kind: TeamRole['kind'], to: string, msgKind: TeamMessage['kind'], instr: string, round: number) => {
      if (stopToken.stop) throw new Error('__stopped__')
      setTeamCurrentRole(r.name)
      add({ from: '시스템', to: r.name, content: `${r.name} 작업 중…`, kind: 'status', fromKind: null }, round)
      const llm: LlmMessage[] = [
        { role: 'system', content: roleSystem(r, instr) },
        { role: 'user', content: `목표: ${goal}\n\n지금까지 협업 내용:\n${transcript() || '(아직 없음)'}\n\n이제 ${r.name}로서 해야 할 일을 수행해라.` },
      ]
      const { text, label } = await callTeamRole(r.modelKey, llm)
      add({ from: r.name, fromKind: r.kind, to, content: text, kind: msgKind, modelLabel: label }, round)
      return text
    }

    try {
      add({ from: '시스템', to: '전체', content: `팀 구성 완료 · ${preset.label} — ${roles.map((r) => r.name).join(' · ')}`, kind: 'status', fromKind: null }, 0)
      add({ from: planner.name, fromKind: 'planner', to: '전체', content: `역할 배정\n${roles.map((r) => `• ${r.name} (${r.duty})`).join('\n')}\n\n모델 배정\n${roles.map((r) => `• ${r.name}: ${labelForKey(r.modelKey)}`).join('\n')}`, kind: 'plan', modelLabel: labelForKey(planner.modelKey) }, 0)

      // 1) 기획
      await runStep(planner, 'planner', '전체', 'plan', '목표를 분석해 3~5단계 실행 계획을 세우고, 각 역할이 무엇을 만들지 구체적으로 적어라. (500자 내외)', 1)
      if (stopToken.stop) throw new Error('__stopped__')
      // 2) 조사
      await runStep(researcher, 'researcher', creator.name, 'draft', '목표에 필요한 핵심 사실·수치·사례·비교를 조사원 관점에서 정리해 작성자에게 넘겨라. 출처가 불확실한 내용은 "확인 필요"로 표시하고, 지어내지 마라. 표·목록으로 구조화해라.', 2)
      if (stopToken.stop) throw new Error('__stopped__')
      // 3) 작성
      await runStep(creator, 'creator', critic.name, 'draft', '기획과 조사 내용을 바탕으로 목표에 맞는 완성 결과물을 작성해 검증 비평가에게 넘겨라. 요청이 코드/앱이면 실행되는 전체 코드를 ```언어 펜스 하나에 담아라. 빠짐없이 충실하게 써라.', 3)
      if (stopToken.stop) throw new Error('__stopped__')
      // 4) 비평
      await runStep(critic, 'critic', creator.name, 'critic', '결과물의 사실 오류·빠진 내용·논리·문체·실행 오류를 구체적으로 검토해 고칠 점을 번호 목록으로 지적하라. 칭찬은 짧게, 개선점 위주로.', 4)
      if (stopToken.stop) throw new Error('__stopped__')
      // 5) 수정
      await runStep(creator, 'creator', '전체', 'revision', '비평가의 지적을 모두 반영해 결과물을 최종본으로 고쳐 완성해라. 최종본 전체를 빠짐없이 다시 출력해라.', 5)
      if (stopToken.stop) throw new Error('__stopped__')
      // 6) 기획자 마무리
      await runStep(planner, 'planner', '사용자', 'final', '팀 작업 전체를 3~5줄로 요약해 사용자에게 최종 보고하라. 핵심 결과와 한계·다음 단계만 간결하게.', 6)
      if (!stopToken.stop) updateTeam(session.id, (s) => ({ ...s, status: 'done' }))
    } catch (e: any) {
      if (e?.message === '__stopped__' || stopToken.stop) {
        add({ from: '시스템', to: '전체', content: '⏹ 사용자가 중지를 눌러 협업을 멈췄어요.', kind: 'status', fromKind: null }, 9)
        updateTeam(session.id, (s) => ({ ...s, status: 'stopped' }))
      } else {
        add({ from: '시스템', to: '전체', content: `협업 중 오류: ${friendlyError(e)}`, kind: 'status', fromKind: null }, 9)
        updateTeam(session.id, (s) => ({ ...s, status: 'error' }))
      }
    } finally {
      teamStopRef.current = null
      setTeamRunningId(null)
      setTeamCurrentRole('')
    }
  }, [candidates, teamRunningId, appendTeamMsg, updateTeam, callTeamRole, labelForKey])

  const stopTeam = useCallback(() => {
    if (teamStopRef.current) teamStopRef.current.stop = true
  }, [])

  const teamInput = useCallback(async (sessionId: string, raw: string) => {
    const text = raw.trim()
    if (!text) return
    const s = teamRef.current.find((x) => x.id === sessionId)
    if (!s) return
    appendTeamMsg(sessionId, { id: st.uid(), from: '나', fromKind: null, to: '전체', content: text, kind: 'user', round: 99, time: Date.now() })
    if (teamRunningId) return
    const planner = s.roles.find((r) => r.kind === 'planner') || s.roles[0]
    const creator = s.roles.find((r) => r.kind === 'creator') || planner
    setTeamRunningId(sessionId)
    setTeamCurrentRole(planner.name)
    try {
      const transcript = (teamRef.current.find((x) => x.id === sessionId)?.messages || [])
        .filter((m) => m.kind !== 'status')
        .map((m) => `[${m.from} → ${m.to}] ${m.content}`)
        .join('\n\n')
        .slice(-9000)
      const llm: LlmMessage[] = [
        {
          role: 'system',
          content: `너는 NOX Web 자동화 협업실의 '${planner.name}' 역할이다. ${planner.duty}\n팀 목표: ${s.goal}\n사용자가 협업 도중 피드백을 보냈다. 피드백을 반영해 지금까지 결과물을 어떻게 고칠지 또는 다음 작업을 구체적으로 수행해 답하라. 필요하면 수정된 결과물 전체를 포함하라.`,
        },
        { role: 'user', content: `지금까지 협업 내용:\n${transcript}\n\n사용자 피드백: ${text}` },
      ]
      const { text: reply, label } = await callTeamRole(planner.modelKey, llm)
      appendTeamMsg(sessionId, { id: st.uid(), from: planner.name, fromKind: 'planner', to: '사용자', content: reply, kind: 'revision', modelLabel: label, round: 99, time: Date.now() })
      if (planner.id !== creator.id) {
        /* 작성자 역할이 따로 있으면 다음 반복에서 이어받는다 */
      }
    } catch (e) {
      appendTeamMsg(sessionId, { id: st.uid(), from: '시스템', fromKind: null, to: '전체', content: `오류: ${friendlyError(e)}`, kind: 'status', round: 99, time: Date.now() })
    } finally {
      setTeamRunningId(null)
      setTeamCurrentRole('')
    }
  }, [teamRunningId, appendTeamMsg, callTeamRole])

  const deleteTeamSession = useCallback((id: string) => {
    setTeamSessions((prev) => prev.filter((s) => s.id !== id))
  }, [])

  const setRoleModel = useCallback((sessionId: string, roleId: string, modelKey: string) => {
    updateTeam(sessionId, (s) => ({ ...s, roles: s.roles.map((r) => (r.id === roleId ? { ...r, modelKey } : r)) }))
  }, [updateTeam])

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
    updateDraft, setSessionGem, sendMessage, busySession, freshIds, clearFresh,
    artifacts, saveArtifact, deleteArtifact, viewer, openViewer, closeViewer,
    gems, saveGem, deleteGem,
    teamSessions, teamRunningId, teamCurrentRole, startTeam, stopTeam, teamInput, deleteTeamSession, setRoleModel,
    images, imageBusy, generateStudioImage, clearImages,
    screen, setScreen, sidebarOpen, setSidebarOpen, isMobile, online, toast, showToast, speakReply, stopSpeakingNow,
  }

  return <Ctx.Provider value={value}>{children}</Ctx.Provider>
}


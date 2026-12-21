// NOX Web — 공용 타입

export type ThemeMode = 'dark' | 'light' | 'system'

export interface ModelInfo {
  id: string
  label?: string
  vision?: boolean
  free?: boolean
  context?: number
  note?: string
}

export interface Provider {
  id: string
  name: string
  kind: 'GEMINI' | 'OPENAI'
  baseUrl: string
  keyUrl: string
  freeNote: string
  models: ModelInfo[]
  needsKey: boolean
  custom?: boolean
  local?: 'pc' | 'ondevice'
  extraHeaders?: Record<string, string>
}

export interface CustomProvider {
  id: string
  name: string
  baseUrl: string
  models: ModelInfo[]
  kind: 'pc-local' | 'custom'
}

export interface ChainItem {
  p: string
  m: string
  v?: boolean
  on: boolean
}

export interface Settings {
  themeMode: ThemeMode
  routingMode: 'auto' | 'single'
  singleModelKey: string
  chain: ChainItem[]
  customProviders: CustomProvider[]
  agentName: string
  fontScale: number
  personality: string
  activeGemId: string
  ttsEngine: 'system' | 'elevenlabs' | 'fish'
  elevenVoiceId: string
  elevenModelId: string
  fishVoiceId: string
  fishModel: string
  ttsGender: 'female' | 'male'
  ttsPitch: number
  ttsRate: number
  imageEngine: 'auto' | 'nano' | 'cloudflare' | 'pollinations'
  cfAccount: string
  localWebModel: string
  webModelLabel?: string
  autoReadReplies: boolean
  writingMode?: boolean
  codingMode?: boolean
  learningMode?: boolean
  imageMode?: boolean
  imageRatio?: string
  /** 제공업체에서 새로 불러온 모델 목록 캐시 (providerId → models) */
  modelCache?: Record<string, ModelInfo[]>
}

export type Keys = Record<string, string>

export interface ArtifactItem {
  id: string
  name: string
  source: string
  ext: string
  createdAt: number
}

export interface GeneratedImage {
  prompt: string
  url: string
  engine?: string
  ratio?: string
}

export interface ChatMessage {
  id: string
  role: 'user' | 'assistant'
  text: string
  time: number
  modelKey?: string
  modelLabel?: string
  images?: string[]
  generated?: GeneratedImage[]
  error?: string
  /** 깊게 생각하기처럼 여러 모델이 참여한 경우의 기록 */
  notes?: { label: string; text: string }[]
}

export interface ChatSession {
  id: string
  title: string
  createdAt: number
  updatedAt: number
  messages: ChatMessage[]
  draft: string
  gemId?: string
}

export interface GemKnowledge {
  id: string
  title: string
  text: string
}

export interface Gem {
  id: string
  name: string
  description: string
  instructions: string
  knowledge: GemKnowledge[]
  preferredModelKey: string
  updatedAt: number
  preset?: boolean
}

export type TeamRoleKind = 'planner' | 'researcher' | 'creator' | 'critic'

export interface TeamRole {
  id: string
  name: string
  kind: TeamRoleKind
  duty: string
  modelKey: string
}

export interface TeamMessage {
  id: string
  from: string
  fromKind?: TeamRoleKind | null
  to: string
  content: string
  kind: 'status' | 'plan' | 'draft' | 'revision' | 'critic' | 'user' | 'final'
  round: number
  time: number
  modelLabel?: string
}

export interface TeamSession {
  id: string
  goal: string
  presetId: string
  roles: TeamRole[]
  messages: TeamMessage[]
  status: 'running' | 'done' | 'stopped' | 'error'
  createdAt: number
  updatedAt: number
}

export interface ImageStudioItem {
  id: string
  role: 'user' | 'assistant'
  text: string
  image?: string
  engine?: string
  ratio?: string
  time: number
}

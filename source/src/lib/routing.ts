// NOX Web — 1.0.49 2단계 초고속 판별 → 전문 AI 협업 라우팅
// (Android FastIntentRouter.kt · ModelSkills.kt · ModelRoutePlanner.kt 의 순수 로직 이식)

export type IntentKind = 'SMALL_TALK' | 'WORK' | 'CODING' | 'WRITING' | 'UNKNOWN'
export type PromptPurpose = 'chat' | 'research' | 'coding' | 'writing' | 'learning'

export const PURPOSE_LABEL: Record<PromptPurpose, string> = {
  chat: '일반 대화',
  research: '자료조사·리서치',
  coding: '코딩·제작',
  writing: '글쓰기',
  learning: '학습',
}

export const PURPOSE_COLOR: Record<PromptPurpose, string> = {
  chat: 'green',
  research: 'cyan',
  coding: 'violet',
  writing: 'amber',
  learning: 'green',
}

export interface Candidate {
  p: string
  m: string
}

// ───────────── 1단계: 규칙 기반 초고속 의도 분류 (0ms) ─────────────

const codingWords = [
  '코드', '코딩', '프로그램', '함수', '클래스', 'html', 'css', 'javascript', 'js', 'typescript', 'tsx', 'jsx',
  'react', 'three.js', 'threejs', 'webgl', 'canvas', '캔버스', '게임', '만들어', '구현', '버그', '오류 고쳐',
  '아티팩트', '알고리즘', '파이썬', 'python', 'java', '자바', '코틀린', 'kotlin', '앱', '웹사이트', '사이트',
  'landing', 'api', 'sql', '스크립트', '마인크래프트', 'fps', 'rpg', '시뮬레이션', '3d', '쉐이더', 'shader',
  'code', 'debug', 'refactor', 'fix this', '에서 오류', '실행했을 때', '런타임',
]
const writingWords = [
  '글', '에세이', '독후감', '감상문', '보고서', '기사', '대본', '시나리오', '편지', '메일', '이메일',
  '자기소개서', '소설', '시 ', '운문', '카피', '슬로건', '요약해서 써', '다듬어', '첨삭', '문장', '문단',
  '블로그', '포스팅', '발표문', '연설', '초안', '작성해', '써 줘', '써줘', '글쓰기', 'essay', 'write ',
]
const workWords = [
  '검색', '찾아', '알아봐', '조사', '리서치', '연구', '정리', '비교', '분석', '요약', '번역', '계산',
  '설명', '가르쳐', '공부', '학습', '시험', '문제', '숙제', '과제', '일정', '예약', '알림', '메시지 보내',
  '화면', '켜줘', '열어', '실행', '클릭', '설정', '날씨', '뉴스', '주가', '환율', '최신', '언제', '어디',
  '얼마', '누가', '왜 ', '어떻게', '추천', '계획', '루틴', '확인해', '정리해', 'search', 'what is', 'how to',
]
const smallTalkWords = [
  '안녕', '하이', '반가', '고마워', '고맙', '감사', '미안', 'ㅋㅋ', 'ㅎㅎ', 'ㅇㅋ', 'ㅇㅇ', '응', '어', '맞아',
  '그렇지', '좋아', '최고', '바보', '심심해', '뭐해', '잘 자', '잘자', '굿나잇', '굿모닝', '사랑', '힘들어',
  '귀여워', '멋있', '웃겨', '배고파', '피곤', 'hi', 'hello', 'hey', 'thanks', 'thx', 'lol', 'ok', 'okay',
  'good night', 'morning',
]

// 1.0.49 — 목적별 초고속 로컬 분류 (0ms)
const researchCues = [
  '조사', '리서치', 'research', '분석', '비교', '통계', '자료', '트렌드', '현황', '전망', '원인', '영향',
  '사례', '근거', '출처', '심층', '자세히', '깊게', '알아봐', '찾아봐', '검색해', '최신', '뉴스', '동향',
  '장단점', '리스크', '전략', '벤치마크', '시장', '산업', '정책', '이슈', '논문', '자료조사', '인사이트',
]
const learningCues = [
  '가르쳐', '학습', '공부', '원리', '개념', '문제 풀', '풀이', '힌트', '단계별로', '퀴즈', '복습', '암기', '시험 대비', '소크라테스',
]
const writingCues = [
  '글 써', '글써', '써줘', '써 줘', '작성해', '에세이', '독후감', '감상문', '기사', '대본', '시나리오', '편지', '메일', '자기소개서', '소설', '블로그', '발표문', '연설', '첨삭', '다듬어',
]

// 1.0.47 — 그래프·차트·도표·시각화·시뮬레이션·SVG 는 코딩이 아닌 일반 채팅(리치 도표·위젯)으로
export const GRAPH_KEYWORDS = [
  '그래프', '차트', '도표', '시각화', '시뮬레이션', '포물선', '파동', 'svg', '축 그래프', 'x축', 'y축',
  'graph', 'chart', 'plot', 'function',
]

export function isGraphRequest(text: string): boolean {
  const t = text.trim().toLowerCase()
  if (!t) return false
  if (GRAPH_KEYWORDS.some((w) => t.includes(w))) return true
  if (t.includes('함수') && ['그려', '보여', '그래프', '차트', '시각', '표현', '그림'].some((w) => t.includes(w))) return true
  return false
}

const strongWrite = ['독후감', '감상문', '에세이', '보고서', '자기소개서', '발표문', '대본', '시나리오', '첨삭', '글쓰기', '블로그', '포스팅', '기사 써', '메일 써', '편지 써']
const graphWords = ['그래프', '차트', '도표', '시각화', '시뮬레이션', '포물선', '파동', 'svg', 'x축', 'y축', 'graph', 'chart', 'plot']
const strongCode = ['코딩', '코드', 'html', 'javascript', 'typescript', 'react', 'three.js', 'threejs', 'webgl', 'canvas', '게임', '프로그램', '앱 만들어', '웹사이트', '사이트 만들어', '버그', '아티팩트', 'python', '파이썬', '자바', 'java', 'kotlin', '코틀린', '마인크래프트', '3d']

export function classifyByRules(text: string): IntentKind {
  const g = text.trim()
  if (!g) return 'SMALL_TALK'
  const low = g.toLowerCase()
  // 1) 코딩 — 코드 펜스·태그·명확한 제작 키워드
  if (g.includes('```')) return 'CODING'
  if (/<(html|!doctype|div|canvas|script)\b/i.test(g)) return 'CODING'
  if (/\b(function|const |let |class [A-Z]|import |def |public static void|fun main)\b/.test(g)) return 'CODING'
  // 2) 글쓰기 — 한 글자 오탐을 막기 위해 '써줘/작성'과 함께일 때만 강한 신호
  if (strongWrite.some((w) => low.includes(w))) return 'WRITING'
  // 1.0.47 — 그래프·차트·도표·시각화·시뮬레이션·SVG 는 업무·학습(일반 채팅 + RICH_FORMAT_GUIDE)으로
  if (graphWords.some((w) => low.includes(w))) return 'WORK'
  // 3) 코딩 키워드 (강한 것 우선)
  if (strongCode.some((w) => low.includes(w))) return 'CODING'
  // 4) 일반 소통
  if (g.length <= 30 && smallTalkWords.some((w) => low.includes(w))) return 'SMALL_TALK'
  if (g.length <= 12 && !workWords.some((w) => low.includes(w)) && !writingWords.some((w) => low.includes(w))) return 'SMALL_TALK'
  // 5) 글쓰기 (약한 신호 — 요청 형태일 때)
  if ((low.includes('써줘') || low.includes('써 줘') || low.includes('작성') || low.includes('write ')) &&
    (low.includes('글') || low.includes('문서') || low.includes('메일') || low.includes('편지') || low.includes('요약') || low.includes('카피'))) {
    return 'WRITING'
  }
  // 6) 업무·검색·학습
  if (workWords.some((w) => low.includes(w))) return 'WORK'
  if (g.endsWith('?')) return 'WORK'
  return g.length <= 20 ? 'SMALL_TALK' : 'UNKNOWN'
}

/**
 * 1.0.49 — 2단계 협업 라우팅의 목적 판별 (규칙 기반 0ms).
 * abilities 에 명시적으로 켜진 능력이 있으면 그 목적을 최우선한다.
 *  - chat: 가장 빠른 FAST 모델로 1~3문장 즉답
 *  - research: 웹 검색 + 자료조사 특화 모델 + 4단 상세 보고서
 *  - coding: 실행 가능한 완결형 아티팩트
 *  - writing: 톤·구조를 갖춘 글쓰기
 *  - learning: 소크라테스식 단계별 학습 코치
 */
export function classifyPurpose(text: string, abilities: Iterable<string> = [], intent?: IntentKind): PromptPurpose {
  const g = text.trim()
  if (!g) return 'chat'
  const low = g.toLowerCase()
  const ab = Array.from(abilities, (x) => String(x).trim().toLowerCase())
  if (ab.some((x) => ['research', 'deep', 'search', '심층리서치', '검색'].includes(x))) return 'research'
  if (ab.some((x) => ['coding', 'code', '코딩'].includes(x))) return 'coding'
  if (ab.some((x) => ['writing', '글쓰기'].includes(x))) return 'writing'
  if (ab.some((x) => ['learning', '학습'].includes(x))) return 'learning'
  if (g.includes('```') || /<(html|!doctype|div|canvas|script)\b/i.test(g)) return 'coding'
  const r = intent ?? classifyByRules(g)
  // 그래프·차트·도표 요청은 코딩이 아니라 일반 대화 + 리치 도표·위젯으로
  if (r === 'CODING' && !isGraphRequest(g)) return 'coding'
  // 강한 자료조사 신호 (단순 인사·짧은 잡담에는 오탐되지 않게)
  if (researchCues.some((w) => low.includes(w))) return 'research'
  if (learningCues.some((w) => low.includes(w))) return 'learning'
  if (r === 'WRITING' || writingCues.some((w) => low.includes(w))) return 'writing'
  return 'chat'
}

/** 설정에서 켜 둔 `+` 능력 이름 집합 */
export function abilitiesFromSettings(s: {
  searchMode?: string
  codingMode?: boolean
  writingMode?: boolean
  learningMode?: boolean
  deepThink?: boolean
}): string[] {
  const out: string[] = []
  if (s.searchMode === 'deep') out.push('research')
  else if (s.searchMode === 'search') out.push('search')
  if (s.codingMode) out.push('coding')
  if (s.writingMode) out.push('writing')
  if (s.learningMode) out.push('learning')
  return out
}

// ───────────── 2단계: 분야별 전문 모델 선택 ─────────────

const BASE_SCORE = 50
export type TaskDomain = 'general' | 'coding' | 'writing' | 'learning' | 'research' | 'fast' | 'critic'

export function shortName(modelId: string): string {
  const m = modelId.trim()
  const short = m.split('/').pop() || m
  return short.length > 28 ? short.slice(0, 26) + '…' : short
}

/** 가장 빠른 경량 모델 점수 (높을수록 빠름) — Cerebras → Groq → Gemini Flash-Lite → Flash → Mini/Haiku/Instant */
export function speedScore(providerId: string, modelId: string): number {
  const p = providerId.trim().toLowerCase()
  const m = modelId.trim().toLowerCase()
  let s = 0
  if (p === 'cerebras') s += 220
  else if (p === 'groq') s += 120
  else if (p === 'gemini') s += 40
  else if (['openai', 'anthropic', 'mistral', 'deepseek', 'zai'].includes(p)) s += 20
  else if (p === 'openrouter') s += 10
  else if (p === 'nvidia') s += 15
  if (m.includes('flash-lite')) s += 60
  else if (m.includes('flash')) s += 40
  if (m.includes('instant') || m.includes('8b')) s += 55
  else if (['lite', 'nano', 'small', 'mini', 'haiku', 'scout'].some((x) => m.includes(x))) s += 30
  if (['oss-20b', '20b', '7b', '12b', '3b', '1b'].some((x) => m.includes(x))) s += 25
  if (['pro', 'opus', 'sonnet', 'r1', 'reasoner'].some((x) => m.includes(x))) s -= 45
  if (m.includes('coder') || m.includes('codestral')) s -= 10
  // 로컬 모델은 분류를 모르므로 온라인 경량 모델보다 뒤로
  if (providerId === 'local-ondevice') s -= 80
  return s
}

/** 분야별 모델 적합도 점수 (0~100) — Android ModelSkills.profile 축약 이식 */
export function skillScore(providerId: string, modelId: string, domain: TaskDomain): number {
  if (domain === 'general') return BASE_SCORE
  if (domain === 'fast') return speedScore(providerId, modelId)
  const p = providerId.trim().toLowerCase()
  const m = modelId.trim().toLowerCase()
  let s = BASE_SCORE
  const add = (d: TaskDomain, v: number) => { if (d === domain) s += v }
  // 제공업체 기본 성향
  if (p === 'groq') { add('fast', 34); add('coding', -6); add('critic', -4); add('research', -16) }
  else if (p === 'gemini') { add('learning', 16); add('writing', 12); add('coding', 8); add('research', 12) }
  else if (p === 'anthropic') { add('coding', 20); add('writing', 26); add('learning', 18); add('critic', 24); add('research', 14) }
  else if (p === 'openai') { add('writing', 16); add('coding', 14); add('learning', 12); add('critic', 12); add('research', 12) }
  else if (p === 'mistral') { add('writing', 6); add('fast', 2) }
  else if (p === 'deepseek') { add('coding', 16); add('learning', 20); add('critic', 12); add('writing', 4); add('research', 10) }
  else if (p === 'nvidia') { add('learning', 6); add('fast', 4) }
  else if (p === 'cerebras') { add('fast', 18); add('coding', 4); add('research', -14) }
  else if (p === 'zai') { add('writing', 4); add('coding', 4) }
  else if (p === 'cloudflare') { add('fast', 6) }
  // 모델 이름 성향
  if (m.includes('claude')) { add('coding', 16); add('writing', 16); add('learning', 8); add('research', 16) }
  if (m.includes('opus') || m.includes('sonnet')) { add('coding', 8); add('writing', 8) }
  if (m.includes('haiku')) { add('coding', -10); add('writing', -6); add('research', -22) }
  if (m.includes('gpt') || m.includes('chatgpt')) { add('coding', 12); add('writing', 18); add('research', 18); add('learning', 10) }
  if (m.includes('o1') || m.includes('o3') || m.includes('o4') || m.includes('gpt-5')) { add('coding', 12); add('research', 12); add('learning', 12) }
  if (m.includes('mini') || m.includes('nano')) { add('coding', -8); add('writing', -4); add('research', -22) }
  if (m.includes('gemini') && m.includes('pro')) { add('coding', 14); add('writing', 12); add('learning', 12); add('research', 22) }
  if (m.includes('flash-lite')) { add('coding', -8); add('writing', -4); add('research', -22) }
  if (m.includes('flash')) { add('coding', 6); add('writing', 4); add('research', 4) }
  if (m.includes('qwen') || m.includes('deepseek-v') || m.includes('kimi') || m.includes('glm') || m.includes('deepseek')) { add('coding', 8); add('research', 8) }
  if (m.includes('codestral') || m.includes('coder') || m.includes('devstral')) { add('coding', 18) }
  if (m.includes('reasoner') || m.includes('r1') || m.includes('thinking') || m.includes('qwq')) { add('learning', 14); add('research', 12); add('coding', 6) }
  if (m.includes('llama-4') || m.includes('maverick')) { add('research', -10); add('learning', 4) }
  if (m.includes('scout')) { add('research', -22); add('coding', -12) }
  if (m.includes('free')) { add('coding', -2); add('research', -2) }
  if (p === 'groq' || p === 'cerebras') { add('research', -12); add('coding', -12) }
  return Math.max(0, Math.min(100, s))
}

const isClaude = (c: Candidate) => c.m.toLowerCase().includes('claude') || c.p === 'anthropic'
const isGpt = (c: Candidate) => {
  const p = c.p.toLowerCase()
  const m = c.m.toLowerCase()
  if (m.includes('gpt-oss')) return false
  if (p === 'openai') return true
  if (['groq', 'cerebras', 'nvidia'].includes(p)) return false
  return m.includes('gpt-') || m.includes('chatgpt') || m.startsWith('openai/')
}
const isGemini = (c: Candidate) => c.p === 'gemini' || c.m.toLowerCase().includes('gemini')
const isDeepCoder = (c: Candidate) => /coding|coder|codestral|devstral|deepseek|qwen/i.test(c.m) || c.p === 'deepseek'
function isLightweightCodingWeak(c: Candidate): boolean {
  const m = c.m.toLowerCase()
  const p = c.p.toLowerCase()
  if (p === 'groq' || p === 'cerebras') return true
  const weak = ['llama-4-scout', 'llama-4-maverick', 'scout', 'flash-lite', 'haiku', 'mini', 'nano', 'instant', '-8b', '3b', '1b', 'oss-20b', '20b', 'flash']
  return weak.some((w) => m.includes(w))
}

/**
 * 2단계 전문 AI 라우팅: 목적에 맞게 후보 순서를 재정렬한다 (안정 정렬).
 *  - chat: 가장 빠른 모델 (speedScore 최고) 즉답
 *  - research: 장문·분석·수치·출처 특화 모델 우선 (Gemini Pro · Claude · GPT · DeepSeek …)
 *  - coding: Claude → GPT → DeepSeek/Qwen/Codestral → Gemini Pro → Gemini, 경량·Flash 계열은 맨 뒤
 *  - writing: GPT → Claude → Gemini Pro → Gemini
 *  - learning: 학습·추론 강점 모델 점수 순
 */
export function rankForPurpose(cands: Candidate[], purpose: PromptPurpose): Candidate[] {
  if (cands.length <= 1) return cands
  const indexed = cands.map((c, i) => ({ c, i }))
  const tier = (c: Candidate): number => {
    switch (purpose) {
      case 'chat':
        return -speedScore(c.p, c.m)
      case 'coding': {
        if (isLightweightCodingWeak(c)) return 9
        if (isClaude(c)) return 0
        if (isGpt(c)) return 1
        if (isDeepCoder(c)) return 2
        if (isGemini(c) && c.m.toLowerCase().includes('pro')) return 3
        if (isGemini(c)) return 4
        return 5
      }
      case 'writing': {
        if (isGpt(c)) return 0
        if (isClaude(c)) return 1
        if (isGemini(c) && c.m.toLowerCase().includes('pro')) return 2
        if (isGemini(c)) return 3
        return 4
      }
      default: {
        const dom: TaskDomain = purpose === 'research' ? 'research' : 'learning'
        return -skillScore(c.p, c.m, dom)
      }
    }
  }
  return indexed
    .sort((a, b) => tier(a.c) - tier(b.c) || a.i - b.i)
    .map((x) => x.c)
}

/** 상태·배지에 표시할 라우팅 안내 */
export function purposeReason(purpose: PromptPurpose, c: Candidate): string {
  const n = shortName(c.m)
  switch (purpose) {
    case 'chat': return `빠른 AI(${n}) 즉답`
    case 'research': return `자료조사·리서치 특화 AI(${n})`
    case 'coding': return `코딩 전문 AI(${n})`
    case 'writing': return `글쓰기 특화 AI(${n})`
    case 'learning': return `학습·추론 강점 AI(${n})`
  }
}

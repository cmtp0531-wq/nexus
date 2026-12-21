// NOX Web — 리치 출력 명령어 파서 (Android RichBlocks.kt RichBlockParser 그대로 이식)

export interface ChartPoint {
  label: string
  value: number
  display: string
  unit: string
}

export type RichBlock =
  | { type: 'text'; text: string }
  | { type: 'box'; title: string; body: string }
  | { type: 'quiz_mc'; question: string; options: string[]; answerIndex: number; explanation: string }
  | { type: 'quiz_sa'; question: string; modelAnswer: string; hint: string }
  | { type: 'chart'; chartType: 'bar' | 'line' | 'pie'; title: string; points: ChartPoint[] }
  | { type: 'callout'; title: string; body: string }
  | { type: 'steps'; title: string; items: string[] }
  | { type: 'spoiler'; label: string; body: string }
  | { type: 'widget'; title: string; source: string }

const OPEN = /\{\s*(boxstart|quiz_mc|quiz_sa|chart|callout|steps|spoiler|widget|sim)(?:\s*:\s*([^}]*))?\}/i
const BOX_END = /\{\s*(?:boxend|\/\s*boxstart)\s*\}/i
const ANY_TAG = /\{\s*\/?\s*(?:boxstart|boxend|quiz_mc|quiz_sa|chart|callout|steps|spoiler|widget|sim)(?:\s*:[^}]*)?\}/i

function closeRegex(tag: string): RegExp {
  if (tag === 'boxstart') return BOX_END
  if (tag === 'sim') return /\{\s*\/\s*(?:sim|widget)\s*\}/i
  return new RegExp(`\\{\\s*/\\s*${tag}\\s*\\}`, 'i')
}

export function hasRichContent(text: string): boolean {
  return OPEN.test(text)
}

export function stripRichTags(text: string): string {
  return text.replace(new RegExp(ANY_TAG.source, 'gi'), '')
}

export function parseRich(raw: string): RichBlock[] {
  const text = raw.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  const out: RichBlock[] = []
  let cursor = 0
  while (cursor < text.length) {
    const rest = text.slice(cursor)
    const m = OPEN.exec(rest)
    if (!m) break
    const start = cursor + m.index
    const tag = m[1].toLowerCase()
    const args = (m[2] || '').trim()
    const afterOpen = start + m[0].length
    const tail = text.slice(afterOpen)
    const cm = closeRegex(tag).exec(tail)
    if (!cm) break // 닫는 태그가 없거나 깨진 경우: 여는 태그부터 끝까지 일반 텍스트로 폴백
    const closeStart = afterOpen + cm.index
    const closeEnd = closeStart + cm[0].length
    const before = text.slice(cursor, start)
    if (before.trim()) out.push({ type: 'text', text: before.trim() })
    const body = text.slice(afterOpen, closeStart)
    let block: RichBlock | null = null
    if (tag === 'boxstart') block = { type: 'box', title: args || '작성 문서', body: body.trim() }
    else if (tag === 'quiz_mc') block = parseQuizMc(body)
    else if (tag === 'quiz_sa') block = parseQuizSa(body)
    else if (tag === 'chart') block = parseChart(args, body)
    else if (tag === 'callout') block = { type: 'callout', title: args || '핵심', body: body.trim() }
    else if (tag === 'steps') block = parseSteps(args, body)
    else if (tag === 'spoiler') block = { type: 'spoiler', label: args || '보기', body: body.trim() }
    else if (tag === 'widget' || tag === 'sim') block = parseWidget(args, body)
    if (block) out.push(block)
    else out.push({ type: 'text', text: text.slice(start, closeEnd) })
    cursor = closeEnd
  }
  if (cursor < text.length) {
    const tailText = text.slice(cursor)
    if (tailText.trim()) out.push({ type: 'text', text: tailText.trim() })
  }
  if (out.length === 0) out.push({ type: 'text', text: text.trim() })
  return out
}

function splitTokens(body: string): string[] {
  return body
    .replace(/\r\n/g, '\n')
    .split(/[|\n]/)
    .map((t) => t.trim())
    .filter((t) => t.length > 0)
}

const ANSWER_TOKEN = /^(?:정답|답|answer)?\s*[:：]?\s*(\d{1,2})\s*번?$/i
function parseAnswerNumber(token: string): number | null {
  const m = ANSWER_TOKEN.exec(token.trim())
  return m ? parseInt(m[1], 10) : null
}

const OPTION_PREFIX = /^\s*(?:[①②③④⑤⑥⑦⑧⑨⑩]|[A-Ea-e][.)]|\d{1,2}[.)]|[-*•])\s*/
function cleanOption(s: string): string {
  const c = s.replace(OPTION_PREFIX, '').trim()
  return c || s.trim()
}

export function parseQuizMc(body: string): RichBlock | null {
  const tokens = splitTokens(body)
  if (tokens.length < 3) return null
  const question = tokens[0]
  let ansPos = -1
  let ansVal = -1
  for (let i = 2; i < tokens.length; i++) {
    const v = parseAnswerNumber(tokens[i])
    if (v !== null && v >= 1 && v <= i - 1) {
      ansPos = i
      ansVal = v
      break
    }
  }
  if (ansPos < 0) {
    return { type: 'quiz_mc', question, options: tokens.slice(1).map(cleanOption), answerIndex: -1, explanation: '' }
  }
  const options = tokens.slice(1, ansPos).map(cleanOption)
  const explanation = tokens.slice(ansPos + 1).join('\n').trim()
  const idx = ansVal >= 1 && ansVal <= options.length ? ansVal - 1 : -1
  return { type: 'quiz_mc', question, options, answerIndex: idx, explanation }
}

export function parseQuizSa(body: string): RichBlock | null {
  const tokens = splitTokens(body)
  if (tokens.length === 0) return null
  return { type: 'quiz_sa', question: tokens[0], modelAnswer: tokens[1] || '', hint: tokens.slice(2).join('\n').trim() }
}

const NUMBER_TOKEN = /-?[\d,]+(?:\.\d+)?/
export function parseChartPoint(entry: string): ChartPoint | null {
  const t = entry.trim()
  if (!t) return null
  const idx = Math.max(t.lastIndexOf(':'), t.lastIndexOf('：'))
  if (idx <= 0 || idx >= t.length - 1) return null
  const label = t.slice(0, idx).trim()
  const valuePart = t.slice(idx + 1).trim()
  const m = NUMBER_TOKEN.exec(valuePart)
  if (!m) return null
  const num = parseFloat(m[0].replace(/,/g, ''))
  if (isNaN(num)) return null
  const unit = (valuePart.slice(0, m.index) + valuePart.slice(m.index + m[0].length)).trim()
  return { label: label || '항목', value: num, display: valuePart, unit }
}

export function parseChart(args: string, body: string): RichBlock | null {
  const a = args.trim()
  const sep = a.indexOf(':')
  const typeCand = sep > 0 ? a.slice(0, sep).trim().toLowerCase() : ''
  const chartType = typeCand === 'line' || typeCand === 'pie' || typeCand === 'bar' ? typeCand : 'bar'
  const title = (sep > 0 && ['bar', 'line', 'pie'].includes(typeCand) ? a.slice(sep + 1).trim() : a) || '도표'
  const points = body
    .replace(/\r\n/g, '\n')
    .split(/[|\n]/)
    .map(parseChartPoint)
    .filter((p): p is ChartPoint => p !== null)
  if (points.length === 0) return null
  return { type: 'chart', chartType, title, points }
}

const STEP_PREFIX = /^\s*(?:[-*•]|\d{1,2}[.)]|☐|□|\[\s?\])\s*/
function parseSteps(args: string, body: string): RichBlock {
  const items = body
    .replace(/\r\n/g, '\n')
    .split(/[|\n]/)
    .map((s) => s.replace(STEP_PREFIX, '').trim())
    .filter((s) => s.length > 0)
  return { type: 'steps', title: args || '체크리스트', items }
}

export function stripCodeFence(src: string): string {
  let t = src.trim()
  if (!t.startsWith('```')) return t
  const firstNl = t.indexOf('\n')
  if (firstNl < 0) return t.replace(/^```/, '').trim()
  t = t.slice(firstNl + 1)
  const end = t.lastIndexOf('```')
  if (end >= 0) t = t.slice(0, end)
  return t.trim()
}

export function parseWidget(args: string, body: string): RichBlock | null {
  const src = stripCodeFence(body)
  if (!src.trim()) return null
  return { type: 'widget', title: args || '인터랙티브 시뮬레이션', source: src }
}

export function previewText(body: string, limit: number): string {
  if (body.length <= limit) return body
  const slice = body.slice(0, limit)
  const nl = slice.lastIndexOf('\n')
  const cut = nl >= (limit * 6) / 10 ? nl : limit
  return body.slice(0, cut).trimEnd()
}

function normalizeAnswer(s: string): string {
  return s.toLowerCase().replace(/[\s~·…!?,.;:'"()[\]{}<>/\\|`@#$%^&*+=_-]+/g, '').trim()
}

export function subjectiveMatches(input: string, modelAnswer: string): boolean {
  const a = normalizeAnswer(input)
  const b = normalizeAnswer(modelAnswer)
  if (!a || !b) return false
  if (a === b) return true
  if (a.length >= 2 && (b.includes(a) || a.includes(b))) return true
  return false
}

export const BOX_COLLAPSE_CHARS = 1400

// ───────── 1.0.47 — 말풍선 안 인라인 그래프·차트·SVG 승격 판정 (Android InlineChartPolicy 이식) ─────────

export const INLINE_CHART_MAX_LINES = 120
const CHART_HINTS = [
  'chart', 'graph', 'plot', 'svg', 'canvas', '시각화', '그래프', '차트', '도표', '포물선', '파동', '함수', '시뮬레이션',
  'axis', '좌표', 'x축', 'y축', 'sin', 'cos', 'sine', 'wave', 'parabola', 'slider', 'input type="range"',
]

/** 짧은 SVG·HTML 차트/시뮬레이션 코드 블록을 아티팩트 카드 대신 말풍선 안에 바로 그릴지 */
export function isInlineChart(lang: string, code: string): boolean {
  const c = code.trim()
  if (!c) return false
  const lines = c.split('\n').length
  if (lines > INLINE_CHART_MAX_LINES) return false
  const l = lang.trim().toLowerCase()
  const lower = c.toLowerCase()
  // 1) SVG 코드 블록은 항상 말풍선 안에 바로 그린다
  if (l === 'svg' || lower.startsWith('<svg')) return true
  // 2) 짧은 HTML 코드 블록 중 캔버스·SVG·스크립트 그래프/시뮬레이션인 것만 인라인 승격 (Three.js·큰 앱은 아티팩트로)
  const htmlLike = l === 'html' || l === 'htm' || lower.startsWith('<!doctype') || lower.startsWith('<html') || lower.startsWith('<div') || lower.startsWith('<canvas')
  if (!htmlLike) return false
  if (lower.includes('three.module') || lower.includes('import * as three') || lower.includes('webgl')) return false
  const visual = lower.includes('<canvas') || lower.includes('<svg') || lower.includes('<script')
  const charty = CHART_HINTS.some((h) => lower.includes(h))
  return visual && charty
}

/** 인라인 카드 제목: <title> · <h1> · <h2> 순으로 꺼내고 없으면 "그래프" */
export function inlineChartTitle(code: string): string {
  const title = /<title[^>]*>([\s\S]*?)<\/title>/i.exec(code)?.[1]?.trim() || ''
  const h1 = /<h[12][^>]*>([\s\S]*?)<\/h[12]>/i.exec(code)?.[1]?.replace(/<[^>]+>/g, '').trim() || ''
  return (title || h1 || '그래프').slice(0, 40)
}

export function describeForVoice(block: RichBlock): string {
  switch (block.type) {
    case 'text': return block.text
    case 'box': return block.body
    case 'quiz_mc':
    case 'quiz_sa': return block.question
    case 'chart': return block.title + '. ' + block.points.map((p) => `${p.label} ${p.display}`).join(', ')
    case 'callout': return block.title + '. ' + block.body
    case 'steps': return block.items.join(', ')
    case 'spoiler': return block.body
    case 'widget': return block.title + ': 화면에서 직접 조작해 볼 수 있어요.'
  }
}

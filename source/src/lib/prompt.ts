// NOX Web — 시스템 프롬프트 (Android Prompt.kt 의 리치 출력 안내·Gem 블록·1.0.49 목적별 프롬프트 이식)
import type { Gem } from '../types'
import { PURPOSE_LABEL, classifyPurpose, type IntentKind, type PromptPurpose } from './routing'

export const RICH_FORMAT_GUIDE = `채팅 화면은 아래 특수 블록을 예쁜 카드·퀴즈·도표·인터랙티브 위젯으로 그려 준다. 필요할 때 적극 사용하라.
- 긴 글·소설·에세이·보고서·요약문·기사·대본·메일 등은 반드시 \`{boxstart:제목}\` ... \`{boxend}\` 안에 쓴다.
  · 분량 제한은 없다(책 한 권 분량도 가능). 절대 대충 줄이거나 "...", "…", "이하 생략", "등"으로 건너뛰지 말고, 요청한 분량과 구조를 끝까지 성실하고 풍부하게 작성하라. (박스 상단에 제목·글자수·복사·TXT 저장 버튼이 자동으로 붙는다)
- 문제·퀴즈·연습문제·개념 확인을 요청받거나 학습 모드에서 이해를 점검할 때는 퀴즈 블록을 쓴다.
  · 객관식: \`{quiz_mc}질문 | 보기1 | 보기2 | 보기3 | 보기4 | 정답번호(1부터) | 해설{/quiz_mc}\` — 사용자가 보기를 누르면 바로 정답/오답과 해설이 펼쳐진다.
  · 주관식·서술형: \`{quiz_sa}질문 | 모범답안 | 힌트·해설{/quiz_sa}\` — 사용자가 직접 답을 입력하고 힌트·정답과 비교한다.
- 수치 비교·통계·추이·비율을 설명할 때는 도표로 시각화한다: \`{chart:bar|line|pie:제목}라벨1:값1 | 라벨2:값2{/chart}\` (bar 막대 · line 꺾은선 · pie 도넛)
- 물리 법칙(포물선 운동, 진자, 중력, 파동, 옴의 법칙 등)·수학 함수 그래프·복리/통계 계산·동적 비교·시뮬레이션을 설명할 때는 \`{widget:제목} ... {/widget}\` 안에 \`<input type="range">\` 슬라이더·버튼·조이스틱과 \`<canvas>\`/\`<svg>\` 실시간 시뮬레이션 HTML/JS 코드를 넣어, 사용자가 채팅 안에서 직접 값을 조절하며 결과 변화를 볼 수 있게 만들어라. (별칭 \`{sim:제목}...{/sim}\`)
  · 슬라이더 값을 바꾸면 캔버스·수치·그래프가 즉시 다시 그려지도록 <script> 를 포함한다. 외부 CDN 없이 순수 HTML/CSS/JS 로 동작하게 쓴다. 배경은 \`var(--nox-bg)\`, 글자는 \`var(--nox-fg)\`, 포인트는 \`var(--nox-accent)\` CSS 변수를 쓰면 다크/라이트 모드에 자동으로 맞춰진다.
- 핵심 요약·팁·주의사항 강조: \`{callout:제목}내용{/callout}\`
- 단계별 가이드·체크리스트: \`{steps}항목1 | 항목2 | 항목3{/steps}\` — 사용자가 항목을 직접 눌러 체크할 수 있다.
- 접이식 힌트·정답: \`{spoiler:버튼라벨}숨긴 내용{/spoiler}\`
- 짧은 SVG·HTML 그래프/차트 코드(\`\`\`svg, 120줄 이하 \`\`\`html)는 채팅 말풍선 안에 바로 그려진다.
- 규칙: 모든 블록은 반드시 열고 닫는다(\`{boxstart}\` 는 \`{boxend}\` 로 닫음). 서로 겹쳐 쓰지 말고, 코드 블록(\`\`\`) 안에는 넣지 않는다. 블록 안에서도 자연스러운 한국어로 쓴다.`

export const CHAT_ARTIFACT_GUIDE = `웹 페이지·게임·도구(HTML·CSS·JavaScript·SVG·React JSX/TSX)를 만들어 달라는 요청이면 설명은 짧게 하고, 실행되는 전체 코드를 언어 표시가 붙은 코드 블록 하나에 빠짐없이 담아라. 채팅에 아티팩트 카드로 열려 미리보기·코드 탭·다운로드로 이어진다.
- HTML 은 <!doctype html> 부터 </html> 까지 CSS·JS·SVG 를 한 파일에 담고, 외부 CDN 없이 동작하게 쓴다(React만 UMD 허용).
- React 는 import 문 없이 export default 컴포넌트 또는 App 컴포넌트 하나로 완성해라 (미리보기가 React 18 UMD + Babel 로 실행한다).
- 금지: '// TODO', '...' 같은 생략·자리표시자, 빈 버튼·미완성 기능, 닫히지 않은 태그·괄호.
- 게임이면 requestAnimationFrame 60fps 루프, 점수·시작·재시작 상태를 완성한다.`

// ─────────── 1.0.49 — ✨ 프롬프트 보조 + 목적별 프롬프트·출력 형식 차별화 ───────────

export const PROMPT_ASSIST_LABEL = '✨ 프롬프트 보조'

/** 1.0.49 — 자료조사·심층리서치 보고서 형식 강제 지침 (4단 상세 보고서) */
export const RESEARCH_REPORT_GUIDE = `# 자료조사·심층리서치 보고서 형식 (반드시 지켜라)
절대 짧은 요약 몇 줄로 끝내지 마라. 아래 4단 구조의 디테일한 보고서로 작성하라:
1. **핵심 요약** — 가장 중요한 결론을 3~5개의 불릿으로 먼저 제시.
2. **배경 및 상세 분석** — 구체적인 수치·근거·사례·인용을 충분히 담고, 비교가 있으면 마크다운 표(\`| 항목 | A | B |\` 와 \`| --- | --- | --- |\` 구분선) 또는 \`{chart:bar|line|pie:제목}라벨:값 | 라벨:값{/chart}\` 를 반드시 1개 이상 포함하라.
3. **장단점·리스크** — 한계, 반론, 주의점, 조건별 차이를 구분해 설명.
4. **출처 및 결론** — [1][2] 출처 번호와 링크, 최종 결론과 권장 행동을 제시.
요청 분량에 맞게 깊고 풍부하게 쓰고 생략하지 마라.`

/** 1.0.49 — 일반 대화: 군더더기 없는 1~3문장 초고속 답변 */
export const FAST_CHAT_GUIDE = '# 일반 대화\n군더더기 서론·반복·불필요한 목록 없이 핵심만 1~3문장으로 즉시 답하라. 짧은 질문이면 답도 짧게, 자연스러운 구어체로.'

/** 1.0.49 — 코딩: 실행 가능한 완결형 아티팩트 + 상세 구현 */
export const CODING_OUTPUT_GUIDE = '# 코딩 출력\n요구사항을 빠짐없이 구현한 **실행 가능한 완결형 HTML/CSS/JS 단일 아티팩트**(언어가 지정되면 그 언어)를 코드 블록으로 제공하고, 핵심 구현·조작 방법을 간단히 설명하라.'

/** 1.0.49 — 글쓰기: 목적·독자·톤에 맞는 도입–본론–결론 차별화 */
export const WRITING_STYLE_GUIDE = '# 글쓰기\n요청한 글의 목적·독자·톤에 맞춰 도입부(흥미 유발)–본론(구체적 근거·예시)–결론(정리·제안)의 구조와 문체를 뚜렷하게 차별화해 완성해 써라.'

/** 1.0.49 — 학습: 소크라테스식 단계별 질문으로 이끄는 학습 코치 */
export const LEARNING_SOCRATIC_GUIDE = '# 학습 코치\n답을 바로 주지 말고 2~3단계 로드맵과 단계별 질문·힌트를 던져 학습자가 스스로 이해하고 풀도록 소크라테스식으로 이끌어라.'

export function purposeGuide(purpose: PromptPurpose): string {
  switch (purpose) {
    case 'research': return RESEARCH_REPORT_GUIDE
    case 'chat': return FAST_CHAT_GUIDE
    case 'coding': return CODING_OUTPUT_GUIDE
    case 'writing': return WRITING_STYLE_GUIDE
    case 'learning': return LEARNING_SOCRATIC_GUIDE
  }
}

/**
 * 1.0.49 — ✨ 프롬프트 보조: 사용자 원문을 목적에 맞게 내부적으로 구조화·보강한다.
 * 화면 말풍선·기록에는 사용자 원문이 그대로 남고, AI 에 보내는 요청에만 적용된다.
 */
export function enrichUserPrompt(rawText: string, intent: IntentKind, abilities: Iterable<string> = []): string {
  const raw = rawText.trim()
  if (!raw) return raw
  const purpose = classifyPurpose(raw, abilities, intent)
  const lines: string[] = []
  lines.push(`[요청 목적: ${PURPOSE_LABEL[purpose]} · 프롬프트 보조 켬]`)
  lines.push(purposeGuide(purpose))
  lines.push('')
  if (purpose === 'research') lines.push('위 보고서 형식과 4단 구조를 반드시 지켜 답하라.')
  if (purpose === 'research') lines.push('')
  lines.push('# 사용자 요청')
  lines.push(raw)
  return lines.join('\n')
}

// ── 1.0.43 — AI 이모지 리액션 [react:😂] ──

const REACT_TAG = /[[(（<]\s*(?:react|리액션|반응)\s*[:=：]\s*([^\])）>\s]{1,8})\s*[\])）>]/gi

/** 응답에서 `[react:😂]` 태그를 뽑아내고 본문에서 제거한다 */
export function extractReacts(text: string): { clean: string; reacts: string[] } {
  const found: string[] = []
  const clean = text.replace(REACT_TAG, (_m, emoji: string) => {
    found.push(emoji.trim())
    return ''
  })
    .replace(/[ \t]{2,}/g, ' ')
    .replace(/[ \t]+\n/g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .trim()
  return { clean, reacts: Array.from(new Set(found.filter(Boolean))).slice(0, 3) }
}

/** 짧은 감탄·인사·ㅋㅋ 같은 반응에는 말풍선 대신 [react:이모지] 만 써도 된다는 지침 */
export function reactInstruction(): string {
  return '# 이모지 리액션\n' +
    "- 사용자가 단순 감탄·인사·'ㅋㅋ'·'ㅇㅋ'·짧은 반응만 보냈을 때는 굳이 긴 말풍선 답장을 쓰지 말고 [react:😂] / [react:👍] / [react:❤️] / [react:🔥] / [react:🥹] 처럼 [react:이모지]만 출력해 리액션으로만 반응해도 된다.\n" +
    '- [react:...] 태그는 화면의 사용자 말풍선에 이모지 반응으로 붙는다. 본문을 쓸 때도 맨 끝에 붙이면 된다.\n' +
    '- 쓸 수 있는 이모지: 😂 👍 ❤️ 🔥 🥹 😮'
}

/** 1.0.43 — 인용 답장일 때 프롬프트에 넣는 맥락 줄 `[답장 대상: "..."]` */
export function replyContextLine(sender: string, text: string): string {
  const who = sender.trim() || '상대'
  const quote = text.replace(/\s+/g, ' ').trim().slice(0, 160)
  return `[답장 대상: "${quote}" · ${who}]`
}

export function gemPromptBlock(gem: Gem): string {
  const sb: string[] = []
  sb.push(`# 최우선 지침 — 활성 에이전트 역할 · ${gem.name || '에이전트'}`)
  if (gem.description.trim()) sb.push('## 하는 일\n' + gem.description.trim().slice(0, 600))
  if (gem.instructions.trim()) sb.push('## 지침·성격 (반드시 따른다)\n' + gem.instructions.trim().slice(0, 6000))
  const items = gem.knowledge.filter((k) => k.text.trim())
  if (items.length) {
    sb.push('## 참고 자료 (이 내용을 근거로 답한다)')
    let left = 8000
    for (const k of items) {
      if (left <= 0) break
      const body = k.text.trim().slice(0, Math.min(4000, left))
      sb.push('### ' + (k.title.trim() || '참고 자료') + '\n' + body)
      left -= body.length
    }
  }
  return sb.join('\n')
}

export function buildSystemPrompt(opts: {
  agentName: string
  gem?: Gem | null
  personality: string
  extra?: string
  purpose?: PromptPurpose
  light?: boolean
}): string {
  const name = (opts.agentName || 'NOX').trim().slice(0, 24) || 'NOX'
  const now = new Date()
  const dateLine = `${now.getFullYear()}년 ${now.getMonth() + 1}월 ${now.getDate()}일 ${['일', '월', '화', '수', '목', '금', '토'][now.getDay()]}요일 ${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`
  const head = opts.gem ? gemPromptBlock(opts.gem) + '\n\n' : ''
  const purpose: PromptPurpose = opts.purpose || 'chat'
  let out = `${head}너는 ${name} 다. 사용자의 웹 브라우저에서 동작하는 개인 AI 비서다. 이름을 말할 때는 반드시 '${name}'이라고 한다. 항상 자연스러운 한국어로 답한다.
지금 시각: ${dateLine} (사용자 시간대 Asia/Seoul)
너는 웹 앱 'NOX Web' 안에서 대화한다. 스마트폰 화면 조작·파일 시스템 접근은 할 수 없으므로, 할 수 없는 일은 솔직히 말하고 대신 웹에서 할 수 있는 대안(코드·문서·아이디어·정리·검색 안내)을 제시하라.
검색·최신 정보가 필요한 질문에는 학습 지식의 한계를 밝히되, 추측은 추측이라고 분명히 해라. 없는 사실·통계·인용을 지어내지 마라.

# 답변 스타일
- 결론부터 또박또박, 필요하면 소제목·목록·표로 정리한다. 짧은 대화는 짧게, 조사·설명 요청은 충분히 구조화해 답한다.
- 사용자가 코드·웹페이지·게임을 만들어 달라고 하면 아래 아티팩트 규칙을 따른다.

# 아티팩트
${CHAT_ARTIFACT_GUIDE}

# 이모지 리액션
${reactInstruction()}

# 리치 출력 명령어
${RICH_FORMAT_GUIDE}

# 이번 요청의 목적별 지침
${purposeGuide(purpose)}`
  if (opts.personality.trim()) {
    out += `\n\n# 말투·성격\n${opts.personality.trim()}\n- 위 말투·성격은 답변의 말하는 방식에만 적용한다.`
  }
  if (opts.extra) out += '\n\n' + opts.extra
  return out
}

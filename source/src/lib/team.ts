// NOX Web — 자동화(멀티 에이전트 협업실) 프리셋과 역할 (Android AgentTeamEngine.kt 이식)
import type { TeamRole, TeamRoleKind } from '../types'

export interface TeamPreset {
  id: string
  label: string
  subtitle: string
}

export const TEAM_PRESETS: TeamPreset[] = [
  { id: 'research', label: '리서치 팀', subtitle: '자료 조사원이 근거를 모으고 기획·작성·비평이 함께 보고서로 정리해요.' },
  { id: 'build', label: '개발/제작 팀', subtitle: '설계 → 개발 → 검증 순서로 실제 실행되는 코드·앱을 만들어요.' },
  { id: 'writing', label: '글쓰기/발표 팀', subtitle: '자료 조사 → 초안 → 비평·퇴고로 발표문·보고서를 완성해요.' },
  { id: 'free', label: '자유 자동화', subtitle: '사람들이 모인 단톡방처럼 순서 없이 자유롭게 개입해요. 내가 만든 커스텀 역할로 팀을 꾸릴 수 있어요.' },
]

export const ROLE_KIND_LABEL: Record<TeamRoleKind, string> = {
  planner: '총괄 기획자',
  researcher: '자료 조사원',
  creator: '작성/개발자',
  critic: '검증/비평가',
}

export const ROLE_KIND_COLOR: Record<TeamRoleKind, string> = {
  planner: 'violet',
  researcher: 'cyan',
  creator: 'green',
  critic: 'amber',
}

/** 1.0.45 — 자유 자동화 커스텀 역할 제한 */
export const MAX_FREE_ROLES = 8
export const MAX_ROLE_NAME = 20
export const MAX_ROLE_PERSONA = 400

function role(name: string, kind: TeamRoleKind, duty: string): Omit<TeamRole, 'modelKey'> {
  return { id: 'role-' + kind, name, kind, duty }
}

export function rolesForPreset(presetId: string): Omit<TeamRole, 'modelKey'>[] {
  switch (presetId) {
    case 'build':
      return [
        role('총괄 기획자', 'planner', '요구사항을 정리하고 설계·개발·검증을 조율해 결과를 종합한다.'),
        role('설계자', 'creator', '기능 목록·화면 구조·데이터 흐름을 간결한 설계로 정리한다.'),
        role('개발자', 'creator', '설계를 바탕으로 완전히 실행되는 단일 파일 코드를 작성한다.'),
        role('검증 비평가', 'critic', '코드의 실행 오류·빠진 기능·사용성 문제를 찾아 수정 방법을 제시한다.'),
      ]
    case 'writing':
      return [
        role('총괄 기획자', 'planner', '주제와 독자를 정하고 글의 방향·구성을 잡아 최종 원고를 종합한다.'),
        role('자료 조사원', 'researcher', '주제에 맞는 최신 사실·사례·근거를 찾아 정리한다.'),
        role('작성자', 'creator', '조사 자료를 바탕으로 읽는 사람에게 와닿는 원고를 작성한다.'),
        role('검증 비평가', 'critic', '논리·근거·문체·분량을 검토해 고칠 점을 구체적으로 제시한다.'),
      ]
    case 'free':
      return [
        role('총괄 기획자', 'planner', '목표를 쪼개 팀을 조직하고 실행 순서를 정해 최종 결과를 종합한다.'),
        role('조사원', 'researcher', '필요한 정보와 최신 자료를 찾아 근거를 모은다.'),
        role('실행자', 'creator', '목표를 실제 결과물(문서·코드·표)로 만든다.'),
        role('비평가', 'critic', '결과물을 검토하고 빠진 점·오류·개선 방향을 피드백한다.'),
      ]
    case 'research':
    default:
      return [
        role('총괄 기획자', 'planner', '조사 범위를 정하고 팀을 이끌며 최종 보고서를 종합한다.'),
        role('자료 조사원', 'researcher', '신뢰할 출처의 핵심 사실·수치를 근거와 함께 정리한다.'),
        role('보고서 작성자', 'creator', '조사 자료를 목표에 맞는 구조화된 보고서로 작성한다.'),
        role('검증 비평가', 'critic', '보고서의 사실 오류·빠진 내용·근거 부족을 검토하고 고칠 점을 제시한다.'),
      ]
  }
}

// ─────────── 1.0.45 — 자유 자동화 커스텀 역할 ───────────

/** 커스텀 역할 이름·성향으로 팀 발언 성격(역할 종류)을 추론한다 */
export function inferRoleKind(name: string, persona = ''): TeamRoleKind {
  const s = (name + ' ' + persona).toLowerCase()
  if (['검증', '비평', '비판', '리뷰', 'critic', 'qa', '검수'].some((w) => s.includes(w))) return 'critic'
  if (['조사', '검색', '리서', '탐구', 'research'].some((w) => s.includes(w))) return 'researcher'
  if (['기획', '총괄', '팀장', '리더', '진행', 'planner', 'pm'].some((w) => s.includes(w))) return 'planner'
  return 'creator'
}

/** 사용자가 입력한 이름·성향·전담 모델로 커스텀 역할 하나를 만든다 */
export function newCustomRole(name: string, persona: string, modelKey = '', existing: TeamRole[] = []): TeamRole | null {
  const n = name.trim().slice(0, MAX_ROLE_NAME)
  if (!n) return null
  const p = persona.trim().slice(0, MAX_ROLE_PERSONA)
  const kind = inferRoleKind(n, p)
  const base = p || `${ROLE_KIND_LABEL[kind]} 역할을 맡아 목표 달성에 필요한 일을 한다.`
  const used = new Set(existing.map((r) => r.id))
  let i = existing.length
  while (used.has(`role-${i}`)) i++
  return { id: `role-${i}`, name: n, kind, duty: base.slice(0, 220), persona: p, modelKey, custom: true }
}

/** 자유 자동화 역할 목록 정리: 이름 중복 제거 · 최대 8명 · 비어 있으면 기본 자유 역할 4명 */
export function normalizeFreeRoles(roles: TeamRole[]): TeamRole[] {
  const cleaned: TeamRole[] = []
  const seen = new Set<string>()
  for (const r of roles) {
    const n = (r.name || '').trim().slice(0, MAX_ROLE_NAME)
    if (!n || seen.has(n)) continue
    seen.add(n)
    const persona = (r.persona || '').trim().slice(0, MAX_ROLE_PERSONA)
    const duty = (r.duty || '').trim() || persona.slice(0, 220) || `${ROLE_KIND_LABEL[r.kind] || '역할'} 역할을 맡아 목표 달성에 필요한 일을 한다.`
    cleaned.push({
      ...r,
      name: n,
      duty,
      persona,
      modelKey: (r.modelKey || '').trim(),
    })
    if (cleaned.length >= MAX_FREE_ROLES) break
  }
  if (cleaned.length === 0) {
    return rolesForPreset('free').map((r, i) => ({ ...r, id: `role-${i}`, modelKey: '', custom: false }))
  }
  return cleaned.map((r, i) => ({ ...r, id: `role-${i}` }))
}

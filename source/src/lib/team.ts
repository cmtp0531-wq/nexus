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
  { id: 'free', label: '자유 자동화', subtitle: '목표에 맞춰 총괄 기획자가 팀 구성을 스스로 정해요.' },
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

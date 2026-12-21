import { useEffect, useMemo, useRef, useState } from 'react'
import { joinKey, useStore } from '../store'
import type { TeamMessage, TeamSession } from '../types'
import { ROLE_KIND_COLOR, TEAM_PRESETS, rolesForPreset } from '../lib/team'
import { renderMarkdown } from '../lib/markdown'
import { Icon } from './Icons'

function statusBadge(status: TeamSession['status']): { label: string; cls: string } {
  switch (status) {
    case 'running': return { label: '협업 중', cls: 'green' }
    case 'done': return { label: '완료', cls: 'cyan' }
    case 'stopped': return { label: '중지됨', cls: 'amber' }
    case 'error': return { label: '오류', cls: 'red' }
  }
}

export function AutomationScreen() {
  const s = useStore()
  const [presetId, setPresetId] = useState('research')
  const [goal, setGoal] = useState('')
  const [historyOpen, setHistoryOpen] = useState(false)
  const [roomId, setRoomId] = useState<string | null>(null)
  const [input, setInput] = useState('')
  const bottomRef = useRef<HTMLDivElement>(null)

  const preset = TEAM_PRESETS.find((p) => p.id === presetId) || TEAM_PRESETS[0]
  const roomSession = roomId ? s.teamSessions.find((x) => x.id === roomId) : null

  useEffect(() => {
    if (roomSession) bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' })
  }, [roomSession?.messages.length, roomSession?.id])

  const start = async () => {
    const g = goal.trim()
    if (!g || s.teamRunningId) return
    setGoal('')
    setHistoryOpen(false)
    // startTeam 이 동기적으로 새 세션을 맨 앞에 추가하므로 그 id 를 바로 잡는다
    const before = s.teamSessions.map((x) => x.id)
    const p = s.startTeam(g, presetId)
    // teamSessions 는 다음 렌더에 반영 — effect 로 잡기 위해 'latest' 모드 사용
    setRoomId('__latest__')
    await p
  }

  // '__latest__' 를 실제 세션 id 로 치환
  useEffect(() => {
    if (roomId === '__latest__' && s.teamSessions[0]) setRoomId(s.teamSessions[0].id)
  }, [roomId, s.teamSessions])

  const previewRoles = useMemo(() => {
    const cands = s.candidates('')
    return rolesForPreset(presetId).map((r, i) => ({
      ...r,
      modelLabel: cands.length ? s.labelForKey(joinKey(cands[i % cands.length].p, cands[i % cands.length].m)) : '모델 없음',
    }))
  }, [presetId, s])

  const sendFeedback = () => {
    const t = input.trim()
    if (!t || !roomSession) return
    setInput('')
    s.teamInput(roomSession.id, t)
  }

  return (
    <div className="screen">
      <header className="top-bar">
        <button className="icon-btn" onClick={() => s.setSidebarOpen(!s.sidebarOpen)} title="사이드바">
          <Icon name="menu" size={20} />
        </button>
        <div className="top-title">자동화</div>
        <div style={{ width: 36 }} />
      </header>
      <div className="screen-scroll">
        <div className="page-wrap">
          <div className="page-head">
            <div>
              <h1 className="page-title">자동화 · 멀티 에이전트 협업실</h1>
              <p className="page-sub">목표 하나만 주면 여러 AI 에이전트가 역할을 나눠 한 채팅방에서 서로 대화하며 함께 완성해요. 역할마다 다른 AI 모델을 분산 배정해요.</p>
            </div>
            {s.teamRunningId && <span className="badge green">협업 중</span>}
          </div>

          {!roomSession ? (
            <>
              <div className="chip-row">
                {TEAM_PRESETS.map((p) => (
                  <button key={p.id} className={`filter-chip ${presetId === p.id ? 'active' : ''}`} onClick={() => { setPresetId(p.id); setHistoryOpen(false) }}>
                    {p.label}
                  </button>
                ))}
              </div>
              <div className="muted small" style={{ marginBottom: 8 }}>{preset.subtitle}</div>

              <div className="section-card">
                <div className="row gap10">
                  <div className="icon-tile"><Icon name="team" size={18} /></div>
                  <div>
                    <div className="section-title" style={{ margin: 0 }}>{preset.label} 기본 구성</div>
                    <div className="section-sub" style={{ margin: 0 }}>기획 → 조사 → 작성/개발 → 검증 비평 → 수정 → 최종 보고 순으로 협업해요</div>
                  </div>
                </div>
                <div className="roster-list">
                  {previewRoles.map((r) => (
                    <div key={r.id} className="roster-row">
                      <span className={`role-dot ${ROLE_KIND_COLOR[r.kind]}`} />
                      <div className="roster-main">
                        <div className="roster-name">{r.name}</div>
                        <div className="roster-duty">{r.duty}</div>
                      </div>
                      <span className="model-badge" title="이 역할에 배정된 AI 모델">{r.modelLabel}</span>
                    </div>
                  ))}
                </div>
                {s.candidates('').length === 0 && (
                  <div className="warn-text">사용 가능한 AI 모델이 없어요. 설정 › AI 모델 & API 키에서 키를 넣어 주세요.</div>
                )}
              </div>

              <div className="section-card">
                <div className="section-title">목표</div>
                <div className="section-sub">무엇을 함께 해결할까요? 구체적으로 적을수록 팀이 정확하게 움직여요.</div>
                <textarea
                  className="field"
                  rows={4}
                  value={goal}
                  onChange={(e) => setGoal(e.target.value)}
                  placeholder="예: 2026년 청소년 AI 활용 트렌드를 조사해 발표용 보고서로 정리해줘"
                />
                <div className="row gap8 wrap mt10">
                  <button className="cbtn primary" onClick={start} disabled={!goal.trim() || !!s.teamRunningId}>
                    <Icon name="sparkle" size={14} /> 팀 구성 시작
                  </button>
                  {s.teamSessions.length > 0 && (
                    <button className="cbtn compact" onClick={() => setHistoryOpen((v) => !v)}>
                      <Icon name="clock" size={13} /> 최근 기록 {s.teamSessions.length}
                    </button>
                  )}
                </div>
              </div>

              {historyOpen && s.teamSessions.length > 0 && (
                <div className="section-card">
                  <div className="section-title">최근 협업 기록</div>
                  <div className="history-list">
                    {s.teamSessions.map((t) => {
                      const b = statusBadge(t.status)
                      return (
                        <div key={t.id} className="history-row" onClick={() => { setRoomId(t.id); setHistoryOpen(false) }}>
                          <div className="history-main">
                            <div className="history-goal">{t.goal}</div>
                            <div className="history-sub">{new Date(t.createdAt).toLocaleString('ko-KR')} · {t.messages.length}개 발언 · {TEAM_PRESETS.find((p) => p.id === t.presetId)?.label}</div>
                          </div>
                          <span className={`badge ${b.cls}`}>{b.label}</span>
                          <button
                            className="icon-btn danger"
                            title="삭제"
                            onClick={(e) => { e.stopPropagation(); s.deleteTeamSession(t.id) }}
                          >
                            <Icon name="trash" size={15} />
                          </button>
                        </div>
                      )
                    })}
                  </div>
                </div>
              )}
            </>
          ) : (
            <TeamRoom
              session={roomSession}
              input={input}
              setInput={setInput}
              onSend={sendFeedback}
              onBack={() => setRoomId(null)}
              bottomRef={bottomRef}
            />
          )}
        </div>
      </div>
    </div>
  )
}

function TeamRoom({
  session, input, setInput, onSend, onBack, bottomRef,
}: {
  session: TeamSession
  input: string
  setInput: (v: string) => void
  onSend: () => void
  onBack: () => void
  bottomRef: React.RefObject<HTMLDivElement>
}) {
  const s = useStore()
  const running = s.teamRunningId === session.id
  const b = statusBadge(session.status)
  const modelOptions = s.candidates('')

  return (
    <>
      <div className="room-head">
        <button className="cbtn compact" onClick={onBack}>
          <Icon name="chevronRight" size={13} style={{ transform: 'rotate(180deg)' }} /> 새 자동화
        </button>
        <div className="room-goal">{session.goal}</div>
        <span className={`badge ${running ? 'green' : b.cls}`}>{running ? '협업 중' : b.label}</span>
      </div>
      <div className="room-roles">
        {session.roles.map((r) => {
          const active = running && s.teamCurrentRole === r.name
          const currentInList = r.modelKey && modelOptions.some((c) => joinKey(c.p, c.m) === r.modelKey)
          return (
            <div key={r.id} className={`role-chip-card ${active ? 'active' : ''}`}>
              <div className="role-chip-top">
                <span className={`role-dot ${ROLE_KIND_COLOR[r.kind]}`} />
                <span className="role-chip-name">{r.name}</span>
                {active && <span className="mini-spinner" />}
              </div>
              <select
                className="select compact"
                value={r.modelKey}
                disabled={running}
                onChange={(e) => s.setRoleModel(session.id, r.id, e.target.value)}
              >
                {!currentInList && r.modelKey && <option value={r.modelKey}>{s.labelForKey(r.modelKey) || r.modelKey}</option>}
                {!r.modelKey && <option value="">모델 선택</option>}
                {modelOptions.map((c) => {
                  const k = joinKey(c.p, c.m)
                  return <option key={k} value={k}>{s.labelForKey(k)}</option>
                })}
              </select>
            </div>
          )
        })}
      </div>

      <div className="room-messages">
        {session.messages.map((m) => (
          <TeamMessageView key={m.id} m={m} />
        ))}
        <div ref={bottomRef} style={{ height: 1 }} />
      </div>

      <div className="composer" style={{ marginTop: 10 }}>
        <textarea
          className="composer-input"
          rows={1}
          value={input}
          onChange={(e) => setInput(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && !e.shiftKey && !(e.nativeEvent as any).isComposing) {
              e.preventDefault()
              onSend()
            }
          }}
          placeholder={running ? '협업 중에는 다음 차례에 피드백이 반영돼요…' : '사용자 피드백을 입력해 팀에 합류하세요'}
        />
        <button className="send-btn" onClick={onSend} disabled={!input.trim() || running} title="보내기">
          <Icon name="send" size={18} />
        </button>
      </div>
      {running && (
        <div className="row center mt8">
          <button className="cbtn compact danger" onClick={() => s.stopTeam()}>
            <Icon name="stop" size={12} /> 협업 중지
          </button>
        </div>
      )}
    </>
  )
}

function TeamMessageView({ m }: { m: TeamMessage }) {
  if (m.kind === 'status') {
    return <div className="team-status-line">{m.content}</div>
  }
  const color = m.fromKind ? ROLE_KIND_COLOR[m.fromKind] : ''
  return (
    <div className={`team-msg ${m.kind}`}>
      <div className="team-msg-head">
        <span className={`role-dot ${color}`} />
        <span className="team-from">{m.from}</span>
        <span className="team-arrow">→</span>
        <span className="team-to">{m.to}</span>
        {m.modelLabel && <span className="model-badge">{m.modelLabel}</span>}
        {m.kind === 'revision' && <span className="badge green">수정본</span>}
        {m.kind === 'final' && <span className="badge cyan">최종</span>}
        {m.round > 0 && m.round < 90 && <span className="team-round">{m.round}단계</span>}
      </div>
      <div className="team-msg-body md" dangerouslySetInnerHTML={{ __html: renderMarkdown(m.content) }} />
    </div>
  )
}

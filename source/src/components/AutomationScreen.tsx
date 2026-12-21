import { useEffect, useMemo, useRef, useState } from 'react'
import { REACTION_EMOJIS, joinKey, useStore } from '../store'
import type { TeamMessage, TeamRole, TeamRoleKind, TeamSession } from '../types'
import {
  MAX_FREE_ROLES, ROLE_KIND_COLOR, ROLE_KIND_LABEL, TEAM_PRESETS, inferRoleKind, newCustomRole, normalizeFreeRoles, rolesForPreset,
} from '../lib/team'
import { RichMessage } from './RichBlocks'
import { Icon } from './Icons'

function statusBadge(status: TeamSession['status'], running: boolean): { label: string; cls: string } {
  if (running) return { label: '협업 중', cls: 'green' }
  switch (status) {
    case 'running': return { label: '협업 중', cls: 'green' }
    case 'done': return { label: '완료', cls: 'cyan' }
    case 'stopped': return { label: '중지됨', cls: 'amber' }
    case 'error': return { label: '오류', cls: 'red' }
  }
}

function timeStr(t: number): string {
  const d = new Date(t)
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

const KIND_LABEL: Partial<Record<TeamMessage['kind'], string>> = {
  plan: '역할 분담',
  directive: '지시',
  draft: '초안',
  critic: '피드백',
  revision: '수정본',
  final: '최종',
  talk: '발언',
  error: '오류',
}

export function AutomationScreen() {
  const s = useStore()
  const [presetId, setPresetId] = useState('research')
  const [goal, setGoal] = useState('')
  const [historyOpen, setHistoryOpen] = useState(false)
  const [input, setInput] = useState('')
  const [replyTo, setReplyTo] = useState<{ sender: string; text: string } | null>(null)
  const bottomRef = useRef<HTMLDivElement>(null)

  const preset = TEAM_PRESETS.find((p) => p.id === presetId) || TEAM_PRESETS[0]
  const roomSession = s.teamActiveRoomId ? s.teamSessions.find((x) => x.id === s.teamActiveRoomId) || null : null

  useEffect(() => {
    if (roomSession) bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' })
  }, [roomSession?.messages.length, roomSession?.id])

  const start = async () => {
    const g = goal.trim()
    if (!g) return
    setGoal('')
    setHistoryOpen(false)
    const roles = presetId === 'free' ? normalizeFreeRoles(s.settings.freeTeamRoles || []) : undefined
    await s.startTeam(g, presetId, roles)
  }

  const previewRoles = useMemo(() => {
    const cands = s.candidates('')
    if (presetId === 'free') {
      return normalizeFreeRoles(s.settings.freeTeamRoles || []).map((r, i) => ({
        ...r,
        modelLabel: r.modelKey ? s.labelForKey(r.modelKey) : cands.length ? s.labelForKey(joinKey(cands[i % cands.length].p, cands[i % cands.length].m)) : '모델 없음',
      }))
    }
    return rolesForPreset(presetId).map((r, i) => ({
      ...r,
      id: `${r.id}-${i}`,
      modelLabel: cands.length ? s.labelForKey(joinKey(cands[i % cands.length].p, cands[i % cands.length].m)) : '모델 없음',
    }))
  }, [presetId, s])

  const sendFeedback = () => {
    const t = input.trim()
    if (!t || !roomSession) return
    setInput('')
    const rt = replyTo
    setReplyTo(null)
    void s.teamInput(roomSession.id, t, rt || undefined)
  }

  const anyRunning = s.teamRunningIds.size > 0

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
              <p className="page-sub">목표 하나만 주면 여러 AI 에이전트가 역할을 나눠 한 채팅방에서 서로 대화하며 함께 완성해요. 방을 옮기거나 새 자동화를 시작해도 진행 중인 방은 백그라운드에서 계속돼요.</p>
            </div>
            {anyRunning && <span className="badge green">{s.teamRunningIds.size}개 방 협업 중</span>}
          </div>

          {!roomSession ? (
            <>
              {anyRunning && (
                <div className="running-rooms">
                  <div className="section-title" style={{ fontSize: 13 }}>지금 협업 중인 방</div>
                  <div className="history-list">
                    {s.teamSessions.filter((t) => s.teamRunningIds.has(t.id)).map((t) => (
                      <div key={t.id} className="history-row running" onClick={() => s.selectTeamRoom(t.id)}>
                        <span className="mini-spinner" />
                        <div className="history-main">
                          <div className="history-goal">{t.goal}</div>
                          <div className="history-sub">{t.messages.length}개 발언 · {TEAM_PRESETS.find((p) => p.id === t.presetId)?.label}</div>
                        </div>
                        <span className="badge green">협업 중 · 들어가기</span>
                      </div>
                    ))}
                  </div>
                </div>
              )}

              <div className="chip-row">
                {TEAM_PRESETS.map((p) => (
                  <button key={p.id} className={`filter-chip ${presetId === p.id ? 'active' : ''}`} onClick={() => { setPresetId(p.id); setHistoryOpen(false) }}>
                    {p.label}
                  </button>
                ))}
              </div>
              <div className="muted small" style={{ marginBottom: 8, marginTop: 6 }}>{preset.subtitle}</div>

              {presetId === 'free' && <FreeRoleEditor />}

              <div className="section-card">
                <div className="row gap10">
                  <div className="icon-tile"><Icon name="team" size={18} /></div>
                  <div>
                    <div className="section-title" style={{ margin: 0 }}>{preset.label} 기본 구성</div>
                    <div className="section-sub" style={{ margin: 0 }}>
                      {presetId === 'free'
                        ? '정해진 순서 없이 사람 단톡방처럼 자유롭게 발언하고, 마지막에 총괄이 종합해요'
                        : '기획 → 조사 → 작성/개발 → 검증 비평 → 수정 → 최종 보고 순으로 협업해요'}
                    </div>
                  </div>
                </div>
                <div className="roster-list">
                  {previewRoles.map((r) => (
                    <div key={r.id} className="roster-row">
                      <span className={`role-dot ${ROLE_KIND_COLOR[r.kind]}`} />
                      <div className="roster-main">
                        <div className="roster-name">
                          {r.name} {('custom' in r && r.custom) && <span className="badge violet">커스텀</span>}
                        </div>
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
                  <button className="cbtn primary" onClick={start} disabled={!goal.trim()}>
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
                      const running = s.teamRunningIds.has(t.id)
                      const b = statusBadge(t.status, running)
                      return (
                        <div key={t.id} className="history-row" onClick={() => { s.selectTeamRoom(t.id); setHistoryOpen(false) }}>
                          {running && <span className="mini-spinner" />}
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
              key={roomSession.id}
              session={roomSession}
              input={input}
              setInput={setInput}
              replyTo={replyTo}
              setReplyTo={setReplyTo}
              onSend={sendFeedback}
              onBack={() => { s.selectTeamRoom(null); setInput(''); setReplyTo(null) }}
              bottomRef={bottomRef}
            />
          )}
        </div>
      </div>
    </div>
  )
}

// ───── 1.0.45 — 자유 자동화 커스텀 역할 편집기 ─────

function FreeRoleEditor() {
  const s = useStore()
  const stored = s.settings.freeTeamRoles && s.settings.freeTeamRoles.length > 0
    ? s.settings.freeTeamRoles
    : rolesForPreset('free').map((r, i) => ({ ...r, id: `role-${i}`, modelKey: '' }))
  const roles = stored.slice(0, MAX_FREE_ROLES)
  const modelOptions = s.candidates('')
  const [name, setName] = useState('')
  const [persona, setPersona] = useState('')
  const [modelKey, setModelKey] = useState('')
  const [adding, setAdding] = useState(false)

  const saveRoles = (next: TeamRole[]) => s.updateSettings({ freeTeamRoles: next })

  const addRole = () => {
    const r = newCustomRole(name, persona, modelKey, roles)
    if (!r) return
    if (roles.some((x) => x.name === r.name)) {
      s.showToast('같은 이름의 역할이 이미 있어요')
      return
    }
    saveRoles([...roles, r].slice(0, MAX_FREE_ROLES))
    setName('')
    setPersona('')
    setModelKey('')
    setAdding(false)
  }

  const removeRole = (id: string) => saveRoles(roles.filter((r) => r.id !== id))
  const setModel = (id: string, mk: string) => saveRoles(roles.map((r) => (r.id === id ? { ...r, modelKey: mk } : r)))

  return (
    <div className="section-card free-role-card">
      <div className="section-title-row">
        <div>
          <div className="section-title">커스텀 역할 · 자유 개입 단톡방</div>
          <div className="section-sub">사람들이 모인 단톡방처럼 이름·성향을 가진 역할을 직접 만들어요. 역할마다 전담 AI 모델을 지정할 수 있고, 최대 {MAX_FREE_ROLES}명까지 구성할 수 있어요.</div>
        </div>
        <button className="cbtn compact" onClick={() => setAdding((v) => !v)}>
          <Icon name="plus" size={13} /> 역할 추가
        </button>
      </div>

      {adding && (
        <div className="free-role-add">
          <div className="field-row">
            <label className="field-label">역할 이름 (최대 20자)</label>
            <input className="field" value={name} maxLength={20} onChange={(e) => setName(e.target.value)} placeholder="예: 마케팅 전략가, 깐깐한 편집장, 10살 꼬마" />
          </div>
          <div className="field-row">
            <label className="field-label">성향·지시 (선택 · 최대 400자)</label>
            <textarea className="field" rows={2} value={persona} maxLength={400} onChange={(e) => setPersona(e.target.value)} placeholder="예: 낯선 사람에게도 쉽게 설명하는 걸 좋아하고, 항상 구체적인 예시를 들어 말한다" />
          </div>
          <div className="field-row">
            <label className="field-label">전담 AI 모델 (선택)</label>
            <select className="select" value={modelKey} onChange={(e) => setModelKey(e.target.value)}>
              <option value="">자동 배정</option>
              {modelOptions.map((c) => {
                const k = joinKey(c.p, c.m)
                return <option key={k} value={k}>{s.labelForKey(k)}</option>
              })}
            </select>
          </div>
          <div className="row gap8 wrap mt8">
            <button className="cbtn primary" onClick={addRole} disabled={!name.trim()}>
              <Icon name="check" size={14} /> 이 역할 추가
            </button>
            {name.trim() && <span className="muted small">성격 추정: {ROLE_KIND_LABEL[inferRoleKind(name, persona)]}</span>}
          </div>
        </div>
      )}

      <div className="free-role-list">
        {roles.map((r) => (
          <div key={r.id} className="free-role-row">
            <span className={`role-dot ${ROLE_KIND_COLOR[r.kind]}`} />
            <div className="free-role-main">
              <div className="free-role-name">
                {r.name} <span className="role-kind-tag">{ROLE_KIND_LABEL[r.kind]}</span>
                {r.custom && <span className="badge violet">커스텀</span>}
              </div>
              <div className="free-role-persona">{r.persona || r.duty}</div>
            </div>
            <select className="select compact" value={r.modelKey || ''} onChange={(e) => setModel(r.id, e.target.value)} title="전담 AI 모델">
              <option value="">자동 배정</option>
              {!modelOptions.some((c) => joinKey(c.p, c.m) === r.modelKey) && r.modelKey && <option value={r.modelKey}>{s.labelForKey(r.modelKey)}</option>}
              {modelOptions.map((c) => {
                const k = joinKey(c.p, c.m)
                return <option key={k} value={k}>{s.labelForKey(k)}</option>
              })}
            </select>
            <button className="icon-btn danger" onClick={() => removeRole(r.id)} title="역할 삭제">
              <Icon name="trash" size={14} />
            </button>
          </div>
        ))}
      </div>
    </div>
  )
}

// ───── 협업 방 ─────

function TeamRoom({
  session, input, setInput, replyTo, setReplyTo, onSend, onBack, bottomRef,
}: {
  session: TeamSession
  input: string
  setInput: (v: string) => void
  replyTo: { sender: string; text: string } | null
  setReplyTo: (v: { sender: string; text: string } | null) => void
  onSend: () => void
  onBack: () => void
  bottomRef: React.RefObject<HTMLDivElement>
}) {
  const s = useStore()
  const running = s.teamRunningIds.has(session.id)
  const currentRole = s.teamCurrentRoles[session.id] || ''
  const b = statusBadge(session.status, running)
  const modelOptions = s.candidates('')

  return (
    <>
      <div className="room-head">
        <button className="cbtn compact" onClick={onBack}>
          <Icon name="chevronRight" size={13} style={{ transform: 'rotate(180deg)' }} /> 새 자동화
        </button>
        <div className="room-goal">{session.goal}</div>
        <span className={`badge ${b.cls}`}>{b.label}</span>
        {running && (
          <button className="cbtn compact danger" onClick={() => s.stopTeam(session.id)}>
            <Icon name="stop" size={12} /> 협업 중지
          </button>
        )}
      </div>

      <div className="room-roles">
        {session.roles.map((r) => {
          const active = running && currentRole === r.name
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
                title="이 역할 전담 AI 모델"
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
          <TeamMessageBubble
            key={m.id}
            m={m}
            onReply={(msg) => setReplyTo({ sender: msg.from, text: msg.content.replace(/[#*`>{}\n]+/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 140) })}
          />
        ))}
        {running && (
          <div className="team-status-line">
            <span className="mini-spinner" /> {currentRole ? `${currentRole} 생각 중…` : '팀이 작업을 이어가는 중…'}
          </div>
        )}
        <div ref={bottomRef} style={{ height: 1 }} />
      </div>

      <div className="composer-wrap team-composer-wrap">
        {replyTo && (
          <div className="reply-bar">
            <div className="reply-bar-main">
              <span className="reply-bar-who">↩ {replyTo.sender}</span>
              <span className="reply-bar-text">{replyTo.text}</span>
            </div>
            <button className="icon-btn" onClick={() => setReplyTo(null)} title="답장 취소">
              <Icon name="close" size={14} />
            </button>
          </div>
        )}
        <div className="composer">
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
            placeholder={running ? '협업 중에도 자유롭게 끼어들 수 있어요 — 다음 차례에 반영돼요' : '사용자 피드백을 입력해 팀에 합류하세요'}
          />
          <button className="send-btn" onClick={onSend} disabled={!input.trim()} title="보내기">
            <Icon name="send" size={18} />
          </button>
        </div>
        <div className="composer-hint">실행 중에도 전송할 수 있어요 · 다른 방으로 옮겨도 이 방의 작업은 계속돼요</div>
      </div>
    </>
  )
}

function TeamReactionBar({ reactions, onToggle }: { reactions?: string[]; onToggle: (emoji: string) => void }) {
  const [open, setOpen] = useState(false)
  const list = reactions || []
  return (
    <div className="reaction-bar">
      {list.map((e) => (
        <button key={e} className="reaction-chip on" onClick={() => onToggle(e)} title="눌러서 반응 빼기">{e}</button>
      ))}
      <div className="reaction-add-wrap">
        <button className="reaction-chip add" onClick={() => setOpen((v) => !v)} title="이모지 반응 달기">＋</button>
        {open && (
          <>
            <div className="menu-backdrop" onClick={() => setOpen(false)} />
            <div className="reaction-picker">
              {REACTION_EMOJIS.map((e) => (
                <button key={e} onClick={() => { onToggle(e); setOpen(false) }}>{e}</button>
              ))}
            </div>
          </>
        )}
      </div>
    </div>
  )
}

function TeamMessageBubble({ m, onReply }: { m: TeamMessage; onReply: (m: TeamMessage) => void }) {
  const s = useStore()
  const sessionId = s.teamActiveRoomId || ''
  const toggle = (e: string) => s.toggleTeamReaction(sessionId, m.id, e)

  if (m.kind === 'status') {
    return <div className="team-status-line">{m.content}</div>
  }
  if (m.kind === 'error') {
    return <div className="team-status-line error-line">{m.content}</div>
  }
  if (m.kind === 'user') {
    return (
      <div className="team-bubble-row user">
        <div className="team-bubble-body user">
          <div className="bubble user-bubble team-user-bubble">
            {m.replyToText && (
              <div className="quote-block">
                <div className="quote-who">↩ {m.replyToSender || '상대'}</div>
                <div className="quote-text">{m.replyToText}</div>
              </div>
            )}
            <div className="bubble-text">{m.content}</div>
          </div>
          <div className="msg-user-foot">
            <TeamReactionBar reactions={m.reactions} onToggle={toggle} />
            <button className="msg-reply-btn" onClick={() => onReply(m)}>↩ 답글</button>
            <span className="msg-time">{timeStr(m.time)}</span>
          </div>
        </div>
      </div>
    )
  }

  const color = m.fromKind ? ROLE_KIND_COLOR[m.fromKind] : ''
  const initial = (m.from || '?').trim().slice(0, 1)
  return (
    <div className={`team-bubble-row ${m.kind}`}>
      <div className={`team-avatar ${color}`}>{initial}</div>
      <div className="team-bubble-body">
        <div className="team-bubble-head">
          <span className={`role-dot ${color}`} />
          <span className="team-from">{m.from}</span>
          <span className="team-arrow">→</span>
          <span className="team-to">{m.to}</span>
          {m.modelLabel && <span className="model-badge">{m.modelLabel}</span>}
          {m.kind === 'revision' && <span className="badge green">수정본</span>}
          {m.kind === 'final' && <span className="badge cyan">최종</span>}
          {m.kind === 'talk' && <span className="badge amber">발언</span>}
          {m.kind === 'directive' && <span className="badge violet">지시</span>}
          {m.kind === 'plan' && <span className="badge dim">역할 분담</span>}
          {m.kind === 'draft' && <span className="badge dim">초안</span>}
          {m.kind === 'critic' && <span className="badge amber">피드백</span>}
          {m.round > 0 && m.round < 90 && <span className="team-round">{m.round}단계</span>}
          <span className="msg-time">{timeStr(m.time)}</span>
        </div>
        <div className="team-bubble">
          {m.replyToText && (
            <div className="quote-block">
              <div className="quote-who">↩ {m.replyToSender || '상대'}</div>
              <div className="quote-text">{m.replyToText}</div>
            </div>
          )}
          <RichMessage text={m.content} onToast={s.showToast} />
        </div>
        <div className="team-bubble-foot">
          <TeamReactionBar reactions={m.reactions} onToggle={toggle} />
          <button className="msg-reply-btn" onClick={() => onReply(m)}>↩ 답글</button>
        </div>
      </div>
    </div>
  )
}

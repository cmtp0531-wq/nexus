import { useState } from 'react'
import { joinKey, useStore } from '../store'
import type { Gem, GemKnowledge } from '../types'
import { uid } from '../lib/storage'
import { Icon } from './Icons'

function blankGem(): Gem {
  return {
    id: 'gem_' + uid(), name: '', description: '', instructions: '', knowledge: [],
    preferredModelKey: '', updatedAt: Date.now(),
  }
}

export function AgentsScreen() {
  const s = useStore()
  const [editing, setEditing] = useState<Gem | null>(null)
  const [name, setName] = useState(s.settings.agentName || 'NOX')
  const [persona, setPersona] = useState(s.settings.personality || '')

  const startEdit = (g: Gem) => setEditing({ ...g, knowledge: g.knowledge.map((k) => ({ ...k })) })
  const startNew = () => setEditing(blankGem())

  const modelOptions = s.candidates('')
  const activeGemId = s.settings.activeGemId || ''

  return (
    <div className="screen">
      <header className="top-bar">
        <button className="icon-btn" onClick={() => s.setSidebarOpen(!s.sidebarOpen)} title="사이드바">
          <Icon name="menu" size={20} />
        </button>
        <div className="top-title">에이전트(Gem)</div>
        <div style={{ width: 36 }} />
      </header>
      <div className="screen-scroll">
        <div className="page-wrap">
          <div className="page-head">
            <div>
              <h1 className="page-title">에이전트(Gem)</h1>
              <p className="page-sub">역할·성격·참고자료를 가진 에이전트를 만들고, 에이전트마다 전용 AI 모델을 지정할 수 있어요.</p>
            </div>
            <button className="cbtn primary" onClick={startNew}>
              <Icon name="plus" size={14} /> 새 에이전트
            </button>
          </div>

          <div className="section-card">
            <div className="section-title">기본 에이전트</div>
            <div className="section-sub">모든 대화에 공통으로 적용되는 이름과 말투예요.</div>
            <div className="field-row" style={{ marginTop: 10 }}>
              <label className="field-label">이름</label>
              <div className="field-with-actions">
                <input className="field" value={name} maxLength={24} onChange={(e) => setName(e.target.value)} placeholder="NOX" />
              </div>
            </div>
            <div className="field-row">
              <label className="field-label">말투 · 성격 <span className="muted small">(비워 두면 기본 톤)</span></label>
              <textarea className="field" rows={3} value={persona} onChange={(e) => setPersona(e.target.value)} placeholder="예: 편하게 반말로, 짧고 핵심만. 가끔 재치 있게." />
            </div>
            <button
              className="cbtn primary"
              onClick={() => {
                s.updateSettings({ agentName: name.trim() || 'NOX', personality: persona })
                s.showToast('저장됐어요')
              }}
            >
              <Icon name="check" size={14} /> 저장
            </button>
          </div>

          <div className="gem-grid">
            {s.gems.map((g) => {
              const isActive = g.id === activeGemId
              return (
                <div key={g.id} className={`gem-card ${isActive ? 'active' : ''}`}>
                  <div className="gem-card-head">
                    <div className="gem-card-icon"><Icon name="agent" size={18} /></div>
                    <div className="gem-card-title-wrap">
                      <div className="gem-card-name">
                        {g.name}
                        {g.preset && <span className="badge dim">기본</span>}
                        {isActive && <span className="badge green">사용 중</span>}
                      </div>
                      <div className="gem-card-model">
                        <Icon name="sparkle" size={12} /> {g.preferredModelKey ? `전용 모델 · ${s.labelForKey(g.preferredModelKey)}` : '자동 모델 (기본 라우팅)'}
                      </div>
                    </div>
                  </div>
                  <div className="gem-card-desc">{g.description || '설명이 없어요.'}</div>
                  <div className="gem-card-stats">
                    지침 {g.instructions.length.toLocaleString()}자 · 참고자료 {g.knowledge.length}개
                  </div>
                  <div className="row gap6 wrap">
                    <button
                      className="cbtn primary compact"
                      onClick={() => {
                        s.updateSettings({ activeGemId: g.id })
                        s.newChat(g.id)
                      }}
                    >
                      <Icon name="plus" size={12} /> 이 에이전트로 대화
                    </button>
                    <button className="cbtn compact" onClick={() => startEdit(g)}>
                      <Icon name="edit" size={12} /> 편집
                    </button>
                    <button
                      className="cbtn compact"
                      onClick={() => {
                        const copy: Gem = { ...g, id: 'gem_' + uid(), name: (g.name + ' 복제').slice(0, 40), preset: false, updatedAt: Date.now(), knowledge: g.knowledge.map((k) => ({ ...k, id: uid() })) }
                        s.saveGem(copy)
                        s.showToast('복제했어요')
                      }}
                    >
                      복제
                    </button>
                    {isActive && (
                      <button className="cbtn compact" onClick={() => s.updateSettings({ activeGemId: '' })}>
                        해제
                      </button>
                    )}
                    <button
                      className="cbtn compact danger"
                      onClick={() => {
                        s.deleteGem(g.id)
                        s.showToast('삭제했어요')
                      }}
                    >
                      <Icon name="trash" size={12} /> 삭제
                    </button>
                  </div>
                </div>
              )
            })}
          </div>
        </div>
      </div>

      {editing && (
        <GemEditor
          gem={editing}
          modelOptions={modelOptions.map((c) => ({ key: joinKey(c.p, c.m), label: s.labelForKey(joinKey(c.p, c.m)) }))}
          onCancel={() => setEditing(null)}
          onSave={(g) => {
            s.saveGem({ ...g, name: g.name.trim() || '내 에이전트', updatedAt: Date.now() })
            setEditing(null)
            s.showToast('에이전트를 저장했어요')
          }}
        />
      )}
    </div>
  )
}

function GemEditor({
  gem, modelOptions, onCancel, onSave,
}: {
  gem: Gem
  modelOptions: { key: string; label: string }[]
  onCancel: () => void
  onSave: (g: Gem) => void
}) {
  const [g, setG] = useState<Gem>(gem)
  const set = (patch: Partial<Gem>) => setG((prev) => ({ ...prev, ...patch }))

  const addKnowledge = () => {
    const k: GemKnowledge = { id: uid(), title: '', text: '' }
    set({ knowledge: [...g.knowledge, k] })
  }
  const updateKnowledge = (id: string, patch: Partial<GemKnowledge>) =>
    set({ knowledge: g.knowledge.map((k) => (k.id === id ? { ...k, ...patch } : k)) })
  const removeKnowledge = (id: string) => set({ knowledge: g.knowledge.filter((k) => k.id !== id) })

  const currentInList = g.preferredModelKey && modelOptions.some((m) => m.key === g.preferredModelKey)

  return (
    <div className="modal-backdrop" onClick={onCancel}>
      <div className="modal gem-editor" onClick={(e) => e.stopPropagation()}>
        <div className="modal-head">
          <span className="modal-title"><Icon name="agent" size={16} /> 에이전트 편집</span>
          <button className="icon-btn" onClick={onCancel}><Icon name="close" size={18} /></button>
        </div>
        <div className="modal-body">
          <div className="field-row">
            <label className="field-label">이름</label>
            <input className="field" value={g.name} maxLength={40} onChange={(e) => set({ name: e.target.value })} placeholder="예: 발표 코치" />
          </div>
          <div className="field-row">
            <label className="field-label">하는 일 (짧은 설명)</label>
            <textarea className="field" rows={2} value={g.description} maxLength={600} onChange={(e) => set({ description: e.target.value })} placeholder="이 에이전트가 무엇을 잘하는지" />
          </div>
          <div className="field-row">
            <label className="field-label">지침 · 성격 (시스템 프롬프트 최우선 적용)</label>
            <textarea className="field" rows={8} value={g.instructions} maxLength={6000} onChange={(e) => set({ instructions: e.target.value })} placeholder="역할, 사고 방식, 출력 구조, 금지 사항…" />
          </div>
          <div className="field-row">
            <label className="field-label">전용 AI 모델</label>
            <select className="select" value={g.preferredModelKey} onChange={(e) => set({ preferredModelKey: e.target.value })}>
              <option value="">자동 모델 (기본 라우팅 사용)</option>
              {!currentInList && g.preferredModelKey && <option value={g.preferredModelKey}>{g.preferredModelKey} (지금 사용 불가)</option>}
              {modelOptions.map((m) => (
                <option key={m.key} value={m.key}>{m.label}</option>
              ))}
            </select>
            <div className="muted small">이 에이전트가 활성일 때는 위에서 고른 모델만 사용해요. 키가 없으면 자동 라우팅으로 대체돼요.</div>
          </div>

          <div className="field-row">
            <div className="row between">
              <label className="field-label">참고 자료 ({g.knowledge.length}개 · 최대 8,000자까지 반영)</label>
              <button className="cbtn compact" onClick={addKnowledge}><Icon name="plus" size={12} /> 자료 추가</button>
            </div>
            {g.knowledge.map((k) => (
              <div key={k.id} className="knowledge-item">
                <div className="row gap6">
                  <input className="field" value={k.title} onChange={(e) => updateKnowledge(k.id, { title: e.target.value })} placeholder="자료 제목" />
                  <button className="icon-btn danger" onClick={() => removeKnowledge(k.id)} title="삭제"><Icon name="trash" size={15} /></button>
                </div>
                <textarea className="field" rows={3} value={k.text} onChange={(e) => updateKnowledge(k.id, { text: e.target.value })} placeholder="참고할 내용을 붙여넣으세요" style={{ marginTop: 6 }} />
              </div>
            ))}
          </div>
        </div>
        <div className="modal-foot">
          <button className="cbtn" onClick={onCancel}>취소</button>
          <button className="cbtn primary" onClick={() => onSave(g)}>
            <Icon name="check" size={14} /> 저장
          </button>
        </div>
      </div>
    </div>
  )
}

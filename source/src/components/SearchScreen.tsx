import { useMemo, useState } from 'react'
import { useStore } from '../store'
import { Icon } from './Icons'

export function SearchScreen() {
  const s = useStore()
  const [q, setQ] = useState('')
  const ql = q.trim().toLowerCase()

  const results = useMemo(() => {
    if (!ql) return []
    const out: { sessionId: string; title: string; role: string; text: string; time: number; msgId: string }[] = []
    for (const sess of s.sessions) {
      for (const m of sess.messages) {
        if (m.text.toLowerCase().includes(ql)) {
          out.push({ sessionId: sess.id, title: sess.title, role: m.role, text: m.text, time: m.time, msgId: m.id })
        }
      }
    }
    return out.sort((a, b) => b.time - a.time).slice(0, 60)
  }, [ql, s.sessions])

  const snippet = (text: string) => {
    const idx = text.toLowerCase().indexOf(ql)
    const start = Math.max(0, idx - 50)
    const piece = text.slice(start, start + 180)
    const before = piece.slice(0, Math.max(0, idx - start))
    const match = piece.slice(Math.max(0, idx - start), Math.max(0, idx - start) + ql.length)
    const after = piece.slice(Math.max(0, idx - start) + ql.length)
    return (
      <>
        {start > 0 && '…'}
        {before}
        <mark>{match}</mark>
        {after}
        {text.length > start + 180 && '…'}
      </>
    )
  }

  return (
    <div className="screen">
      <header className="top-bar">
        <button className="icon-btn" onClick={() => s.setSidebarOpen(!s.sidebarOpen)} title="사이드바">
          <Icon name="menu" size={20} />
        </button>
        <div className="top-title">채팅 검색</div>
        <div style={{ width: 36 }} />
      </header>
      <div className="screen-scroll">
        <div className="page-wrap narrow">
          <div className="search-box">
            <Icon name="search" size={18} />
            <input
              className="search-input"
              placeholder="모든 대화에서 검색…"
              value={q}
              onChange={(e) => setQ(e.target.value)}
              autoFocus
            />
            {q && (
              <button className="icon-btn" onClick={() => setQ('')}><Icon name="close" size={16} /></button>
            )}
          </div>
          {ql && (
            <div className="search-count">
              {results.length ? `${results.length}개 결과` : '일치하는 내용이 없어요'}
            </div>
          )}
          <div className="search-results">
            {results.map((r) => (
              <button key={r.msgId} className="search-result" onClick={() => s.selectSession(r.sessionId)}>
                <div className="search-result-top">
                  <span className="search-session">{r.title}</span>
                  <span className={`pill-role ${r.role}`}>{r.role === 'user' ? '나' : 'NOX'}</span>
                  <span className="search-time">{new Date(r.time).toLocaleDateString('ko-KR')}</span>
                </div>
                <div className="search-snippet">{snippet(r.text)}</div>
              </button>
            ))}
          </div>
          {!ql && (
            <div className="empty-hint">
              <Icon name="search" size={28} />
              <div>대화 제목·내용으로 모든 세션에서 찾아요</div>
            </div>
          )}
        </div>
      </div>
    </div>
  )
}

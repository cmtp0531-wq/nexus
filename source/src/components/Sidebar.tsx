import { useStore, type Screen } from '../store'
import { NOX_LOGO_PATH } from '../lib/logo'
import { Icon, type IconName } from './Icons'

export function NoxLogo({ size = 30, mono = false }: { size?: number; mono?: boolean }) {
  return (
    <svg width={size} height={size} viewBox="0 0 108 108" aria-label="NOX" className="nox-logo-svg">
      {!mono && <rect width="108" height="108" rx="26" fill="var(--logo-bg, #0B0B0F)" />}
      <path d={NOX_LOGO_PATH} fill="currentColor" fillRule="nonzero" />
    </svg>
  )
}

function relTime(t: number): string {
  const d = new Date(t)
  const now = new Date()
  const sameDay = d.toDateString() === now.toDateString()
  const hm = `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
  if (sameDay) return hm
  const y = new Date(now)
  y.setDate(now.getDate() - 1)
  if (d.toDateString() === y.toDateString()) return '어제'
  return `${d.getMonth() + 1}/${d.getDate()}`
}

export function Sidebar() {
  const s = useStore()
  const isLight =
    s.settings.themeMode === 'light' ||
    (s.settings.themeMode === 'system' && typeof window !== 'undefined' && window.matchMedia('(prefers-color-scheme: light)').matches)

  const toggleTheme = () => {
    s.updateSettings({ themeMode: isLight ? 'dark' : 'light' })
  }

  const go = (scr: Screen) => {
    s.setScreen(scr)
  }

  const sorted = [...s.sessions].sort((a, b) => b.updatedAt - a.updatedAt)

  return (
    <>
      {s.isMobile && s.sidebarOpen && <div className="sidebar-backdrop" onClick={() => s.setSidebarOpen(false)} />}
      <aside className={`sidebar ${s.isMobile ? 'drawer' : ''}`} aria-label="사이드바">
        <div className="sidebar-inner">
          <div className="brand">
            <NoxLogo size={30} />
            <div className="brand-text">
              <div className="brand-name">NOX</div>
              <div className="brand-sub">Web · v1.0.49</div>
            </div>
            <button className="icon-btn" onClick={() => s.setSidebarOpen(false)} title="사이드바 접기">
              <Icon name="menu" size={18} />
            </button>
          </div>

          <div className="sidebar-scroll">
            <div className="side-group-label">대화</div>
            <button className="side-row" onClick={() => s.newChat()}>
              <Icon name="plus" size={17} />
              <span>새 대화</span>
            </button>
            <button className={`side-row ${s.screen === 'search' ? 'active' : ''}`} onClick={() => go('search')}>
              <Icon name="search" size={17} />
              <span>채팅 검색</span>
            </button>

            <div className="side-section-label">최근 대화 · {sorted.length}</div>
            <div className="session-list">
              {sorted.map((sess) => (
                <div
                  key={sess.id}
                  className={`session-row ${sess.id === s.activeId && s.screen === 'chat' ? 'active' : ''}`}
                  onClick={() => s.selectSession(sess.id)}
                  role="button"
                  tabIndex={0}
                  onKeyDown={(e) => e.key === 'Enter' && s.selectSession(sess.id)}
                >
                  <div className="session-main">
                    <div className="session-title">{sess.title || '새 대화'}</div>
                    <div className="session-sub">
                      {sess.messages.length ? `${sess.messages.length}개 메시지 · ${relTime(sess.updatedAt)}` : `빈 대화 · ${relTime(sess.createdAt)}`}
                    </div>
                  </div>
                  {s.busySessions.has(sess.id) && <span className="mini-spinner" />}
                  <button
                    className="row-del"
                    title="대화 삭제"
                    onClick={(e) => {
                      e.stopPropagation()
                      s.deleteSession(sess.id)
                    }}
                  >
                    <Icon name="trash" size={14} />
                  </button>
                </div>
              ))}
            </div>

            {s.busySessions.size > 0 && (
              <div className="side-running-hint">
                <span className="mini-spinner" /> {s.busySessions.size}개 방 답변 생성 중 — 다른 방으로 옮겨도 계속돼요
              </div>
            )}

            <div className="side-group-label">스튜디오</div>
            <SideItem icon="team" label="자동화" sub="멀티 에이전트 협업실" active={s.screen === 'automation'} onClick={() => go('automation')} />
            <SideItem icon="image" label="이미지" sub="나노바나나 · FLUX · Pollinations" active={s.screen === 'image'} onClick={() => go('image')} />
            <SideItem icon="artifact" label="아티팩트" sub={`코딩 결과물 ${s.artifacts.length}개`} active={s.screen === 'artifacts'} onClick={() => go('artifacts')} />

            <div className="side-group-label">설정</div>
            <SideItem icon="sparkle" label="AI 모델 & API 키" sub="제공업체 · 키 · 로컬 AI" active={s.screen === 'models'} onClick={() => go('models')} />
            <SideItem icon="agent" label="에이전트(Gem)" sub={`${s.gems.length}개 · 전용 모델 지정`} active={s.screen === 'agents'} onClick={() => go('agents')} />
            <SideItem icon="voice" label="음성 · 화면" sub="TTS · 음성인식 · 테마" active={s.screen === 'voice'} onClick={() => go('voice')} />
          </div>

          <div className="sidebar-foot">
            <button className="theme-row" onClick={toggleTheme} title={isLight ? '다크 모드로 전환' : '라이트 모드로 전환'}>
              <span className="theme-row-icon">
                <Icon name={isLight ? 'moon' : 'sun'} size={16} />
              </span>
              <span className="theme-row-text">{isLight ? '다크 모드로 전환' : '라이트 모드로 전환'}</span>
              <span className={`theme-pill ${isLight ? 'light' : 'dark'}`}>{isLight ? 'Light' : 'Dark'}</span>
            </button>
          </div>
        </div>
      </aside>
    </>
  )
}

function SideItem({ icon, label, sub, active, onClick }: { icon: IconName; label: string; sub: string; active: boolean; onClick: () => void }) {
  return (
    <button className={`side-row tall ${active ? 'active' : ''}`} onClick={onClick}>
      <Icon name={icon} size={17} />
      <span className="side-row-text">
        <span className="side-row-title">{label}</span>
        <span className="side-row-sub">{sub}</span>
      </span>
    </button>
  )
}

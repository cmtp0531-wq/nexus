import { useEffect, useRef, useState } from 'react'
import { useStore } from '../store'
import { IMAGE_ENGINES, IMAGE_RATIOS, ratioLabel } from '../lib/image'
import { Icon } from './Icons'

export function ImageStudio() {
  const s = useStore()
  const [input, setInput] = useState('')
  const [ratio, setRatio] = useState('1:1')
  const bottomRef = useRef<HTMLDivElement | null>(null)

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' })
  }, [s.images.length, s.imageBusy])

  const send = () => {
    const p = input.trim()
    if (!p || s.imageBusy) return
    setInput('')
    s.generateStudioImage(p, ratio)
  }

  const hasGemini = !!(s.keys.gemini || '').trim()
  const hasCf = !!(s.keys.cloudflare || '').trim() && !!s.settings.cfAccount.trim()

  return (
    <div className="screen">
      <header className="top-bar">
        <button className="icon-btn" onClick={() => s.setSidebarOpen(!s.sidebarOpen)} title="사이드바">
          <Icon name="menu" size={20} />
        </button>
        <div className="top-title">이미지</div>
        <div style={{ width: 36 }} />
      </header>
      <div className="screen-scroll">
        <div className="page-wrap narrow">
          <div className="page-head">
            <div>
              <h1 className="page-title">이미지 스튜디오</h1>
              <p className="page-sub">대화하듯 설명하면 이미지를 만들어요. 나노바나나(Gemini) → Cloudflare FLUX → Pollinations(키 없이 무료) 순서로 자동 폴백합니다.</p>
            </div>
            {s.images.length > 0 && (
              <button className="cbtn compact" onClick={() => s.clearImages()}>
                <Icon name="trash" size={13} /> 기록 지우기
              </button>
            )}
          </div>

          <div className="section-card">
            <div className="field-row">
              <label className="field-label">이미지 엔진</label>
              <select className="select" value={s.settings.imageEngine} onChange={(e) => s.updateSettings({ imageEngine: e.target.value as any })}>
                {IMAGE_ENGINES.map((e) => (
                  <option key={e.id} value={e.id}>{e.label}</option>
                ))}
              </select>
              <div className="muted small" style={{ marginTop: 4 }}>
                {IMAGE_ENGINES.find((e) => e.id === s.settings.imageEngine)?.note} · 지금 Gemini 키 {hasGemini ? '있음' : '없음'}, Cloudflare {hasCf ? '연결됨' : '미연결'}.
              </div>
            </div>
            <div className="row gap8 wrap">
              {Object.keys(IMAGE_RATIOS).map((r) => (
                <button key={r} className={`filter-chip ${ratio === r ? 'active' : ''}`} onClick={() => setRatio(r)} title={ratioLabel(r)}>
                  {r}
                </button>
              ))}
            </div>
          </div>

          <div className="image-thread">
            {s.images.length === 0 && (
              <div className="empty-hint large">
                <Icon name="image" size={34} />
                <div className="empty-hint-title">어떤 이미지를 만들어 볼까요?</div>
                <div>예: “파란 하늘 아래 달리는 검은 고양이, 애니메이션풍으로” · “네온 빛 가득한 미래 도시 야경 16:9”</div>
              </div>
            )}
            {s.images.map((it) =>
              it.role === 'user' ? (
                <div key={it.id} className="msg user">
                  <div className="bubble user-bubble">
                    <div className="bubble-text">{it.text}</div>
                  </div>
                </div>
              ) : (
                <div key={it.id} className="generated-card studio">
                  {it.image ? (
                    <>
                      <img src={it.image} alt={it.text} />
                      <div className="generated-meta">
                        <span className="gen-engine">{it.engine}{it.ratio ? ` · ${it.ratio}` : ''}</span>
                        <a className="cbtn compact" href={it.image} download="nox-image.png" target="_blank" rel="noreferrer">
                          <Icon name="download" size={12} /> 다운로드
                        </a>
                      </div>
                    </>
                  ) : (
                    <div className="warn-text" style={{ padding: 14, whiteSpace: 'pre-wrap' }}>{it.text}</div>
                  )}
                </div>
              ),
            )}
            {s.imageBusy && (
              <div className="generated-card studio">
                <div className="thinking-bubble">
                  <span className="dots"><i /> <i /> <i /></span>
                  이미지를 그리고 있어요…
                </div>
              </div>
            )}
            <div ref={bottomRef} style={{ height: 1 }} />
          </div>
        </div>
      </div>

      <div className="composer-wrap">
        <div className="composer">
          <textarea
            className="composer-input"
            rows={1}
            value={input}
            onChange={(e) => setInput(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.shiftKey && !(e.nativeEvent as any).isComposing) {
                e.preventDefault()
                send()
              }
            }}
            placeholder="만들고 싶은 이미지를 설명해 주세요…"
          />
          <button className="send-btn" onClick={send} disabled={!input.trim() || s.imageBusy} title="만들기">
            {s.imageBusy ? <span className="mini-spinner light" /> : <Icon name="sparkle" size={18} />}
          </button>
        </div>
        <div className="composer-hint">비율 {ratio} · 엔진 {IMAGE_ENGINES.find((e) => e.id === s.settings.imageEngine)?.label.split(' (')[0]}</div>
      </div>
    </div>
  )
}

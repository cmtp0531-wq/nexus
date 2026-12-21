import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { joinKey, splitKey, useStore } from '../store'
import type { ChatMessage, ChatSession } from '../types'
import { Icon } from './Icons'
import { NoxLogo } from './Sidebar'
import { pickGreeting } from '../lib/greetings'
import { RichMessage } from './RichBlocks'
import { ArtifactCard } from './ArtifactViewer'
import { artifactFileName, codeExtension, copyToClipboard, downloadTextFile, splitMessage } from '../lib/artifacts'
import { renderMarkdown } from '../lib/markdown'
import { IMAGE_RATIOS } from '../lib/image'
import { recognitionSupported, startRecognition, stopSpeaking } from '../lib/tts'

const SUGGESTIONS = ['오늘 할 일 계획 짜줘', '도표로 비교해 줘', '객관식 퀴즈 3문제 내줘', '슬라이더로 조작하는 시뮬레이션 만들어 줘']

function timeStr(t: number): string {
  const d = new Date(t)
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

export function ChatScreen() {
  const s = useStore()
  const session = s.activeSession
  if (!session) return null
  return <ChatView key={session.id} session={session} />
}

function ChatView({ session }: { session: ChatSession }) {
  const s = useStore()
  const sessionId = session.id
  const [input, setInput] = useState(session.draft || '')
  const [images, setImages] = useState<string[]>([])
  const [plusOpen, setPlusOpen] = useState(false)
  const [modelMenu, setModelMenu] = useState(false)
  const [gemMenu, setGemMenu] = useState(false)
  const [listening, setListening] = useState(false)
  const [greeting] = useState(() => pickGreeting(new Date().getHours()))
  const [greetShown, setGreetShown] = useState(0)
  const recRef = useRef<{ stop: () => void } | null>(null)
  const bottomRef = useRef<HTMLDivElement | null>(null)
  const taRef = useRef<HTMLTextAreaElement | null>(null)
  const fileRef = useRef<HTMLInputElement | null>(null)

  const busy = s.busySession === sessionId
  const effectiveGemId = session.gemId || s.settings.activeGemId || ''
  const gem = s.gems.find((g) => g.id === effectiveGemId) || null

  // 빈 화면 인사말 타자 모션 (26ms 간격)
  useEffect(() => {
    if (session.messages.length > 0) return
    let i = 0
    const t = setInterval(() => {
      i += 1
      setGreetShown(i)
      if (i >= greeting.length) clearInterval(t)
    }, 26)
    return () => clearInterval(t)
  }, [greeting, session.messages.length])

  // 스크롤 맨 아래로
  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: session.messages.length > 1 ? 'smooth' : 'auto', block: 'end' })
  }, [session.messages.length, busy])

  // 입력창 자동 높이
  useEffect(() => {
    const ta = taRef.current
    if (!ta) return
    ta.style.height = 'auto'
    ta.style.height = Math.min(200, ta.scrollHeight) + 'px'
  }, [input])

  useEffect(() => () => recRef.current?.stop(), [])

  const doSend = useCallback(
    (textArg?: string) => {
      const text = (textArg ?? input).trim()
      if (!text || busy) return
      setInput('')
      setImages([])
      setPlusOpen(false)
      s.updateDraft(sessionId, '')
      s.sendMessage(sessionId, text, images.length ? images : undefined)
    },
    [input, busy, images, s, sessionId],
  )

  const autoResize = () => {
    const ta = taRef.current
    if (!ta) return
    ta.style.height = 'auto'
    ta.style.height = Math.min(200, ta.scrollHeight) + 'px'
  }

  const toggleMic = () => {
    if (listening) {
      recRef.current?.stop()
      return
    }
    if (!recognitionSupported()) {
      s.showToast('이 브라우저는 음성 인식을 지원하지 않아요. Chrome · Edge에서 사용해 주세요.')
      return
    }
    setListening(true)
    recRef.current = startRecognition(
      (text, isFinal) => {
        setInput(text)
        s.updateDraft(sessionId, text)
        if (isFinal) setListening(false)
      },
      (msg) => {
        s.showToast(msg)
        setListening(false)
      },
      () => setListening(false),
    )
  }

  const attachFiles = (files: FileList | null) => {
    if (!files) return
    Array.from(files)
      .filter((f) => f.type.startsWith('image/') || f.type === 'text/plain')
      .slice(0, 4)
      .forEach((f) => {
        const reader = new FileReader()
        reader.onload = () => {
          if (typeof reader.result === 'string' && f.type.startsWith('image/')) {
            setImages((prev) => [...prev, reader.result as string].slice(0, 4))
          } else if (typeof reader.result === 'string') {
            setInput((prev) => (prev ? prev + '\n\n' : '') + `[첨부 파일: ${f.name}]\n${reader.result}`.slice(0, 12000))
          }
        }
        reader.readAsDataURL(f)
        if (f.type === 'text/plain') reader.readAsText(f)
      })
  }

  const modelSummary = (() => {
    if (s.settings.routingMode === 'single' && s.settings.singleModelKey) return s.labelForKey(s.settings.singleModelKey)
    const n = s.candidates('').length
    return n > 0 ? `자동 · ${n}개 모델` : '모델 없음'
  })()
  const autoCandidates = s.candidates('')

  const activeModes: { key: 'writingMode' | 'codingMode' | 'learningMode' | 'imageMode'; label: string }[] = [
    { key: 'writingMode', label: '글쓰기' },
    { key: 'codingMode', label: '코딩' },
    { key: 'learningMode', label: '학습' },
    { key: 'imageMode', label: '이미지 만들기' },
  ]

  const toggleMode = (key: 'writingMode' | 'codingMode' | 'learningMode' | 'imageMode') => {
    const on = !s.settings[key]
    s.updateSettings({
      writingMode: key === 'writingMode' && on,
      codingMode: key === 'codingMode' && on,
      learningMode: key === 'learningMode' && on,
      imageMode: key === 'imageMode' && on,
    })
  }

  return (
    <div className="chat-screen">
      <header className="top-bar">
        <button className="icon-btn" onClick={() => s.setSidebarOpen(!s.sidebarOpen)} title="사이드바">
          <Icon name="menu" size={20} />
        </button>
        <div className="top-center">
          <div className="model-picker-wrap">
            <button className="model-pill" onClick={() => { setModelMenu((v) => !v); setGemMenu(false) }}>
              <span>{modelSummary}</span>
              <Icon name="chevronDown" size={14} />
            </button>
            {modelMenu && (
              <>
                <div className="menu-backdrop" onClick={() => setModelMenu(false)} />
                <div className="menu-pop">
                  <button
                    className={`menu-item ${s.settings.routingMode === 'auto' ? 'active' : ''}`}
                    onClick={() => {
                      s.updateSettings({ routingMode: 'auto' })
                      setModelMenu(false)
                    }}
                  >
                    <div>
                      <div className="menu-item-title">자동 (체인 순서)</div>
                      <div className="menu-item-sub">한도에 걸리면 다음 모델로 이어서</div>
                    </div>
                    {s.settings.routingMode === 'auto' && <Icon name="check" size={15} />}
                  </button>
                  {autoCandidates.length === 0 && (
                    <button
                      className="menu-item"
                      onClick={() => {
                        setModelMenu(false)
                        s.setScreen('models')
                      }}
                    >
                      <div>
                        <div className="menu-item-title">API 키를 넣은 모델이 없어요</div>
                        <div className="menu-item-sub">설정 › AI 모델 & API 키로 이동</div>
                      </div>
                    </button>
                  )}
                  {autoCandidates.map((c) => {
                    const key = joinKey(c.p, c.m)
                    return (
                      <button
                        key={key}
                        className={`menu-item ${s.settings.routingMode === 'single' && s.settings.singleModelKey === key ? 'active' : ''}`}
                        onClick={() => {
                          s.updateSettings({ routingMode: 'single', singleModelKey: key })
                          setModelMenu(false)
                        }}
                      >
                        <div className="menu-item-title">{s.labelForKey(key)}</div>
                        {(s.settings.routingMode === 'single' && s.settings.singleModelKey === key) && <Icon name="check" size={15} />}
                      </button>
                    )
                  })}
                </div>
              </>
            )}
          </div>
        </div>
        <button className="icon-btn" disabled={!!s.busySession} onClick={() => s.newChat()} title="새 대화">
          <Icon name="plus" size={20} />
        </button>
      </header>

      {!s.online && (
        <div className="offline-banner">
          <Icon name="wifiOff" size={15} />
          오프라인 — 인터넷 연결이 없어요. 온디바이스·PC 로컬 AI만 사용할 수 있어요.
        </div>
      )}

      <div className="chat-body">
        {gem && (
          <div className="gem-bar">
            <button className="gem-chip" onClick={() => { setGemMenu((v) => !v); setModelMenu(false) }}>
              <Icon name="agent" size={14} />
              <span>에이전트 · {gem.name}</span>
              {gem.preferredModelKey && <em className="gem-model-tag">{s.labelForKey(gem.preferredModelKey).split(' · ')[0]}</em>}
              <Icon name="chevronDown" size={13} />
            </button>
            {gemMenu && (
              <>
                <div className="menu-backdrop" onClick={() => setGemMenu(false)} />
                <div className="menu-pop left">
                  <button
                    className="menu-item"
                    onClick={() => {
                      s.setSessionGem(sessionId, '')
                      s.updateSettings({ activeGemId: '' })
                      setGemMenu(false)
                    }}
                  >
                    <div>
                      <div className="menu-item-title">에이전트 역할 없이 일반 대화</div>
                      <div className="menu-item-sub">기본 NOX 로 대화</div>
                    </div>
                  </button>
                  {s.gems.map((g) => (
                    <button
                      key={g.id}
                      className={`menu-item ${g.id === effectiveGemId ? 'active' : ''}`}
                      onClick={() => {
                        s.setSessionGem(sessionId, g.id)
                        s.updateSettings({ activeGemId: g.id })
                        setGemMenu(false)
                      }}
                    >
                      <div>
                        <div className="menu-item-title">{g.name}</div>
                        <div className="menu-item-sub">{g.preferredModelKey ? s.labelForKey(g.preferredModelKey) : '자동 모델'}</div>
                      </div>
                      {g.id === effectiveGemId && <Icon name="check" size={15} />}
                    </button>
                  ))}
                  <button
                    className="menu-item"
                    onClick={() => {
                      setGemMenu(false)
                      s.setScreen('agents')
                    }}
                  >
                    <div className="menu-item-title">에이전트 만들기 · 편집</div>
                  </button>
                </div>
              </>
            )}
          </div>
        )}

        {session.messages.length === 0 ? (
          <div className="empty-chat">
            <div className="empty-logo">
              <NoxLogo size={84} />
            </div>
            <div className="empty-greeting">
              {greeting.slice(0, greetShown)}
              {greetShown < greeting.length && <span className="cursor">▍</span>}
            </div>
            <div className="suggestion-row">
              {SUGGESTIONS.map((t) => (
                <button key={t} className="suggestion-chip" onClick={() => doSend(t)} disabled={busy}>
                  {t}
                </button>
              ))}
            </div>
            {autoCandidates.length === 0 && (
              <button className="cbtn primary" style={{ marginTop: 14 }} onClick={() => s.setScreen('models')}>
                <Icon name="sparkle" size={14} /> AI 모델 & API 키 설정하러 가기
              </button>
            )}
          </div>
        ) : (
          <div className="messages">
            {session.messages.map((m) => (
              <MessageRow key={m.id} msg={m} />
            ))}
            {busy && (
              <div className="msg assistant">
                <div className="assistant-avatar">
                  <NoxLogo size={22} mono />
                </div>
                <div className="thinking-bubble">
                  <span className="dots">
                    <i /> <i /> <i />
                  </span>
                  답변을 만들고 있어요…
                </div>
              </div>
            )}
            <div ref={bottomRef} style={{ height: 1 }} />
          </div>
        )}
      </div>

      <div className="composer-wrap">
        {activeModes.some((m) => s.settings[m.key]) && (
          <div className="mode-badges">
            {activeModes.map((m) =>
              s.settings[m.key] ? (
                <span key={m.key} className="mode-badge">
                  {m.label} 켜짐
                  <button onClick={() => s.updateSettings({ [m.key]: false } as any)} title="끄기">
                    <Icon name="close" size={11} />
                  </button>
                </span>
              ) : null,
            )}
            {s.settings.imageMode && (
              <span className="ratio-chips">
                {Object.keys(IMAGE_RATIOS).map((r) => (
                  <button
                    key={r}
                    className={`ratio-chip ${(s.settings.imageRatio || '1:1') === r ? 'active' : ''}`}
                    onClick={() => s.updateSettings({ imageRatio: r })}
                  >
                    {r}
                  </button>
                ))}
              </span>
            )}
          </div>
        )}

        {images.length > 0 && (
          <div className="attach-row">
            {images.map((src, i) => (
              <div className="attach-chip" key={i}>
                <img src={src} alt="첨부" />
                <button onClick={() => setImages((prev) => prev.filter((_, j) => j !== i))}>
                  <Icon name="close" size={12} />
                </button>
              </div>
            ))}
          </div>
        )}

        {plusOpen && (
          <>
            <div className="menu-backdrop" onClick={() => setPlusOpen(false)} />
            <div className="plus-sheet">
              <div className="plus-sheet-title">능력 · 도구</div>
              <PlusRow icon="edit" title="글쓰기" sub="독후감·에세이·보고서·기사·대본·메일 — 문서 박스로 완성" on={!!s.settings.writingMode} onClick={() => toggleMode('writingMode')} />
              <PlusRow icon="code" title="코딩" sub="요구사항 분석 → 설계 → 코드 → 아티팩트" on={!!s.settings.codingMode} onClick={() => toggleMode('codingMode')} />
              <PlusRow icon="agent" title="학습" sub="답을 바로 주지 않고 로드맵·힌트로 스스로 풀게 이끄는 학습 코치" on={!!s.settings.learningMode} onClick={() => toggleMode('learningMode')} />
              <PlusRow icon="image" title="이미지 만들기" sub="채팅처럼 말하면 바로 이미지를 만들고 이어서 수정해요" on={!!s.settings.imageMode} onClick={() => toggleMode('imageMode')} />
              <div className="plus-divider" />
              <PlusRow icon="plus" title="사진·파일 첨부" sub="이미지는 비전 모델에 함께 보내요" on={false} onClick={() => { fileRef.current?.click(); setPlusOpen(false) }} />
            </div>
          </>
        )}
        <input ref={fileRef} type="file" accept="image/*,.txt,text/plain" multiple hidden onChange={(e) => { attachFiles(e.target.files); e.target.value = '' }} />

        <div className="composer">
          <button className="icon-btn composer-plus" onClick={() => setPlusOpen((v) => !v)} title="도구">
            <Icon name="plus" size={20} />
          </button>
          <textarea
            ref={taRef}
            className="composer-input"
            rows={1}
            value={input}
            placeholder={s.settings.imageMode ? '만들고 싶은 이미지를 설명해 주세요…' : '메시지를 입력하세요'}
            onChange={(e) => {
              setInput(e.target.value)
              s.updateDraft(sessionId, e.target.value)
              autoResize()
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.shiftKey && !(e.nativeEvent as any).isComposing) {
                e.preventDefault()
                doSend()
              }
            }}
          />
          <button className={`icon-btn mic-btn ${listening ? 'listening' : ''}`} onClick={toggleMic} title="음성 입력">
            <Icon name="mic" size={19} />
          </button>
          <button className="send-btn" disabled={busy || !input.trim()} onClick={() => doSend()} title="보내기">
            {busy ? <span className="mini-spinner light" /> : <Icon name="send" size={18} />}
          </button>
        </div>
        <div className="composer-hint">Enter 전송 · Shift+Enter 줄바꿈 · 모든 설정은 이 브라우저에만 저장돼요</div>
      </div>
    </div>
  )
}

function PlusRow({ icon, title, sub, on, onClick }: { icon: any; title: string; sub: string; on: boolean; onClick: () => void }) {
  return (
    <button className={`plus-row ${on ? 'on' : ''}`} onClick={onClick}>
      <span className="plus-icon">
        <Icon name={icon} size={16} />
      </span>
      <span className="plus-text">
        <span className="plus-title">{title}</span>
        <span className="plus-sub">{sub}</span>
      </span>
      {on && <Icon name="check" size={16} />}
    </button>
  )
}

function MessageRow({ msg }: { msg: ChatMessage }) {
  const s = useStore()
  const fresh = s.freshIds.has(msg.id) && msg.role === 'assistant' && msg.text.length > 0
  const [shown, setShown] = useState(fresh ? 0 : msg.text.length)

  useEffect(() => {
    if (msg.role !== 'assistant') return
    if (!fresh) {
      setShown(msg.text.length)
      return
    }
    const len = msg.text.length
    const ticks = Math.min(len, 450)
    const step = Math.max(1, Math.ceil(len / ticks))
    const interval = len <= 450 ? 22 : 14
    let i = 0
    setShown(0)
    const t = setInterval(() => {
      i += step
      if (i >= len) {
        clearInterval(t)
        setShown(len)
        s.clearFresh(msg.id)
      } else {
        setShown(i)
      }
    }, interval)
    return () => clearInterval(t)
  }, [fresh, msg.id, msg.text, msg.role, s])

  if (msg.role === 'user') {
    return (
      <div className="msg user">
        <div className="bubble user-bubble">
          {msg.images && msg.images.length > 0 && (
            <div className="bubble-images">
              {msg.images.map((src, i) => (
                <img key={i} src={src} alt="첨부 이미지" />
              ))}
            </div>
          )}
          <div className="bubble-text">{msg.text}</div>
        </div>
        <div className="msg-time">{timeStr(msg.time)}</div>
      </div>
    )
  }

  const typing = fresh && shown < msg.text.length
  const parts = useMemo(() => (typing ? [] : splitMessage(msg.text)), [typing, msg.text])
  let codeIdx = 0

  return (
    <div className={`msg assistant ${msg.error ? 'error' : ''}`}>
      <div className="assistant-avatar">
        <NoxLogo size={24} mono />
      </div>
      <div className="assistant-content">
        {msg.generated && msg.generated.length > 0 && (
          <div className="generated-grid">
            {msg.generated.map((g, i) => (
              <div key={i} className="generated-card">
                <img src={g.url} alt={g.prompt} loading="lazy" />
                <div className="generated-meta">
                  <span className="gen-engine">{g.engine}{g.ratio ? ` · ${g.ratio}` : ''}</span>
                  <a className="cbtn compact" href={g.url} download={`nox-image-${i + 1}.png`} target="_blank" rel="noreferrer">
                    <Icon name="download" size={12} /> 저장
                  </a>
                </div>
                <div className="generated-prompt">{g.prompt}</div>
              </div>
            ))}
          </div>
        )}
        {msg.text && typing && (
          <div className="md typing-text">
            {msg.text.slice(0, shown)}
            <span className="cursor">▍</span>
          </div>
        )}
        {msg.text && !typing && (
          <>
            {parts.map((p, i) => {
              if (p.kind === 'text') return <RichMessage key={i} text={p.text} onToast={s.showToast} />
              const ext = codeExtension(p.block.lang, p.block.code)
              if (ext !== 'txt' && p.block.code.trim().length >= 24) {
                const name = artifactFileName(p.block, codeIdx++)
                return <ArtifactCard key={i} name={name} source={p.block.code} onOpen={() => s.openViewer(name, p.block.code, 'preview')} />
              }
              return (
                <pre key={i} className="code-inline">
                  <code>{p.block.code}</code>
                </pre>
              )
            })}
          </>
        )}
        {msg.notes && msg.notes.length > 0 && (
          <details className="notes-box">
            <summary>다른 모델 {msg.notes.length}개는 건너뛰었어요</summary>
            {msg.notes.map((n, i) => (
              <div key={i} className="note-row">
                <b>{n.label}</b> — {n.text}
              </div>
            ))}
          </details>
        )}
        <div className="msg-meta">
          {msg.modelLabel && <span className="model-tag">{msg.modelLabel}</span>}
          <span className="msg-time">{timeStr(msg.time)}</span>
          {msg.text && (
            <>
              <button className="meta-btn" title="복사" onClick={async () => { const ok = await copyToClipboard(msg.text); s.showToast(ok ? '복사했어요' : '복사하지 못했어요') }}>
                <Icon name="copy" size={13} />
              </button>
              <button className="meta-btn" title="음성으로 듣기" onClick={() => s.speakReply(msg)}>
                <Icon name="speaker" size={13} />
              </button>
            </>
          )}
        </div>
      </div>
    </div>
  )
}

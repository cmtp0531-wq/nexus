import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react'
import { REACTION_EMOJIS, joinKey, useStore } from '../store'
import type { ChatMessage, ChatSession } from '../types'
import { Icon } from './Icons'
import { NoxLogo } from './Sidebar'
import { pickGreeting } from '../lib/greetings'
import { InlineChartCard, RichMessage } from './RichBlocks'
import { ArtifactCard } from './ArtifactViewer'
import { artifactFileName, codeExtension, copyToClipboard, splitMessage } from '../lib/artifacts'
import { hasRichContent, inlineChartTitle, isInlineChart } from '../lib/rich'
import { IMAGE_RATIOS } from '../lib/image'
import { recognitionSupported, startRecognition, getSpeechProgress, subscribeSpeech, mapSpokenToDisplay } from '../lib/tts'
import { PURPOSE_COLOR, type PromptPurpose } from '../lib/routing'

const SUGGESTIONS = ['오늘 할 일 계획 짜줘', 'AI 트렌드 자료조사 보고서 써줘', '도표로 비교해 줘', '객관식 퀴즈 3문제 내줘']

const VOICE_SYNC_WAIT_MS = 5000
/** 1.0.49 — 타이핑이 끝난 말풍선 키(메시지 id+시각). 화면을 다시 열어도 다시 타이핑하지 않는다 */
const finishedTyping = new Set<string>()

/** 1.0.49 — 타이핑 글자 수 단조 증가 (썼다 지워졌다 하는 현상 방지) */
function monotonicTyped(current: number, target: number, max: number): number {
  return Math.max(current, Math.max(0, Math.min(max, target)))
}

const sleep = (ms: number) => new Promise<void>((r) => window.setTimeout(r, ms))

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
  const [replyTo, setReplyTo] = useState<{ sender: string; text: string } | null>(null)
  const [greeting] = useState(() => pickGreeting(new Date().getHours()))
  const [greetShown, setGreetShown] = useState(0)
  const recRef = useRef<{ stop: () => void } | null>(null)
  const bottomRef = useRef<HTMLDivElement | null>(null)
  const taRef = useRef<HTMLTextAreaElement | null>(null)
  const fileRef = useRef<HTMLInputElement | null>(null)

  const busy = s.busySessions.has(sessionId)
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
      const rt = replyTo
      setReplyTo(null)
      s.updateDraft(sessionId, '')
      s.sendMessage(sessionId, text, images.length ? images : undefined, rt ? { replyTo: rt } : undefined)
    },
    [input, busy, images, replyTo, s, sessionId],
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

  // 1.0.42 — 능력 중복 선택: 각 능력은 서로 독립적으로 켜고 끌 수 있다
  const st = s.settings
  const assistOn = st.promptAssistEnabled !== false
  const abilities: { key: string; label: string; on: boolean; off: () => void }[] = [
    { key: 'coding', label: '코딩 모드', on: !!st.codingMode, off: () => s.updateSettings({ codingMode: false }) },
    { key: 'deep', label: '깊게 생각하기', on: !!st.deepThink, off: () => s.updateSettings({ deepThink: false }) },
    { key: 'writing', label: '글쓰기 켜짐', on: !!st.writingMode, off: () => s.updateSettings({ writingMode: false }) },
    { key: 'search', label: '검색 켜짐', on: st.searchMode === 'search', off: () => s.updateSettings({ searchMode: 'off' }) },
    { key: 'research', label: '심층리서치 켜짐', on: st.searchMode === 'deep', off: () => s.updateSettings({ searchMode: 'off' }) },
    { key: 'learning', label: '학습 켜짐', on: !!st.learningMode, off: () => s.updateSettings({ learningMode: false }) },
  ].filter((a) => a.on)

  const toggleSearch = (mode: 'search' | 'deep') => {
    s.updateSettings({ searchMode: s.settings.searchMode === mode ? 'off' : mode })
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
                      <div className="menu-item-title">자동 (2단계 판별 → 전문 모델 라우팅)</div>
                      <div className="menu-item-sub">일상 대화는 가장 빠른 모델 · 조사·코딩·글쓰기·학습은 전문 모델로</div>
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
        <button className="icon-btn" onClick={() => s.newChat()} title="새 대화 (다른 방이 답변 중이어도 새 대화를 열 수 있어요)">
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
              <MessageRow key={m.id} msg={m} onReply={(msg) => setReplyTo({ sender: msg.role === 'user' ? '나' : (s.settings.agentName || 'NOX'), text: msg.text.replace(/\s+/g, ' ').slice(0, 140) })} />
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
        {abilities.length > 0 && (
          <div className="mode-badges">
            {abilities.map((a) => (
              <span key={a.key} className="mode-badge">
                {a.label}
                <button onClick={a.off} title="끄기">
                  <Icon name="close" size={11} />
                </button>
              </span>
            ))}
            {s.settings.imageMode && (
              <>
                <span className="mode-badge">
                  이미지 만들기 켜짐
                  <button onClick={() => s.updateSettings({ imageMode: false })} title="끄기">
                    <Icon name="close" size={11} />
                  </button>
                </span>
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
              </>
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
              <div className="plus-sheet-title">능력 · 여러 개를 동시에 켜서 조합할 수 있어요</div>
              <PlusRow icon="edit" title="글쓰기" sub="독후감·에세이·보고서·기사·대본·메일 — 문체와 구성을 다듬어 써요" on={!!st.writingMode} onClick={() => s.updateSettings({ writingMode: !st.writingMode })} />
              <PlusRow icon="search" title="검색" sub="빠른 웹 검색 — 상위 2~3개 자료의 핵심만 읽고 출처 번호로 답해요" on={st.searchMode === 'search'} onClick={() => toggleSearch('search')} />
              <PlusRow icon="doc" title="심층리서치" sub="여러 자료를 정독 → 4단 구조(요약·분석·리스크·출처)의 리서치 보고서" on={st.searchMode === 'deep'} onClick={() => toggleSearch('deep')} />
              <PlusRow icon="sparkle" title="깊게 생각하기" sub="여러 AI가 병렬로 분석하고 하나로 종합해요" on={!!st.deepThink} onClick={() => s.updateSettings({ deepThink: !st.deepThink })} />
              <PlusRow icon="code" title="코딩" sub="요구사항 분석 → 설계 → 코드 → 아티팩트" on={!!st.codingMode} onClick={() => s.updateSettings({ codingMode: !st.codingMode })} />
              <PlusRow icon="image" title="이미지 만들기" sub="채팅처럼 말하면 바로 이미지를 만들고 이어서 수정해요" on={!!st.imageMode} onClick={() => s.updateSettings({ imageMode: !st.imageMode })} />
              <PlusRow icon="agent" title="학습" sub="답을 바로 주지 않고 2~3단계 로드맵·힌트로 스스로 풀게 이끄는 학습 코치" on={!!st.learningMode} onClick={() => s.updateSettings({ learningMode: !st.learningMode })} />
              <PlusRow
                icon="sparkle"
                title="✨ 프롬프트 보조"
                sub="목적(자료조사·코딩·글쓰기·학습·일반대화)에 맞게 요청을 구조화·보강해 AI 에 넘겨요 · 화면 말풍선엔 원문 그대로"
                on={assistOn}
                onClick={() => s.updateSettings({ promptAssistEnabled: !assistOn })}
              />
              <div className="plus-divider" />
              <PlusRow icon="plus" title="사진·파일 첨부" sub="이미지는 비전 모델에 함께 보내요" on={false} onClick={() => { fileRef.current?.click(); setPlusOpen(false) }} />
            </div>
          </>
        )}
        <input ref={fileRef} type="file" accept="image/*,.txt,text/plain" multiple hidden onChange={(e) => { attachFiles(e.target.files); e.target.value = '' }} />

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
          <button className="icon-btn composer-plus" onClick={() => setPlusOpen((v) => !v)} title="능력 · 도구">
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
        <div className="composer-hint">
          Enter 전송 · Shift+Enter 줄바꿈 · ✨ 프롬프트 보조 {assistOn ? '켜짐' : '꺼짐'} · 모든 설정은 이 브라우저에만 저장돼요
        </div>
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

function QuoteBlock({ who, text }: { who: string; text: string }) {
  return (
    <div className="quote-block">
      <div className="quote-who">↩ {who}</div>
      <div className="quote-text">{text}</div>
    </div>
  )
}

function ReactionBar({ reactions, onToggle }: { reactions?: string[]; onToggle: (emoji: string) => void }) {
  const [open, setOpen] = useState(false)
  const list = reactions || []
  return (
    <div className="reaction-bar">
      {list.map((e) => (
        <button key={e} className="reaction-chip on" onClick={() => onToggle(e)} title="눌러서 반응 빼기">
          {e}
        </button>
      ))}
      <div className="reaction-add-wrap">
        <button className="reaction-chip add" onClick={() => setOpen((v) => !v)} title="이모지 반응 달기">
          ＋
        </button>
        {open && (
          <>
            <div className="menu-backdrop" onClick={() => setOpen(false)} />
            <div className="reaction-picker">
              {REACTION_EMOJIS.map((e) => (
                <button key={e} onClick={() => { onToggle(e); setOpen(false) }}>
                  {e}
                </button>
              ))}
            </div>
          </>
        )}
      </div>
    </div>
  )
}

function MessageRow({ msg, onReply }: { msg: ChatMessage; onReply: (m: ChatMessage) => void }) {
  const s = useStore()
  const sessionId = s.activeSession?.id || ''
  const clearFresh = s.clearFresh
  const toggleReaction = s.toggleReaction
  const agentName = s.settings.agentName || 'NOX'
  const voiceOn = !!s.settings.autoReadReplies

  const fresh = s.freshIds.has(msg.id) && msg.role === 'assistant' && msg.text.length > 0
  const typingKey = `${msg.id}_${msg.time}`
  const eligible = useMemo(
    () => fresh && !!msg.text && !finishedTyping.has(typingKey) && !msg.text.includes('```') && !hasRichContent(msg.text) && !(msg.generated && msg.generated.length),
    [fresh, msg.text, typingKey],
  )
  const [shown, setShown] = useState(eligible ? 0 : msg.text.length)
  const typedRef = useRef(eligible ? 0 : msg.text.length)
  const speech = useSyncExternalStore(subscribeSpeech, getSpeechProgress, getSpeechProgress)

  useEffect(() => {
    if (msg.role !== 'assistant') return
    if (!fresh) {
      typedRef.current = msg.text.length
      setShown(msg.text.length)
      return
    }
    if (!eligible) {
      typedRef.current = msg.text.length
      setShown(msg.text.length)
      finishedTyping.add(typingKey)
      clearFresh(msg.id)
      return
    }
    let cancelled = false
    const len = msg.text.length
    const setTyped = (target: number) => {
      const next = monotonicTyped(typedRef.current, target, len)
      if (next !== typedRef.current) {
        typedRef.current = next
        setShown(next)
      }
      return next
    }
    ;(async () => {
      let synced = false
      // 1.0.49 — 음성이 켜져 있으면 실제 재생이 시작될 때까지 최대 5초 기다렸다가,
      //          실제 재생 위치(spokenChars)를 화면 본문에 비율 매핑해 한 글자씩 따라간다.
      if (voiceOn) {
        const deadline = Date.now() + VOICE_SYNC_WAIT_MS
        while (!cancelled) {
          const st = getSpeechProgress()
          if (st.finishedMessageId === msg.id) {
            setTyped(len)
            synced = true
            break
          }
          if (st.messageId !== msg.id) break
          if (st.startedAt > 0) {
            const target = mapSpokenToDisplay(msg.text, st.spokenChars, st.totalChars)
            setTyped(target)
            if (typedRef.current >= len) { synced = true; break }
          } else if (Date.now() > deadline) {
            break
          }
          await sleep(33)
        }
      }
      if (!cancelled && !synced && typedRef.current < len) {
        // 음성이 꺼졌거나 5초 안에 시작되지 않으면 빠른 타자(22ms/14ms)로 폴백
        const ticks = Math.min(len, 450)
        const step = Math.max(1, Math.ceil(len / ticks))
        const interval = len <= 450 ? 22 : 14
        while (!cancelled && typedRef.current < len) {
          await sleep(interval)
          setTyped(typedRef.current + step)
        }
      }
      if (!cancelled) {
        setTyped(len)
        finishedTyping.add(typingKey)
        clearFresh(msg.id)
      }
    })()
    return () => { cancelled = true }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [eligible, fresh, msg.id, msg.text, msg.role, typingKey, clearFresh, voiceOn])

  if (msg.role === 'user') {
    return (
      <div className="msg user">
        <div className="bubble user-bubble">
          {msg.replyTo && <QuoteBlock who={msg.replyTo.sender} text={msg.replyTo.text} />}
          {msg.images && msg.images.length > 0 && (
            <div className="bubble-images">
              {msg.images.map((src, i) => (
                <img key={i} src={src} alt="첨부 이미지" />
              ))}
            </div>
          )}
          <div className="bubble-text">{msg.text}</div>
        </div>
        <div className="msg-user-foot">
          <ReactionBar reactions={msg.reactions} onToggle={(e) => toggleReaction(sessionId, msg.id, e)} />
          <button className="msg-reply-btn" onClick={() => onReply(msg)}>↩ 답글</button>
          <span className="msg-time">{timeStr(msg.time)}</span>
        </div>
      </div>
    )
  }

  const typing = eligible && shown < msg.text.length
  const parts = useMemo(() => (typing ? [] : splitMessage(msg.text)), [typing, msg.text])
  let codeIdx = 0
  const speaking = speech.speaking && speech.messageId === msg.id
  const purposeColor = msg.purposeKey ? PURPOSE_COLOR[msg.purposeKey as PromptPurpose] || 'green' : ''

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
              // 1.0.47 — 짧은 SVG·HTML 차트/시뮬레이션 코드는 말풍선 안에 바로 그린다
              if (isInlineChart(p.block.lang, p.block.code)) {
                return <InlineChartCard key={i} title={inlineChartTitle(p.block.code)} source={p.block.code} />
              }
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
        {msg.sources && msg.sources.length > 0 && (
          <details className="sources-box">
            <summary>
              <Icon name="search" size={12} /> 웹 검색 출처 {msg.sources.length}개
            </summary>
            {msg.sources.map((src, i) => (
              <div key={i} className="source-row">
                <a href={src.url} target="_blank" rel="noreferrer">
                  [{i + 1}] {src.title}
                </a>
                <div className="source-snippet">{src.snippet}</div>
              </div>
            ))}
          </details>
        )}
        {msg.notes && msg.notes.length > 0 && (
          <details className="notes-box">
            <summary>참여 AI 분석·건너뜀 {msg.notes.length}건</summary>
            {msg.notes.map((n, i) => (
              <div key={i} className="note-row">
                <b>{n.label}</b> — {n.text.slice(0, 400)}
              </div>
            ))}
          </details>
        )}
        <div className="msg-meta">
          {msg.purposeLabel && <span className={`purpose-tag ${purposeColor}`}>{msg.purposeLabel}</span>}
          {msg.modelLabel && <span className="model-tag">{msg.modelLabel}</span>}
          <span className="msg-time">{timeStr(msg.time)}</span>
          {msg.text && (
            <>
              <button className="meta-btn" title="복사" onClick={async () => { const ok = await copyToClipboard(msg.text); s.showToast(ok ? '복사했어요' : '복사하지 못했어요') }}>
                <Icon name="copy" size={13} />
              </button>
              <button className={`meta-btn ${speaking ? 'speaking' : ''}`} title="음성으로 듣기" onClick={() => s.speakReply(msg)}>
                <Icon name="speaker" size={13} />
              </button>
              <button className="meta-btn" title="답글" onClick={() => onReply(msg)}>
                ↩
              </button>
            </>
          )}
          <ReactionBar reactions={msg.reactions} onToggle={(e) => toggleReaction(sessionId, msg.id, e)} />
        </div>
      </div>
    </div>
  )
}

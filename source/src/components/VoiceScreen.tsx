import { useEffect, useState } from 'react'
import { useStore } from '../store'
import type { ThemeMode } from '../types'
import { ELEVEN_MODELS, FISH_MODELS, TTS_ENGINES, listVoices, recognitionSupported, speechSupported, stopSpeaking, speakText } from '../lib/tts'
import { Icon } from './Icons'

export function ThemeSegmented({ value, onChange }: { value: ThemeMode; onChange: (v: ThemeMode) => void }) {
  return (
    <div className="segmented">
      <button className={value === 'dark' ? 'active' : ''} onClick={() => onChange('dark')}>
        <Icon name="moon" size={13} /> 다크
      </button>
      <button className={value === 'light' ? 'active' : ''} onClick={() => onChange('light')}>
        <Icon name="sun" size={13} /> 라이트
      </button>
      <button className={value === 'system' ? 'active' : ''} onClick={() => onChange('system')}>
        시스템
      </button>
    </div>
  )
}

const TEST_SENTENCE = '안녕하세요, NOX예요. 이 목소리로 답변을 읽어 드릴게요.'

export function VoiceScreen() {
  const s = useStore()
  const st = s.settings
  const [elKey, setElKey] = useState(s.keys.elevenlabs || '')
  const [fishKey, setFishKey] = useState(s.keys.fish_audio || '')
  const [voiceCount, setVoiceCount] = useState(0)

  useEffect(() => {
    const scan = () => setVoiceCount(listVoices().filter((v) => /^ko/i.test(v.lang)).length)
    scan()
    if (speechSupported()) {
      window.speechSynthesis.onvoiceschanged = scan
    }
    return () => {
      if (speechSupported()) window.speechSynthesis.onvoiceschanged = null
    }
  }, [])

  const testSpeak = () => {
    stopSpeaking()
    speakText(TEST_SENTENCE, s.settings, { ...s.keys, elevenlabs: elKey, fish_audio: fishKey }).catch((e) => s.showToast(String(e?.message || e)))
  }

  return (
    <div className="screen">
      <header className="top-bar">
        <button className="icon-btn" onClick={() => s.setSidebarOpen(!s.sidebarOpen)} title="사이드바">
          <Icon name="menu" size={20} />
        </button>
        <div className="top-title">음성 · 화면</div>
        <div style={{ width: 36 }} />
      </header>
      <div className="screen-scroll">
        <div className="page-wrap">
          <div className="page-head">
            <div>
              <h1 className="page-title">음성 · 화면</h1>
              <p className="page-sub">다크/라이트 테마, 글씨 크기, 음성 합성(TTS)과 음성 인식을 설정해요.</p>
            </div>
          </div>

          <div className="section-card">
            <div className="section-title-row">
              <div>
                <div className="section-title">화면 테마</div>
                <div className="section-sub">다크(#131316) ↔ 클로드풍 라이트(#FAF9F6 · #FFFFFF · #2563EB)를 즉시 전환해요.</div>
              </div>
              <ThemeSegmented value={st.themeMode} onChange={(v) => s.updateSettings({ themeMode: v })} />
            </div>
            <div className="field-row" style={{ marginTop: 14 }}>
              <div className="row between">
                <label className="field-label">글씨 크기 ({Math.round((st.fontScale || 1) * 100)}%)</label>
                <button className="link-btn" onClick={() => s.updateSettings({ fontScale: 1 })}>기본값</button>
              </div>
              <input
                type="range"
                className="slider"
                min={0.85}
                max={1.45}
                step={0.05}
                value={st.fontScale || 1}
                onChange={(e) => s.updateSettings({ fontScale: parseFloat(e.target.value) })}
              />
              <div className="scale-preview">이 크기로 채팅·제목·설정 글씨가 바뀌어요. 가나다 ABC 123</div>
            </div>
          </div>

          <div className="section-card">
            <div className="section-title">음성 합성 (TTS)</div>
            <div className="section-sub">답변 아래 스피커 버튼을 누르면 읽어 줘요. 엔진은 언제든 바꿀 수 있어요.</div>
            <div className="chip-row">
              {TTS_ENGINES.map((e) => (
                <button key={e.id} className={`filter-chip ${st.ttsEngine === e.id ? 'active' : ''}`} onClick={() => s.updateSettings({ ttsEngine: e.id })}>
                  {e.label}
                </button>
              ))}
            </div>

            {st.ttsEngine === 'system' && (
              <div className="sub-card">
                <div className="field-row">
                  <label className="field-label">목소리 성별</label>
                  <div className="segmented">
                    <button className={st.ttsGender === 'female' ? 'active' : ''} onClick={() => s.updateSettings({ ttsGender: 'female' })}>여성</button>
                    <button className={st.ttsGender === 'male' ? 'active' : ''} onClick={() => s.updateSettings({ ttsGender: 'male' })}>남성</button>
                  </div>
                </div>
                <div className="field-row">
                  <div className="row between">
                    <label className="field-label">음높이 (피치) {st.ttsPitch.toFixed(2)}</label>
                    <button className="link-btn" onClick={() => s.updateSettings({ ttsPitch: 1 })}>기본값</button>
                  </div>
                  <input type="range" className="slider" min={0.6} max={1.5} step={0.05} value={st.ttsPitch} onChange={(e) => s.updateSettings({ ttsPitch: parseFloat(e.target.value) })} />
                </div>
                <div className="field-row">
                  <div className="row between">
                    <label className="field-label">말하기 속도 {st.ttsRate.toFixed(2)}×</label>
                    <button className="link-btn" onClick={() => s.updateSettings({ ttsRate: 1 })}>기본값</button>
                  </div>
                  <input type="range" className="slider" min={0.7} max={1.4} step={0.05} value={st.ttsRate} onChange={(e) => s.updateSettings({ ttsRate: parseFloat(e.target.value) })} />
                </div>
                <div className="muted small">
                  {speechSupported()
                    ? `이 브라우저에서 한국어 음성 ${voiceCount}개를 찾았어요. 남성/여성 선택에 맞춰 목소리와 피치를 자동으로 보정합니다.`
                    : '이 브라우저는 Web Speech 음성 합성을 지원하지 않아요. ElevenLabs 또는 Fish Audio 키를 넣어 주세요.'}
                </div>
              </div>
            )}

            {st.ttsEngine === 'elevenlabs' && (
              <div className="sub-card">
                <div className="field-row">
                  <label className="field-label">ElevenLabs API 키 {(s.keys.elevenlabs || '').trim() && <span className="saved-hint">저장됨</span>}</label>
                  <div className="field-with-actions">
                    <input className="field" type="password" value={elKey} onChange={(e) => setElKey(e.target.value)} placeholder="xi-api-key" autoComplete="off" />
                    <button className="cbtn primary" onClick={() => { s.setKey('elevenlabs', elKey); s.showToast('ElevenLabs 키를 저장했어요') }}>
                      <Icon name="check" size={14} /> 저장
                    </button>
                  </div>
                  <a className="link-btn" href="https://elevenlabs.io/app/settings/api-keys" target="_blank" rel="noreferrer">키 발급 페이지 <Icon name="external" size={12} /></a>
                </div>
                <div className="field-row">
                  <label className="field-label">Voice ID <span className="muted small">(비워 두면 브라우저 음성으로 대체돼요)</span></label>
                  <div className="field-with-actions">
                    <input className="field" value={st.elevenVoiceId} onChange={(e) => s.updateSettings({ elevenVoiceId: e.target.value.trim() })} placeholder="예: JBFqnCBsd6RMkjVDRZzb" />
                    <button className="cbtn primary" onClick={() => s.showToast('저장됐어요')}>
                      <Icon name="check" size={14} /> 저장
                    </button>
                  </div>
                </div>
                <div className="field-row">
                  <label className="field-label">모델</label>
                  <select className="select" value={st.elevenModelId} onChange={(e) => s.updateSettings({ elevenModelId: e.target.value })}>
                    {ELEVEN_MODELS.map((m) => (
                      <option key={m.id} value={m.id}>{m.label}</option>
                    ))}
                  </select>
                </div>
                <div className="muted small">월 크레딧을 다 쓰면 HTTP 401 quota_exceeded가 나와요 — 그때는 브라우저 기본 음성으로 자동 대체됩니다.</div>
              </div>
            )}

            {st.ttsEngine === 'fish' && (
              <div className="sub-card">
                <div className="field-row">
                  <label className="field-label">Fish Audio API 키 {(s.keys.fish_audio || '').trim() && <span className="saved-hint">저장됨</span>}</label>
                  <div className="field-with-actions">
                    <input className="field" type="password" value={fishKey} onChange={(e) => setFishKey(e.target.value)} placeholder="Fish Audio API 키" autoComplete="off" />
                    <button className="cbtn primary" onClick={() => { s.setKey('fish_audio', fishKey); s.showToast('Fish Audio 키를 저장했어요') }}>
                      <Icon name="check" size={14} /> 저장
                    </button>
                  </div>
                  <a className="link-btn" href="https://fish.audio/app/api-keys/" target="_blank" rel="noreferrer">키 발급 페이지 <Icon name="external" size={12} /></a>
                </div>
                <div className="field-row">
                  <label className="field-label">Voice ID (reference_id)</label>
                  <div className="field-with-actions">
                    <input className="field" value={st.fishVoiceId} onChange={(e) => s.updateSettings({ fishVoiceId: e.target.value.trim() })} placeholder="비우면 기본 목소리" />
                    <button className="cbtn primary" onClick={() => s.showToast('저장됐어요')}>
                      <Icon name="check" size={14} /> 저장
                    </button>
                  </div>
                </div>
                <div className="field-row">
                  <label className="field-label">모델</label>
                  <select className="select" value={st.fishModel} onChange={(e) => s.updateSettings({ fishModel: e.target.value })}>
                    {FISH_MODELS.map((m) => (
                      <option key={m.id} value={m.id}>{m.label}</option>
                    ))}
                  </select>
                </div>
              </div>
            )}

            <div className="row gap8 wrap mt12">
              <button className="cbtn primary" onClick={testSpeak}>
                <Icon name="speaker" size={14} /> 테스트 재생
              </button>
              <button className="cbtn" onClick={() => stopSpeaking()}>
                <Icon name="stop" size={14} /> 멈춤
              </button>
              <label className="toggle-row">
                <input type="checkbox" checked={!!st.autoReadReplies} onChange={(e) => s.updateSettings({ autoReadReplies: e.target.checked })} />
                <span>답변을 자동으로 읽어 주기</span>
              </label>
            </div>
          </div>

          <div className="section-card">
            <div className="section-title">음성 인식 (마이크 입력)</div>
            <div className="section-sub">채팅 입력창의 마이크 버튼을 누르고 말하면 글로 바꿔 줘요 (한국어 · Web Speech API).</div>
            <div className="notice-box">
              <Icon name="mic" size={15} />
              <div>
                {recognitionSupported()
                  ? '이 브라우저는 음성 인식을 지원해요. Chrome·Edge에서 가장 안정적으로 동작하고, 마이크 권한을 허용하면 바로 쓸 수 있어요.'
                  : '이 브라우저는 음성 인식(Web Speech)을 지원하지 않아요. Chrome · Edge에서 열어 주세요.'}
              </div>
            </div>
          </div>

          <div className="section-card">
            <div className="section-title">에이전트 표시 이름</div>
            <div className="section-sub">대화에서 NOX가 스스로를 부르는 이름이에요.</div>
            <div className="field-with-actions">
              <input
                className="field"
                value={st.agentName}
                maxLength={24}
                onChange={(e) => s.updateSettings({ agentName: e.target.value })}
                placeholder="NOX"
              />
              <button className="cbtn primary" onClick={() => { if (!st.agentName.trim()) s.updateSettings({ agentName: 'NOX' }); s.showToast('저장됐어요') }}>
                <Icon name="check" size={14} /> 저장
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  )
}

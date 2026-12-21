import { useEffect, useMemo, useState } from 'react'
import { joinKey, splitKey, useStore } from '../store'
import type { ModelInfo, Provider } from '../types'
import {
  LMSTUDIO, LOCAL_ONDEVICE_ID, OLLAMA, PC_AI_CUSTOM, PC_PRESETS, WEB_LLM_MODELS, guessVision, resolvePcBaseUrl,
} from '../lib/providers'
import { Icon } from './Icons'
import { ThemeSegmented } from './VoiceScreen'

export function ModelsScreen() {
  const s = useStore()
  const [addProvider, setAddProvider] = useState('')
  const [addModel, setAddModel] = useState('')

  const theme = s.settings.themeMode
  const addableProviders = s.providers.filter((p) => p.id !== LOCAL_ONDEVICE_ID && p.models.length > 0)
  const selProvider = addableProviders.find((p) => p.id === addProvider) || addableProviders[0]
  const selModels = selProvider?.models || []

  useEffect(() => {
    if (!addProvider && addableProviders[0]) setAddProvider(addableProviders[0].id)
  }, [addProvider, addableProviders])

  const addToChain = () => {
    if (!selProvider || !addModel) return
    if (s.settings.chain.some((c) => c.p === selProvider.id && c.m === addModel)) {
      s.showToast('이미 순서에 있는 모델이에요')
      return
    }
    s.updateSettings({
      chain: [...s.settings.chain, { p: selProvider.id, m: addModel, v: guessVision(selProvider.id, addModel), on: true }],
    })
    s.showToast('모델을 자동 전환 순서에 추가했어요')
  }

  const moveChain = (i: number, dir: -1 | 1) => {
    const list = [...s.settings.chain]
    const j = i + dir
    if (j < 0 || j >= list.length) return
    ;[list[i], list[j]] = [list[j], list[i]]
    s.updateSettings({ chain: list })
  }

  const toggleChain = (i: number) => {
    const list = s.settings.chain.map((c, idx) => (idx === i ? { ...c, on: !c.on } : c))
    s.updateSettings({ chain: list })
  }

  const removeChain = (i: number) => {
    s.updateSettings({ chain: s.settings.chain.filter((_, idx) => idx !== i) })
  }

  const availableModels = s.candidates('')
  const keyedCount = s.providers.filter((p) => p.id !== LOCAL_ONDEVICE_ID && s.hasKeyFor(p)).length

  return (
    <div className="screen">
      <header className="top-bar">
        <button className="icon-btn" onClick={() => s.setSidebarOpen(!s.sidebarOpen)} title="사이드바">
          <Icon name="menu" size={20} />
        </button>
        <div className="top-title">AI 모델 & API 키</div>
        <div style={{ width: 36 }} />
      </header>
      <div className="screen-scroll">
        <div className="page-wrap">
          <div className="page-head">
            <div>
              <h1 className="page-title">설정 허브 · AI 모델 & API 키</h1>
              <p className="page-sub">제공업체 키 · 자동 전환 순서 · PC 로컬 AI(Ollama/LM Studio) · 브라우저 온디바이스 로컬 AI를 한곳에서 관리해요.</p>
            </div>
            <span className="badge green">사용 가능 {keyedCount}곳</span>
          </div>

          <div className="section-card">
            <div className="section-title-row">
              <div>
                <div className="section-title">화면 테마</div>
                <div className="section-sub">다크 ↔ 클로드풍 라이트(#FAF9F6 · #FFFFFF · #2563EB)를 즉시 전환해요</div>
              </div>
              <ThemeSegmented value={theme} onChange={(v) => s.updateSettings({ themeMode: v })} />
            </div>
          </div>

          <div className="section-card">
            <div className="section-title-row">
              <div>
                <div className="section-title">✨ 프롬프트 보조</div>
                <div className="section-sub">목적(자료조사·코딩·글쓰기·학습·일반대화)에 맞게 요청을 구조화·보강해 AI 에 전달합니다. 화면 말풍선과 대화 기록에는 사용자가 쓴 원문이 그대로 남아요. (기본 켜짐 · 채팅 <b>+</b> 시트에서도 켜고 끌 수 있어요)</div>
              </div>
              <label className="toggle-row">
                <input
                  type="checkbox"
                  checked={s.settings.promptAssistEnabled !== false}
                  onChange={(e) => s.updateSettings({ promptAssistEnabled: e.target.checked })}
                />
                <span>{s.settings.promptAssistEnabled !== false ? '켜짐' : '꺼짐'}</span>
              </label>
            </div>
          </div>

          <div className="section-card">
            <div className="section-title">AI 엔진 (2단계 초고속 판별 → 전문 AI 협업 라우팅)</div>
            <div className="section-sub">질문이 들어오면 0ms 규칙 판별로 목적을 나눠 <b>일상 대화는 가장 빠른 모델</b>로 즉답하고, <b>자료조사·코딩·글쓰기·학습은 분야별 전문 모델</b>로 보내요. 한도에 걸리거나 실패하면 다음 모델로 이어서 자동 전환해요. 지금 사용 가능한 모델 {availableModels.length}개.</div>
            <div className="segmented full" style={{ marginTop: 10 }}>
              <button className={s.settings.routingMode === 'auto' ? 'active' : ''} onClick={() => s.updateSettings({ routingMode: 'auto' })}>
                자동 (체인 순서)
              </button>
              <button className={s.settings.routingMode === 'single' ? 'active' : ''} onClick={() => s.updateSettings({ routingMode: 'single' })}>
                모델 하나만
              </button>
            </div>

            {s.settings.routingMode === 'single' ? (
              <div className="mt10">
                <label className="field-label">사용할 모델 하나</label>
                <select
                  className="select"
                  value={s.settings.singleModelKey}
                  onChange={(e) => s.updateSettings({ singleModelKey: e.target.value })}
                >
                  <option value="">— 모델 선택 —</option>
                  {availableModels.map((c) => {
                    const k = joinKey(c.p, c.m)
                    return (
                      <option key={k} value={k}>
                        {s.labelForKey(k)}
                      </option>
                    )
                  })}
                </select>
                {availableModels.length === 0 && <div className="warn-text">키가 있거나 로컬로 준비된 모델이 없어요. 아래에서 키를 넣거나 로컬 AI를 연결해 주세요.</div>}
              </div>
            ) : (
              <>
                <div className="chain-list">
                  {s.settings.chain.map((c, i) => {
                    const prov = s.providers.find((p) => p.id === c.p)
                    const label = prov ? (prov.models.find((m) => m.id === c.m)?.label || c.m) + ' · ' + prov.name : c.m
                    const ready = prov ? s.hasKeyFor(prov) : false
                    return (
                      <div key={`${c.p}/${c.m}/${i}`} className={`chain-row ${c.on ? '' : 'off'}`}>
                        <button className={`check-box ${c.on ? 'on' : ''}`} onClick={() => toggleChain(i)} title={c.on ? '끄기' : '켜기'}>
                          {c.on && <Icon name="check" size={12} />}
                        </button>
                        <div className="chain-info">
                          <div className="chain-label">{label}</div>
                          <div className="chain-sub">
                            {c.p === LOCAL_ONDEVICE_ID ? '온디바이스 · 오프라인' : ready ? '사용 가능' : '키 필요'}
                            {c.v ? ' · 비전' : ''}
                          </div>
                        </div>
                        <div className="row gap4">
                          <button className="icon-btn" onClick={() => moveChain(i, -1)} disabled={i === 0} title="위로"><Icon name="chevronDown" size={15} style={{ transform: 'rotate(180deg)' }} /></button>
                          <button className="icon-btn" onClick={() => moveChain(i, 1)} disabled={i === s.settings.chain.length - 1} title="아래로"><Icon name="chevronDown" size={15} /></button>
                          <button className="icon-btn danger" onClick={() => removeChain(i)} title="빼기"><Icon name="close" size={15} /></button>
                        </div>
                      </div>
                    )
                  })}
                </div>
                <div className="chain-add">
                  <select className="select" value={selProvider?.id || ''} onChange={(e) => { setAddProvider(e.target.value); setAddModel('') }}>
                    {addableProviders.map((p) => (
                      <option key={p.id} value={p.id}>{p.name}</option>
                    ))}
                  </select>
                  <select className="select" value={addModel} onChange={(e) => setAddModel(e.target.value)}>
                    <option value="">— 모델 선택 —</option>
                    {selModels.map((m) => (
                      <option key={m.id} value={m.id}>{m.label || m.id}{m.free ? ' (무료)' : ''}</option>
                    ))}
                  </select>
                  <button className="cbtn primary" onClick={addToChain} disabled={!addModel}>
                    <Icon name="plus" size={14} /> 추가
                  </button>
                </div>
              </>
            )}
          </div>

          <PcLocalCard />
          <OnDeviceCard />

          <div className="section-heading">제공업체 API 키</div>
          <div className="section-note">
            키는 이 브라우저의 <b>localStorage</b>에만 저장되고 NOX 서버 같은 것은 없어요. 요청은 브라우저에서 해당 제공업체로 바로 나갑니다.
          </div>
          {s.providers.filter((p) => p.id !== LOCAL_ONDEVICE_ID && p.local !== 'pc').map((p) => (
            <ProviderKeyCard key={p.id} provider={p} />
          ))}

          <CustomAddCard />
        </div>
      </div>
    </div>
  )
}

function ProviderKeyCard({ provider }: { provider: Provider }) {
  const s = useStore()
  const savedKey = s.keys[provider.id] || ''
  const [value, setValue] = useState(savedKey)
  const [cfAcc, setCfAcc] = useState(s.settings.cfAccount || '')
  const [status, setStatus] = useState<{ ok: boolean; text: string } | null>(null)
  const [loading, setLoading] = useState(false)
  const [showModels, setShowModels] = useState(false)
  const [showKey, setShowKey] = useState(false)

  useEffect(() => setValue(savedKey), [savedKey])
  useEffect(() => setCfAcc(s.settings.cfAccount || ''), [s.settings.cfAccount])

  const hasKey = !!savedKey
  const isCf = provider.id === 'cloudflare'
  const ready = s.hasKeyFor(provider)

  const save = () => {
    s.setKey(provider.id, value)
    if (isCf) s.updateSettings({ cfAccount: cfAcc.trim() })
    s.showToast(`${provider.name} 저장됐어요`)
    setStatus({ ok: true, text: '저장됐어요' })
  }

  const loadModels = async () => {
    if (isCf) {
      s.setKey(provider.id, value)
      s.updateSettings({ cfAccount: cfAcc.trim() })
    } else {
      s.setKey(provider.id, value)
    }
    setLoading(true)
    setStatus(null)
    // setKey 는 다음 렌더에 반영되므로 약간 기다린다
    await new Promise((r) => setTimeout(r, 60))
    const res = await s.refreshModels(provider.id)
    setLoading(false)
    setStatus({ ok: res.ok, text: res.ok ? `${res.message}` : `불러오기 실패: ${res.message}` })
  }

  const cachedCount = s.settings.modelCache?.[provider.id]?.length || 0

  return (
    <div className="section-card provider-card">
      <div className="provider-head">
        <div>
          <div className="provider-name">
            {provider.name}
            {ready ? <span className="badge green">연결됨</span> : <span className="badge dim">키 필요</span>}
            {provider.models.some((m) => m.free) && <span className="badge cyan">무료 모델 있음</span>}
          </div>
          <div className="provider-note">{provider.freeNote}</div>
        </div>
        {provider.keyUrl && (
          <a className="cbtn compact" href={provider.keyUrl} target="_blank" rel="noreferrer">
            키 발급 <Icon name="external" size={12} />
          </a>
        )}
      </div>

      {isCf && (
        <div className="field-row">
          <label className="field-label">Cloudflare 계정 ID (32자리)</label>
          <input className="field" value={cfAcc} onChange={(e) => setCfAcc(e.target.value)} placeholder="예: 0123456789abcdef0123456789abcdef" />
        </div>
      )}

      <div className="field-row">
        <label className="field-label">API 키 {hasKey && <span className="saved-hint">저장됨 · {savedKey.slice(0, 4)}••••{savedKey.slice(-4)}</span>}</label>
        <div className="field-with-actions">
          <input
            className="field"
            type={showKey ? 'text' : 'password'}
            value={value}
            onChange={(e) => setValue(e.target.value)}
            placeholder={isCf ? 'Workers AI 토큰' : 'API 키를 붙여넣으세요'}
            autoComplete="off"
            spellCheck={false}
          />
          <button className="icon-btn" onClick={() => setShowKey((v) => !v)} title={showKey ? '숨기기' : '보기'}>
            <Icon name="eye" size={16} />
          </button>
          <button className="cbtn primary" onClick={save}>
            <Icon name="check" size={14} /> 저장
          </button>
        </div>
      </div>

      <div className="row gap8 wrap mt8">
        <button className="cbtn" onClick={loadModels} disabled={loading}>
          {loading ? <span className="mini-spinner" /> : <Icon name="refresh" size={14} />} 모델 목록 불러오기
        </button>
        <span className="muted small">기본 카탈로그 {provider.models.length}개{cachedCount ? ` · 불러온 목록 ${cachedCount}개` : ''}</span>
        <button className="link-btn" onClick={() => setShowModels((v) => !v)}>
          {showModels ? '모델 목록 닫기' : '모델 목록 보기'} <Icon name={showModels ? 'chevronDown' : 'chevronRight'} size={13} style={{ transform: showModels ? 'rotate(180deg)' : undefined }} />
        </button>
      </div>
      {status && <div className={status.ok ? 'ok-text' : 'warn-text'}>{status.text}</div>}
      {showModels && (
        <div className="model-chip-grid">
          {provider.models.map((m) => (
            <span key={m.id} className="model-chip" title={m.id}>
              {m.label || m.id}
              {m.free ? ' · 무료' : ''}
            </span>
          ))}
        </div>
      )}
    </div>
  )
}

function PcLocalCard() {
  const s = useStore()
  const [preset, setPreset] = useState<string>(OLLAMA)
  const [address, setAddress] = useState('')
  const baseUrl = resolvePcBaseUrl(address, preset)
  const savedProviders = s.settings.customProviders.filter((c) => c.kind === 'pc-local')

  const pickPreset = (id: string) => {
    setPreset(id)
  }

  return (
    <div className="section-card">
      <div className="section-title">PC 로컬 AI (Ollama · LM Studio)</div>
      <div className="section-sub">
        같은 Wi-Fi 에 있는 PC 의 로컬 AI 서버를 원터치로 연결합니다. 프리셋을 고르고 PC 주소를 넣은 뒤 [연결 테스트 & 모델 불러오기] → 모델 자동 등록 → [저장]. API 키는 필요 없습니다.
      </div>
      <div className="chip-row">
        {PC_PRESETS.map((p) => (
          <button key={p.id} className={`filter-chip ${preset === p.id ? 'active' : ''}`} onClick={() => pickPreset(p.id)}>
            {p.label}
          </button>
        ))}
        <button className={`filter-chip ${preset === PC_AI_CUSTOM ? 'active' : ''}`} onClick={() => pickPreset(PC_AI_CUSTOM)}>
          직접 입력
        </button>
      </div>
      <div className="field-row">
        <input
          className="field"
          value={address}
          onChange={(e) => setAddress(e.target.value)}
          placeholder={preset === PC_AI_CUSTOM ? 'http://192.168.0.10:8000/v1' : 'PC IP 주소 (예: 192.168.0.10) — 포트는 자동'}
        />
        {baseUrl && <div className="ok-text">주소: {baseUrl}</div>}
        <div className="muted small" style={{ marginTop: 4 }}>
          {PC_PRESETS.find((p) => p.id === preset)?.hint || 'OpenAI 호환(/v1/chat/completions) 서버 주소를 직접 입력하세요. HTTPS 사이트에서 http:// 주소가 차단되면 사이트 설정 › 안전하지 않은 콘텐츠 허용 또는 HTTPS 터널 주소를 쓰세요.'}
        </div>
      </div>
      <div className="row gap8 wrap mt8">
        <button className="cbtn primary" onClick={() => s.testPc(preset, address)} disabled={!address.trim() || s.pcStatus.loading}>
          {s.pcStatus.loading ? <span className="mini-spinner light" /> : <Icon name="refresh" size={14} />} 연결 테스트 & 모델 불러오기
        </button>
        <button className="cbtn" onClick={() => s.savePc(preset, address)} disabled={!address.trim()}>
          <Icon name="check" size={14} /> 저장
        </button>
      </div>
      {s.pcStatus.message && (
        <div className={s.pcStatus.ok ? 'ok-text' : 'warn-text'} style={{ marginTop: 6 }}>
          {s.pcStatus.message}
        </div>
      )}
      {savedProviders.length > 0 && (
        <div className="saved-list">
          {savedProviders.map((c) => (
            <div key={c.id} className="saved-row">
              <span className="badge green">연결됨 · {c.name} · 모델 {c.models.length}개</span>
              <span className="muted small">{c.baseUrl}</span>
              <button
                className="link-btn danger"
                onClick={() => {
                  s.updateSettings({
                    customProviders: s.settings.customProviders.filter((x) => x.id !== c.id),
                    chain: s.settings.chain.filter((x) => x.p !== c.id),
                  })
                  s.showToast('연결을 삭제했어요')
                }}
              >
                삭제
              </button>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}

function OnDeviceCard() {
  const s = useStore()
  const wm = s.webModel
  const savedModel = s.settings.localWebModel || ''

  const card = (m: ModelInfo) => {
    const loadingThis = wm.loading === m.id
    const loadedThis = wm.loaded === m.id
    return (
      <div key={m.id} className="ondevice-row">
        <div className="ondevice-info">
          <div className="ondevice-label">
            {m.label || m.id}
            {m.id === savedModel && <span className="badge cyan">저장됨</span>}
            {loadedThis && <span className="badge green">사용 중</span>}
          </div>
          <div className="ondevice-note">{m.note}</div>
        </div>
        <div className="row gap6">
          {loadedThis ? (
            <button className="cbtn compact" onClick={() => s.unloadOnDevice()}>
              <Icon name="stop" size={12} /> 내리기
            </button>
          ) : (
            <button className="cbtn compact primary" onClick={() => s.loadOnDevice(m.id)} disabled={!!wm.loading || !s.webgpuOk}>
              <Icon name="download" size={12} /> {loadingThis ? '불러오는 중…' : '다운로드 & 불러오기'}
            </button>
          )}
        </div>
      </div>
    )
  }

  return (
    <div className="section-card">
      <div className="section-title-row">
        <div>
          <div className="section-title">온디바이스 로컬 AI (브라우저 · WebGPU)</div>
          <div className="section-sub">
            인터넷·API 키 없이 브라우저 안에서만 모델을 실행합니다(@mlc-ai/web-llm). 모델은 브라우저 캐시에 저장되고, 큰 모델일수록 RAM·저장공간을 많이 쓰고 첫 응답이 느립니다.
          </div>
        </div>
        {s.webgpuOk ? <span className="badge green">WebGPU 지원</span> : <span className="badge amber">WebGPU 미지원</span>}
      </div>
      {!s.webgpuOk && (
        <div className="notice-box amber">
          <Icon name="info" size={15} />
          <div>
            이 브라우저는 <b>WebGPU</b>를 지원하지 않아요. 최신 <b>Chrome · Edge</b>(PC 또는 WebGPU가 켜진 안드로이드 태블릿)에서 열면 완전 오프라인 로컬 AI를 내려받아 쓸 수 있어요.
            <br />
            대안: 위의 <b>PC 로컬 AI(Ollama · LM Studio)</b>를 연결하거나 제공업체 API 키를 넣어 주세요.
          </div>
        </div>
      )}
      {wm.error && <div className="warn-text" style={{ marginTop: 8 }}>{wm.error}</div>}
      {wm.loading && (
        <div className="progress-wrap">
          <div className="progress-bar">
            <div className="progress-fill" style={{ width: `${Math.round((wm.progress?.progress || 0) * 100)}%` }} />
          </div>
          <div className="progress-text">
            {Math.round((wm.progress?.progress || 0) * 100)}% · {(wm.progress?.text || '모델을 준비하는 중…').slice(0, 110)}
          </div>
        </div>
      )}
      <div className="ondevice-list">{WEB_LLM_MODELS.map(card)}</div>
      <div className="muted small" style={{ marginTop: 8 }}>
        [다운로드 & 불러오기]를 누르면 모델이 캐시에 내려받아지고 [저장]과 동시에 AI 엔진 순서에 '온디바이스 로컬 AI'가 추가돼요. 자동 모드에서는 다른 모델이 실패할 때 이어서 시도하고, '모델 하나만'에서 고르면 로컬만 사용합니다.
      </div>
    </div>
  )
}

function CustomAddCard() {
  const s = useStore()
  const [name, setName] = useState('')
  const [url, setUrl] = useState('')
  const customList = s.settings.customProviders.filter((c) => c.kind === 'custom')

  const add = () => {
    const base = url.trim().replace(/\/+$/, '')
    if (!name.trim() || !/^https?:\/\//i.test(base)) return
    const id = 'custom_' + Date.now().toString(36)
    s.updateSettings({
      customProviders: [...s.settings.customProviders, { id, name: name.trim().slice(0, 40), baseUrl: base, models: [], kind: 'custom' }],
    })
    setName('')
    setUrl('')
    s.showToast('추가됨 · 아래 제공업체 카드에서 키(필요하면)와 [모델 목록 불러오기]를 눌러 주세요')
  }

  return (
    <div className="section-card">
      <div className="section-title">OpenAI 호환 제공업체 직접 추가</div>
      <div className="section-sub">Together, Groq 호환, 사내 서버 등 /v1/chat/completions 형식이면 모두 연결됩니다. 예) http://192.168.0.10:11434/v1</div>
      <div className="field-row">
        <input className="field" value={name} onChange={(e) => setName(e.target.value)} placeholder="이름 (예: 내 회사 서버)" />
        <input className="field" value={url} onChange={(e) => setUrl(e.target.value)} placeholder="기본 주소 (…/v1 까지)" style={{ marginTop: 6 }} />
        <button className="cbtn primary" style={{ marginTop: 8 }} onClick={add} disabled={!name.trim() || !/^https?:\/\//i.test(url.trim())}>
          <Icon name="plus" size={14} /> 추가
        </button>
      </div>
      {customList.length > 0 && (
        <div className="saved-list">
          {customList.map((c) => (
            <div key={c.id} className="saved-row">
              <span className="badge violet">{c.name}</span>
              <span className="muted small">{c.baseUrl} · 모델 {c.models.length}개</span>
              <button
                className="link-btn danger"
                onClick={() => s.updateSettings({ customProviders: s.settings.customProviders.filter((x) => x.id !== c.id) })}
              >
                삭제
              </button>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}

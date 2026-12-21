import { useEffect, useMemo, useRef, useState } from 'react'
import { useStore } from '../store'
import { artifactKind, codeExtension, copyToClipboard, downloadTextFile, isPreviewableExt, previewHtml } from '../lib/artifacts'
import { Icon } from './Icons'

/** 1.0.47 — 미리보기 iframe 안에서 난 JS 오류를 부모 뷰어로 보내는 훅 (Android NoxBridge 이식) */
const PREVIEW_ERROR_HOOK = `<script>(function(){function r(m){try{window.parent.postMessage({source:'nox-web-preview',type:'error',message:String(m||'').slice(0,300)},'*');}catch(e){}}` +
  `window.addEventListener('error',function(e){r('JS 오류: '+(e.message||e.error)+(e.lineno?' (line '+e.lineno+')':''));},true);` +
  `window.addEventListener('unhandledrejection',function(e){r('Promise 오류: '+((e.reason&&e.reason.message)||e.reason||''));});` +
  `try{var ce=console.error;console.error=function(){try{r(Array.prototype.join.call(arguments,' '));}catch(e){}return ce.apply(console,arguments);};}catch(e){}})();</script>`

export function withPreviewErrorHook(html: string): string {
  if (html.includes("source:'nox-web-preview'")) return html
  const head = /<head[^>]*>/i.exec(html)
  if (head && head.index >= 0) return html.slice(0, head.index + head[0].length) + PREVIEW_ERROR_HOOK + html.slice(head.index + head[0].length)
  return PREVIEW_ERROR_HOOK + html
}

export function ArtifactCard({ name, source, onOpen }: { name: string; source: string; onOpen: () => void }) {
  const saved = useStore((s) => s.saveArtifact)
  const showToast = useStore((s) => s.showToast)
  const ext = codeExtension('', source) // name 기반 확장자가 있으면 그걸 우선한다
  const nameExt = (name.split('.').pop() || '').toLowerCase()
  const finalExt = ext === 'txt' ? nameExt : (nameExt || ext)
  const kind = artifactKind(finalExt, source)
  const lines = source.split('\n').length
  const previewable = isPreviewableExt(nameExt || ext)
  return (
    <div className="artifact-card" onClick={onOpen} role="button" tabIndex={0} onKeyDown={(e) => e.key === 'Enter' && onOpen()}>
      <div className="artifact-icon">
        <Icon name={previewable ? 'artifact' : 'code'} size={18} />
      </div>
      <div className="artifact-meta">
        <div className="artifact-name">{name}</div>
        <div className="artifact-sub">
          아티팩트 · {kind} · {lines}줄
        </div>
      </div>
      <button
        className="cbtn compact"
        onClick={async (e) => {
          e.stopPropagation()
          saved(name, source)
          showToast('아티팩트 보관함에 저장했어요')
        }}
      >
        보관함 저장
      </button>
      <span className="cbtn compact primary">열기</span>
    </div>
  )
}

export function ArtifactViewerOverlay() {
  const viewer = useStore((s) => s.viewer)
  const close = useStore((s) => s.closeViewer)
  const saveArtifact = useStore((s) => s.saveArtifact)
  const showToast = useStore((s) => s.showToast)
  const fixArtifactWithAi = useStore((s) => s.fixArtifactWithAi)
  const submitArtifactEdit = useStore((s) => s.submitArtifactEdit)

  const ext = useMemo(() => {
    if (!viewer) return 'txt'
    const nameExt = (viewer.name.split('.').pop() || '').toLowerCase()
    if (['html', 'htm', 'xhtml', 'svg', 'js', 'mjs', 'jsx', 'tsx', 'css', 'json', 'py', 'kt', 'java', 'ts', 'xml', 'sql', 'sh', 'md'].includes(nameExt)) {
      return nameExt === 'htm' || nameExt === 'xhtml' ? 'html' : nameExt
    }
    return codeExtension('', viewer.source)
  }, [viewer])

  const canPreview = isPreviewableExt(ext)
  const [tab, setTab] = useState<'preview' | 'code'>('preview')
  const [refreshKey, setRefreshKey] = useState(0)
  const [copied, setCopied] = useState(false)
  const [errorMsg, setErrorMsg] = useState('')
  const [editInput, setEditInput] = useState('')
  const frameRef = useRef<HTMLIFrameElement | null>(null)

  useEffect(() => {
    if (!viewer) return
    setTab(viewer.startTab === 'code' || !canPreview ? 'code' : 'preview')
    setCopied(false)
    setErrorMsg('')
    setEditInput('')
  }, [viewer, canPreview])

  useEffect(() => {
    if (!viewer) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') close()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [viewer, close])

  // 1.0.47 — 미리보기 iframe 이 보내는 JS 오류(console.error · window.onerror · unhandledrejection)
  useEffect(() => {
    if (!viewer) return
    const onMsg = (e: MessageEvent) => {
      const d: any = e.data
      if (!d || d.source !== 'nox-web-preview' || d.type !== 'error') return
      if (d.message) setErrorMsg(String(d.message).slice(0, 260))
    }
    window.addEventListener('message', onMsg)
    return () => window.removeEventListener('message', onMsg)
  }, [viewer])

  if (!viewer) return null
  const rawHtml = canPreview ? previewHtml(viewer.source, viewer.name) : ''
  const html = canPreview ? withPreviewErrorHook(rawHtml) : ''
  const kind = artifactKind(ext, viewer.source)
  const lines = viewer.source.split('\n').length
  const mime = ext === 'html' ? 'text/html;charset=utf-8' : ext === 'svg' ? 'image/svg+xml' : 'text/plain;charset=utf-8'

  const share = async () => {
    try {
      const blob = new Blob([viewer.source], { type: mime })
      const file = new File([blob], viewer.name, { type: mime })
      const nav: any = navigator
      if (nav.canShare && nav.canShare({ files: [file] })) {
        await nav.share({ files: [file], title: viewer.name, text: `NOX 아티팩트 · ${viewer.name}` })
        showToast('아티팩트를 공유했어요')
        return
      }
      if (nav.share) {
        await nav.share({ title: viewer.name, text: `NOX 아티팩트 · ${viewer.name}\n\n${viewer.source.slice(0, 1500)}` })
        showToast('아티팩트를 공유했어요')
        return
      }
    } catch (e: any) {
      if (e?.name === 'AbortError') return
    }
    // 브라우저 공유 API를 지원하지 않으면 파일 저장 + 코드 복사로 대신한다
    downloadTextFile(viewer.name, viewer.source, mime)
    const ok = await copyToClipboard(viewer.source)
    showToast(ok ? '브라우저 공유 미지원 — 파일로 저장하고 코드를 복사했어요' : '브라우저 공유 미지원 — 파일로 저장했어요')
  }

  const fixError = () => {
    const msg = errorMsg
    setErrorMsg('')
    fixArtifactWithAi(viewer.name, viewer.source, msg)
    showToast('AI가 오류를 수정하기 시작했어요')
    close()
  }

  const sendEdit = () => {
    const ins = editInput.trim()
    if (!ins) return
    setEditInput('')
    submitArtifactEdit(viewer.name, viewer.source, ins)
    showToast('AI가 아티팩트를 수정하기 시작했어요')
    close()
  }

  return (
    <div className="viewer-overlay">
      <div className="viewer-top">
        <div className="viewer-title-wrap">
          <div className="viewer-icon">
            <Icon name={canPreview ? 'artifact' : 'code'} size={17} />
          </div>
          <div>
            <div className="viewer-name">{viewer.name}</div>
            <div className="viewer-sub">
              {kind} · {lines}줄
            </div>
          </div>
        </div>
        <div className="segmented">
          <button className={tab === 'preview' ? 'active' : ''} disabled={!canPreview} onClick={() => setTab('preview')}>
            미리보기
          </button>
          <button className={tab === 'code' ? 'active' : ''} onClick={() => setTab('code')}>
            코드
          </button>
        </div>
        <div className="viewer-actions">
          <button
            className="cbtn compact"
            onClick={async () => {
              const ok = await copyToClipboard(viewer.source)
              setCopied(ok)
              showToast(ok ? '코드를 복사했어요' : '복사하지 못했어요')
              if (ok) setTimeout(() => setCopied(false), 1600)
            }}
          >
            <Icon name={copied ? 'check' : 'copy'} size={13} /> {copied ? '복사됨' : '복사'}
          </button>
          <button
            className="cbtn compact"
            onClick={() => {
              saveArtifact(viewer.name, viewer.source)
              showToast('보관함에 저장했어요')
            }}
          >
            <Icon name="download" size={13} /> 보관함 저장
          </button>
          <button className="cbtn compact" onClick={() => downloadTextFile(viewer.name, viewer.source, mime)}>
            <Icon name="download" size={13} /> 다운로드
          </button>
          <button className="cbtn compact" onClick={share} title="공유">
            <Icon name="external" size={13} /> 공유
          </button>
          <button
            className="cbtn compact"
            onClick={() => {
              setRefreshKey((k) => k + 1)
              setErrorMsg('')
            }}
            title="미리보기 새로고침"
          >
            <Icon name="refresh" size={13} />
          </button>
          <button className="icon-btn" onClick={close} title="닫기">
            <Icon name="close" size={20} />
          </button>
        </div>
      </div>
      <div className="viewer-body">
        {tab === 'preview' && canPreview ? (
          <div className="viewer-preview-wrap">
            <iframe
              key={refreshKey}
              ref={frameRef}
              className="viewer-frame"
              title={viewer.name}
              sandbox="allow-scripts allow-forms allow-modals allow-popups allow-downloads"
              srcDoc={html}
            />
            {errorMsg && (
              <div className="viewer-error-banner">
                <div className="viewer-error-main" onClick={fixError} role="button" tabIndex={0}>
                  <div className="viewer-error-msg">{errorMsg}</div>
                  <div className="viewer-error-fix">⚡ 탭해서 AI에게 오류 수정 시키기</div>
                </div>
                <button
                  className="viewer-error-close"
                  title="오류 배너 닫기"
                  onClick={(e) => {
                    e.stopPropagation()
                    setErrorMsg('')
                  }}
                >
                  <Icon name="close" size={13} />
                </button>
              </div>
            )}
          </div>
        ) : (
          <pre className="code-view">
            <code>{viewer.source}</code>
          </pre>
        )}
      </div>
      <div className="viewer-edit-bar">
        <span className="viewer-edit-icon">
          <Icon name="sparkle" size={14} />
        </span>
        <input
          className="viewer-edit-input"
          value={editInput}
          onChange={(e) => setEditInput(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && !(e.nativeEvent as any).isComposing) {
              e.preventDefault()
              sendEdit()
            }
          }}
          placeholder="이 아티팩트 수정 지시… (예: 배경색 바꾸고 점수판 추가해줘)"
        />
        <button className="send-btn small" onClick={sendEdit} disabled={!editInput.trim()} title="AI로 수정">
          <Icon name="send" size={15} />
        </button>
      </div>
    </div>
  )
}

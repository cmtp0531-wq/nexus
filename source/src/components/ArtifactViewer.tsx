import { useEffect, useMemo, useState } from 'react'
import { useStore } from '../store'
import { artifactKind, codeExtension, copyToClipboard, downloadTextFile, isPreviewableExt, previewHtml } from '../lib/artifacts'
import { Icon } from './Icons'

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

  useEffect(() => {
    if (!viewer) return
    setTab(viewer.startTab === 'code' || !canPreview ? 'code' : 'preview')
    setCopied(false)
  }, [viewer, canPreview])

  useEffect(() => {
    if (!viewer) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') close()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [viewer, close])

  if (!viewer) return null
  const html = canPreview ? previewHtml(viewer.source, viewer.name) : ''
  const kind = artifactKind(ext, viewer.source)
  const lines = viewer.source.split('\n').length
  const mime = ext === 'html' ? 'text/html;charset=utf-8' : ext === 'svg' ? 'image/svg+xml' : 'text/plain;charset=utf-8'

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
          <button className="cbtn compact" onClick={() => setRefreshKey((k) => k + 1)} title="미리보기 새로고침">
            <Icon name="refresh" size={13} />
          </button>
          <button className="icon-btn" onClick={close} title="닫기">
            <Icon name="close" size={20} />
          </button>
        </div>
      </div>
      <div className="viewer-body">
        {tab === 'preview' && canPreview ? (
          <iframe
            key={refreshKey}
            className="viewer-frame"
            title={viewer.name}
            sandbox="allow-scripts allow-forms allow-modals allow-popups allow-downloads"
            srcDoc={html}
          />
        ) : (
          <pre className="code-view">
            <code>{viewer.source}</code>
          </pre>
        )}
      </div>
    </div>
  )
}

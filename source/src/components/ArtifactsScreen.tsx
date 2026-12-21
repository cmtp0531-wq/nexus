import { useStore } from '../store'
import { artifactKind, downloadTextFile, isPreviewableExt, previewHtml } from '../lib/artifacts'
import { Icon } from './Icons'

export function ArtifactsScreen() {
  const s = useStore()
  return (
    <div className="screen">
      <header className="top-bar">
        <button className="icon-btn" onClick={() => s.setSidebarOpen(!s.sidebarOpen)} title="사이드바">
          <Icon name="menu" size={20} />
        </button>
        <div className="top-title">아티팩트</div>
        <div style={{ width: 36 }} />
      </header>
      <div className="screen-scroll">
        <div className="page-wrap">
          <div className="page-head">
            <div>
              <h1 className="page-title">아티팩트 보관함</h1>
              <p className="page-sub">채팅에서 만든 코딩 결과물(HTML · React · SVG · JS · CSS)이 자동으로 저장돼요. 눌러서 바로 실행해 보세요.</p>
            </div>
            <span className="badge cyan">{s.artifacts.length}개</span>
          </div>

          {s.artifacts.length === 0 ? (
            <div className="empty-hint large">
              <Icon name="artifact" size={34} />
              <div className="empty-hint-title">아직 저장된 아티팩트가 없어요</div>
              <div>채팅에서 “HTML 게임 만들어 줘”, “React 카운터 만들어 줘”처럼 요청하면 코드 블록이 자동으로 여기에 저장돼요.</div>
              <button className="cbtn primary" onClick={() => s.newChat()}>
                <Icon name="plus" size={14} /> 새 대화 시작
              </button>
            </div>
          ) : (
            <div className="artifact-grid">
              {s.artifacts.map((a) => {
                const previewable = isPreviewableExt(a.ext)
                return (
                  <div key={a.id} className="artifact-tile">
                    <button className="artifact-thumb" onClick={() => s.openViewer(a.name, a.source, previewable ? 'preview' : 'code')}>
                      {previewable ? (
                        <iframe
                          title={a.name}
                          sandbox="allow-scripts"
                          srcDoc={previewHtml(a.source, a.name)}
                          tabIndex={-1}
                        />
                      ) : (
                        <div className="artifact-thumb-code">
                          <Icon name="code" size={26} />
                          <span>{artifactKind(a.ext, a.source)}</span>
                        </div>
                      )}
                    </button>
                    <div className="artifact-info">
                      <div className="artifact-info-main">
                        <div className="artifact-info-name">{a.name}</div>
                        <div className="artifact-info-sub">
                          {artifactKind(a.ext, a.source)} · {a.source.split('\n').length}줄 · {new Date(a.createdAt).toLocaleDateString('ko-KR')}
                        </div>
                      </div>
                      <div className="row gap4">
                        <button className="icon-btn" title="다운로드" onClick={() => downloadTextFile(a.name, a.source)}>
                          <Icon name="download" size={16} />
                        </button>
                        <button className="icon-btn danger" title="삭제" onClick={() => s.deleteArtifact(a.id)}>
                          <Icon name="trash" size={16} />
                        </button>
                      </div>
                    </div>
                  </div>
                )
              })}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}

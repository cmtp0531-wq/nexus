import { useEffect, useMemo, useState } from 'react'
import type { ChartPoint, RichBlock } from '../lib/rich'
import { BOX_COLLAPSE_CHARS, parseRich, previewText, subjectiveMatches } from '../lib/rich'
import { renderMarkdown } from '../lib/markdown'
import { copyToClipboard, downloadTextFile } from '../lib/artifacts'
import { Icon } from './Icons'

const CHART_COLORS = ['var(--mist)', 'var(--cyan)', 'var(--violet)', 'var(--green)', 'var(--amber)', 'var(--red)', 'var(--accent)']

export function RichMessage({ text, onToast }: { text: string; onToast?: (m: string) => void }) {
  const blocks = useMemo(() => parseRich(text), [text])
  return (
    <div className="rich-stack">
      {blocks.map((b, i) => (
        <RichBlockView key={i} block={b} onToast={onToast} />
      ))}
    </div>
  )
}

function RichBlockView({ block, onToast }: { block: RichBlock; onToast?: (m: string) => void }) {
  switch (block.type) {
    case 'text':
      return <div className="md" dangerouslySetInnerHTML={{ __html: renderMarkdown(block.text) }} />
    case 'box':
      return <BoxDocView block={block} onToast={onToast} />
    case 'quiz_mc':
      return <QuizMcView block={block} />
    case 'quiz_sa':
      return <QuizSaView block={block} />
    case 'chart':
      return <ChartView block={block} />
    case 'callout':
      return (
        <div className="rich-card callout-card">
          <div className="callout-title">
            <Icon name="info" size={15} /> {block.title}
          </div>
          <div className="md" dangerouslySetInnerHTML={{ __html: renderMarkdown(block.body) }} />
        </div>
      )
    case 'steps':
      return <StepsView block={block} />
    case 'spoiler':
      return <SpoilerView block={block} />
    case 'widget':
      return <WidgetView block={block} />
  }
}

// ───── {boxstart:제목} ... {boxend} ─────

function BoxDocView({ block, onToast }: { block: Extract<RichBlock, { type: 'box' }>; onToast?: (m: string) => void }) {
  const long = block.body.length > BOX_COLLAPSE_CHARS
  const [expanded, setExpanded] = useState(!long)
  useEffect(() => setExpanded(!long), [block.body, long])
  const preview = useMemo(() => previewText(block.body, BOX_COLLAPSE_CHARS), [block.body])
  const shown = expanded ? block.body : preview

  const copy = async () => {
    const ok = await copyToClipboard(block.body)
    onToast?.(ok ? '문서 전체를 복사했어요' : '복사하지 못했어요')
  }
  const saveTxt = () => {
    const safe = block.title.replace(/[\\/:*?"<>|\n]/g, '_').slice(0, 40).trim() || 'NOX-문서'
    const fileName = /\.txt$/i.test(safe) ? safe : `${safe}.txt`
    downloadTextFile(fileName, block.body)
    onToast?.('TXT 파일로 저장했어요')
  }

  return (
    <div className="rich-card boxdoc">
      <div className="boxdoc-bar">
        <span className="boxdoc-title">
          <Icon name="doc" size={14} /> {block.title}
        </span>
        <span className="boxdoc-count">{block.body.length.toLocaleString()}자</span>
        <button className="cbtn compact" onClick={copy}>
          <Icon name="copy" size={12} /> 복사
        </button>
        <button className="cbtn compact" onClick={saveTxt}>
          <Icon name="download" size={12} /> TXT 저장
        </button>
      </div>
      <div className="boxdoc-body md" dangerouslySetInnerHTML={{ __html: renderMarkdown(shown) }} />
      {long && (
        <button className="boxdoc-more" onClick={() => setExpanded((v) => !v)}>
          <Icon name={expanded ? 'chevronDown' : 'chevronRight'} size={13} style={{ transform: expanded ? 'rotate(180deg)' : undefined }} />
          {expanded ? '접기' : `전체 펼치기 · 남은 ${block.body.length - preview.length}자`}
        </button>
      )}
    </div>
  )
}

// ───── {quiz_mc} ─────

function QuizMcView({ block }: { block: Extract<RichBlock, { type: 'quiz_mc' }> }) {
  const [picked, setPicked] = useState<number | null>(null)
  const hasAnswer = block.answerIndex >= 0
  return (
    <div className="rich-card quiz-card">
      <div className="quiz-badge">객관식 퀴즈</div>
      <div className="quiz-q">{block.question}</div>
      <div className="quiz-options">
        {block.options.map((opt, i) => {
          const isPicked = picked === i
          const correct = hasAnswer && i === block.answerIndex
          const cls = picked == null ? '' : correct ? 'correct' : isPicked ? 'wrong' : 'dim'
          return (
            <button
              key={i}
              className={`quiz-opt ${cls}`}
              onClick={() => setPicked(i)}
              disabled={picked != null && hasAnswer}
            >
              <span className="quiz-num">{['①', '②', '③', '④', '⑤', '⑥', '⑦', '⑧', '⑨', '⑩'][i] || i + 1}</span>
              <span>{opt}</span>
              {picked != null && correct && <Icon name="check" size={15} />}
              {picked != null && isPicked && !correct && <Icon name="close" size={15} />}
            </button>
          )
        })}
      </div>
      {picked != null && (
        <div className={`quiz-result ${!hasAnswer ? 'neutral' : picked === block.answerIndex ? 'good' : 'bad'}`}>
          {hasAnswer ? (picked === block.answerIndex ? '정답이에요! 🎉' : `아쉬워요 — 정답은 ${block.answerIndex + 1}번이에요.`) : '답을 확인했어요.'}
          {block.explanation && (
            <div className="md quiz-expl" dangerouslySetInnerHTML={{ __html: renderMarkdown(block.explanation) }} />
          )}
          <button className="cbtn compact" onClick={() => setPicked(null)} style={{ marginTop: 6 }}>
            다시 풀기
          </button>
        </div>
      )}
    </div>
  )
}

// ───── {quiz_sa} ─────

function QuizSaView({ block }: { block: Extract<RichBlock, { type: 'quiz_sa' }> }) {
  const [value, setValue] = useState('')
  const [submitted, setSubmitted] = useState(false)
  const [showHint, setShowHint] = useState(false)
  const matched = submitted && subjectiveMatches(value, block.modelAnswer)
  return (
    <div className="rich-card quiz-card">
      <div className="quiz-badge">주관식 퀴즈</div>
      <div className="quiz-q">{block.question}</div>
      <textarea
        className="field"
        rows={3}
        placeholder="답을 직접 적어 보세요"
        value={value}
        onChange={(e) => {
          setValue(e.target.value)
          setSubmitted(false)
        }}
      />
      <div className="row gap8 wrap">
        <button className="cbtn primary" onClick={() => setSubmitted(true)} disabled={!value.trim()}>
          <Icon name="check" size={14} /> 확인
        </button>
        {block.hint && (
          <button className="cbtn" onClick={() => setShowHint((v) => !v)}>
            <Icon name="eye" size={14} /> 힌트 {showHint ? '숨기기' : '보기'}
          </button>
        )}
      </div>
      {showHint && block.hint && (
        <div className="quiz-hint md" dangerouslySetInnerHTML={{ __html: renderMarkdown(block.hint) }} />
      )}
      {submitted && (
        <div className={`quiz-result ${matched ? 'good' : 'neutral'}`}>
          {matched ? '모범답안과 잘 맞아요! 🎉' : '모범답안과 비교해 보세요.'}
          {block.modelAnswer && (
            <div className="quiz-model-answer">
              <div className="label">모범답안</div>
              <div className="md" dangerouslySetInnerHTML={{ __html: renderMarkdown(block.modelAnswer) }} />
            </div>
          )}
        </div>
      )}
    </div>
  )
}

// ───── {chart:bar|line|pie:제목} ─────

function fmtPoint(p: ChartPoint): string {
  return p.display || String(p.value)
}

function ChartView({ block }: { block: Extract<RichBlock, { type: 'chart' }> }) {
  const { chartType, title, points } = block
  const max = Math.max(...points.map((p) => Math.abs(p.value)), 1)
  const total = points.reduce((a, p) => a + Math.max(0, p.value), 0) || 1

  return (
    <div className="rich-card chart-card">
      <div className="chart-title">
        <Icon name="sparkle" size={14} /> {title}
      </div>
      {chartType === 'bar' && (
        <div className="chart-bars">
          {points.map((p, i) => (
            <div className="chart-bar-row" key={i}>
              <div className="chart-bar-label" title={p.label}>{p.label}</div>
              <div className="chart-bar-track">
                <div
                  className="chart-bar-fill"
                  style={{ width: `${Math.max(2, (Math.abs(p.value) / max) * 100)}%`, background: CHART_COLORS[i % CHART_COLORS.length], animationDelay: `${i * 70}ms` }}
                />
              </div>
              <div className="chart-bar-value">{fmtPoint(p)}</div>
            </div>
          ))}
        </div>
      )}
      {chartType === 'line' && <LineChart points={points} max={max} />}
      {chartType === 'pie' && (
        <div className="chart-pie-wrap">
          <svg viewBox="0 0 42 42" className="chart-pie" aria-label={title}>
            <circle cx="21" cy="21" r="15.915" fill="none" stroke="var(--panel3)" strokeWidth="6" />
            {(() => {
              let offset = 25
              return points.map((p, i) => {
                const frac = (Math.max(0, p.value) / total) * 100
                const el = (
                  <circle
                    key={i}
                    cx="21" cy="21" r="15.915" fill="none"
                    stroke={CHART_COLORS[i % CHART_COLORS.length]}
                    strokeWidth="6"
                    strokeDasharray={`${frac} ${100 - frac}`}
                    strokeDashoffset={offset}
                    className="pie-slice"
                    style={{ animationDelay: `${i * 90}ms` }}
                  />
                )
                offset -= frac
                return el
              })
            })()}
            <text x="21" y="22.6" textAnchor="middle" className="pie-center-text">{points.length}개</text>
          </svg>
          <div className="chart-legend">
            {points.map((p, i) => (
              <div className="legend-row" key={i}>
                <span className="legend-dot" style={{ background: CHART_COLORS[i % CHART_COLORS.length] }} />
                <span className="legend-label">{p.label}</span>
                <span className="legend-val">{fmtPoint(p)} · {Math.round((Math.max(0, p.value) / total) * 100)}%</span>
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  )
}

function LineChart({ points, max }: { points: ChartPoint[]; max: number }) {
  const W = 420
  const H = 190
  const padL = 14, padR = 14, padT = 16, padB = 34
  const innerW = W - padL - padR
  const innerH = H - padT - padB
  const n = points.length
  const xs = points.map((_, i) => padL + (n === 1 ? innerW / 2 : (i / (n - 1)) * innerW))
  const ys = points.map((p) => padT + innerH - (Math.max(0, p.value) / max) * innerH)
  const path = xs.map((x, i) => `${i === 0 ? 'M' : 'L'}${x.toFixed(1)},${ys[i].toFixed(1)}`).join(' ')
  const area = `${path} L${xs[n - 1].toFixed(1)},${padT + innerH} L${xs[0].toFixed(1)},${padT + innerH} Z`
  return (
    <svg viewBox={`0 0 ${W} ${H}`} className="chart-line" role="img" aria-label="꺾은선 도표">
      {[0, 0.5, 1].map((t) => (
        <line key={t} x1={padL} x2={W - padR} y1={padT + innerH * t} y2={padT + innerH * t} stroke="var(--hairline)" strokeWidth="1" />
      ))}
      <path d={area} fill="var(--mist)" opacity="0.12" />
      <path d={path} fill="none" stroke="var(--mist)" strokeWidth="2.2" strokeLinejoin="round" strokeLinecap="round" className="line-path" />
      {points.map((p, i) => (
        <g key={i}>
          <circle cx={xs[i]} cy={ys[i]} r="3.6" fill="var(--bg)" stroke="var(--cyan)" strokeWidth="2.2" />
          <text x={xs[i]} y={ys[i] - 8} textAnchor="middle" className="line-val">{fmtPoint(p)}</text>
          <text x={xs[i]} y={H - 10} textAnchor="middle" className="line-label">{p.label.length > 8 ? p.label.slice(0, 7) + '…' : p.label}</text>
        </g>
      ))}
    </svg>
  )
}

// ───── {steps} · {spoiler} ─────

function StepsView({ block }: { block: Extract<RichBlock, { type: 'steps' }> }) {
  const [done, setDone] = useState<Record<number, boolean>>({})
  const count = Object.values(done).filter(Boolean).length
  return (
    <div className="rich-card steps-card">
      <div className="steps-head">
        <span>{block.title}</span>
        <span className="steps-count">{count}/{block.items.length}</span>
      </div>
      <div className="steps-list">
        {block.items.map((item, i) => (
          <button key={i} className={`step-row ${done[i] ? 'done' : ''}`} onClick={() => setDone((d) => ({ ...d, [i]: !d[i] }))}>
            <span className={`step-box ${done[i] ? 'on' : ''}`}>{done[i] && <Icon name="check" size={12} />}</span>
            <span>{item}</span>
          </button>
        ))}
      </div>
    </div>
  )
}

function SpoilerView({ block }: { block: Extract<RichBlock, { type: 'spoiler' }> }) {
  const [open, setOpen] = useState(false)
  return (
    <div className="rich-card spoiler-card">
      <button className="spoiler-btn" onClick={() => setOpen((v) => !v)}>
        <Icon name={open ? 'chevronDown' : 'chevronRight'} size={15} />
        {block.label || '보기'}
      </button>
      {open && <div className="spoiler-body md" dangerouslySetInnerHTML={{ __html: renderMarkdown(block.body) }} />}
    </div>
  )
}

// ───── {widget:제목} · {sim:제목} ─────

function readThemeVars() {
  const cs = getComputedStyle(document.documentElement)
  const g = (n: string) => cs.getPropertyValue(n).trim()
  return { bg: g('--bg') || '#131316', fg: g('--text') || '#F5F5F7', accent: g('--mist') || '#DCE3EE', panel: g('--panel') || '#1B1B1F' }
}

export function widgetDoc(src: string): string {
  const v = readThemeVars()
  const style = `<style>:root{--nox-bg:${v.bg};--nox-fg:${v.fg};--nox-accent:${v.accent};--nox-panel:${v.panel}}html,body{margin:0;padding:14px;background:var(--nox-bg);color:var(--nox-fg);font-family:system-ui,-apple-system,'Noto Sans KR',sans-serif;font-size:14px}*{box-sizing:border-box}button{cursor:pointer}</style>`
  const t = src.trim()
  if (/^<!doctype|^<html/i.test(t)) {
    if (/<\/head>/i.test(t)) return t.replace(/<\/head>/i, style + '</head>')
    return style + t
  }
  return `<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">${style}</head><body>${t}</body></html>`
}

function WidgetView({ block }: { block: Extract<RichBlock, { type: 'widget' }> }) {
  const [enlarged, setEnlarged] = useState(false)
  const doc = useMemo(() => widgetDoc(block.source), [block.source])
  return (
    <div className="rich-card widget-card">
      <div className="widget-bar">
        <span className="widget-title">
          <Icon name="sparkle" size={14} /> {block.title}
        </span>
        <button className="cbtn compact" onClick={() => setEnlarged(true)}>
          <Icon name="external" size={12} /> 크게 보기
        </button>
      </div>
      <iframe className="widget-frame" sandbox="allow-scripts allow-forms allow-modals allow-popups" srcDoc={doc} title={block.title} />
      {enlarged && (
        <div className="modal-backdrop" onClick={() => setEnlarged(false)}>
          <div className="modal widget-modal" onClick={(e) => e.stopPropagation()}>
            <div className="modal-head">
              <span className="modal-title">
                <Icon name="sparkle" size={15} /> {block.title}
              </span>
              <button className="icon-btn" onClick={() => setEnlarged(false)} title="닫기">
                <Icon name="close" size={18} />
              </button>
            </div>
            <iframe className="widget-frame enlarged" sandbox="allow-scripts allow-forms allow-modals allow-popups" srcDoc={doc} title={block.title + ' 크게'} />
          </div>
        </div>
      )}
    </div>
  )
}


// ───── 1.0.47 — 짧은 SVG/HTML 차트 말풍선 인라인 렌더링 ─────

export function InlineChartCard({ title, source }: { title: string; source: string }) {
  const [enlarged, setEnlarged] = useState(false)
  const [refreshKey, setRefreshKey] = useState(0)
  const doc = useMemo(() => widgetDoc(source), [source, refreshKey])
  return (
    <div className="rich-card inline-chart-card">
      <div className="widget-bar">
        <span className="widget-title">
          <Icon name="sparkle" size={14} /> {title}
        </span>
        <span className="row gap4">
          <button className="cbtn compact" onClick={() => setRefreshKey((k) => k + 1)} title="새로고침">
            <Icon name="refresh" size={12} />
          </button>
          <button className="cbtn compact" onClick={() => setEnlarged(true)}>
            <Icon name="external" size={12} /> 크게 보기
          </button>
        </span>
      </div>
      <iframe
        key={refreshKey}
        className="widget-frame inline-chart-frame"
        sandbox="allow-scripts allow-forms allow-modals allow-popups"
        srcDoc={doc}
        title={title}
      />
      {enlarged && (
        <div className="modal-backdrop" onClick={() => setEnlarged(false)}>
          <div className="modal widget-modal" onClick={(e) => e.stopPropagation()}>
            <div className="modal-head">
              <span className="modal-title">
                <Icon name="sparkle" size={15} /> {title}
              </span>
              <button className="icon-btn" onClick={() => setEnlarged(false)} title="닫기">
                <Icon name="close" size={18} />
              </button>
            </div>
            <iframe className="widget-frame enlarged" sandbox="allow-scripts allow-forms allow-modals allow-popups" srcDoc={doc} title={title + ' 크게'} />
          </div>
        </div>
      )}
    </div>
  )
}

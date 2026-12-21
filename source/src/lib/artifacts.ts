// NOX Web — 코드 블록 분리·아티팩트 판별·미리보기 HTML (Android Artifacts.kt / ArtifactViewer.kt 이식)

export interface CodeBlock {
  lang: string
  code: string
}

export type MessagePart = { kind: 'text'; text: string } | { kind: 'code'; block: CodeBlock }

/** ```lang ... ``` 코드 블록과 일반 글을 순서대로 나눈다. 닫히지 않은 마지막 블록도 코드로 본다. */
export function splitMessage(text: string): MessagePart[] {
  const parts: MessagePart[] = []
  let idx = 0
  while (idx < text.length) {
    const start = text.indexOf('```', idx)
    if (start < 0) {
      parts.push({ kind: 'text', text: text.slice(idx) })
      break
    }
    if (start > idx) parts.push({ kind: 'text', text: text.slice(idx, start) })
    const headerEnd = text.indexOf('\n', start + 3)
    if (headerEnd < 0) {
      parts.push({ kind: 'text', text: text.slice(start) })
      break
    }
    const lang = text.slice(start + 3, headerEnd).trim().toLowerCase().slice(0, 20)
    const close = text.indexOf('```', headerEnd + 1)
    if (close < 0) {
      parts.push({ kind: 'code', block: { lang, code: text.slice(headerEnd + 1).trimEnd() } })
      break
    }
    parts.push({ kind: 'code', block: { lang, code: text.slice(headerEnd + 1, close).trimEnd() } })
    idx = close + 3
  }
  return parts.filter((p) => p.kind !== 'text' || p.text.trim().length > 0)
}

const CODE_EXT_MAP: Record<string, string> = {
  html: 'html', htm: 'html', xhtml: 'html',
  svg: 'svg',
  js: 'js', javascript: 'js', mjs: 'js',
  jsx: 'jsx', react: 'jsx',
  tsx: 'tsx', 'react-ts': 'tsx',
  css: 'css', json: 'json',
  kotlin: 'kt', kt: 'kt', kts: 'kt',
  python: 'py', py: 'py',
  java: 'java', ts: 'ts', typescript: 'ts',
  xml: 'xml', markdown: 'md', md: 'md',
  sql: 'sql', sh: 'sh', bash: 'sh',
}

export function codeExtension(lang: string, code: string): string {
  const e = CODE_EXT_MAP[lang.trim().toLowerCase()]
  if (e) return e
  const t = code.trimStart().toLowerCase()
  if (t.startsWith('<!doctype html') || t.startsWith('<html')) return 'html'
  if (t.startsWith('<svg')) return 'svg'
  return 'txt'
}

export function isPreviewableExt(ext: string): boolean {
  return ['html', 'svg', 'js', 'css', 'jsx', 'tsx'].includes(ext)
}

export function artifactKind(lang: string, code: string): string {
  switch (codeExtension(lang, code)) {
    case 'html': return 'HTML'
    case 'svg': return 'SVG'
    case 'js': return 'JavaScript'
    case 'jsx': return 'React (JSX)'
    case 'tsx': return 'React (TSX)'
    case 'css': return 'CSS'
    case 'json': return 'JSON'
    case 'kt': return 'Kotlin'
    case 'py': return 'Python'
    case 'java': return 'Java'
    case 'ts': return 'TypeScript'
    case 'xml': return 'XML'
    case 'md': return 'Markdown'
    case 'sql': return 'SQL'
    case 'sh': return 'Shell'
    default: return lang.trim().toUpperCase() || '코드'
  }
}

function htmlTitle(code: string): string | null {
  const t = /<title[^>]*>([\s\S]*?)<\/title>/i.exec(code)
  if (t && t[1].trim()) return t[1].trim()
  const h = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(code)
  if (h) {
    const txt = h[1].replace(/<[^>]+>/g, '').trim()
    if (txt) return txt
  }
  return null
}

function slugify(raw: string): string {
  let sb = ''
  for (const ch of raw.toLowerCase()) {
    if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) sb += ch
    else if (ch === ' ' || ch === '-' || ch === '_' || ch === '.') sb += '-'
  }
  return sb.replace(/-+/g, '-').replace(/^-|-$/g, '').slice(0, 40)
}

export function artifactFileName(block: CodeBlock, index: number): string {
  const ext = codeExtension(block.lang, block.code)
  const base = (htmlTitle(block.code) && slugify(htmlTitle(block.code)!)) || 'artifact'
  const suffix = index > 0 ? `-${index + 1}` : ''
  return `${base}${suffix}.${ext}`
}

export function safeArtifactName(raw: string, fallbackExt = 'html'): string {
  const cleaned = (raw.trim() || `untitled.${fallbackExt}`)
    .replace(/[^A-Za-z0-9._\-가-힣]/g, '_')
    .replace(/^[._]+|[._]+$/g, '')
  const name = cleaned || `untitled.${fallbackExt}`
  return name.includes('.') ? name : `${name}.${fallbackExt}`
}

export function isReactArtifact(name: string, code: string): boolean {
  const lowerName = name.trim().toLowerCase()
  if (lowerName.endsWith('.jsx') || lowerName.endsWith('.tsx') || lowerName.endsWith('.react')) return true
  if (/(?:import|from)\s*['"]react(?:-dom)?(?:\/client)?['"]/.test(code)) return true
  if (code.includes('ReactDOM') || code.includes('React.createElement') || code.includes('createRoot(')) return true
  if (/\bexport\s+default\s+(?:async\s+)?(?:function|class|const|let|var|\(|[A-Za-z_$])/.test(code)) return true
  if (/return\s*\(?\s*<[A-Za-z][\w.]*[\s>/]/.test(code)) return true
  if (/<[A-Z][A-Za-z0-9]*[\s>]/.test(code) && /\bfunction\s+[A-Z]\w*\s*\(/.test(code)) return true
  return false
}

// ───── 미리보기 HTML (ArtifactViewer.kt previewHtml 이식) ─────

const REACT_CDN = 'https://unpkg.com/react@18/umd/react.production.min.js'
const REACT_DOM_CDN = 'https://unpkg.com/react-dom@18/umd/react-dom.production.min.js'
const BABEL_CDN = 'https://unpkg.com/@babel/standalone@7/babel.min.js'
const REACT_CDN_FALLBACK = 'https://cdn.jsdelivr.net/npm/react@18/umd/react.production.min.js'
const REACT_DOM_CDN_FALLBACK = 'https://cdn.jsdelivr.net/npm/react-dom@18/umd/react-dom.production.min.js'
const BABEL_CDN_FALLBACK = 'https://cdn.jsdelivr.net/npm/@babel/standalone@7/babel.min.js'
const TAILWIND_CDN = 'https://cdn.tailwindcss.com'

const TAILWIND_CLASS_PATTERN =
  /(?:^|\s)(?:flex|grid|hidden|inline-flex|inline-block|items-(?:center|start|end|stretch)|justify-(?:center|between|around|start|end)|gap-\d+|p[xytblr]?-\d+|m[xytblr]?-\d+|px-\d+|py-\d+|w-(?:\d+|full|screen|fit)|h-(?:\d+|full|screen|fit)|min-h-(?:screen|full)|max-w-[a-z0-9]+|text-(?:xs|sm|base|lg|xl|\d?xl|left|center|right|[a-z]+-\d{2,3})|font-(?:bold|semibold|medium|normal)|bg-[a-z]+-\d{2,3}|rounded(?:-[a-z]+|-\d+)?|shadow(?:-[a-z]+)?|border(?:-[a-z0-9]+)?|space-[xy]-\d+|animate-[a-z-]+|hover:[a-z-]+)/

export function usesTailwindClasses(src: string): boolean {
  if (!/class/i.test(src)) return false
  const classAttr = /class(?:Name)?\s*=\s*["']([^"']+)["']/g
  const classes: string[] = []
  let m: RegExpExecArray | null
  while ((m = classAttr.exec(src))) classes.push(m[1])
  const tokens = classes.flatMap((c) => c.split(/\s+/)).map((t) => t.trim().replace(/:$/, '')).filter(Boolean)
  if (tokens.length === 0) return false
  const hits = tokens.filter((t) => TAILWIND_CLASS_PATTERN.test(t) || /(?:sm|md|lg|xl|2xl):[a-z0-9-]+/.test(t)).length
  const prefixCount = tokens.filter(
    (t) =>
      t.includes('-') &&
      (t.startsWith('p-') || t.startsWith('m-') || t.startsWith('text-') || t.startsWith('bg-') ||
        t.startsWith('rounded') || t.startsWith('gap-') || t.startsWith('w-') || t.startsWith('h-') ||
        t.startsWith('flex') || t.startsWith('grid')),
  ).length
  return hits >= 2 || prefixCount >= 2
}

export function looksLikeHtmlFragment(src: string): boolean {
  const t = src.trimStart()
  if (!t || !t.startsWith('<')) return false
  const lower = t.toLowerCase()
  if (lower.startsWith('<!doctype') || lower.startsWith('<html')) return false
  return /<(div|section|main|header|footer|nav|article|aside|button|span|p|h[1-6]|ul|ol|li|table|form|input|canvas|style|script|svg)\b/i.test(t)
}

export function wrapHtmlFragment(src: string): string {
  const tail = usesTailwindClasses(src) ? `\n<script src="${TAILWIND_CDN}"></script>` : ''
  return `<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">${tail}
<style>html,body{margin:0;min-height:100%;background:#0b0e17;color:#eef2fa;font-family:system-ui,-apple-system,'Noto Sans KR',sans-serif}</style>
</head><body>
${src}
</body></html>`
}

export function withTailwindCdn(html: string): string {
  if (!usesTailwindClasses(html)) return html
  if (html.includes(TAILWIND_CDN)) return html
  const tag = `<script src="${TAILWIND_CDN}"></script>`
  const headIdx = html.toLowerCase().indexOf('</head>')
  if (headIdx >= 0) return html.slice(0, headIdx) + tag + '\n' + html.slice(headIdx)
  const bodyIdx = html.toLowerCase().indexOf('<body')
  if (bodyIdx >= 0) return html.slice(0, bodyIdx) + tag + '\n' + html.slice(bodyIdx)
  return tag + '\n' + html
}

export function normalizeJsxSource(src: string): string {
  let out = ''
  const defaults: string[] = []
  const lines = src.replace(/\r\n/g, '\n').split('\n')
  let i = 0
  while (i < lines.length) {
    const line = lines[i]
    const trimmed = line.trim()
    if (trimmed.startsWith('import ') || trimmed.startsWith('import{')) {
      if (/^import\s*['"][^'"]+['"];?\s*$/.test(trimmed)) {
        i++
        continue
      }
      let buf = trimmed
      let j = i
      while (!/from\s+['"][^'"]+['"]/.test(buf) && j + 1 < lines.length && j - i < 6) {
        j++
        buf += ' ' + lines[j].trim()
      }
      const m = /^import\s+(.*?)\s+from\s+['"]([^'"]+)['"]/.exec(buf)
      if (!m) {
        i++
        continue
      }
      const what = m[1].trim()
      const module = m[2]
      if (module === 'react' || module.startsWith('react/')) {
        const named = /\{([^}]*)\}/.exec(what)?.[1] || ''
        const names = named
          .split(',')
          .map((s) => s.trim().split(/\s+as\s+/)[0].trim())
          .filter((s) => s && s !== 'React')
        if (names.length) out += `const { ${names.join(', ')} } = React;\n`
      } else if (module === 'react-dom' || module === 'react-dom/client') {
        out += '// (react-dom is global)\n'
      }
      i = j + 1
      continue
    }
    let l = line
    let dm = /^(\s*)export\s+default\s+(async\s+)?function\s+([A-Za-z_$][\w$]*)/.exec(l)
    if (dm) {
      defaults.push(dm[3])
      l = l.replace(dm[0], `${dm[1]}${dm[2] || ''}function ${dm[3]}`)
    }
    let dc = /^(\s*)export\s+default\s+class\s+([A-Za-z_$][\w$]*)/.exec(l)
    if (dc) {
      defaults.push(dc[2])
      l = l.replace(dc[0], `${dc[1]}class ${dc[2]}`)
    }
    l = l.replace(/^(\s*)export\s+default\s+/, '$1const __NoxDefault = ')
    l = l.replace(/^(\s*)export\s+(?=(?:const|let|var|function|class|async)\b)/, '$1')
    out += l + '\n'
    i++
  }
  if (defaults.length) out += defaults.map((d) => `const __NoxDefault = ${d};`).join('\n') + '\n'
  return out.trimEnd()
}

function escapeForScriptTag(src: string): string {
  return src.replace(/<\/script/gi, '<\\/script').replace(/<!--/g, '<\\!--')
}

function reactPreviewHtml(src: string, name: string): string {
  const tsx = name.trim().toLowerCase().endsWith('.tsx') || name.toLowerCase().includes('tsx')
  const normalized = normalizeJsxSource(src)
  const safe = escapeForScriptTag(normalized)
  const filename = tsx ? 'component.tsx' : 'component.jsx'
  const presets = "[['react'], ['typescript', { isTSX: true, allExtensions: true }]]"
  const tw = usesTailwindClasses(src) ? `\n<script src="${TAILWIND_CDN}"></script>` : ''
  return `<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">${tw}
<style>
html,body{margin:0;min-height:100%;background:#0b0e17;color:#eef2fa;font-family:system-ui,-apple-system,'Noto Sans KR',sans-serif}
#root{min-height:100vh}
#nox-banner{position:fixed;left:10px;right:10px;bottom:10px;padding:10px 12px;border-radius:12px;background:#3a1f24;color:#ffd7d7;font:12px/1.5 monospace;white-space:pre-wrap;z-index:9999;display:none}
.nox-offline{padding:24px;font:14px/1.6 system-ui;color:#a0a0a8}
</style></head><body>
<div id="root"></div>
<div id="nox-banner"></div>
<script type="text/plain" id="nox-source">${safe}</script>
<script>
(function(){
  function banner(msg){ var b=document.getElementById('nox-banner'); b.style.display='block'; b.textContent=msg; }
  function loadOne(urls, idx, done){
    if (idx >= urls.length) { done(false); return; }
    var s = document.createElement('script');
    s.src = urls[idx];
    s.onload = function(){ done(true); };
    s.onerror = function(){ s.remove(); loadOne(urls, idx + 1, done); };
    document.head.appendChild(s);
  }
  function showOffline(){
    banner('React 미리보기를 실행하려면 인터넷으로 React 18 CDN(unpkg / jsdelivr)을 한 번 불러와야 해요. 오프라인이라면 코드 탭에서 코드를 복사해 쓰세요.');
    var r = document.getElementById('root');
    if (r) r.innerHTML = '<div class="nox-offline">React 라이브러리를 불러오지 못했어요. 새로고침을 눌러 다시 시도하거나 코드 탭에서 복사하세요.</div>';
  }
  loadOne(['${REACT_CDN}', '${REACT_CDN_FALLBACK}'], 0, function(ok1){
    if (!ok1) { showOffline(); return; }
    loadOne(['${REACT_DOM_CDN}', '${REACT_DOM_CDN_FALLBACK}'], 0, function(ok2){
      if (!ok2) { showOffline(); return; }
      loadOne(['${BABEL_CDN}', '${BABEL_CDN_FALLBACK}'], 0, function(ok3){
        if (!ok3) { showOffline(); return; }
        runApp();
      });
    });
  });
  function runApp(){
    try {
      var src = document.getElementById('nox-source').textContent;
      var out = Babel.transform(src, { presets: ${presets}, filename: '${filename}' }).code;
      out += '\\n;(function(){ var C = (typeof __NoxDefault !== "undefined") ? __NoxDefault : (typeof App !== "undefined") ? App : null; if (!C) { throw new Error("내보낼 React 컴포넌트를 찾지 못했어요 (export default 또는 App 필요)"); } var el = document.getElementById("root"); ReactDOM.createRoot(el).render(React.createElement(C)); })();';
      var s = document.createElement('script');
      s.textContent = out;
      document.body.appendChild(s);
    } catch (e) {
      banner('React 변환 오류: ' + (e && e.message ? e.message : e));
      document.getElementById('root').innerHTML = '<div class="nox-offline">코드를 실행하지 못했어요. 코드 탭에서 확인하세요.</div>';
    }
  }
  window.addEventListener('error', function(e){ if (e && e.message) banner('JS 오류: ' + e.message); });
})();
</script>
</body></html>`
}

export function previewHtml(src: string, name: string): string {
  const lower = src.trimStart().toLowerCase()
  const ext = (name.split('.').pop() || '').toLowerCase()
  const htmlExt = ext === 'html' || ext === 'htm' || ext === 'xhtml'
  if (htmlExt && !lower.startsWith('<!doctype') && !lower.startsWith('<html') && looksLikeHtmlFragment(src)) return wrapHtmlFragment(src)
  if (htmlExt || lower.startsWith('<!doctype') || lower.startsWith('<html')) return withTailwindCdn(src)
  if (ext === 'svg' || lower.startsWith('<svg'))
    return `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>html,body{margin:0;height:100%;display:grid;place-items:center;background:#0b0e17}svg{max-width:96vw;max-height:92vh}</style></head><body>${src}</body></html>`
  if (ext === 'css')
    return `<!doctype html><html><head><meta charset="utf-8"><style>${src}</style></head><body style="font-family:system-ui;background:#10131c;color:#f5f5f7;padding:24px"><h1>CSS 미리보기</h1><p>스타일시트가 적용되었습니다.</p><button>버튼</button></body></html>`
  if (isReactArtifact(name, src)) return reactPreviewHtml(src, name)
  return `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head><body style="font-family:monospace;padding:16px;background:#0b0e17;color:#f5f5f7"><pre id="out" style="white-space:pre-wrap"></pre><script>
try { ${src.replace(/<\/script/gi, '<\\/script')} ; document.getElementById('out').textContent += '\\n\\n[JavaScript 실행 완료]'; }
catch(e) { document.getElementById('out').textContent = e.stack || String(e); }
</script></body></html>`
}

/** 저장된 아티팩트가 코드 결과물인지 (아티팩트 보관함에는 코딩 결과물만) */
export function isCodeArtifact(name: string): boolean {
  const ext = (name.split('.').pop() || '').toLowerCase()
  return ['html', 'htm', 'svg', 'js', 'mjs', 'jsx', 'tsx', 'css', 'json', 'py', 'kt', 'java', 'ts', 'xml', 'sql', 'sh', 'md'].includes(ext)
}

/** 텍스트에서 코드 펜스 목록을 뽑아 아티팩트로 변환할 후보를 만든다 */
export function extractArtifactsFromText(text: string): { name: string; source: string; ext: string }[] {
  const out: { name: string; source: string; ext: string }[] = []
  const parts = splitMessage(text)
  let idx = 0
  for (const p of parts) {
    if (p.kind !== 'code') continue
    const ext = codeExtension(p.block.lang, p.block.code)
    if (ext === 'txt' || p.block.code.trim().length < 20) continue
    out.push({ name: artifactFileName(p.block, idx), source: p.block.code, ext })
    idx++
  }
  return out
}

export function downloadTextFile(name: string, content: string, mime = 'text/plain;charset=utf-8') {
  const blob = new Blob([content], { type: mime })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = name
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1500)
}

export async function copyToClipboard(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    try {
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      const ok = document.execCommand('copy')
      ta.remove()
      return ok
    } catch {
      return false
    }
  }
}

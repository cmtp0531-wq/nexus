import { marked } from 'marked'
import DOMPurify from 'dompurify'

marked.setOptions({ gfm: true, breaks: true })

/** 마크다운 → 안전한 HTML (테이블·목록·코드·링크 지원) */
export function renderMarkdown(src: string): string {
  const rawHtml = marked.parse(src || '', { async: false }) as string
  return DOMPurify.sanitize(rawHtml, {
    ADD_ATTR: ['target', 'rel'],
    FORBID_TAGS: ['style', 'form', 'input', 'iframe', 'object', 'embed'],
  })
}

/** 공통 마크다운 미리보기용 순수 텍스트 (알림·제목 등) */
export function plainText(src: string, max = 120): string {
  const noCode = src.replace(/```[\s\S]*?```/g, ' ').replace(/[#>*_`~\-]/g, ' ')
  const t = noCode.replace(/\s+/g, ' ').trim()
  return t.length > max ? t.slice(0, max) + '…' : t
}

export function escapeHtml(s: string): string {
  return s
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

// NOX Web — 1.0.49 검색 · 심층리서치용 가벼운 웹 자료 수집 (위키백과 오픈 API · CORS 지원)
// 실패해도 조용히 빈 결과를 돌려주고, 모델의 기본 지식으로 계속 답한다.

export interface WebSource {
  title: string
  url: string
  snippet: string
  extract?: string
}

async function fetchWithTimeout(url: string, ms: number): Promise<Response | null> {
  const ctrl = new AbortController()
  const timer = setTimeout(() => ctrl.abort(), ms)
  try {
    const res = await fetch(url, { signal: ctrl.signal })
    if (!res.ok) return null
    return res
  } catch {
    return null
  } finally {
    clearTimeout(timer)
  }
}

function stripHtml(s: string): string {
  return s.replace(/<[^>]+>/g, '').replace(/&quot;/g, '"').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/\s+/g, ' ').trim()
}

function pageUrl(lang: string, title: string): string {
  return `https://${lang}.wikipedia.org/wiki/${encodeURIComponent(title.replace(/ /g, '_'))}`
}

async function wikiSearch(lang: 'ko' | 'en', query: string, limit: number): Promise<WebSource[]> {
  const params = new URLSearchParams({
    action: 'query', list: 'search', srsearch: query, srlimit: String(limit), format: 'json', origin: '*',
  })
  const res = await fetchWithTimeout(`https://${lang}.wikipedia.org/w/api.php?${params.toString()}`, 4500)
  if (!res) return []
  try {
    const j = await res.json()
    const hits = j?.query?.search || []
    return hits.map((h: any) => ({
      title: String(h.title || ''),
      url: pageUrl(lang, String(h.title || '')),
      snippet: stripHtml(String(h.snippet || '')).slice(0, 220),
    })).filter((s: WebSource) => s.title)
  } catch {
    return []
  }
}

async function wikiExtract(lang: 'ko' | 'en', title: string): Promise<string> {
  const res = await fetchWithTimeout(`https://${lang}.wikipedia.org/api/rest_v1/page/summary/${encodeURIComponent(title.replace(/ /g, '_'))}`, 4500)
  if (!res) return ''
  try {
    const j = await res.json()
    return String(j?.extract || '').replace(/\s+/g, ' ').trim().slice(0, 900)
  } catch {
    return ''
  }
}

/**
 * 검색(빠른 · top 3) / 심층리서치 · 자료조사(deep · top 5 + 본문 요약).
 * 한국어 위키를 먼저 찾고 결과가 적으면 영어 위키도 함께 찾는다.
 */
export async function webResearch(query: string, deep: boolean): Promise<{ sources: WebSource[]; block: string }> {
  const q = query.replace(/\s+/g, ' ').trim().slice(0, 120)
  if (!q) return { sources: [], block: '' }
  const limit = deep ? 5 : 3
  let hits = await wikiSearch('ko', q, limit)
  if (hits.length < Math.min(2, limit)) {
    const en = await wikiSearch('en', q, limit - hits.length)
    const seen = new Set(hits.map((h) => h.title))
    for (const e of en) if (!seen.has(e.title)) hits.push(e)
  }
  hits = hits.slice(0, limit)
  if (hits.length === 0) return { sources: [], block: '' }
  const withExtracts = await Promise.all(
    hits.map(async (h) => ({ ...h, extract: await wikiExtract(h.url.includes('/en.') ? 'en' : 'ko', h.title) })),
  )
  const sources: WebSource[] = withExtracts.map((s) => ({
    title: s.title,
    url: s.url,
    snippet: (s.extract || s.snippet || '').slice(0, deep ? 500 : 260),
  }))
  const lines: string[] = []
  lines.push(`# 웹 검색 자료 (위키백과 · ${new Date().toLocaleDateString('ko-KR')})`)
  lines.push('아래 자료를 근거로 활용하고, 답의 출처에는 [1][2] 번호와 함께 링크를 적어라. 자료에 없는 내용은 추측하지 말고 한계를 밝혀라.')
  sources.forEach((s, i) => {
    lines.push(`[${i + 1}] ${s.title} — ${s.url}`)
    lines.push(s.snippet || '(요약 없음)')
  })
  return { sources, block: lines.join('\n') }
}

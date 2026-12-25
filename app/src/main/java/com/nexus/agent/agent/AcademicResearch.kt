package com.nexus.agent.agent

import com.nexus.agent.ai.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.76 — 대학급 학술 리서치 & 인용 엔진 (스킬 #1~#12).
 *  - Semantic Scholar · PubMed(NCBI E-utilities) · KCI/RISS 실제 무료 API/검색 URL + 파서
 *  - arXiv · Crossref · OpenAlex 는 [Scholar] 의 파서를 그대로 쓴다.
 *  - MLA 9판 / APA 7판 / Chicago 참고문헌 포매터, 본문 인용 매핑, 교차 팩트체크, 용어집, 신뢰도 배지.
 *  - Android 의존 없는 순수 Kotlin (네트워크 호출만 OkHttp) → 단위 테스트 대상.
 */
object AcademicResearch {

    // ─────────── 1. Semantic Scholar ───────────

    const val S2_FIELDS = "title,authors,year,venue,abstract,citationCount,externalIds,openAccessPdf,tldr,url,publicationTypes"

    fun semanticScholarUrl(q: String, limit: Int = 8): String = "https://api.semanticscholar.org/graph/v1/paper/search".toHttpUrl().newBuilder()
        .addQueryParameter("query", q.trim())
        .addQueryParameter("limit", limit.coerceIn(1, 20).toString())
        .addQueryParameter("fields", S2_FIELDS)
        .build().toString()

    fun parseSemanticScholar(json: String): List<Scholar.Paper> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("data") ?: return emptyList()
        val out = mutableListOf<Scholar.Paper>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title").trim()
            if (title.isBlank()) continue
            val authors = o.optJSONArray("authors")?.let { a ->
                (0 until a.length()).mapNotNull { j -> a.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() } }
            }.orEmpty()
            val ext = o.optJSONObject("externalIds")
            val doi = ext?.optString("DOI")?.takeIf { it.isNotBlank() && it != "null" } ?: ""
            val pdf = o.optJSONObject("openAccessPdf")?.optString("url")?.takeIf { it.startsWith("http") } ?: ""
            val tldr = o.optJSONObject("tldr")?.optString("text")?.takeIf { it.isNotBlank() && it != "null" }
            val abstract = o.optString("abstract").takeIf { it.isNotBlank() && it != "null" } ?: tldr.orEmpty()
            val url = pdf.ifBlank { o.optString("url").takeIf { it.startsWith("http") } ?: (if (doi.isNotBlank()) "https://doi.org/$doi" else "") }
            out += Scholar.Paper(
                title = title, authors = authors, year = o.optInt("year", 0),
                venue = o.optString("venue").takeIf { it != "null" }.orEmpty(),
                doi = doi, url = url, abstract = abstract, citations = o.optInt("citationCount", 0),
            )
        }
        return out
    }

    suspend fun searchSemanticScholar(http: OkHttpClient, q: String, limit: Int = 8): List<Scholar.Paper> =
        runCatching {
            withTimeoutOrNull(9_000L) { parseSemanticScholar(get(http, semanticScholarUrl(q, limit))) }.orEmpty()
        }.getOrElse { if (it is CancellationException) throw it; emptyList() }

    // ─────────── 2. PubMed (NCBI E-utilities) ───────────

    fun pubmedSearchUrl(term: String, retmax: Int = 8): String = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esearch.fcgi".toHttpUrl().newBuilder()
        .addQueryParameter("db", "pubmed").addQueryParameter("term", term.trim())
        .addQueryParameter("retmode", "json").addQueryParameter("retmax", retmax.coerceIn(1, 20).toString())
        .addQueryParameter("sort", "relevance").build().toString()

    fun pubmedSummaryUrl(pmids: List<String>): String = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esummary.fcgi".toHttpUrl().newBuilder()
        .addQueryParameter("db", "pubmed").addQueryParameter("id", pmids.joinToString(","))
        .addQueryParameter("retmode", "json").build().toString()

    fun pubmedFetchUrl(pmids: List<String>): String = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/efetch.fcgi".toHttpUrl().newBuilder()
        .addQueryParameter("db", "pubmed").addQueryParameter("id", pmids.joinToString(","))
        .addQueryParameter("retmode", "xml").build().toString()

    /** esearch.fcgi JSON → PMID 목록 */
    fun parsePubmedIds(json: String): List<String> {
        val ids = runCatching { JSONObject(json).optJSONObject("esearchresult")?.optJSONArray("idlist") }.getOrNull() ?: return emptyList()
        return (0 until ids.length()).mapNotNull { ids.optString(it).takeIf { s -> s.isNotBlank() } }
    }

    /** esummary.fcgi JSON → 논문 목록 */
    fun parsePubmedSummary(json: String): List<Scholar.Paper> {
        val result = runCatching { JSONObject(json).optJSONObject("result") }.getOrNull() ?: return emptyList()
        val uids = result.optJSONArray("uids") ?: return emptyList()
        val out = mutableListOf<Scholar.Paper>()
        for (i in 0 until uids.length()) {
            val uid = uids.optString(i)
            val o = result.optJSONObject(uid) ?: continue
            val title = o.optString("title").trim().trimEnd('.')
            if (title.isBlank()) continue
            val authors = o.optJSONArray("authors")?.let { a ->
                (0 until a.length()).mapNotNull { j -> a.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() } }
            }.orEmpty()
            val doi = o.optJSONArray("articleids")?.let { a ->
                (0 until a.length()).mapNotNull { j -> a.optJSONObject(j) }
                    .firstOrNull { it.optString("idtype") == "doi" }?.optString("value")
            }.orEmpty()
            val year = Regex("(\\d{4})").find(o.optString("pubdate"))?.groupValues?.get(1)?.toIntOrNull() ?: 0
            out += Scholar.Paper(
                title = title, authors = authors, year = year,
                venue = o.optString("fulljournalname").ifBlank { o.optString("source") },
                doi = doi, url = "https://pubmed.ncbi.nlm.nih.gov/$uid/",
                abstract = "", citations = 0,
            )
        }
        return out
    }

    /** efetch XML → 제목·초록 보완 (PMID 순서 유지) */
    fun parsePubmedXml(xml: String): List<Scholar.Paper> {
        val blocks = Regex("<PubmedArticle[\\s\\S]*?</PubmedArticle>").findAll(xml).map { it.value }.toList()
        if (blocks.isEmpty()) return emptyList()
        return blocks.mapNotNull { b ->
            fun tag(n: String): String = Regex("<$n[^>]*>([\\s\\S]*?)</$n>").find(b)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), " ")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            val title = tag("ArticleTitle").trimEnd('.')
            if (title.isBlank()) return@mapNotNull null
            val authors = Regex("<Author[\\s\\S]*?</Author>").findAll(b).mapNotNull { a ->
                val last = Regex("<LastName>([\\s\\S]*?)</LastName>").find(a.value)?.groupValues?.get(1).orEmpty()
                val fore = Regex("<ForeName>([\\s\\S]*?)</ForeName>").find(a.value)?.groupValues?.get(1).orEmpty()
                listOf(fore, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }
            }.toList()
            val pmid = tag("PMID")
            val abstract = Regex("<AbstractText[^>]*>([\\s\\S]*?)</AbstractText>").findAll(b).joinToString(" ") {
                it.groupValues[1].replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
            }.trim()
            val journal = tag("Title")
            val year = Regex("<PubDate[\\s\\S]*?<Year>(\\d{4})</Year>").find(b)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("<PubMedPubDate[\\s\\S]*?<Year>(\\d{4})</Year>").find(b)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val doi = Regex("<ArticleId IdType=\"doi\">([\\s\\S]*?)</ArticleId>").find(b)?.groupValues?.get(1).orEmpty()
            Scholar.Paper(title, authors, year, journal, doi, "https://pubmed.ncbi.nlm.nih.gov/$pmid/", abstract, 0)
        }
    }

    suspend fun searchPubMed(http: OkHttpClient, q: String, limit: Int = 6): List<Scholar.Paper> = runCatching {
        withTimeoutOrNull(10_000L) {
            val ids = parsePubmedIds(get(http, pubmedSearchUrl(q, limit)))
            if (ids.isEmpty()) return@withTimeoutOrNull emptyList<Scholar.Paper>()
            val summary = parsePubmedSummary(get(http, pubmedSummaryUrl(ids)))
            // 초록은 efetch XML 로 보완 (실패해도 요약 정보는 남긴다)
            val xml = runCatching { get(http, pubmedFetchUrl(ids)) }.getOrDefault("")
            val byTitle = runCatching { parsePubmedXml(xml).associateBy { it.title.lowercase().take(40) } }.getOrDefault(emptyMap())
            summary.map { p ->
                val extra = byTitle[p.title.lowercase().take(40)]
                if (extra != null && p.abstract.isBlank()) p.copy(abstract = extra.abstract) else p
            }
        }.orEmpty()
    }.getOrElse { if (it is CancellationException) throw it; emptyList() }

    // ─────────── 3. KCI / RISS 한국 학술지 탐색 URL ───────────

    fun koreanSearchUrl(q: String): String = "https://www.kci.go.kr/kciportal/po/search/poArtiSearList.kci?poSearchBean.searchQuery=" +
        java.net.URLEncoder.encode(q.trim(), "UTF-8")

    fun rissSearchUrl(q: String): String = "https://www.riss.kr/search/Search.do?query=" +
        java.net.URLEncoder.encode(q.trim(), "UTF-8")

    // ─────────── 4. 인용 포매터 (MLA 9 · APA 7 · Chicago 17) ───────────

    /** "Given Family" → (성, 이름) */
    private fun splitName(full: String): Pair<String, String> {
        val t = full.trim()
        if (t.isEmpty()) return "" to ""
        if (t.contains(",")) {
            val p = t.split(",", limit = 2)
            return p[0].trim() to p[1].trim()
        }
        val parts = t.split(Regex("\\s+"))
        if (parts.size == 1) return parts[0] to ""
        return parts.last() to parts.dropLast(1).joinToString(" ")
    }

    private fun initials(given: String): String = given.split(Regex("[\\s.-]+")).filter { it.isNotBlank() }
        .joinToString(" ") { it.first().uppercase() + "." }

    private fun cleanTitle(t: String): String = t.trim().trimEnd('.')

    private fun doiOrUrl(p: Scholar.Paper): String = when {
        p.doi.isNotBlank() -> "https://doi.org/${p.doi.trim()}"
        p.url.isNotBlank() -> p.url.trim()
        else -> ""
    }

    /** MLA 9판 Works Cited 한 항목 (저자 3명 이상 → 첫 저자 + et al.) */
    fun citeMla9(p: Scholar.Paper, accessed: String = "", pages: String = "", volume: String = "", issue: String = ""): String {
        val title = cleanTitle(p.title)
        val authors = p.authors.filter { it.isNotBlank() }
        val who = when (authors.size) {
            0 -> ""
            1 -> splitName(authors[0]).let { (f, g) -> if (g.isBlank()) f else "$f, $g" }
            2 -> {
                val (f1, g1) = splitName(authors[0]); val (f2, g2) = splitName(authors[1])
                val a1 = if (g1.isBlank()) f1 else "$f1, $g1"
                "$a1, and ${listOf(g2, f2).filter { it.isNotBlank() }.joinToString(" ")}"
            }
            else -> {
                val (f1, g1) = splitName(authors[0])
                (if (g1.isBlank()) f1 else "$f1, $g1") + ", et al."
            }
        }
        val isJournal = p.venue.isNotBlank()
        val parts = mutableListOf<String>()
        if (isJournal) parts += p.venue.trim()
        if (volume.isNotBlank()) parts += "vol. $volume"
        if (issue.isNotBlank()) parts += "no. $issue"
        if (p.year > 0) parts += p.year.toString()
        if (pages.isNotBlank()) parts += "pp. $pages"
        val link = doiOrUrl(p)
        if (link.isNotBlank()) parts += link
        val sb = StringBuilder()
        if (who.isNotBlank()) {
            sb.append(who)
            if (!who.endsWith(".")) sb.append(".")
            sb.append(" ")
        }
        sb.append("\"").append(title).append(".\"")
        if (parts.isNotEmpty()) sb.append(" ").append(parts.joinToString(", ")).append(".")
        else sb.append(".")
        if (accessed.isNotBlank()) sb.append(" Accessed ").append(accessed).append(".")
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    /** APA 7판 References 한 항목 */
    fun citeApa7(p: Scholar.Paper): String {
        val authors = p.authors.filter { it.isNotBlank() }.map { a ->
            val (f, g) = splitName(a)
            if (g.isBlank()) f else "$f, ${initials(g)}"
        }
        val who = when {
            authors.isEmpty() -> ""
            authors.size == 1 -> authors[0]
            authors.size <= 20 -> authors.dropLast(1).joinToString(", ") + ", & " + authors.last()
            else -> authors.take(19).joinToString(", ") + ", ... " + authors.last()
        }
        val year = if (p.year > 0) "(${p.year})." else "(n.d.)."
        val title = cleanTitle(p.title)
        val venue = if (p.venue.isNotBlank()) "${p.venue.trim()}." else ""
        val link = doiOrUrl(p)
        return listOf(who, year, "$title.", venue, link).filter { it.isNotBlank() }.joinToString(" ").replace(Regex("\\s+"), " ").trim()
    }

    /** Chicago 17판 (Notes-Bibliography · 참고문헌 형식) */
    fun citeChicago(p: Scholar.Paper): String {
        val authors = p.authors.filter { it.isNotBlank() }.mapIndexed { i, a ->
            val (f, g) = splitName(a)
            if (i == 0) listOf(f, g).filter { it.isNotBlank() }.joinToString(", ") else listOf(g, f).filter { it.isNotBlank() }.joinToString(" ")
        }
        val who = when {
            authors.isEmpty() -> ""
            authors.size == 1 -> authors[0]
            authors.size == 2 -> authors.joinToString(", and ")
            else -> authors.dropLast(1).joinToString(", ") + ", and " + authors.last()
        }
        val title = cleanTitle(p.title)
        val venue = p.venue.trim()
        val year = if (p.year > 0) p.year.toString() else "n.d."
        val link = doiOrUrl(p)
        val body = if (venue.isNotBlank()) "\"$title.\" $venue ($year)." else "\"$title.\" $year."
        return listOf(who + ".", body, link).filter { it.isNotBlank() && it != "." }.joinToString(" ").replace(Regex("\\s+"), " ").trim()
    }

    /** 본문 인용 — MLA "(성)" / APA "(성, 연도)" / Chicago "(성 연도)" */
    fun inTextCitation(p: Scholar.Paper, style: String = "mla", page: String = ""): String {
        val family = p.authors.firstOrNull()?.let { splitName(it).first }.orEmpty()
        val y = if (p.year > 0) p.year.toString() else "n.d."
        return when (style.lowercase()) {
            "apa" -> "(${family.ifBlank { "저자 미상" }}, $y${if (page.isNotBlank()) ", p. $page" else ""})"
            "chicago" -> "(${family.ifBlank { "저자 미상" }} $y${if (page.isNotBlank()) ", $page" else ""})"
            else -> "(${family.ifBlank { "저자 미상" }}${if (page.isNotBlank()) " $page" else ""})"
        }
    }

    /** MLA 9판 Works Cited — 저자 성 알파벳 순 정렬 */
    fun worksCited(papers: List<Scholar.Paper>): String = papers
        .sortedBy { it.authors.firstOrNull()?.let { splitName(it).first.lowercase() } ?: it.title.lowercase() }
        .joinToString("\n") { citeMla9(it).let { s -> (if (s.endsWith(".")) s else "$s.") } }

    // ─────────── 5. 교차 팩트체크 ───────────

    enum class VerifyStatus(val label: String) { CONFIRMED("확정"), SINGLE_SOURCE("단일 출처"), DISPUTED("출처 간 불일치"), UNVERIFIED("미확인") }

    data class Claim(val text: String, val value: String = "", val sources: List<String>)
    data class VerifiedClaim(val text: String, val status: VerifyStatus, val credible: List<String>, val note: String)

    private fun domain(url: String): String = runCatching { java.net.URI(url.trim()).host?.removePrefix("www.").orEmpty() }
        .getOrElse { url.trim().lowercase().substringAfter("://", url).substringBefore("/") }

    /** 공신력 있는(신뢰도 2 이상) 독립 도메인이 2개 이상 같은 값을 주장하면 확정 */
    fun crossVerify(claims: List<Claim>): List<VerifiedClaim> = claims.map { c ->
        val credible = c.sources.filter { ResearchFlow.trust(it) >= 2 }
        val domains = credible.map { domain(it) }.filter { it.isNotBlank() }.distinct()
        val values = if (c.value.isNotBlank()) {
            // "url=값" 형태의 sources 가 있으면 값 불일치를 본다
            c.sources.mapNotNull { s -> s.substringAfter('=', "").takeIf { it.isNotBlank() } }.distinct()
        } else emptyList()
        when {
            values.size > 1 -> VerifiedClaim(c.text, VerifyStatus.DISPUTED, credible, "값 후보 ${values.joinToString(" vs ")} — 조사 시기·대상 확인 필요")
            domains.size >= 2 -> VerifiedClaim(c.text, VerifyStatus.CONFIRMED, credible, "독립 출처 ${domains.size}곳: ${domains.joinToString(", ")}")
            domains.size == 1 -> VerifiedClaim(c.text, VerifyStatus.SINGLE_SOURCE, credible, "출처 1곳(${domains[0]}) — 교차 확인 필요")
            else -> VerifiedClaim(c.text, VerifyStatus.UNVERIFIED, credible, "공신력 있는 출처 없음")
        }
    }

    // ─────────── 6. 용어집 추출 ───────────

    data class Term(val term: String, val definition: String)

    /** 보고서에서 핵심 용어와 정의를 뽑는다: "**용어**: 정의", "용어란 ...", "용어(설명)" 등 */
    fun extractGlossary(text: String, max: Int = 10): List<Term> {
        val out = LinkedHashMap<String, String>()
        // ① "**용어**: 정의" / "- 용어: 정의"
        Regex("(?m)^\\s*(?:[-*•]|\\d+[.)])?\\s*(?:\\*\\*|__)?([가-힣A-Za-z][가-힣A-Za-z0-9 ·-]{1,22})(?:\\*\\*|__)?\\s*[:：]\\s*(.{8,180})$")
            .findAll(text).forEach { m ->
                val term = m.groupValues[1].trim()
                if (term !in out) out[term] = m.groupValues[2].trim()
            }
        // ② "용어(영어)는 ...을 의미한다" / "용어란 ...이다"
        Regex("([가-힣A-Za-z][가-힣A-Za-z0-9-]{1,18})\\s*(?:\\([^)]{0,30}\\))?\\s*(?:이란|란|은|는)\\s+([^.!\n]{8,140}?(?:이다|한다|뜻한다|의미한다))").findAll(text).forEach { m ->
            val term = m.groupValues[1].trim()
            if (term.length in 2..20 && term !in out && out.size < max) out[term] = m.groupValues[2].trim()
        }
        // ③ **용어** — 정의 (아이러니하게 강조된 용어)
        Regex("(?:\\*\\*|__)?([가-힣A-Za-z][가-힣A-Za-z0-9 ·-]{1,22})(?:\\*\\*|__)?\\s+[—–]\\s+([^.\n]{8,160})").findAll(text).forEach { m ->
            val term = m.groupValues[1].trim()
            if (term !in out) out[term] = m.groupValues[2].trim()
        }
        return out.entries.take(max).map { Term(it.key, it.value) }
    }

    fun glossaryBlock(terms: List<Term>): String =
        if (terms.isEmpty()) "" else "## 용어집\n" + terms.joinToString("\n") { "- **${it.term}**: ${it.definition}" }

    // ─────────── 7. 출처 신뢰도 등급 배지 ───────────

    data class Badge(val level: Int, val label: String, val tone: String)

    private val PEER_HOSTS = listOf(
        "doi.org", "arxiv.org", "pubmed.ncbi.nlm.nih.gov", "ncbi.nlm.nih.gov", "nature.com", "science.org", "sciencedirect.com",
        "springer.com", "wiley.com", "ieee.org", "acm.org", "jstor.org", "kci.go.kr", "riss.kr", "dbpia.co.kr", "semanticscholar.org",
        "openalex.org", "crossref.org", "plos.org", "mdpi.com", "frontiersin.org", "cell.com", "thelancet.com", "nejm.org", "bmj.com",
    )

    fun reliabilityBadge(url: String): Badge {
        val h = domain(url).lowercase()
        fun under(vararg ds: String) = ds.any { h == it || h.endsWith(".$it") }
        return when {
            under(*PEER_HOSTS.toTypedArray()) || h.endsWith(".ac.kr") || h.endsWith(".edu") -> Badge(4, "동료심사 논문·학술", "violet")
            Regex("(^|\\.)(gov|go\\.kr|mil|int)(\\.[a-z]{2})?$|\\.or\\.kr$").containsMatchIn(h) ||
                under("oecd.org", "worldbank.org", "imf.org", "un.org", "europa.eu", "kostat.go.kr", "kosis.kr") -> Badge(3, "공식기관", "cyan")
            under("reuters.com", "apnews.com", "bbc.com", "bbc.co.uk", "yna.co.kr", "nytimes.com", "ft.com", "bloomberg.com",
                "economist.com", "kbs.co.kr", "hani.co.kr", "chosun.com", "joongang.co.kr", "donga.com", "khan.co.kr") -> Badge(2, "뉴스·언론", "amber")
            under("tistory.com", "blog.naver.com", "cafe.naver.com", "brunch.co.kr", "namu.wiki", "medium.com", "quora.com",
                "reddit.com", "youtube.com", "facebook.com", "instagram.com", "x.com", "wikipedia.org", "velog.io", "kin.naver.com") -> Badge(0, "개인 글·위키", "red")
            else -> Badge(1, "일반 웹", "dim")
        }
    }

    /** 참고문헌 목록에 배지 붙이기 */
    fun withBadges(urls: List<String>): String = urls.joinToString("\n") { u ->
        val b = reliabilityBadge(u); "- [${b.label}] $u"
    }

    private suspend fun get(http: OkHttpClient, url: String): String =
        http.newCall(Request.Builder().url(url).header("User-Agent", "NOX-Android/1.0").get().build()).await().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
}

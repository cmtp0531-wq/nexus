package com.nexus.agent.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import com.nexus.agent.ai.await
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.52 — 심층리서치용 학술 자료 검색. 키 없이 쓰는 공개 서지 DB(Crossref · OpenAlex · arXiv)에서
 * 실제 논문의 저자·연도·학술지·DOI·초록을 가져온다. 한 곳이 막혀도 나머지로 계속한다.
 */
object Scholar {

    data class Paper(
        val title: String, val authors: List<String>, val year: Int, val venue: String,
        val doi: String, val url: String, val abstract: String, val citations: Int,
    ) {
        /** 참고문헌 한 줄 (저자 (연도). 제목. 학술지. DOI) */
        fun reference(): String {
            val who = when {
                authors.isEmpty() -> ""
                authors.size > 6 -> authors.take(6).joinToString(", ") + " 외"
                else -> authors.joinToString(", ")
            }
            val head = listOf(who, if (year > 0) "($year)" else "").filter { it.isNotBlank() }.joinToString(" ")
            return listOf(head, title.trimEnd('.'), venue, if (doi.isNotBlank()) "https://doi.org/$doi" else url)
                .filter { it.isNotBlank() }.joinToString(". ")
        }
    }

    private fun clean(s: String) = WebTools.decodeEntities(s.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim()
    private fun doiOf(s: String) = s.trim().removePrefix("https://doi.org/").removePrefix("http://dx.doi.org/").removePrefix("http://doi.org/").lowercase()
    private fun <T> JSONArray?.objects(f: (JSONObject) -> T?): List<T> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { i -> optJSONObject(i)?.let(f) }

    fun crossrefUrl(q: String, limit: Int): String = "https://api.crossref.org/works".toHttpUrl().newBuilder()
        .addQueryParameter("query.bibliographic", q).addQueryParameter("rows", limit.toString())
        .addQueryParameter("select", "title,author,issued,container-title,DOI,URL,abstract,is-referenced-by-count,type").build().toString()

    fun openAlexUrl(q: String, limit: Int): String = "https://api.openalex.org/works".toHttpUrl().newBuilder()
        .addQueryParameter("search", q).addQueryParameter("per-page", limit.toString())
        .addQueryParameter("filter", "is_retracted:false").build().toString()

    fun arxivUrl(q: String, limit: Int): String = "https://export.arxiv.org/api/query".toHttpUrl().newBuilder()
        .addQueryParameter("search_query", "all:" + q.replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().split(Regex("\\s+")).joinToString(" AND all:"))
        .addQueryParameter("max_results", limit.toString()).addQueryParameter("sortBy", "relevance").build().toString()

    fun parseCrossref(json: String): List<Paper> =
        JSONObject(json).optJSONObject("message")?.optJSONArray("items").objects { o ->
            val title = clean(o.optJSONArray("title")?.optString(0).orEmpty())
            val doi = doiOf(o.optString("DOI"))
            if (title.isBlank() || doi.isBlank() || o.optString("type") == "component") return@objects null
            Paper(
                title,
                o.optJSONArray("author").objects { a -> listOf(a.optString("given"), a.optString("family")).filter { it.isNotBlank() }.joinToString(" ").ifBlank { a.optString("name") }.ifBlank { null } },
                o.optJSONObject("issued")?.optJSONArray("date-parts")?.optJSONArray(0)?.optInt(0, 0) ?: 0,
                clean(o.optJSONArray("container-title")?.optString(0).orEmpty()),
                doi, "https://doi.org/$doi", clean(o.optString("abstract")), o.optInt("is-referenced-by-count", 0),
            )
        }

    fun parseOpenAlex(json: String): List<Paper> =
        JSONObject(json).optJSONArray("results").objects { o ->
            val title = clean(o.optString("display_name").takeIf { it != "null" }.orEmpty())
            if (title.isBlank() || o.optBoolean("is_retracted", false)) return@objects null
            val doi = doiOf(o.optString("doi").takeIf { it != "null" }.orEmpty())
            val loc = o.optJSONObject("primary_location")
            val landing = loc?.optString("landing_page_url")?.takeIf { it.startsWith("http") }
            Paper(
                title,
                o.optJSONArray("authorships").objects { a -> a.optJSONObject("author")?.optString("display_name")?.takeIf { it.isNotBlank() && it != "null" } },
                o.optInt("publication_year", 0),
                loc?.optJSONObject("source")?.optString("display_name")?.takeIf { it != "null" }.orEmpty(),
                doi, if (doi.isNotBlank()) "https://doi.org/$doi" else landing ?: o.optString("id"),
                abstractOf(o.optJSONObject("abstract_inverted_index")), o.optInt("cited_by_count", 0),
            )
        }

    /** OpenAlex 는 초록을 {단어: [위치…]} 로 준다 */
    fun abstractOf(index: JSONObject?): String {
        if (index == null) return ""
        val words = java.util.TreeMap<Int, String>()
        for (w in index.keys()) {
            val at = index.optJSONArray(w) ?: continue
            for (i in 0 until at.length()) words[at.optInt(i)] = w
        }
        return words.values.joinToString(" ")
    }

    fun parseArxiv(xml: String): List<Paper> = xml.split("<entry>").drop(1).mapNotNull { e ->
        fun tag(n: String) = Regex("<$n[^>]*>([\\s\\S]*?)</$n>").find(e)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
        val title = tag("title")
        val id = tag("id").replace("http://", "https://")
        if (title.isBlank() || !id.startsWith("https://arxiv.org/")) return@mapNotNull null
        Paper(
            title, Regex("<name>([\\s\\S]*?)</name>").findAll(e).map { clean(it.groupValues[1]) }.toList(),
            tag("published").take(4).toIntOrNull() ?: 0, "arXiv (동료 심사 전 원고)", doiOf(tag("arxiv:doi")), id, tag("summary"), 0,
        )
    }

    /** 여러 DB·검색어 결과를 합친다: 같은 논문은 정보가 많은 쪽을 남기고, 질의와 관련 있는 것만, 초록·인용이 있는 것부터 */
    fun merge(all: List<Paper>, queries: List<String>, limit: Int): List<Paper> {
        val terms = queries.flatMap { it.lowercase().split(Regex("[^\\p{L}\\p{N}]+")) }.filter { it.length >= 3 }.toSet() - setOf("the", "and", "for", "with", "from", "effect", "effects", "study", "analysis", "review")
        fun hits(p: Paper): Int { val t = (p.title + " " + p.abstract).lowercase(); return terms.count { t.contains(it) } }
        val need = if (terms.size >= 3) 2 else 1
        return all.groupBy { p -> p.title.lowercase().filter { it.isLetterOrDigit() } }
            .map { (_, same) -> same.maxBy { it.abstract.length + (if (it.doi.isNotBlank()) 200 else 0) } }
            .filter { terms.isEmpty() || hits(it) >= need }
            .sortedByDescending { p -> hits(p) * 10.0 + (if (p.abstract.length > 100) 12.0 else 0.0) + minOf(15.0, Math.log1p(p.citations.toDouble()) * 2.5) }
            .take(limit)
    }

    private suspend fun get(http: OkHttpClient, url: String): String =
        http.newCall(Request.Builder().url(url).header("User-Agent", "NOX-Android/1.0").get().build()).await().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            r.body?.string().orEmpty()
        }

    suspend fun search(http: OkHttpClient, queries: List<String>, limit: Int = 8): List<Paper> = coroutineScope {
        val found = queries.take(3).flatMap { q ->
            listOf<suspend () -> List<Paper>>(
                { parseOpenAlex(get(http, openAlexUrl(q, 8))) },
                { parseCrossref(get(http, crossrefUrl(q, 8))) },
                { parseArxiv(get(http, arxivUrl(q, 5))) },
                // 1.0.76 — Semantic Scholar · PubMed (NCBI E-utilities) 무료 API 추가
                { AcademicResearch.parseSemanticScholar(get(http, AcademicResearch.semanticScholarUrl(q, 8))) },
                { AcademicResearch.searchPubMed(http, q, 3) },
            ).map { call ->
                async {
                    withTimeoutOrNull(9_000L) {
                        try { call() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                    }.orEmpty()
                }
            }
        }.awaitAll().flatten()
        merge(found, queries, limit)
    }
}

/** 1.0.52 — 자료조사의 순수 로직: 검색 계획, 출처 신뢰도, 인용 번호 검사, 참고문헌 목록 */
object ResearchFlow {

    data class Plan(val web: List<String>, val papers: List<String>)

    fun planSystem(): String =
        "너는 학술 사서다. 조사 요청을 읽고 검색어만 만든다. JSON 객체 하나만 출력한다.\n" +
            "{\"web\":[웹 검색어 3~4개],\"papers\":[논문 검색용 영어 키워드 2개]}\n" +
            "- web: 서로 다른 면(정의·현황 수치, 공식 통계나 기관 발표, 반론·한계, 최신 변화)을 찾는 짧은 검색어. 국내 주제면 한국어, 국제 주제면 영어도 섞는다.\n" +
            "- papers: 핵심 개념 3~6단어의 영어. 논문으로 다룰 주제가 아니면 빈 배열."

    fun parsePlan(raw: String, goal: String): Plan {
        val o = runCatching { JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1)) }.getOrNull()
        fun list(k: String, n: Int) = o?.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }.orEmpty()
            .filter { it.length in 2..160 }.distinct().take(n)
        val base = WebTools.secondaryQuery(goal) ?: goal.trim().take(160)
        return Plan(list("web", 4).ifEmpty { listOf(base) }, list("papers", 2))
    }

    /** 출처를 얼마나 믿을 수 있는가 (3 공공·학술 · 2 언론·기관 · 1 일반 · 0 개인 글·위키) */
    fun trust(url: String): Int {
        val h = WebAnswer.domainOf(url).lowercase()
        fun isOrUnder(vararg d: String) = d.any { h == it || h.endsWith(".$it") }
        return when {
            Regex("(^|\\.)(gov|edu|mil|int)(\\.[a-z]{2})?$|\\.(go|ac|re)\\.kr$|\\.ac\\.[a-z]{2}$").containsMatchIn(h) -> 3
            isOrUnder("doi.org", "arxiv.org", "nature.com", "science.org", "sciencedirect.com", "springer.com", "wiley.com", "ieee.org", "acm.org", "oecd.org", "worldbank.org", "imf.org", "kostat.go.kr", "kosis.kr", "riss.kr", "dbpia.co.kr", "un.org", "europa.eu", "pewresearch.org") -> 3
            isOrUnder("tistory.com", "blog.naver.com", "cafe.naver.com", "brunch.co.kr", "namu.wiki", "medium.com", "quora.com", "reddit.com", "pinterest.com", "youtube.com", "facebook.com", "instagram.com", "x.com", "wikipedia.org", "velog.io", "kin.naver.com") -> 0
            isOrUnder("reuters.com", "apnews.com", "bbc.com", "bbc.co.uk", "yna.co.kr", "yonhapnews.co.kr", "nytimes.com", "ft.com", "bloomberg.com", "economist.com", "kbs.co.kr", "hani.co.kr", "chosun.com", "joongang.co.kr", "donga.com", "khan.co.kr", "mk.co.kr", "hankyung.com") || h.endsWith(".or.kr") -> 2
            else -> 1
        }
    }

    fun trustLabel(url: String): String = when (trust(url)) { 3 -> "공공·학술"; 2 -> "언론·기관"; 1 -> "일반"; else -> "개인 글·위키" }

    /** 검색 순서를 크게 흔들지 않으면서 믿을 만한 곳을 앞으로 */
    fun rank(hits: List<WebTools.Hit>): List<WebTools.Hit> =
        hits.withIndex().sortedBy { (i, h) -> i - trust(h.url) * 4 }.map { it.value }

    /** 읽기에 실패했거나 본문이 없는 페이지는 근거가 될 수 없다 */
    fun readable(text: String): Boolean {
        val t = text.trim()
        if (t.startsWith("읽기 실패") || t.startsWith("PDF 문서입니다")) return false
        val body = if (t.startsWith("제목:") || t.startsWith("주소:")) t.substringAfter("\n\n", "") else t
        if (body.length < 120) return false
        return !(body.length < 1500 && Regex("(?i)enable javascript|access denied|are you a robot|captcha|just a moment|접근이 거부|로그인이 필요").containsMatchIn(body))
    }

    private val cite = Regex("\\[(\\d{1,3}(?:\\s*[,，]\\s*\\d{1,3})*)](?!\\()")

    /** 없는 번호를 단 인용을 지운다 — 모델이 지어낸 [17] 같은 번호가 출처처럼 보이지 않게 */
    fun fixCitations(text: String, count: Int): String = cite.replace(text) { m ->
        val ok = m.groupValues[1].split(',', '，').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..count }
        if (ok.isEmpty()) "" else ok.joinToString("") { "[$it]" }
    }

    fun cited(text: String): Set<Int> =
        cite.findAll(text).flatMap { m -> m.groupValues[1].split(',', '，').mapNotNull { it.trim().toIntOrNull() } }.toSortedSet()

    const val REFERENCES_TITLE = "## 참고문헌"

    /** 본문에 실제로 인용된 자료만, 앱이 가진 서지 정보로 목록을 만든다 (모델이 쓴 목록은 버린다) */
    fun withReferences(text: String, sources: List<WebSource>, references: Map<String, String>, today: String): String {
        val body = text.replace(Regex("\\n#{1,4}\\s*(?:\\d+[.)]\\s*)?(?:참고 ?문헌|참고 ?자료|출처 ?목록|References)\\s*\\n[\\s\\S]*?(?=\\n#{1,4}\\s|\\[tts_script]|\\[mood:|$)", RegexOption.IGNORE_CASE), "\n").trimEnd()
        val used = cited(body)
        val list = sources.filter { it.n in used }
        if (list.isEmpty()) return body
        val lines = list.joinToString("\n") { s ->
            "- [${s.n}] " + (references[s.url] ?: "${s.title}. ${WebAnswer.domainOf(s.url)}. ${s.url} (확인일 $today)")
        }
        val at = Regex("\\[(?:tts_script|mood:)", RegexOption.IGNORE_CASE).find(body)?.range?.first ?: body.length
        return body.substring(0, at).trimEnd() + "\n\n$REFERENCES_TITLE\n" + lines + (if (at < body.length) "\n\n" + body.substring(at) else "")
    }

    const val EVIDENCE_RULES = """
# 근거 규칙 (논문 수준)
- 수치·날짜·인과 주장·인용마다 그 내용이 실제로 적힌 자료의 번호를 [1] 처럼 바로 뒤에 붙인다. 번호를 붙일 자료가 없으면 쓰지 않거나 "확인된 자료 없음"이라고 쓴다.
- 자료 옆의 등급을 본다. 공공·학술 자료를 우선하고, '개인 글·위키' 하나에만 있는 내용은 핵심 근거로 쓰지 않는다.
- 자료끼리 다르면 한쪽을 고르지 말고 두 값과 이유(조사 시기·대상·방법)를 함께 적는다.
- 상관관계를 인과관계로 바꿔 쓰지 않는다. 논문은 연구 대상·방법·한계를 한 줄이라도 밝힌다. 초록만 본 논문은 초록에 있는 내용까지만 쓴다.
- 검색으로 확인하지 못한 부분과 추가로 찾아봐야 할 것을 마지막에 솔직하게 적는다.
- 참고문헌 목록은 앱이 자동으로 붙이니 직접 쓰지 않는다. 논문·기관 이름을 기억으로 지어내지 않는다."""

    fun checkSystem(): String =
        "너는 사실 확인 담당이다. 보고서의 각 주장을 붙은 번호의 자료와 대조한다. 자료에 없는 수치, 자료와 다른 내용, 번호가 엉뚱한 인용, 과장된 단정만 찾는다. " +
            "문체나 취향은 지적하지 않는다. 문제가 없으면 PASS 한 단어만, 있으면 한 줄에 하나씩 `1. 문제 문장 → 자료에 맞게 고칠 내용` 형식으로 최대 8개."

    fun checkUser(report: String, material: String): String = "# 자료\n$material\n\n# 보고서\n$report"

    /** 고칠 점 목록. 문제가 없거나 해석할 수 없으면 빈 목록 */
    fun parseCheck(raw: String): List<String> =
        if (raw.trim().uppercase().startsWith("PASS")) emptyList()
        else Regex("(?m)^\\s*\\d+[.)]\\s*(.{6,})$").findAll(raw).map { it.groupValues[1].trim() }.take(8).toList()
}

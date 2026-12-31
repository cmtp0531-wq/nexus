package com.nexus.agent.agent

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.99 — list_files 한 번에 스캔 · 페이지네이션 · 총 개수 · 하위 폴더 안내 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 제보 (NOX 1.0.98 캡처): 파일이 25개를 넘으면 목록이 25개에서 잘려 나머지를 볼 방법이 없어
 *  모델이 같은 폴더를 끝없이 다시 스캔하며 300스텝을 태웠다.
 *  - 기본 60개 · 최대 100개까지 한 번에 보여 주고, 응답에 **총 파일 개수**, **현재 범위(1..60 / 총 142개)**,
 *    **남은 파일이 있으면 다음 호출 힌트(offset=60)**, **하위 폴더 목록(상위 20개)** 을 명시한다.
 */
object FileLister {

    const val DEFAULT_LIMIT = 60
    const val MAX_LIMIT = 100
    const val MAX_SUBFOLDERS = 20

    /** limit 정규화: 0 이하·미지정이면 기본 60, 최대 100 */
    fun clampLimit(limit: Int?): Int = when {
        limit == null || limit <= 0 -> DEFAULT_LIMIT
        limit > MAX_LIMIT -> MAX_LIMIT
        else -> limit
    }

    /** offset 정규화: 음수는 0 */
    fun clampOffset(offset: Int?): Int = (offset ?: 0).coerceAtLeast(0)

    /** 폴더 바로 아래 파일 + 한 단계 하위 폴더의 파일까지, 확장자 필터 · 최근 수정 순으로 모은다 */
    fun collect(dir: File, ext: String?): List<File> {
        val e = ext?.trim()?.trimStart('.')?.lowercase().orEmpty()
        return (dir.listFiles()?.toList() ?: emptyList())
            .flatMap { if (it.isDirectory) (it.listFiles()?.toList() ?: emptyList()) else listOf(it) }
            .filter { it.isFile && (e.isEmpty() || it.extension.lowercase() == e) }
            .sortedByDescending { it.lastModified() }
    }

    fun subfolders(dir: File): List<File> =
        (dir.listFiles()?.toList() ?: emptyList()).filter { it.isDirectory }.sortedBy { it.name.lowercase() }

    /** 현재 페이지에 보여 줄 파일 범위 (start..end, 1부터 · end 는 포함) */
    fun pageRange(total: Int, offset: Int?, limit: Int?): IntRange {
        if (total <= 0) return IntRange.EMPTY
        val off = clampOffset(offset)
        if (off >= total) return IntRange.EMPTY
        val end = minOf(off + clampLimit(limit), total)
        return (off + 1)..end
    }

    fun hasMore(total: Int, offset: Int?, limit: Int?): Boolean {
        if (total <= 0) return false
        val off = clampOffset(offset)
        return off < total && off + clampLimit(limit) < total
    }

    /** 다음 페이지가 있을 때 모델에게 보여 줄 다음 호출 힌트에 쓰는 offset 값 */
    fun nextOffset(offset: Int?, limit: Int?): Int = clampOffset(offset) + clampLimit(limit)

    /** list_files 도구 응답 문자열을 만든다 */
    fun render(dir: File, folderArg: String, all: List<File>, offset: Int?, limit: Int?): String {
        val total = all.size
        val subs = subfolders(dir).take(MAX_SUBFOLDERS)
        val sb = StringBuilder()
        sb.append(dir.absolutePath).append(" · 총 ").append(total).append("개 파일 (최근 수정 순)")
        if (subs.isNotEmpty()) {
            sb.append("\n[하위 폴더 ").append(subs.size).append("개] ").append(subs.joinToString(", ") { it.name + "/" })
        }
        if (total == 0) {
            sb.append("\n해당 파일 없음")
            return sb.toString()
        }
        val off = clampOffset(offset)
        val lim = clampLimit(limit)
        val range = pageRange(total, off, lim)
        if (range.isEmpty()) {
            sb.append("\n현재 범위: 없음 (offset=").append(off).append(" ≥ 총 ").append(total)
                .append("개) — 처음부터 다시 보려면 offset=0")
            return sb.toString()
        }
        sb.append("\n현재 범위: ").append(range.first).append("..").append(range.last).append(" / 총 ").append(total).append("개")
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREAN)
        for (i in (range.first - 1) until range.last) {
            val f = all[i]
            sb.append("\n- ").append(f.absolutePath).append(" · ").append(fmt.format(Date(f.lastModified())))
                .append(" · ").append(f.length() / 1024).append("KB")
        }
        val remain = total - range.last
        if (remain > 0) {
            val next = range.last
            val folder = folderArg.trim().ifBlank { "Download" }
            sb.append("\n남은 파일 ").append(remain).append("개 — 다음 호출 힌트: offset=").append(next)
                .append(", limit=").append(lim)
                .append(" (list_files{\"folder\":\"").append(folder).append("\",\"offset\":").append(next)
                .append(",\"limit\":").append(lim).append("})")
        } else {
            sb.append("\n(마지막 페이지 — 남은 파일 없음)")
        }
        return sb.toString()
    }
}

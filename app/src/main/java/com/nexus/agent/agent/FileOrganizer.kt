package com.nexus.agent.agent

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

/**
 * 1.0.98 — 파일 정리 도구(mkdir · move_file · rename_file)의 순수 파일 로직 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  - [resolve] : 사용자가 준 경로를 허용 저장소 [root] 안의 실제 [File] 로 바꾼다. `..` 경로 탈출, `/system` · `/data/data` 같은
 *                시스템·앱 보호 경로, root 밖의 절대 경로·심볼릭 링크 탈출은 모두 거부한다.
 *  - [mkdir] : 폴더 생성 (상위 폴더 자동 생성 · 이미 있으면 안내만 한다).
 *  - [moveFile] : 파일 이동 (대상 폴더 자동 생성 · 기존 파일 덮어쓰기 금지 · 없는 원본/폴더 이동 거부).
 *  - [renameFile] : 같은 폴더 안에서 이름 변경 (새 이름에 확장자가 없으면 기존 확장자 유지 · 덮어쓰기 금지 · 경로 이탈 차단).
 *  - 삭제(delete) 도구는 의도적으로 없다 — 파일을 지우는 일은 하지 않는다.
 */
object FileOrganizer {

    data class Result(val ok: Boolean, val message: String)

    /** root 안에서도 접근하면 안 되는 보호 경로 조각 (Android/data · Android/obb) */
    private val PROTECTED_SUBSTRINGS = listOf("android/data", "android/obb")

    /** 절대경로 기준 시스템·앱 보호 경로 (root 밖이면 어차피 거부되지만 안내를 분명히 한다) */
    private val PROTECTED_ABSOLUTE = listOf(
        "/system", "/data/data", "/data/user", "/data/app", "/data", "/proc", "/sys", "/dev", "/vendor", "/etc",
        "/root", "/sbin", "/bin", "/product", "/apex", "/odm", "/mnt/expand", "/storage/emulated/0/android",
    )

    /** 시스템·앱 보호 경로인가 ("/system", "/data/data/com.app", "…/Android/data/…" 등) */
    fun isProtectedPath(path: String): Boolean {
        val norm = path.replace('\\', '/').trim()
        if (PROTECTED_SUBSTRINGS.any { norm.contains(it) }) return true
        val withSlash = if (norm.startsWith("/")) norm else "/$norm"
        return PROTECTED_ABSOLUTE.any { p ->
            withSlash == p || withSlash.startsWith("$p/") ||
                (p == "/data/data" && withSlash.startsWith("/data/data")) ||
                (p == "/storage/emulated/0/android" && withSlash.startsWith("/storage/emulated/0/android"))
        }
    }

    /** [root] 안에 있는 경로인가 (root 자신 포함) */
    fun isWithin(root: File, target: File): Boolean {
        val r = root.path.trimEnd(File.separatorChar)
        val t = target.path
        return t == r || t.startsWith(r + File.separator)
    }

    /**
     * 사용자·모델이 준 경로를 허용 저장소 [root] 안의 [File] 로 바꾼다.
     *  - 상대 경로("Download/영수증", "Documents/보고서.pdf")는 root 기준으로 푼다.
     *  - 절대 경로는 root 안에 있을 때만 허용한다.
     *  - `..` · 시스템/앱 보호 경로 · root 밖(심볼릭 링크 포함)은 거부한다.
     * @return (파일, "") 또는 (null, 거부 이유)
     */
    fun resolve(root: File, pathIn: String): Pair<File?, String> {
        val raw = pathIn.trim().replace('\\', '/').trimEnd('/')
        if (raw.isEmpty()) return null to "경로가 비어 있어요."
        if (raw.contains('\u0000')) return null to "잘못된 경로예요: $pathIn"
        if (raw.split('/').any { it == ".." }) {
            return null to "경로에 '..' 는 쓸 수 없어요 — 허용된 저장소 밖으로 나갈 수 없습니다: $pathIn"
        }
        if (isProtectedPath(raw.lowercase())) {
            return null to "시스템·앱 보호 경로에는 접근할 수 없어요: $pathIn"
        }
        val canonRoot = runCatching { root.canonicalFile }.getOrElse { root.absoluteFile }
        val candidate = if (raw.startsWith("/")) File(raw) else File(canonRoot, raw)
        val canon = runCatching { candidate.canonicalFile }.getOrNull()
            ?: return null to "경로를 확인할 수 없어요: $pathIn"
        // canonicalFile 은 심볼릭 링크를 풀어 주므로 링크로 root 밖을 가리키는 경우도 여기서 막힌다
        if (!isWithin(canonRoot, canon)) {
            return null to "허용된 저장소 범위(Download·Documents 등) 밖이에요: $pathIn"
        }
        if (isProtectedPath(canon.path.lowercase())) {
            return null to "시스템·앱 보호 경로에는 접근할 수 없어요: $pathIn"
        }
        return canon to ""
    }

    /** 파일 이름·폴더 이름 하나로 쓸 수 있는가 — 경로 구분자·상위 경로·제어문자 금지 */
    fun isPlainName(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty() || n == "." || n == "..") return false
        if (n.contains('/') || n.contains('\\') || n.contains('\u0000')) return false
        if (n.length > 200) return false
        return true
    }

    private fun canonRoot(root: File): File = runCatching { root.canonicalFile }.getOrElse { root.absoluteFile }

    /** 안내용 짧은 경로 — root 안이면 root 기준 상대 경로 ("Download/영수증/a.pdf") */
    fun displayPath(root: File, file: File): String {
        val r = canonRoot(root)
        val c = runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }
        return if (isWithin(r, c)) c.relativeTo(r).path.ifEmpty { "." } else c.path
    }

    /** 덮어쓰지 않고 옮긴다. 대상이 이미 있으면 false. 다른 파일 시스템이면 renameTo → 복사 후 원본 삭제 */
    private fun moveNoReplace(src: File, dst: File): Boolean {
        if (dst.exists()) return false
        val moved = runCatching {
            Files.move(src.toPath(), dst.toPath())
            true
        }.getOrElse { e ->
            if (e is FileAlreadyExistsException) return false
            runCatching {
                if (dst.exists()) return@runCatching false
                if (src.renameTo(dst)) true else {
                    if (dst.exists()) return@runCatching false
                    src.copyTo(dst, overwrite = false)
                    if (src.delete()) true else {
                        runCatching { dst.delete() }
                        false
                    }
                }
            }.getOrDefault(false)
        }
        return moved
    }

    /** 폴더 생성 (상위 폴더 자동 생성). 이미 폴더면 성공으로 안내, 같은 이름의 파일이 있으면 실패 */
    fun mkdir(root: File, pathIn: String): Result {
        val (dir, err) = resolve(root, pathIn)
        if (dir == null) return Result(false, err)
        if (dir == canonRoot(root)) return Result(false, "저장소 루트 폴더는 만들 수 없어요.")
        if (dir.isDirectory) return Result(true, "폴더가 이미 있어요: ${displayPath(root, dir)}")
        if (dir.exists()) return Result(false, "같은 이름의 파일이 이미 있어 폴더를 만들 수 없어요: ${displayPath(root, dir)}")
        val made = runCatching { dir.mkdirs() }.getOrDefault(false)
        return if (made || dir.isDirectory) Result(true, "폴더를 만들었어요: ${displayPath(root, dir)}")
        else Result(false, "폴더를 만들지 못했어요: ${displayPath(root, dir)}")
    }

    /**
     * 파일 이동.
     *  - [to] 가 existing 폴더이거나 '/' 로 끝나면 그 폴더 안에 원래 파일 이름으로 옮긴다.
     *  - 그 밖에는 [to] 를 목적지 파일 경로로 보고, 없는 상위 폴더는 자동으로 만든다.
     *  - 대상에 같은 이름의 파일이 이미 있으면 덮어쓰지 않고 실패로 돌려준다.
     */
    fun moveFile(root: File, fromIn: String, toIn: String): Result {
        val (src, err1) = resolve(root, fromIn)
        if (src == null) return Result(false, err1)
        if (!src.exists()) return Result(false, "원본 파일이 없어요: ${displayPath(root, src)}")
        if (src.isDirectory) return Result(false, "폴더는 move_file 로 옮길 수 없어요(파일만 이동): ${displayPath(root, src)}")
        if (!src.isFile) return Result(false, "원본이 일반 파일이 아니에요: ${displayPath(root, src)}")

        val toRaw = toIn.trim()
        if (toRaw.isEmpty()) return Result(false, "옮길 대상 경로(to)가 비어 있어요.")
        val toEndsSlash = toRaw.endsWith("/") || toRaw.endsWith("\\")
        val (dstCandidate, err2) = resolve(root, toRaw)
        if (dstCandidate == null) return Result(false, err2)
        val intoFolder = toEndsSlash || dstCandidate.isDirectory
        val dst = if (intoFolder) File(dstCandidate, src.name) else dstCandidate

        if (dst.canonicalPath == src.canonicalPath) return Result(false, "원본과 대상이 같은 파일이에요: ${displayPath(root, src)}")
        val r = canonRoot(root)
        val dstCanon = runCatching { dst.canonicalFile }.getOrNull()
            ?: return Result(false, "대상 경로를 확인할 수 없어요: $toIn")
        if (!isWithin(r, dstCanon) || isProtectedPath(dstCanon.path.lowercase())) {
            return Result(false, "허용된 저장소 밖으로는 옮길 수 없어요: $toIn")
        }
        val parent = dstCanon.parentFile
        if (parent != null && parent.exists() && !parent.isDirectory) {
            return Result(false, "대상 폴더 자리에 파일이 있어요: ${displayPath(root, parent)}")
        }
        if (dstCanon.exists()) {
            return Result(false, "대상에 같은 이름의 파일이 이미 있어 덮어쓰지 않았어요: ${displayPath(root, dstCanon)}")
        }
        // 대상 폴더 자동 생성
        if (parent != null && !parent.exists()) {
            val made = runCatching { parent.mkdirs() }.getOrDefault(false)
            if (!made && !parent.isDirectory) return Result(false, "대상 폴더를 만들지 못했어요: ${displayPath(root, parent)}")
        }
        if (!moveNoReplace(src, dstCanon)) {
            return Result(false, "파일을 옮기지 못했어요: ${displayPath(root, src)} → ${displayPath(root, dstCanon)}")
        }
        return Result(true, "파일을 옮겼어요: ${displayPath(root, src)} → ${displayPath(root, dstCanon)}")
    }

    /**
     * 같은 폴더 안에서 파일 이름 변경.
     *  - [newNameIn] 에는 경로 구분자를 쓸 수 없다 ("..", "/", "\\" 금지).
     *  - 새 이름에 점(확장자)이 없으면 기존 확장자를 그대로 붙인다 ("2024 영수증" → "2024 영수증.pdf").
     *  - 같은 이름의 파일이 이미 있으면 덮어쓰지 않고 실패로 돌려준다.
     */
    fun renameFile(root: File, pathIn: String, newNameIn: String): Result {
        val (src, err) = resolve(root, pathIn)
        if (src == null) return Result(false, err)
        if (!src.exists()) return Result(false, "파일이 없어요: ${displayPath(root, src)}")
        if (src.isDirectory) return Result(false, "폴더 이름은 rename_file 대상이 아니에요(파일만 변경): ${displayPath(root, src)}")
        val rawName = newNameIn.trim()
        if (!isPlainName(rawName)) return Result(false, "새 이름에는 경로(/ \\ ..)를 쓸 수 없어요: $newNameIn")

        val oldName = src.name
        val dotAt = oldName.lastIndexOf('.')
        val oldExt = if (dotAt > 0 && dotAt < oldName.length - 1) oldName.substring(dotAt + 1) else ""
        val newHasExt = rawName.contains('.') && !rawName.startsWith(".")
        val finalName = if (!newHasExt && oldExt.isNotEmpty()) "$rawName.$oldExt" else rawName
        val keptExt = finalName != rawName
        if (finalName == oldName) {
            return Result(true, "이미 같은 이름이에요: ${displayPath(root, src)}" + (if (keptExt) " (확장자 .$oldExt 유지)" else ""))
        }
        if (!isPlainName(finalName)) return Result(false, "새 이름이 올바르지 않아요: $finalName")

        val parent = src.parentFile
        val dst = File(parent, finalName)
        val r = canonRoot(root)
        val dstCanon = runCatching { dst.canonicalFile }.getOrNull()
            ?: return Result(false, "새 이름 경로를 확인할 수 없어요: $finalName")
        if (!isWithin(r, dstCanon) || isProtectedPath(dstCanon.path.lowercase())) {
            return Result(false, "허용된 저장소 범위 밖으로는 바꿀 수 없어요: $finalName")
        }
        if (dstCanon.exists()) {
            return Result(false, "같은 이름의 파일이 이미 있어 덮어쓰지 않았어요: ${displayPath(root, dstCanon)}")
        }
        if (!moveNoReplace(src, dstCanon)) {
            return Result(false, "이름을 바꾸지 못했어요: ${displayPath(root, src)} → $finalName")
        }
        val extNote = if (keptExt) " (확장자 .$oldExt 유지)" else ""
        return Result(true, "이름을 바꿨어요: $oldName → $finalName$extNote")
    }
}

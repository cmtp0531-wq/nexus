package com.nexus.agent

import com.nexus.agent.agent.Prompt
import com.nexus.agent.ui.CodeBlock
import com.nexus.agent.ui.MessagePart
import com.nexus.agent.ui.artifactFileName
import com.nexus.agent.ui.artifactKind
import com.nexus.agent.ui.codeExtension
import com.nexus.agent.ui.isPreviewableExt
import com.nexus.agent.ui.safeArtifactName
import com.nexus.agent.ui.splitMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOX 1.0.21 — 채팅 속 코드/아티팩트 카드 파싱 검증. */
class ArtifactParsingTest {

    @Test fun splitsTextAndFencedHtml() {
        val msg = "만들었어!\n```html\n<!doctype html><html><head><title>My Timer</title></head><body>hi</body></html>\n```\n확인해 봐."
        val parts = splitMessage(msg)
        assertEquals(3, parts.size)
        assertTrue(parts[0] is MessagePart.Text)
        val code = parts[1] as MessagePart.Code
        assertEquals("html", code.block.lang)
        assertTrue(code.block.code.startsWith("<!doctype html"))
        assertTrue((parts[2] as MessagePart.Text).text.contains("확인해 봐"))
    }

    @Test fun unclosedFenceIsStillCode() {
        val parts = splitMessage("```js\nconsole.log('hi')")
        assertEquals(1, parts.size)
        val code = parts[0] as MessagePart.Code
        assertEquals("js", code.block.lang)
        assertEquals("console.log('hi')", code.block.code)
    }

    @Test fun plainTextHasNoCodePart() {
        val parts = splitMessage("그냥 대화만 있어요.")
        assertEquals(1, parts.size)
        assertTrue(parts[0] is MessagePart.Text)
        assertFalse(parts.any { it is MessagePart.Code })
    }

    @Test fun filenameComesFromTitleOrHeading() {
        val titled = CodeBlock("html", "<html><head><title>My Timer</title></head><body></body></html>")
        assertEquals("my-timer.html", artifactFileName(titled, 0))
        assertEquals("my-timer-3.html", artifactFileName(titled, 2))
        val headed = CodeBlock("html", "<html><body><h1>할 일 목록</h1></body></html>")
        assertEquals("artifact.html", artifactFileName(headed, 0))
    }

    @Test fun extensionDetectsAndSniffs() {
        assertEquals("html", codeExtension("html", "<div></div>"))
        assertEquals("js", codeExtension("javascript", "let a = 1"))
        assertEquals("py", codeExtension("python", "print(1)"))
        assertEquals("html", codeExtension("", "<!DOCTYPE html><html></html>"))
        assertEquals("svg", codeExtension("", "<svg xmlns='http://www.w3.org/2000/svg'></svg>"))
        assertEquals("txt", codeExtension("", "plain code"))
    }

    @Test fun previewableOnlyForWebArtifacts() {
        assertTrue(isPreviewableExt("html"))
        assertTrue(isPreviewableExt("svg"))
        assertTrue(isPreviewableExt("js"))
        assertTrue(isPreviewableExt("css"))
        assertFalse(isPreviewableExt("py"))
        assertFalse(isPreviewableExt("txt"))
        assertEquals("JavaScript", artifactKind("js", ""))
        assertEquals("Kotlin", artifactKind("kotlin", "fun main() {}"))
    }

    @Test fun safeArtifactNameStripsUnsafeCharacters() {
        assertEquals("my_page.html", safeArtifactName("../my page.html"))
        assertEquals("untitled.html", safeArtifactName("   "))
        assertEquals("note.md", safeArtifactName("note.md"))
        assertEquals("hello.js", safeArtifactName("hello", "js"))
    }

    @Test fun promptsAskForFencedArtifacts() {
        assertTrue(Prompt.chatArtifactInstruction().contains("아티팩트"))
        assertTrue(Prompt.chatArtifactInstruction().contains("```html"))
        assertTrue(Prompt.SYSTEM.contains("아티팩트 카드"))
    }
}

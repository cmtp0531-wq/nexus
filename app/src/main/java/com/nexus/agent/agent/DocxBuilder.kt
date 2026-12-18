package com.nexus.agent.agent

import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 외부 라이브러리 없이 순수 Kotlin + java.util.zip 으로 표준 OOXML(.docx) 파일을 만든다.
 * 최소 구성: [Content_Types].xml · _rels/.rels · word/document.xml (+ styles, docProps)
 * Google Docs / Microsoft Word / 한컴오피스에서 바로 열린다.
 *
 * Android 클래스에 의존하지 않아 JVM 단위 테스트에서 그대로 검증할 수 있다.
 */
object DocxBuilder {

    const val MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    private const val XML_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

    private const val CONTENT_TYPES = XML_HEAD +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
        "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
        "<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>" +
        "<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>" +
        "</Types>"

    private const val ROOT_RELS = XML_HEAD +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/>" +
        "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties\" Target=\"docProps/app.xml\"/>" +
        "</Relationships>"

    private const val DOCUMENT_RELS = XML_HEAD +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
        "</Relationships>"

    private const val APP_XML = XML_HEAD +
        "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\">" +
        "<Application>NEXUS</Application></Properties>"

    private const val STYLES = XML_HEAD +
        "<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
        "<w:docDefaults>" +
        "<w:rPrDefault><w:rPr>" +
        "<w:rFonts w:ascii=\"Malgun Gothic\" w:hAnsi=\"Malgun Gothic\" w:eastAsia=\"Malgun Gothic\" w:cs=\"Malgun Gothic\"/>" +
        "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/><w:lang w:val=\"ko-KR\" w:eastAsia=\"ko-KR\"/>" +
        "</w:rPr></w:rPrDefault>" +
        "<w:pPrDefault><w:pPr><w:spacing w:after=\"120\" w:line=\"300\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault>" +
        "</w:docDefaults>" +
        "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
        "<w:style w:type=\"paragraph\" w:styleId=\"Title\"><w:name w:val=\"Title\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
        "<w:pPr><w:spacing w:after=\"280\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"52\"/><w:szCs w:val=\"52\"/></w:rPr></w:style>" +
        "<w:style w:type=\"paragraph\" w:styleId=\"Heading1\"><w:name w:val=\"heading 1\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
        "<w:pPr><w:keepNext/><w:spacing w:before=\"280\" w:after=\"120\"/><w:outlineLvl w:val=\"0\"/></w:pPr>" +
        "<w:rPr><w:b/><w:sz w:val=\"36\"/><w:szCs w:val=\"36\"/></w:rPr></w:style>" +
        "<w:style w:type=\"paragraph\" w:styleId=\"Heading2\"><w:name w:val=\"heading 2\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
        "<w:pPr><w:keepNext/><w:spacing w:before=\"220\" w:after=\"100\"/><w:outlineLvl w:val=\"1\"/></w:pPr>" +
        "<w:rPr><w:b/><w:sz w:val=\"28\"/><w:szCs w:val=\"28\"/></w:rPr></w:style>" +
        "</w:styles>"

    /**
     * [title] 과 [content] 로 .docx 바이트를 만든다.
     * content 는 줄바꿈으로 문단을 나누고, 마크다운풍 표기(`# `, `## `, `- `)를 제목·목록 스타일로 옮긴다.
     */
    fun build(title: String, content: String, createdIso: String = nowIso()): ByteArray {
        val document = buildDocumentXml(title, content)
        val core = XML_HEAD +
            "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\" " +
            "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" +
            "<dc:title>${esc(title)}</dc:title><dc:creator>NEXUS</dc:creator>" +
            "<dcterms:created xsi:type=\"dcterms:W3CDTF\">${esc(createdIso)}</dcterms:created>" +
            "<dcterms:modified xsi:type=\"dcterms:W3CDTF\">${esc(createdIso)}</dcterms:modified>" +
            "</cp:coreProperties>"

        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("[Content_Types].xml", CONTENT_TYPES)
            put("_rels/.rels", ROOT_RELS)
            put("word/document.xml", document)
            put("word/_rels/document.xml.rels", DOCUMENT_RELS)
            put("word/styles.xml", STYLES)
            put("docProps/core.xml", core)
            put("docProps/app.xml", APP_XML)
        }
        return bos.toByteArray()
    }

    /** word/document.xml 본문 (테스트에서 문자열 내용을 직접 확인하기 쉽게 공개) */
    fun buildDocumentXml(title: String, content: String): String {
        val sb = StringBuilder()
        sb.append(XML_HEAD)
        sb.append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>")
        val t = title.trim()
        if (t.isNotEmpty()) sb.append(para("Title", t))
        val lines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for (raw in lines) {
            val line = raw.trimEnd()
            when {
                line.isBlank() -> sb.append("<w:p/>")
                line.startsWith("### ") -> sb.append(para("Heading2", line.removePrefix("### ").trim()))
                line.startsWith("## ") -> sb.append(para("Heading2", line.removePrefix("## ").trim()))
                line.startsWith("# ") -> sb.append(para("Heading1", line.removePrefix("# ").trim()))
                line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") ->
                    sb.append(para("Normal", "• " + line.drop(2).trim(), indent = 360, hanging = 240))
                else -> sb.append(para("Normal", line))
            }
        }
        // 제목만 있고 본문이 비었으면 빈 문단 하나
        if (t.isEmpty() && content.isBlank()) sb.append("<w:p/>")
        sb.append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
            "<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
            "</w:sectPr>")
        sb.append("</w:body></w:document>")
        return sb.toString()
    }

    private fun para(style: String, text: String, indent: Int = 0, hanging: Int = 0): String {
        val sb = StringBuilder("<w:p><w:pPr>")
        sb.append("<w:pStyle w:val=\"").append(style).append("\"/>")
        if (indent > 0) sb.append("<w:ind w:left=\"").append(indent).append("\" w:hanging=\"").append(hanging).append("\"/>")
        sb.append("</w:pPr>")
        if (text.isNotEmpty()) {
            sb.append("<w:r><w:t xml:space=\"preserve\">").append(esc(text)).append("</w:t></w:r>")
        }
        sb.append("</w:p>")
        return sb.toString()
    }

    /** XML 특수문자 이스케이프 + XML 1.0에서 금지된 제어문자 제거 */
    fun esc(s: String): String {
        val out = StringBuilder(s.length + 16)
        for (ch in s) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                '\t' -> out.append("&#9;")
                else -> if (ch == '\n' || ch == '\r' || ch >= ' ') out.append(ch)
            }
        }
        return out.toString()
    }

    private fun nowIso(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }
}

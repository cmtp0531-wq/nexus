package com.nexus.agent.agent

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream

/**
 * 1.0.81 — 안드로이드 기본 [PdfDocument] 로 실제 A4 .pdf 파일을 만든다 (외부 라이브러리 없음).
 *
 *  - A4 595×842pt · 한글 본문/제목/소제목/글머리/번호/인용/구분선/표 · 자동 줄바꿈 · 다중 페이지 · 하단 `1 / N`
 *  - 레이아웃 계산은 Android 의존이 없는 [PdfLayout] 이 하고, 여기서는 Paint 로 측정해 Canvas 에 그리기만 한다.
 *  - [build] 로 만든 바이트를 [DeviceTools.savePdfToOutbox] 가 아웃박스 + Download/NOX 에 저장하고
 *    채팅 다운로드 카드([다운로드] · [열기] · [보관함에 저장])로 전달한다.
 */
object PdfBuilder {

    const val MIME = "application/pdf"

    /** Android Paint 로 글자 폭을 재는 [PdfLayout.Measure] */
    private val measureCache = HashMap<String, Paint>()

    private fun paintFor(size: Float, bold: Boolean, italic: Boolean = false): Paint {
        val style = when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val key = "${size}_$style"
        return synchronized(measureCache) {
            measureCache.getOrPut(key) {
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = size
                    typeface = Typeface.create("sans-serif", style)
                }
            }
        }
    }

    /** [PdfLayout.Measure] 구현 — Android Paint.measureText */
    val measure: PdfLayout.Measure = { text, size, bold ->
        paintFor(size, bold).measureText(text)
    }

    /** 제목+본문이 실제 Paint 기준으로 몇 장인지 */
    fun pageCount(title: String, content: String): Int = PdfLayout.pagesFor(title, content, measure)

    /** 목표 장수에 맞게 본문을 자른다 (실제 Paint 기준) */
    fun fitToPages(title: String, content: String, targetPages: Int): String =
        PdfLayout.fitToPages(title, content, targetPages, measure)

    /**
     * [title] 과 [content](마크다운풍 본문) 로 실제 PDF 바이트를 만든다.
     * 실패 시 예외를 던진다 — 호출부([DeviceTools.savePdfToOutbox])가 잡아 메시지로 돌려준다.
     */
    fun build(title: String, content: String): ByteArray {
        val layout = PdfLayout.layout(title, content, measure)
        val doc = PdfDocument()
        try {
            for (page in layout.pages) {
                val info = PdfDocument.PageInfo.Builder(
                    PdfLayout.PAGE_W.toInt(), PdfLayout.PAGE_H.toInt(), page.number,
                ).create()
                val p = doc.startPage(info)
                drawPage(p.canvas, page)
                doc.finishPage(p)
            }
            val bos = ByteArrayOutputStream()
            doc.writeTo(bos)
            return bos.toByteArray()
        } finally {
            runCatching { doc.close() }
        }
    }

    private fun drawPage(canvas: Canvas, page: PdfLayout.Page) {
        for (op in page.ops) {
            when (op) {
                is PdfLayout.DrawOp.Text -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = op.color
                        textSize = op.size
                        typeface = paintFor(op.size, op.bold, op.italic).typeface
                    }
                    canvas.drawText(op.text, op.x, op.baseline, paint)
                }
                is PdfLayout.DrawOp.FillRect -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = op.color; style = Paint.Style.FILL }
                    canvas.drawRect(op.x, op.top, op.x + op.w, op.top + op.h, paint)
                }
                is PdfLayout.DrawOp.StrokeRect -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = op.color; style = Paint.Style.STROKE; strokeWidth = op.strokeWidth
                    }
                    canvas.drawRect(op.x, op.top, op.x + op.w, op.top + op.h, paint)
                }
                is PdfLayout.DrawOp.HLine -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = op.color; style = Paint.Style.STROKE; strokeWidth = op.strokeWidth
                    }
                    canvas.drawLine(op.x, op.y, op.x + op.w, op.y, paint)
                }
                is PdfLayout.DrawOp.VLine -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = op.color; style = Paint.Style.STROKE; strokeWidth = op.strokeWidth
                    }
                    canvas.drawLine(op.x, op.y1, op.x, op.y2, paint)
                }
            }
        }
        // 하단 페이지 번호 (1 / N)
        val f = page.footer
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = f.color
            textSize = f.size
            typeface = paintFor(f.size, false, false).typeface
        }
        canvas.drawText(f.text, f.x, f.baseline, footerPaint)
    }
}

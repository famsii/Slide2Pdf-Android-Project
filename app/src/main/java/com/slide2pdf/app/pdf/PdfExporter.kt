package com.slide2pdf.app.pdf

import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.slide2pdf.app.pptx.PptxDocument
import com.slide2pdf.app.pptx.SlideRenderer
import java.io.OutputStream
import kotlin.math.min
import kotlin.math.roundToInt

enum class PdfPageLayout(val label: String, val subtitle: String) {
    ORIGINAL("Original", "Tamaño exacto de diapositiva"),
    A4_LANDSCAPE("A4 Horizontal", "Ideal para imprimir"),
    A4_HANDOUT_2UP("Apuntes (2x1)", "2 diapositivas por hoja A4")
}

data class PdfExportOptions(
    val layout: PdfPageLayout = PdfPageLayout.ORIGINAL,
    val pageRangeText: String = "",
    val showPageNumbers: Boolean = false
)

object PdfExporter {

    private const val A4_SHORT_PT = 595
    private const val A4_LONG_PT = 842

    fun parseSlideIndices(rangeText: String, totalSlides: Int): List<Int> {
        val trimmed = rangeText.trim()
        if (trimmed.isEmpty()) return (1..totalSlides).toList()

        val result = linkedSetOf<Int>()
        for (part in trimmed.split(",")) {
            val token = part.trim()
            if (token.isEmpty()) continue
            if (token.contains("-")) {
                val pieces = token.split("-")
                val start = pieces.getOrNull(0)?.trim()?.toIntOrNull()
                val end = pieces.getOrNull(1)?.trim()?.toIntOrNull()
                if (start != null && end != null) {
                    val lo = minOf(start, end).coerceIn(1, totalSlides)
                    val hi = maxOf(start, end).coerceIn(1, totalSlides)
                    for (i in lo..hi) result.add(i)
                }
            } else {
                val single = token.toIntOrNull()
                if (single != null && single in 1..totalSlides) {
                    result.add(single)
                }
            }
        }
        return if (result.isEmpty()) (1..totalSlides).toList() else result.toList()
    }

    fun export(
        document: PptxDocument,
        options: PdfExportOptions,
        outputStream: OutputStream,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        val selectedIndices = parseSlideIndices(options.pageRangeText, document.slides.size)
        val selectedSlides = selectedIndices.mapNotNull { idx ->
            document.slides.getOrNull(idx - 1)
        }
        val pdfDocument = PdfDocument()

        try {
            when (options.layout) {
                PdfPageLayout.ORIGINAL -> {
                    val pageW = document.slideWidthPt.roundToInt().coerceAtLeast(100)
                    val pageH = document.slideHeightPt.roundToInt().coerceAtLeast(100)
                    selectedSlides.forEachIndexed { idx, slide ->
                        val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, idx + 1).create()
                        val page = pdfDocument.startPage(pageInfo)
                        SlideRenderer.renderSlide(page.canvas, slide, document.slideWidthPt, document.slideHeightPt)
                        if (options.showPageNumbers) {
                            drawPageFooter(page.canvas, pageW.toFloat(), pageH.toFloat(), "${idx + 1} / ${selectedSlides.size}")
                        }
                        pdfDocument.finishPage(page)
                        onProgress(idx + 1, selectedSlides.size)
                    }
                }

                PdfPageLayout.A4_LANDSCAPE -> {
                    val pageW = A4_LONG_PT
                    val pageH = A4_SHORT_PT
                    val margin = 24f
                    val availW = pageW - margin * 2f
                    val availH = pageH - margin * 2f - if (options.showPageNumbers) 14f else 0f
                    val scale = min(availW / document.slideWidthPt, availH / document.slideHeightPt)
                    val drawW = document.slideWidthPt * scale
                    val drawH = document.slideHeightPt * scale
                    val offsetX = (pageW - drawW) / 2f
                    val offsetY = (pageH - drawH) / 2f

                    selectedSlides.forEachIndexed { idx, slide ->
                        val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, idx + 1).create()
                        val page = pdfDocument.startPage(pageInfo)
                        page.canvas.drawColor(Color.WHITE)

                        page.canvas.save()
                        page.canvas.translate(offsetX, offsetY)
                        page.canvas.scale(scale, scale)
                        SlideRenderer.renderSlide(page.canvas, slide, document.slideWidthPt, document.slideHeightPt)
                        page.canvas.restore()

                        drawSubtleBorder(page.canvas, RectF(offsetX, offsetY, offsetX + drawW, offsetY + drawH))
                        if (options.showPageNumbers) {
                            drawPageFooter(page.canvas, pageW.toFloat(), pageH.toFloat(), "${idx + 1} / ${selectedSlides.size}")
                        }
                        pdfDocument.finishPage(page)
                        onProgress(idx + 1, selectedSlides.size)
                    }
                }

                PdfPageLayout.A4_HANDOUT_2UP -> {
                    val pageW = A4_SHORT_PT
                    val pageH = A4_LONG_PT
                    val margin = 28f
                    val gap = 22f
                    val footerSpace = if (options.showPageNumbers) 18f else 0f
                    val slotW = pageW - margin * 2f
                    val slotH = (pageH - margin * 2f - gap - footerSpace) / 2f
                    val scale = min(slotW / document.slideWidthPt, slotH / document.slideHeightPt)
                    val drawW = document.slideWidthPt * scale
                    val drawH = document.slideHeightPt * scale
                    val offsetX = (pageW - drawW) / 2f

                    val pairs = selectedSlides.chunked(2)
                    var processed = 0
                    pairs.forEachIndexed { pageIdx, pair ->
                        val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, pageIdx + 1).create()
                        val page = pdfDocument.startPage(pageInfo)
                        page.canvas.drawColor(Color.WHITE)

                        pair.forEachIndexed { slotIdx, slide ->
                            val slotTop = margin + slotIdx * (slotH + gap)
                            val offsetY = slotTop + (slotH - drawH) / 2f

                            page.canvas.save()
                            page.canvas.translate(offsetX, offsetY)
                            page.canvas.scale(scale, scale)
                            SlideRenderer.renderSlide(page.canvas, slide, document.slideWidthPt, document.slideHeightPt)
                            page.canvas.restore()

                            drawSubtleBorder(page.canvas, RectF(offsetX, offsetY, offsetX + drawW, offsetY + drawH))
                            processed++
                            onProgress(processed, selectedSlides.size)
                        }

                        if (options.showPageNumbers) {
                            drawPageFooter(page.canvas, pageW.toFloat(), pageH.toFloat(), "${pageIdx + 1} / ${pairs.size}")
                        }
                        pdfDocument.finishPage(page)
                    }
                }
            }

            pdfDocument.writeTo(outputStream)
            outputStream.flush()
        } finally {
            pdfDocument.close()
        }
    }

    private fun drawSubtleBorder(canvas: android.graphics.Canvas, rect: RectF) {
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xFFD1D5DB.toInt()
            strokeWidth = 0.75f
        }
        canvas.drawRect(rect, borderPaint)
    }

    private fun drawPageFooter(canvas: android.graphics.Canvas, pageW: Float, pageH: Float, text: String) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF64748B.toInt()
            textSize = 9.5f
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(text, pageW - 18f, pageH - 10f, paint)
    }
}

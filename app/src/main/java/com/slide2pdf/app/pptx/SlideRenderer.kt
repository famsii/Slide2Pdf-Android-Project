package com.slide2pdf.app.pptx

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object SlideRenderer {

    fun renderToBitmap(
        slide: PptxSlide,
        slideWidthPt: Float,
        slideHeightPt: Float,
        targetWidthPx: Int
    ): Bitmap {
        val safeW = targetWidthPx.coerceIn(240, 1600)
        val scale = safeW / slideWidthPt
        val targetHeightPx = max(1, (slideHeightPt * scale).roundToInt())
        val bitmap = Bitmap.createBitmap(safeW, targetHeightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        renderSlide(canvas, slide, slideWidthPt, slideHeightPt)
        return bitmap
    }

    fun renderSlide(
        canvas: Canvas,
        slide: PptxSlide,
        slideWidthPt: Float,
        slideHeightPt: Float
    ) {
        canvas.save()
        canvas.clipRect(0f, 0f, slideWidthPt, slideHeightPt)

        // 1. Fondo
        drawBackground(canvas, slide.background, slideWidthPt, slideHeightPt)

        // 2. Elementos de la diapositiva
        for (element in slide.elements) {
            when (element) {
                is SlideElement.ShapeElement -> drawShape(canvas, element)
                is SlideElement.ImageElement -> drawImage(canvas, element)
                is SlideElement.TableElement -> drawTable(canvas, element)
                is SlideElement.ConnectorElement -> drawConnector(canvas, element)
            }
        }

        canvas.restore()
    }

    private fun drawBackground(
        canvas: Canvas,
        bg: SlideBackground,
        width: Float,
        height: Float
    ) {
        val rect = RectF(0f, 0f, width, height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        when {
            bg.imageBytes != null -> {
                val bmp = decodeBitmapSafely(bg.imageBytes, 1600)
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, rect, paint)
                    bmp.recycle()
                } else {
                    paint.color = Color.WHITE
                    canvas.drawRect(rect, paint)
                }
            }
            bg.gradient != null -> {
                paint.shader = createLinearGradient(bg.gradient, rect)
                canvas.drawRect(rect, paint)
            }
            bg.solidColor != null -> {
                paint.color = bg.solidColor
                canvas.drawRect(rect, paint)
            }
            else -> {
                paint.color = Color.WHITE
                canvas.drawRect(rect, paint)
            }
        }
    }

    private fun drawShape(canvas: Canvas, shape: SlideElement.ShapeElement) {
        val rect = RectF(shape.x, shape.y, shape.x + shape.width, shape.y + shape.height)
        canvas.save()
        applyTransform(canvas, rect, shape.rotationDeg, shape.flipH, shape.flipV)

        val path = buildShapePath(shape.presetGeom, rect)

        // Relleno
        when {
            shape.imageBytes != null -> {
                val bmp = decodeBitmapSafely(shape.imageBytes, 1400)
                if (bmp != null) {
                    canvas.save()
                    canvas.clipPath(path)
                    canvas.drawBitmap(bmp, null, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    canvas.restore()
                    bmp.recycle()
                }
            }
            shape.gradientFill != null -> {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = createLinearGradient(shape.gradientFill, rect)
                }
                canvas.drawPath(path, p)
            }
            shape.fillColor != null -> {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = shape.fillColor
                }
                canvas.drawPath(path, p)
            }
        }

        // Contorno
        if (shape.strokeColor != null && shape.strokeWidthPt > 0f) {
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = shape.strokeColor
                strokeWidth = shape.strokeWidthPt
                pathEffect = dashEffect(shape.strokeDash, shape.strokeWidthPt)
            }
            canvas.drawPath(path, strokePaint)
        }

        // Texto (revertimos flip para no espejar letras si la forma estaba volteada)
        if (shape.textBody != null) {
            if (shape.flipH || shape.flipV) {
                canvas.scale(
                    if (shape.flipH) -1f else 1f,
                    if (shape.flipV) -1f else 1f,
                    rect.centerX(),
                    rect.centerY()
                )
            }
            drawTextBody(canvas, shape.textBody, rect)
        }

        canvas.restore()
    }

    private fun drawImage(canvas: Canvas, img: SlideElement.ImageElement) {
        val bmp = decodeBitmapSafely(img.imageBytes, 1600) ?: return
        val dst = RectF(img.x, img.y, img.x + img.width, img.y + img.height)
        val src = Rect(
            (bmp.width * img.cropLeft).roundToInt().coerceIn(0, bmp.width - 1),
            (bmp.height * img.cropTop).roundToInt().coerceIn(0, bmp.height - 1),
            (bmp.width * (1f - img.cropRight)).roundToInt().coerceIn(1, bmp.width),
            (bmp.height * (1f - img.cropBottom)).roundToInt().coerceIn(1, bmp.height)
        )
        canvas.save()
        applyTransform(canvas, dst, img.rotationDeg, img.flipH, img.flipV)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(bmp, src, dst, paint)
        canvas.restore()
        bmp.recycle()
    }

    private fun drawConnector(canvas: Canvas, conn: SlideElement.ConnectorElement) {
        val rect = RectF(conn.x, conn.y, conn.x + conn.width, conn.y + conn.height)
        canvas.save()
        applyTransform(canvas, rect, conn.rotationDeg, conn.flipH, conn.flipV)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = conn.strokeColor
            strokeWidth = conn.strokeWidthPt
            strokeCap = Paint.Cap.ROUND
            pathEffect = dashEffect(conn.strokeDash, conn.strokeWidthPt)
        }
        val x1 = rect.left
        val y1 = rect.top
        val x2 = rect.right
        val y2 = rect.bottom
        canvas.drawLine(x1, y1, x2, y2, paint)

        val arrowSize = max(6f, conn.strokeWidthPt * 3.5f)
        if (conn.hasTailArrow) {
            drawArrowHead(canvas, x1, y1, x2, y2, arrowSize, conn.strokeColor)
        }
        if (conn.hasHeadArrow) {
            drawArrowHead(canvas, x2, y2, x1, y1, arrowSize, conn.strokeColor)
        }

        canvas.restore()
    }

    private fun drawArrowHead(
        canvas: Canvas,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        size: Float,
        color: Int
    ) {
        val angle = atan2((toY - fromY).toDouble(), (toX - fromX).toDouble())
        val a1 = angle - Math.toRadians(28.0)
        val a2 = angle + Math.toRadians(28.0)
        val path = Path().apply {
            moveTo(toX, toY)
            lineTo((toX - size * cos(a1)).toFloat(), (toY - size * sin(a1)).toFloat())
            lineTo((toX - size * cos(a2)).toFloat(), (toY - size * sin(a2)).toFloat())
            close()
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }
        canvas.drawPath(path, fill)
    }

    private fun drawTable(canvas: Canvas, table: SlideElement.TableElement) {
        val totalGridW = table.colWidths.sum().coerceAtLeast(1f)
        val scaleX = if (table.width > 1f) table.width / totalGridW else 1f
        val scaledColWidths = table.colWidths.map { it * scaleX }

        val rowHeights = table.rows.map { it.heightPt }
        var curY = table.y

        for ((rIdx, row) in table.rows.withIndex()) {
            var curX = table.x
            for ((cIdx, cell) in row.cells.withIndex()) {
                if (cIdx >= scaledColWidths.size) break
                val colW = scaledColWidths[cIdx]
                if (!cell.hMerge && !cell.vMerge) {
                    val spanW = (0 until cell.gridSpan)
                        .mapNotNull { scaledColWidths.getOrNull(cIdx + it) }
                        .sum()
                    val spanH = (0 until cell.rowSpan)
                        .mapNotNull { rowHeights.getOrNull(rIdx + it) }
                        .sum()
                    val cellRect = RectF(curX, curY, curX + spanW, curY + spanH)

                    if (cell.fillColor != null) {
                        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.FILL
                            color = cell.fillColor
                        }
                        canvas.drawRect(cellRect, fillPaint)
                    }
                    if (cell.borderColor != null) {
                        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.STROKE
                            color = cell.borderColor
                            strokeWidth = cell.borderWidthPt
                        }
                        canvas.drawRect(cellRect, borderPaint)
                    }
                    if (cell.textBody != null) {
                        drawTextBody(canvas, cell.textBody, cellRect)
                    }
                }
                curX += colW
            }
            curY += row.heightPt
        }
    }

    private fun drawTextBody(canvas: Canvas, textBody: TextBody, bounds: RectF) {
        val contentLeft = bounds.left + textBody.marginLeftPt
        val contentTop = bounds.top + textBody.marginTopPt
        val contentWidth = (bounds.width() - textBody.marginLeftPt - textBody.marginRightPt).coerceAtLeast(8f)
        val contentHeight = (bounds.height() - textBody.marginTopPt - textBody.marginBottomPt).coerceAtLeast(8f)

        val basePaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)

        fun buildLayouts(fontScale: Float): Pair<List<Triple<StaticLayout, Float, Float>>, Float> {
            val items = mutableListOf<Triple<StaticLayout, Float, Float>>()
            var totalH = 0f

            for (para in textBody.paragraphs) {
                val ssb = SpannableStringBuilder()
                val firstRun = para.runs.firstOrNull()
                if (!para.bulletText.isNullOrEmpty()) {
                    val start = ssb.length
                    ssb.append(para.bulletText)
                    val end = ssb.length
                    val sz = ((firstRun?.fontSizePt ?: 16f) * fontScale).roundToInt().coerceAtLeast(5)
                    ssb.setSpan(AbsoluteSizeSpan(sz, false), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(
                        ForegroundColorSpan(firstRun?.color ?: 0xFF111827.toInt()),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }

                for (run in para.runs) {
                    val start = ssb.length
                    ssb.append(run.text)
                    val end = ssb.length
                    val sz = (run.fontSizePt * fontScale).roundToInt().coerceAtLeast(5)
                    ssb.setSpan(AbsoluteSizeSpan(sz, false), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(run.color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

                    val style = when {
                        run.bold && run.italic -> Typeface.BOLD_ITALIC
                        run.bold -> Typeface.BOLD
                        run.italic -> Typeface.ITALIC
                        else -> Typeface.NORMAL
                    }
                    if (style != Typeface.NORMAL) {
                        ssb.setSpan(StyleSpan(style), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (run.underline) {
                        ssb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (run.strikeThrough) {
                        ssb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (run.highlightColor != null) {
                        ssb.setSpan(BackgroundColorSpan(run.highlightColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    mapFontFamily(run.fontFamily)?.let { fam ->
                        ssb.setSpan(TypefaceSpan(fam), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }

                if (ssb.isEmpty()) {
                    // Párrafo vacío: respetar espacio vertical
                    val emptyH = (12f * fontScale)
                    totalH += emptyH
                    continue
                }

                val leftOffset = (para.marginLeftPt * fontScale).coerceAtMost(contentWidth * 0.45f)
                val availW = (contentWidth - leftOffset).roundToInt().coerceAtLeast(1)
                val alignment = when (para.alignment) {
                    TextAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
                    TextAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
                    else -> Layout.Alignment.ALIGN_NORMAL
                }

                val layout = StaticLayout.Builder
                    .obtain(ssb, 0, ssb.length, basePaint, availW)
                    .setAlignment(alignment)
                    .setLineSpacing(0f, para.lineSpacingMult)
                    .setIncludePad(false)
                    .build()

                val spcBefore = para.spaceBeforePt * fontScale
                val spcAfter = para.spaceAfterPt * fontScale
                totalH += spcBefore
                items.add(Triple(layout, leftOffset, totalH))
                totalH += layout.height + spcAfter
            }
            return items to totalH
        }

        // Auto-ajuste suave si el texto desborda el contenedor por diferencias de métricas de fuente
        var (layouts, totalHeight) = buildLayouts(1f)
        if (totalHeight > contentHeight * 1.06f && totalHeight > 1f) {
            val ratio = (contentHeight / totalHeight).coerceIn(0.58f, 0.96f)
            val scaled = buildLayouts(ratio)
            layouts = scaled.first
            totalHeight = scaled.second
        }

        val startY = when (textBody.verticalAnchor) {
            VerticalAnchor.MIDDLE -> contentTop + max(0f, (contentHeight - totalHeight) / 2f)
            VerticalAnchor.BOTTOM -> contentTop + max(0f, contentHeight - totalHeight)
            VerticalAnchor.TOP -> contentTop
        }

        canvas.save()
        canvas.clipRect(bounds)
        for ((layout, leftOffset, yOffset) in layouts) {
            canvas.save()
            canvas.translate(contentLeft + leftOffset, startY + yOffset)
            layout.draw(canvas)
            canvas.restore()
        }
        canvas.restore()
    }

    private fun mapFontFamily(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val lower = raw.lowercase()
        return when {
            lower.contains("courier") || lower.contains("consolas") || lower.contains("mono") -> "monospace"
            lower.contains("times") || lower.contains("georgia") || lower.contains("garamond") ||
                lower.contains("cambria") || lower.contains("serif") && !lower.contains("sans") -> "serif"
            else -> "sans-serif"
        }
    }

    private fun applyTransform(
        canvas: Canvas,
        rect: RectF,
        rotationDeg: Float,
        flipH: Boolean,
        flipV: Boolean
    ) {
        if (rotationDeg != 0f) {
            canvas.rotate(rotationDeg, rect.centerX(), rect.centerY())
        }
        if (flipH || flipV) {
            canvas.scale(
                if (flipH) -1f else 1f,
                if (flipV) -1f else 1f,
                rect.centerX(),
                rect.centerY()
            )
        }
    }

    private fun createLinearGradient(grad: GradientFill, rect: RectF): LinearGradient {
        val rad = Math.toRadians(grad.angleDeg.toDouble())
        val dx = cos(rad).toFloat()
        val dy = sin(rad).toFloat()
        val cx = rect.centerX()
        val cy = rect.centerY()
        val halfW = rect.width() / 2f
        val halfH = rect.height() / 2f

        val colors = grad.stops.map { it.color }.toIntArray()
        val positions = grad.stops.map { it.position }.toFloatArray()
        return LinearGradient(
            cx - dx * halfW,
            cy - dy * halfH,
            cx + dx * halfW,
            cy + dy * halfH,
            colors,
            positions,
            Shader.TileMode.CLAMP
        )
    }

    private fun dashEffect(dash: String?, strokeWidth: Float): DashPathEffect? {
        val w = max(1f, strokeWidth)
        return when (dash) {
            "dash", "sysDash", "lgDash" -> DashPathEffect(floatArrayOf(w * 4f, w * 2.5f), 0f)
            "dot", "sysDot" -> DashPathEffect(floatArrayOf(w * 1.2f, w * 2f), 0f)
            "dashDot", "sysDashDot" -> DashPathEffect(floatArrayOf(w * 4f, w * 2f, w * 1.2f, w * 2f), 0f)
            else -> null
        }
    }

    private fun buildShapePath(preset: String, r: RectF): Path {
        val path = Path()
        val w = r.width()
        val h = r.height()
        when (preset) {
            "roundRect", "snip1Rect", "snip2SameRect" -> {
                val radius = min(w, h) * 0.14f
                path.addRoundRect(r, radius, radius, Path.Direction.CW)
            }
            "ellipse", "oval" -> {
                path.addOval(r, Path.Direction.CW)
            }
            "triangle" -> {
                path.moveTo(r.centerX(), r.top)
                path.lineTo(r.right, r.bottom)
                path.lineTo(r.left, r.bottom)
                path.close()
            }
            "rtTriangle" -> {
                path.moveTo(r.left, r.top)
                path.lineTo(r.right, r.bottom)
                path.lineTo(r.left, r.bottom)
                path.close()
            }
            "diamond" -> {
                path.moveTo(r.centerX(), r.top)
                path.lineTo(r.right, r.centerY())
                path.lineTo(r.centerX(), r.bottom)
                path.lineTo(r.left, r.centerY())
                path.close()
            }
            "parallelogram" -> {
                val skew = w * 0.18f
                path.moveTo(r.left + skew, r.top)
                path.lineTo(r.right, r.top)
                path.lineTo(r.right - skew, r.bottom)
                path.lineTo(r.left, r.bottom)
                path.close()
            }
            "trapezoid" -> {
                val inset = w * 0.16f
                path.moveTo(r.left + inset, r.top)
                path.lineTo(r.right - inset, r.top)
                path.lineTo(r.right, r.bottom)
                path.lineTo(r.left, r.bottom)
                path.close()
            }
            "rightArrow" -> {
                val headW = min(w * 0.35f, h * 0.6f)
                val shaftTop = r.top + h * 0.25f
                val shaftBot = r.bottom - h * 0.25f
                path.moveTo(r.left, shaftTop)
                path.lineTo(r.right - headW, shaftTop)
                path.lineTo(r.right - headW, r.top)
                path.lineTo(r.right, r.centerY())
                path.lineTo(r.right - headW, r.bottom)
                path.lineTo(r.right - headW, shaftBot)
                path.lineTo(r.left, shaftBot)
                path.close()
            }
            "leftArrow" -> {
                val headW = min(w * 0.35f, h * 0.6f)
                val shaftTop = r.top + h * 0.25f
                val shaftBot = r.bottom - h * 0.25f
                path.moveTo(r.right, shaftTop)
                path.lineTo(r.left + headW, shaftTop)
                path.lineTo(r.left + headW, r.top)
                path.lineTo(r.left, r.centerY())
                path.lineTo(r.left + headW, r.bottom)
                path.lineTo(r.left + headW, shaftBot)
                path.lineTo(r.right, shaftBot)
                path.close()
            }
            "hexagon" -> {
                val dx = w * 0.22f
                path.moveTo(r.left + dx, r.top)
                path.lineTo(r.right - dx, r.top)
                path.lineTo(r.right, r.centerY())
                path.lineTo(r.right - dx, r.bottom)
                path.lineTo(r.left + dx, r.bottom)
                path.lineTo(r.left, r.centerY())
                path.close()
            }
            "line", "straightConnector1" -> {
                path.moveTo(r.left, r.top)
                path.lineTo(r.right, r.bottom)
            }
            else -> {
                path.addRect(r, Path.Direction.CW)
            }
        }
        return path
    }

    private fun decodeBitmapSafely(bytes: ByteArray, maxDim: Int): Bitmap? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

            var sampleSize = 1
            val largest = max(boundsOpts.outWidth, boundsOpts.outHeight)
            while (largest / sampleSize > maxDim) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: Throwable) {
            null
        }
    }
}

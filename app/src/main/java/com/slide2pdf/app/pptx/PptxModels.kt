package com.slide2pdf.app.pptx

data class PptxDocument(
    val fileName: String,
    val slideWidthPt: Float,
    val slideHeightPt: Float,
    val slides: List<PptxSlide>,
    val theme: PptxTheme
)

data class PptxTheme(
    val colorScheme: Map<String, Int>,
    val colorMap: Map<String, String>,
    val majorFont: String,
    val minorFont: String
)

data class PptxSlide(
    val index: Int,
    val background: SlideBackground,
    val elements: List<SlideElement>
)

data class SlideBackground(
    val solidColor: Int? = null,
    val gradient: GradientFill? = null,
    val imageBytes: ByteArray? = null
)

data class GradientFill(
    val angleDeg: Float,
    val stops: List<GradientStop>
)

data class GradientStop(
    val position: Float,
    val color: Int
)

enum class TextAlign {
    LEFT, CENTER, RIGHT, JUSTIFY
}

enum class VerticalAnchor {
    TOP, MIDDLE, BOTTOM
}

sealed class SlideElement {
    data class ShapeElement(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val rotationDeg: Float = 0f,
        val flipH: Boolean = false,
        val flipV: Boolean = false,
        val presetGeom: String = "rect",
        val fillColor: Int? = null,
        val gradientFill: GradientFill? = null,
        val imageBytes: ByteArray? = null,
        val strokeColor: Int? = null,
        val strokeWidthPt: Float = 0f,
        val strokeDash: String? = null,
        val textBody: TextBody? = null
    ) : SlideElement()

    data class ImageElement(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val rotationDeg: Float = 0f,
        val flipH: Boolean = false,
        val flipV: Boolean = false,
        val imageBytes: ByteArray,
        val cropLeft: Float = 0f,
        val cropTop: Float = 0f,
        val cropRight: Float = 0f,
        val cropBottom: Float = 0f
    ) : SlideElement()

    data class TableElement(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val colWidths: List<Float>,
        val rows: List<TableRow>
    ) : SlideElement()

    data class ConnectorElement(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val rotationDeg: Float = 0f,
        val flipH: Boolean = false,
        val flipV: Boolean = false,
        val strokeColor: Int,
        val strokeWidthPt: Float,
        val strokeDash: String? = null,
        val hasHeadArrow: Boolean = false,
        val hasTailArrow: Boolean = false
    ) : SlideElement()
}

data class TextBody(
    val paragraphs: List<TextParagraph>,
    val marginLeftPt: Float = 7.2f,
    val marginTopPt: Float = 3.6f,
    val marginRightPt: Float = 7.2f,
    val marginBottomPt: Float = 3.6f,
    val verticalAnchor: VerticalAnchor = VerticalAnchor.TOP
)

data class TextParagraph(
    val runs: List<TextRun>,
    val alignment: TextAlign = TextAlign.LEFT,
    val spaceBeforePt: Float = 0f,
    val spaceAfterPt: Float = 0f,
    val lineSpacingMult: Float = 1.15f,
    val marginLeftPt: Float = 0f,
    val indentPt: Float = 0f,
    val bulletText: String? = null,
    val level: Int = 0
)

data class TextRun(
    val text: String,
    val fontSizePt: Float = 18f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikeThrough: Boolean = false,
    val color: Int = 0xFF111827.toInt(),
    val fontFamily: String? = null,
    val highlightColor: Int? = null
)

data class TableRow(
    val heightPt: Float,
    val cells: List<TableCell>
)

data class TableCell(
    val textBody: TextBody?,
    val fillColor: Int? = null,
    val borderColor: Int? = null,
    val borderWidthPt: Float = 0.75f,
    val gridSpan: Int = 1,
    val rowSpan: Int = 1,
    val hMerge: Boolean = false,
    val vMerge: Boolean = false
)

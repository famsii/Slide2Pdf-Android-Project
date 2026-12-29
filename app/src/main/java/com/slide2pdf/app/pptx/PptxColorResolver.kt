package com.slide2pdf.app.pptx

import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object PptxColorResolver {

    val defaultColorScheme: Map<String, Int> = mapOf(
        "dk1" to 0xFF000000.toInt(),
        "lt1" to 0xFFFFFFFF.toInt(),
        "dk2" to 0xFF44546A.toInt(),
        "lt2" to 0xFFE7E6E6.toInt(),
        "accent1" to 0xFF4472C4.toInt(),
        "accent2" to 0xFFED7D31.toInt(),
        "accent3" to 0xFFA5A5A5.toInt(),
        "accent4" to 0xFFFFC000.toInt(),
        "accent5" to 0xFF5B9BD5.toInt(),
        "accent6" to 0xFF70AD47.toInt(),
        "hlink" to 0xFF0563C1.toInt(),
        "folHlink" to 0xFF954F72.toInt()
    )

    val defaultColorMap: Map<String, String> = mapOf(
        "bg1" to "lt1",
        "tx1" to "dk1",
        "bg2" to "lt2",
        "tx2" to "dk2",
        "accent1" to "accent1",
        "accent2" to "accent2",
        "accent3" to "accent3",
        "accent4" to "accent4",
        "accent5" to "accent5",
        "accent6" to "accent6",
        "hlink" to "hlink",
        "folHlink" to "folHlink"
    )

    private val presetColors: Map<String, Int> = mapOf(
        "black" to 0xFF000000.toInt(),
        "white" to 0xFFFFFFFF.toInt(),
        "red" to 0xFFFF0000.toInt(),
        "green" to 0xFF008000.toInt(),
        "blue" to 0xFF0000FF.toInt(),
        "yellow" to 0xFFFFFF00.toInt(),
        "cyan" to 0xFF00FFFF.toInt(),
        "magenta" to 0xFFFF00FF.toInt(),
        "gray" to 0xFF808080.toInt(),
        "grey" to 0xFF808080.toInt(),
        "dkGray" to 0xFFA9A9A9.toInt(),
        "ltGray" to 0xFFD3D3D3.toInt(),
        "silver" to 0xFFC0C0C0.toInt(),
        "navy" to 0xFF000080.toInt(),
        "teal" to 0xFF008080.toInt(),
        "orange" to 0xFFFFA500.toInt(),
        "purple" to 0xFF800080.toInt(),
        "maroon" to 0xFF800000.toInt(),
        "olive" to 0xFF808000.toInt(),
        "lime" to 0xFF00FF00.toInt(),
        "aqua" to 0xFF00FFFF.toInt(),
        "fuchsia" to 0xFFFF00FF.toInt(),
        "darkBlue" to 0xFF00008B.toInt(),
        "darkRed" to 0xFF8B0000.toInt(),
        "darkGreen" to 0xFF006400.toInt(),
        "lightBlue" to 0xFFADD8E6.toInt(),
        "gold" to 0xFFFFD700.toInt(),
        "brown" to 0xFFA52A2A.toInt(),
        "pink" to 0xFFFFC0CB.toInt()
    )

    fun parseHexColor(hex: String?): Int? {
        if (hex.isNullOrBlank()) return null
        val clean = hex.trim().removePrefix("#")
        return try {
            when (clean.length) {
                6 -> (0xFF000000L or clean.toLong(16)).toInt()
                8 -> clean.toLong(16).toInt()
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun resolveColorNode(colorParent: XmlNode?, theme: PptxTheme): Int? {
        if (colorParent == null) return null
        val srgb = colorParent.child("srgbClr")
        if (srgb != null) {
            val base = parseHexColor(srgb.attr("val")) ?: return null
            return applyTransforms(base, srgb)
        }
        val scheme = colorParent.child("schemeClr")
        if (scheme != null) {
            val rawName = scheme.attr("val") ?: return null
            val mappedName = theme.colorMap[rawName] ?: rawName
            val base = theme.colorScheme[mappedName]
                ?: defaultColorScheme[mappedName]
                ?: (if (rawName == "phClr") theme.colorScheme["accent1"] else null)
                ?: return null
            return applyTransforms(base, scheme)
        }
        val prst = colorParent.child("prstClr")
        if (prst != null) {
            val base = presetColors[prst.attr("val")] ?: return null
            return applyTransforms(base, prst)
        }
        val sys = colorParent.child("sysClr")
        if (sys != null) {
            val base = parseHexColor(sys.attr("lastClr")) ?: 0xFF000000.toInt()
            return applyTransforms(base, sys)
        }
        return null
    }

    private fun applyTransforms(baseColor: Int, node: XmlNode): Int {
        var r = Color.red(baseColor)
        var g = Color.green(baseColor)
        var b = Color.blue(baseColor)
        var a = Color.alpha(baseColor)

        val lumMod = node.child("lumMod")?.attr("val")?.toFloatOrNull()?.div(100000f)
        val lumOff = node.child("lumOff")?.attr("val")?.toFloatOrNull()?.div(100000f)
        if (lumMod != null || lumOff != null) {
            val hsl = rgbToHsl(r, g, b)
            var l = hsl[2]
            if (lumMod != null) l *= lumMod
            if (lumOff != null) l += lumOff
            hsl[2] = l.coerceIn(0f, 1f)
            val rgb = hslToRgb(hsl[0], hsl[1], hsl[2])
            r = rgb[0]
            g = rgb[1]
            b = rgb[2]
        }

        val tint = node.child("tint")?.attr("val")?.toFloatOrNull()?.div(100000f)
        if (tint != null) {
            r = (r * tint + 255f * (1f - tint)).roundToInt().coerceIn(0, 255)
            g = (g * tint + 255f * (1f - tint)).roundToInt().coerceIn(0, 255)
            b = (b * tint + 255f * (1f - tint)).roundToInt().coerceIn(0, 255)
        }

        val shade = node.child("shade")?.attr("val")?.toFloatOrNull()?.div(100000f)
        if (shade != null) {
            r = (r * shade).roundToInt().coerceIn(0, 255)
            g = (g * shade).roundToInt().coerceIn(0, 255)
            b = (b * shade).roundToInt().coerceIn(0, 255)
        }

        val alpha = node.child("alpha")?.attr("val")?.toFloatOrNull()?.div(100000f)
        if (alpha != null) {
            a = (a * alpha).roundToInt().coerceIn(0, 255)
        }

        return Color.argb(a, r, g, b)
    }

    private fun rgbToHsl(rInt: Int, gInt: Int, bInt: Int): FloatArray {
        val r = rInt / 255f
        val g = gInt / 255f
        val b = bInt / 255f
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin
        val l = (cMax + cMin) / 2f
        val s = if (delta == 0f) 0f else delta / (1f - abs(2f * l - 1f))
        val h = when {
            delta == 0f -> 0f
            cMax == r -> 60f * (((g - b) / delta) % 6f)
            cMax == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        return floatArrayOf(if (h < 0f) h + 360f else h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }

    private fun hslToRgb(h: Float, s: Float, l: Float): IntArray {
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return intArrayOf(
            ((r1 + m) * 255f).roundToInt().coerceIn(0, 255),
            ((g1 + m) * 255f).roundToInt().coerceIn(0, 255),
            ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
        )
    }
}

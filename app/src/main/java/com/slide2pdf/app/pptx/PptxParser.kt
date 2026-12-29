package com.slide2pdf.app.pptx

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlin.math.max

class XmlNode(
    val localName: String,
    val attributes: Map<String, String>,
    val children: MutableList<XmlNode> = mutableListOf(),
    val textBuilder: StringBuilder = StringBuilder()
) {
    val text: String get() = textBuilder.toString()

    fun attr(name: String): String? = attributes[name]

    fun child(localName: String): XmlNode? = children.firstOrNull { it.localName == localName }

    fun children(localName: String): List<XmlNode> = children.filter { it.localName == localName }
}

private data class BoxTransform(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val rotationDeg: Float = 0f,
    val flipH: Boolean = false,
    val flipV: Boolean = false
)

private data class PlaceholderInfo(
    val transform: BoxTransform?,
    val defaultFontSizePt: Float?,
    val defaultColor: Int?,
    val defaultBold: Boolean?,
    val defaultAlign: TextAlign?
)

private data class LayoutOrMasterData(
    val background: SlideBackground?,
    val placeholdersByType: Map<String, PlaceholderInfo>,
    val placeholdersByIdx: Map<String, PlaceholderInfo>,
    val staticElements: List<SlideElement>,
    val colorMap: Map<String, String>?,
    val rels: Map<String, String>
)

object PptxParser {

    private const val EMU_PER_POINT = 12700f
    private const val MAX_MEDIA_BYTES = 18 * 1024 * 1024 // Omitir videos/audios enormes

    fun parse(inputStream: InputStream, fileName: String): PptxDocument {
        val entries = readZipEntries(inputStream)
        val presBytes = entries["ppt/presentation.xml"]
            ?: throw IllegalArgumentException("El archivo no parece ser un .pptx válido (falta ppt/presentation.xml).")

        val presRoot = parseXml(presBytes)
        val presRels = parseRelationships(entries["ppt/_rels/presentation.xml.rels"])

        // Dimensiones de diapositiva (por defecto 16:9 widescreen = 960x540 pt)
        val sldSz = presRoot.child("sldSz")
        val slideWidthPt = (sldSz?.attr("cx")?.toFloatOrNull() ?: (960f * EMU_PER_POINT)) / EMU_PER_POINT
        val slideHeightPt = (sldSz?.attr("cy")?.toFloatOrNull() ?: (540f * EMU_PER_POINT)) / EMU_PER_POINT

        // Tema (colores + fuentes)
        val theme = parseTheme(entries)

        // Caché de masters y layouts
        val masterCache = mutableMapOf<String, LayoutOrMasterData>()
        val layoutCache = mutableMapOf<String, Pair<LayoutOrMasterData, LayoutOrMasterData?>>()

        fun getMaster(masterPath: String): LayoutOrMasterData? {
            masterCache[masterPath]?.let { return it }
            val bytes = entries[masterPath] ?: return null
            val root = parseXml(bytes)
            val rels = parseRelationships(entries[relsPathFor(masterPath)])
            val clrMapNode = root.child("clrMap")
            val clrMap = if (clrMapNode != null) {
                PptxColorResolver.defaultColorMap + clrMapNode.attributes
            } else {
                null
            }
            val effectiveTheme = if (clrMap != null) theme.copy(colorMap = clrMap) else theme
            val data = extractLayoutOrMaster(root, masterPath, rels, entries, effectiveTheme, null)
            masterCache[masterPath] = data
            return data
        }

        fun getLayout(layoutPath: String): Pair<LayoutOrMasterData, LayoutOrMasterData?>? {
            layoutCache[layoutPath]?.let { return it }
            val bytes = entries[layoutPath] ?: return null
            val root = parseXml(bytes)
            val rels = parseRelationships(entries[relsPathFor(layoutPath)])
            val masterTarget = rels.values.firstOrNull { it.contains("slideMasters/") }
            val masterPath = masterTarget?.let { resolvePath(layoutPath, it) }
            val masterData = masterPath?.let { getMaster(it) }
            val effectiveTheme = if (masterData?.colorMap != null) {
                theme.copy(colorMap = masterData.colorMap)
            } else {
                theme
            }
            val layoutData = extractLayoutOrMaster(root, layoutPath, rels, entries, effectiveTheme, masterData)
            val pair = layoutData to masterData
            layoutCache[layoutPath] = pair
            return pair
        }

        // Orden de diapositivas según ppt/presentation.xml
        val slideIdList = presRoot.child("sldIdLst")?.children("sldId").orEmpty()
        val slidePaths = slideIdList.mapNotNull { sldId ->
            val rId = sldId.attr("r:id") ?: sldId.attr("id") ?: return@mapNotNull null
            val target = presRels[rId] ?: return@mapNotNull null
            resolvePath("ppt/presentation.xml", target)
        }.ifEmpty {
            // Respaldo si sldIdLst estuviera vacío
            entries.keys
                .filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                .sortedBy { it.substringAfter("slide").substringBefore(".xml").toIntOrNull() ?: 0 }
        }

        if (slidePaths.isEmpty()) {
            throw IllegalArgumentException("No se encontraron diapositivas dentro del archivo .pptx.")
        }

        val slides = slidePaths.mapIndexedNotNull { idx, slidePath ->
            val slideBytes = entries[slidePath] ?: return@mapIndexedNotNull null
            val slideRoot = parseXml(slideBytes)
            val slideRels = parseRelationships(entries[relsPathFor(slidePath)])

            val layoutTarget = slideRels.values.firstOrNull { it.contains("slideLayouts/") }
            val layoutPath = layoutTarget?.let { resolvePath(slidePath, it) }
            val layoutAndMaster = layoutPath?.let { getLayout(it) }
            val layoutData = layoutAndMaster?.first
            val masterData = layoutAndMaster?.second

            val effectiveTheme = if (masterData?.colorMap != null) {
                theme.copy(colorMap = masterData.colorMap)
            } else {
                theme
            }

            val cSld = slideRoot.child("cSld")
            val slideBg = parseBackground(cSld?.child("bg"), slidePath, slideRels, entries, effectiveTheme)
                ?: layoutData?.background
                ?: masterData?.background
                ?: SlideBackground(solidColor = effectiveTheme.colorScheme[effectiveTheme.colorMap["bg1"] ?: "lt1"] ?: 0xFFFFFFFF.toInt())

            val elements = mutableListOf<SlideElement>()
            // Elementos decorativos fijos del Master y Layout (si la diapositiva no los oculta)
            val showMasterSp = slideRoot.attr("showMasterSp") != "0"
            if (showMasterSp) {
                masterData?.staticElements?.let { elements.addAll(it) }
                layoutData?.staticElements?.let { elements.addAll(it) }
            }

            val spTree = cSld?.child("spTree")
            if (spTree != null) {
                parseShapeTree(
                    spTree = spTree,
                    currentPath = slidePath,
                    rels = slideRels,
                    entries = entries,
                    theme = effectiveTheme,
                    layoutData = layoutData,
                    masterData = masterData,
                    out = elements
                )
            }

            PptxSlide(
                index = idx + 1,
                background = slideBg,
                elements = elements
            )
        }

        return PptxDocument(
            fileName = fileName,
            slideWidthPt = slideWidthPt,
            slideHeightPt = slideHeightPt,
            slides = slides,
            theme = theme
        )
    }

    private fun readZipEntries(inputStream: InputStream): Map<String, ByteArray> {
        val result = mutableMapOf<String, ByteArray>()
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name.trimStart('/')
                    val lower = name.lowercase()
                    val isHeavyMedia = lower.endsWith(".mp4") || lower.endsWith(".mov") ||
                        lower.endsWith(".avi") || lower.endsWith(".wmv") ||
                        lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".m4a")
                    if (!isHeavyMedia && (entry.size <= MAX_MEDIA_BYTES)) {
                        result[name] = zis.readBytes()
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun parseXml(bytes: ByteArray): XmlNode {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        val stack = ArrayDeque<XmlNode>()
        var root: XmlNode? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val attrs = mutableMapOf<String, String>()
                    for (i in 0 until parser.attributeCount) {
                        val attrName = parser.getAttributeName(i)
                        val ns = parser.getAttributeNamespace(i) ?: ""
                        val value = parser.getAttributeValue(i)
                        if (ns.contains("relationships")) {
                            attrs["r:$attrName"] = value
                        } else {
                            attrs[attrName] = value
                        }
                    }
                    val node = XmlNode(localName = parser.name, attributes = attrs)
                    if (stack.isNotEmpty()) {
                        stack.last().children.add(node)
                    } else {
                        root = node
                    }
                    stack.addLast(node)
                }
                XmlPullParser.TEXT -> {
                    if (stack.isNotEmpty()) {
                        stack.last().textBuilder.append(parser.text ?: "")
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (stack.isNotEmpty()) {
                        stack.removeLast()
                    }
                }
            }
            eventType = parser.next()
        }
        return root ?: XmlNode("empty", emptyMap())
    }

    private fun parseRelationships(bytes: ByteArray?): Map<String, String> {
        if (bytes == null) return emptyMap()
        val root = parseXml(bytes)
        val map = mutableMapOf<String, String>()
        for (rel in root.children("Relationship")) {
            val id = rel.attr("Id")
            val target = rel.attr("Target")
            if (id != null && target != null) {
                map[id] = target
            }
        }
        return map
    }

    private fun relsPathFor(partPath: String): String {
        val slash = partPath.lastIndexOf('/')
        return if (slash >= 0) {
            val dir = partPath.substring(0, slash)
            val file = partPath.substring(slash + 1)
            "$dir/_rels/$file.rels"
        } else {
            "_rels/$partPath.rels"
        }
    }

    private fun resolvePath(basePartPath: String, relativeTarget: String): String {
        if (relativeTarget.startsWith("/")) return relativeTarget.trimStart('/')
        val baseSegments = basePartPath.split('/').dropLast(1).toMutableList()
        for (seg in relativeTarget.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (baseSegments.isNotEmpty()) baseSegments.removeAt(baseSegments.lastIndex)
                else -> baseSegments.add(seg)
            }
        }
        return baseSegments.joinToString("/")
    }

    private fun parseTheme(entries: Map<String, ByteArray>): PptxTheme {
        val themeKey = entries.keys.firstOrNull { it.matches(Regex("ppt/theme/theme\\d+\\.xml")) }
        val scheme = PptxColorResolver.defaultColorScheme.toMutableMap()
        var majorFont = "sans-serif"
        var minorFont = "sans-serif"

        if (themeKey != null) {
            val root = parseXml(entries[themeKey]!!)
            val themeElements = root.child("themeElements")
            val clrScheme = themeElements?.child("clrScheme")
            clrScheme?.children?.forEach { colorTag ->
                val resolved = PptxColorResolver.resolveColorNode(
                    colorTag,
                    PptxTheme(scheme, PptxColorResolver.defaultColorMap, majorFont, minorFont)
                )
                if (resolved != null) {
                    scheme[colorTag.localName] = resolved
                }
            }
            val fontScheme = themeElements?.child("fontScheme")
            fontScheme?.child("majorFont")?.child("latin")?.attr("typeface")?.let {
                if (it.isNotBlank()) majorFont = it
            }
            fontScheme?.child("minorFont")?.child("latin")?.attr("typeface")?.let {
                if (it.isNotBlank()) minorFont = it
            }
        }

        return PptxTheme(
            colorScheme = scheme,
            colorMap = PptxColorResolver.defaultColorMap,
            majorFont = majorFont,
            minorFont = minorFont
        )
    }

    private fun extractLayoutOrMaster(
        root: XmlNode,
        partPath: String,
        rels: Map<String, String>,
        entries: Map<String, ByteArray>,
        theme: PptxTheme,
        parentMaster: LayoutOrMasterData?
    ): LayoutOrMasterData {
        val cSld = root.child("cSld")
        val bg = parseBackground(cSld?.child("bg"), partPath, rels, entries, theme)
        val byType = mutableMapOf<String, PlaceholderInfo>()
        val byIdx = mutableMapOf<String, PlaceholderInfo>()
        val staticElements = mutableListOf<SlideElement>()

        val spTree = cSld?.child("spTree")
        if (spTree != null) {
            for (child in spTree.children) {
                when (child.localName) {
                    "sp" -> {
                        val ph = child.child("nvSpPr")?.child("nvPr")?.child("ph")
                        if (ph != null) {
                            val type = ph.attr("type")
                            val idx = ph.attr("idx")
                            val xfrm = parseTransform(child.child("spPr")?.child("xfrm"))
                            val defRPr = child.child("txBody")?.child("lstStyle")?.child("lvl1pPr")?.child("defRPr")
                                ?: child.child("txBody")?.child("p")?.child("pPr")?.child("defRPr")
                            val align = parseAlign(
                                child.child("txBody")?.child("lstStyle")?.child("lvl1pPr")?.attr("algn")
                                    ?: child.child("txBody")?.child("p")?.child("pPr")?.attr("algn")
                            )
                            val info = PlaceholderInfo(
                                transform = xfrm,
                                defaultFontSizePt = defRPr?.attr("sz")?.toFloatOrNull()?.div(100f),
                                defaultColor = PptxColorResolver.resolveColorNode(defRPr?.child("solidFill"), theme),
                                defaultBold = defRPr?.attr("b")?.let { it == "1" || it == "true" },
                                defaultAlign = align
                            )
                            if (type != null) byType[type] = info
                            if (idx != null) byIdx[idx] = info
                        } else {
                            // Forma decorativa fija (sin texto de marcador)
                            parseShape(child, partPath, rels, entries, theme, parentMaster, null)?.let {
                                staticElements.add(it)
                            }
                        }
                    }
                    "pic" -> {
                        parsePicture(child, partPath, rels, entries)?.let { staticElements.add(it) }
                    }
                }
            }
        }

        val clrMapNode = root.child("clrMap")
        val clrMap = clrMapNode?.let { PptxColorResolver.defaultColorMap + it.attributes }

        return LayoutOrMasterData(
            background = bg,
            placeholdersByType = byType,
            placeholdersByIdx = byIdx,
            staticElements = staticElements,
            colorMap = clrMap,
            rels = rels
        )
    }

    private fun parseBackground(
        bgNode: XmlNode?,
        partPath: String,
        rels: Map<String, String>,
        entries: Map<String, ByteArray>,
        theme: PptxTheme
    ): SlideBackground? {
        if (bgNode == null) return null
        val bgPr = bgNode.child("bgPr")
        if (bgPr != null) {
            val solid = PptxColorResolver.resolveColorNode(bgPr.child("solidFill"), theme)
            if (solid != null) return SlideBackground(solidColor = solid)

            val grad = parseGradient(bgPr.child("gradFill"), theme)
            if (grad != null) return SlideBackground(gradient = grad)

            val blip = bgPr.child("blipFill")?.child("blip")
            val rId = blip?.attr("r:embed") ?: blip?.attr("embed")
            if (rId != null) {
                val target = rels[rId]
                if (target != null) {
                    val imgBytes = entries[resolvePath(partPath, target)]
                    if (imgBytes != null) return SlideBackground(imageBytes = imgBytes)
                }
            }
        }
        val bgRef = bgNode.child("bgRef")
        if (bgRef != null) {
            val color = PptxColorResolver.resolveColorNode(bgRef, theme)
            if (color != null) return SlideBackground(solidColor = color)
        }
        return null
    }

    private fun parseGradient(gradNode: XmlNode?, theme: PptxTheme): GradientFill? {
        if (gradNode == null) return null
        val gsLst = gradNode.child("gsLst") ?: return null
        val stops = gsLst.children("gs").mapNotNull { gs ->
            val pos = (gs.attr("pos")?.toFloatOrNull() ?: 0f) / 100000f
            val color = PptxColorResolver.resolveColorNode(gs, theme) ?: return@mapNotNull null
            GradientStop(pos.coerceIn(0f, 1f), color)
        }.sortedBy { it.position }
        if (stops.size < 2) return null
        val ang = (gradNode.child("lin")?.attr("ang")?.toFloatOrNull() ?: 0f) / 60000f
        return GradientFill(angleDeg = ang, stops = stops)
    }

    private fun parseShapeTree(
        spTree: XmlNode,
        currentPath: String,
        rels: Map<String, String>,
        entries: Map<String, ByteArray>,
        theme: PptxTheme,
        layoutData: LayoutOrMasterData?,
        masterData: LayoutOrMasterData?,
        out: MutableList<SlideElement>,
        groupTransform: GroupMapping? = null
    ) {
        for (child in spTree.children) {
            when (child.localName) {
                "sp" -> {
                    parseShape(child, currentPath, rels, entries, theme, layoutData, masterData, groupTransform)?.let {
                        out.add(it)
                    }
                }
                "pic" -> {
                    parsePicture(child, currentPath, rels, entries, groupTransform)?.let {
                        out.add(it)
                    }
                }
                "graphicFrame" -> {
                    parseTable(child, theme, groupTransform)?.let {
                        out.add(it)
                    }
                }
                "cxnSp" -> {
                    parseConnector(child, theme, groupTransform)?.let {
                        out.add(it)
                    }
                }
                "grpSp" -> {
                    val xfrm = child.child("grpSpPr")?.child("xfrm")
                    val mapping = buildGroupMapping(xfrm, groupTransform)
                    parseShapeTree(
                        spTree = child,
                        currentPath = currentPath,
                        rels = rels,
                        entries = entries,
                        theme = theme,
                        layoutData = layoutData,
                        masterData = masterData,
                        out = out,
                        groupTransform = mapping
                    )
                }
            }
        }
    }

    private data class GroupMapping(
        val offsetX: Float,
        val offsetY: Float,
        val scaleX: Float,
        val scaleY: Float,
        val childOriginX: Float,
        val childOriginY: Float
    ) {
        fun mapBox(box: BoxTransform): BoxTransform {
            val nx = offsetX + (box.x - childOriginX) * scaleX
            val ny = offsetY + (box.y - childOriginY) * scaleY
            val nw = box.width * scaleX
            val nh = box.height * scaleY
            return box.copy(x = nx, y = ny, width = nw, height = nh)
        }
    }

    private fun buildGroupMapping(xfrm: XmlNode?, parent: GroupMapping?): GroupMapping? {
        if (xfrm == null) return parent
        val off = xfrm.child("off")
        val ext = xfrm.child("ext")
        val chOff = xfrm.child("chOff")
        val chExt = xfrm.child("chExt")

        val x = (off?.attr("x")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val y = (off?.attr("y")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val w = (ext?.attr("cx")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val h = (ext?.attr("cy")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT

        val chX = (chOff?.attr("x")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val chY = (chOff?.attr("y")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val chW = (chExt?.attr("cx")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val chH = (chExt?.attr("cy")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT

        val rawBox = BoxTransform(x, y, w, h)
        val mapped = parent?.mapBox(rawBox) ?: rawBox
        val sx = if (chW > 0.01f) mapped.width / chW else 1f
        val sy = if (chH > 0.01f) mapped.height / chH else 1f

        return GroupMapping(
            offsetX = mapped.x,
            offsetY = mapped.y,
            scaleX = sx,
            scaleY = sy,
            childOriginX = chX,
            childOriginY = chY
        )
    }

    private fun parseTransform(xfrm: XmlNode?): BoxTransform? {
        if (xfrm == null) return null
        val off = xfrm.child("off") ?: return null
        val ext = xfrm.child("ext") ?: return null
        val x = (off.attr("x")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val y = (off.attr("y")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val w = (ext.attr("cx")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val h = (ext.attr("cy")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT
        val rot = (xfrm.attr("rot")?.toFloatOrNull() ?: 0f) / 60000f
        val flipH = xfrm.attr("flipH") == "1" || xfrm.attr("flipH") == "true"
        val flipV = xfrm.attr("flipV") == "1" || xfrm.attr("flipV") == "true"
        return BoxTransform(x, y, w, h, rot, flipH, flipV)
    }

    private fun resolvePlaceholder(
        phNode: XmlNode?,
        layoutData: LayoutOrMasterData?,
        masterData: LayoutOrMasterData?
    ): PlaceholderInfo? {
        if (phNode == null) return null
        val type = phNode.attr("type")
        val idx = phNode.attr("idx")
        val fromLayout = (idx?.let { layoutData?.placeholdersByIdx?.get(it) })
            ?: (type?.let { layoutData?.placeholdersByType?.get(it) })
        val fromMaster = (idx?.let { masterData?.placeholdersByIdx?.get(it) })
            ?: (type?.let { masterData?.placeholdersByType?.get(it) })

        if (fromLayout == null && fromMaster == null) return null
        return PlaceholderInfo(
            transform = fromLayout?.transform ?: fromMaster?.transform,
            defaultFontSizePt = fromLayout?.defaultFontSizePt ?: fromMaster?.defaultFontSizePt,
            defaultColor = fromLayout?.defaultColor ?: fromMaster?.defaultColor,
            defaultBold = fromLayout?.defaultBold ?: fromMaster?.defaultBold,
            defaultAlign = fromLayout?.defaultAlign ?: fromMaster?.defaultAlign
        )
    }

    private fun parseShape(
        spNode: XmlNode,
        currentPath: String,
        rels: Map<String, String>,
        entries: Map<String, ByteArray>,
        theme: PptxTheme,
        layoutData: LayoutOrMasterData?,
        masterData: LayoutOrMasterData?,
        groupTransform: GroupMapping? = null
    ): SlideElement.ShapeElement? {
        val phNode = spNode.child("nvSpPr")?.child("nvPr")?.child("ph")
        val phType = phNode?.attr("type")
        val phInfo = resolvePlaceholder(phNode, layoutData, masterData)

        val spPr = spNode.child("spPr")
        val rawBox = parseTransform(spPr?.child("xfrm")) ?: phInfo?.transform ?: return null
        val box = groupTransform?.mapBox(rawBox) ?: rawBox
        if (box.width <= 0.1f && box.height <= 0.1f) return null

        val presetGeom = spPr?.child("prstGeom")?.attr("prst") ?: "rect"
        val styleNode = spNode.child("style")

        // Relleno
        val hasNoFill = spPr?.child("noFill") != null
        var fillColor: Int? = null
        var gradientFill: GradientFill? = null
        var imageBytes: ByteArray? = null

        if (!hasNoFill) {
            fillColor = PptxColorResolver.resolveColorNode(spPr?.child("solidFill"), theme)
            gradientFill = parseGradient(spPr?.child("gradFill"), theme)
            val rId = spPr?.child("blipFill")?.child("blip")?.let { it.attr("r:embed") ?: it.attr("embed") }
            if (rId != null) {
                rels[rId]?.let { target ->
                    imageBytes = entries[resolvePath(currentPath, target)]
                }
            }
            if (fillColor == null && gradientFill == null && imageBytes == null) {
                val fillRef = styleNode?.child("fillRef")
                val fillIdx = fillRef?.attr("idx")?.toIntOrNull() ?: 0
                if (fillIdx > 0) {
                    fillColor = PptxColorResolver.resolveColorNode(fillRef, theme)
                }
            }
        }

        // Borde / contorno
        val ln = spPr?.child("ln")
        val lnNoFill = ln?.child("noFill") != null
        var strokeColor: Int? = null
        var strokeWidthPt = 0f
        var strokeDash: String? = null
        if (ln != null && !lnNoFill) {
            strokeColor = PptxColorResolver.resolveColorNode(ln.child("solidFill"), theme)
            strokeWidthPt = (ln.attr("w")?.toFloatOrNull() ?: 12700f) / EMU_PER_POINT
            strokeDash = ln.child("prstDash")?.attr("val")
        } else if (ln == null) {
            val lnRef = styleNode?.child("lnRef")
            val lnIdx = lnRef?.attr("idx")?.toIntOrNull() ?: 0
            if (lnIdx > 0) {
                strokeColor = PptxColorResolver.resolveColorNode(lnRef, theme)
                strokeWidthPt = 1f
            }
        }

        // Texto
        val defaultFontSize = phInfo?.defaultFontSizePt ?: when (phType) {
            "title", "ctrTitle" -> 36f
            "subTitle" -> 22f
            "ftr", "sldNum", "dt" -> 11f
            else -> 18f
        }
        val defaultTextColor = phInfo?.defaultColor
            ?: PptxColorResolver.resolveColorNode(styleNode?.child("fontRef"), theme)
            ?: theme.colorScheme[theme.colorMap["tx1"] ?: "dk1"]
            ?: 0xFF111827.toInt()
        val defaultBold = phInfo?.defaultBold ?: (phType == "title" || phType == "ctrTitle")
        val defaultAlign = phInfo?.defaultAlign ?: if (phType == "ctrTitle" || phType == "subTitle") {
            TextAlign.CENTER
        } else {
            TextAlign.LEFT
        }

        val txBody = spNode.child("txBody")?.let {
            parseTextBody(it, theme, defaultFontSize, defaultTextColor, defaultBold, defaultAlign)
        }

        // Omitir formas completamente vacías e invisibles
        val hasVisual = fillColor != null || gradientFill != null || imageBytes != null ||
            (strokeColor != null && strokeWidthPt > 0f) ||
            (txBody != null && txBody.paragraphs.any { p -> p.runs.any { it.text.isNotBlank() } })
        if (!hasVisual) return null

        return SlideElement.ShapeElement(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            rotationDeg = box.rotationDeg,
            flipH = box.flipH,
            flipV = box.flipV,
            presetGeom = presetGeom,
            fillColor = fillColor,
            gradientFill = gradientFill,
            imageBytes = imageBytes,
            strokeColor = strokeColor,
            strokeWidthPt = strokeWidthPt,
            strokeDash = strokeDash,
            textBody = txBody
        )
    }

    private fun parsePicture(
        picNode: XmlNode,
        currentPath: String,
        rels: Map<String, String>,
        entries: Map<String, ByteArray>,
        groupTransform: GroupMapping? = null
    ): SlideElement.ImageElement? {
        val blipFill = picNode.child("blipFill") ?: return null
        val rId = blipFill.child("blip")?.let { it.attr("r:embed") ?: it.attr("embed") } ?: return null
        val target = rels[rId] ?: return null
        val imgBytes = entries[resolvePath(currentPath, target)] ?: return null

        val rawBox = parseTransform(picNode.child("spPr")?.child("xfrm")) ?: return null
        val box = groupTransform?.mapBox(rawBox) ?: rawBox
        if (box.width <= 0.1f || box.height <= 0.1f) return null

        val srcRect = blipFill.child("srcRect")
        val cropL = ((srcRect?.attr("l")?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(0f, 0.9f)
        val cropT = ((srcRect?.attr("t")?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(0f, 0.9f)
        val cropR = ((srcRect?.attr("r")?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(0f, 0.9f)
        val cropB = ((srcRect?.attr("b")?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(0f, 0.9f)

        return SlideElement.ImageElement(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            rotationDeg = box.rotationDeg,
            flipH = box.flipH,
            flipV = box.flipV,
            imageBytes = imgBytes,
            cropLeft = cropL,
            cropTop = cropT,
            cropRight = cropR,
            cropBottom = cropB
        )
    }

    private fun parseConnector(
        cxnNode: XmlNode,
        theme: PptxTheme,
        groupTransform: GroupMapping? = null
    ): SlideElement.ConnectorElement? {
        val spPr = cxnNode.child("spPr") ?: return null
        val rawBox = parseTransform(spPr.child("xfrm")) ?: return null
        val box = groupTransform?.mapBox(rawBox) ?: rawBox

        val ln = spPr.child("ln")
        val strokeColor = PptxColorResolver.resolveColorNode(ln?.child("solidFill"), theme)
            ?: PptxColorResolver.resolveColorNode(cxnNode.child("style")?.child("lnRef"), theme)
            ?: theme.colorScheme["accent1"]
            ?: 0xFF334155.toInt()
        val strokeWidthPt = max(0.75f, (ln?.attr("w")?.toFloatOrNull() ?: 12700f) / EMU_PER_POINT)
        val strokeDash = ln?.child("prstDash")?.attr("val")
        val headType = ln?.child("headEnd")?.attr("type")
        val tailType = ln?.child("tailEnd")?.attr("type")

        return SlideElement.ConnectorElement(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            rotationDeg = box.rotationDeg,
            flipH = box.flipH,
            flipV = box.flipV,
            strokeColor = strokeColor,
            strokeWidthPt = strokeWidthPt,
            strokeDash = strokeDash,
            hasHeadArrow = headType != null && headType != "none",
            hasTailArrow = tailType != null && tailType != "none"
        )
    }

    private fun parseTable(
        graphicFrame: XmlNode,
        theme: PptxTheme,
        groupTransform: GroupMapping? = null
    ): SlideElement.TableElement? {
        val tbl = graphicFrame.child("graphic")?.child("graphicData")?.child("tbl") ?: return null
        val rawBox = parseTransform(graphicFrame.child("xfrm")) ?: return null
        val box = groupTransform?.mapBox(rawBox) ?: rawBox

        val gridCols = tbl.child("tblGrid")?.children("gridCol").orEmpty()
        val colWidths = gridCols.map {
            max(10f, (it.attr("w")?.toFloatOrNull() ?: (box.width * EMU_PER_POINT / max(1, gridCols.size))) / EMU_PER_POINT)
        }
        if (colWidths.isEmpty()) return null

        val defaultTextColor = theme.colorScheme[theme.colorMap["tx1"] ?: "dk1"] ?: 0xFF111827.toInt()
        val rows = tbl.children("tr").mapIndexed { rIdx, tr ->
            val h = max(16f, (tr.attr("h")?.toFloatOrNull() ?: (28f * EMU_PER_POINT)) / EMU_PER_POINT)
            val cells = tr.children("tc").map { tc ->
                val tcPr = tc.child("tcPr")
                val fill = PptxColorResolver.resolveColorNode(tcPr?.child("solidFill"), theme)
                    ?: if (rIdx == 0) theme.colorScheme["accent1"] else if (rIdx % 2 == 1) 0xFFF8FAFC.toInt() else 0xFFFFFFFF.toInt()
                val border = PptxColorResolver.resolveColorNode(tcPr?.child("lnB")?.child("solidFill"), theme)
                    ?: 0xFFCBD5E1.toInt()
                val cellTextColor = if (rIdx == 0 && tcPr?.child("solidFill") == null) 0xFFFFFFFF.toInt() else defaultTextColor
                val textBody = tc.child("txBody")?.let {
                    parseTextBody(it, theme, 12f, cellTextColor, rIdx == 0, TextAlign.LEFT)
                }
                TableCell(
                    textBody = textBody,
                    fillColor = fill,
                    borderColor = border,
                    borderWidthPt = 0.75f,
                    gridSpan = tc.attr("gridSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                    rowSpan = tc.attr("rowSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                    hMerge = tc.attr("hMerge") == "1" || tc.attr("hMerge") == "true",
                    vMerge = tc.attr("vMerge") == "1" || tc.attr("vMerge") == "true"
                )
            }
            TableRow(heightPt = h, cells = cells)
        }

        return SlideElement.TableElement(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            colWidths = colWidths,
            rows = rows
        )
    }

    private fun parseTextBody(
        txBody: XmlNode,
        theme: PptxTheme,
        defaultFontSizePt: Float,
        defaultColor: Int,
        defaultBold: Boolean,
        defaultAlign: TextAlign
    ): TextBody {
        val bodyPr = txBody.child("bodyPr")
        val lIns = (bodyPr?.attr("lIns")?.toFloatOrNull() ?: 91440f) / EMU_PER_POINT
        val tIns = (bodyPr?.attr("tIns")?.toFloatOrNull() ?: 45720f) / EMU_PER_POINT
        val rIns = (bodyPr?.attr("rIns")?.toFloatOrNull() ?: 91440f) / EMU_PER_POINT
        val bIns = (bodyPr?.attr("bIns")?.toFloatOrNull() ?: 45720f) / EMU_PER_POINT
        val anchor = when (bodyPr?.attr("anchor")) {
            "ctr" -> VerticalAnchor.MIDDLE
            "b" -> VerticalAnchor.BOTTOM
            else -> VerticalAnchor.TOP
        }

        var autoNumCounter = 1
        val paragraphs = txBody.children("p").map { pNode ->
            val pPr = pNode.child("pPr")
            val level = pPr?.attr("lvl")?.toIntOrNull() ?: 0
            val align = parseAlign(pPr?.attr("algn")) ?: defaultAlign
            val marL = (pPr?.attr("marL")?.toFloatOrNull() ?: (level * 18f * EMU_PER_POINT)) / EMU_PER_POINT
            val indent = (pPr?.attr("indent")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT

            val spcBef = parseSpacingPt(pPr?.child("spcBef"), defaultFontSizePt)
            val spcAft = parseSpacingPt(pPr?.child("spcAft"), defaultFontSizePt)
            val lnSpc = pPr?.child("lnSpc")?.child("spcPct")?.attr("val")?.toFloatOrNull()
                ?.div(100000f)?.coerceIn(0.85f, 2.5f) ?: 1.15f

            val buNone = pPr?.child("buNone") != null
            val buChar = pPr?.child("buChar")?.attr("char")
            val buAutoNum = pPr?.child("buAutoNum")
            val bulletText = when {
                buNone -> null
                buChar != null -> "$buChar "
                buAutoNum != null -> {
                    val startAt = buAutoNum.attr("startAt")?.toIntOrNull()
                    if (startAt != null && autoNumCounter == 1) autoNumCounter = startAt
                    "${autoNumCounter++}. "
                }
                else -> null
            }
            if (buAutoNum == null) autoNumCounter = 1

            val pDefRPr = pPr?.child("defRPr")
            val pDefaultSize = pDefRPr?.attr("sz")?.toFloatOrNull()?.div(100f) ?: defaultFontSizePt
            val pDefaultColor = PptxColorResolver.resolveColorNode(pDefRPr?.child("solidFill"), theme) ?: defaultColor
            val pDefaultBold = pDefRPr?.attr("b")?.let { it == "1" || it == "true" } ?: defaultBold

            val runs = mutableListOf<TextRun>()
            for (child in pNode.children) {
                when (child.localName) {
                    "r", "fld" -> {
                        val tText = child.child("t")?.text ?: ""
                        if (tText.isNotEmpty()) {
                            val rPr = child.child("rPr")
                            val sz = rPr?.attr("sz")?.toFloatOrNull()?.div(100f) ?: pDefaultSize
                            val bold = rPr?.attr("b")?.let { it == "1" || it == "true" } ?: pDefaultBold
                            val italic = rPr?.attr("i")?.let { it == "1" || it == "true" } ?: false
                            val underline = rPr?.attr("u")?.let { it != "none" && it.isNotEmpty() } ?: false
                            val strike = rPr?.attr("strike")?.let { it != "noStrike" && it.isNotEmpty() } ?: false
                            val color = PptxColorResolver.resolveColorNode(rPr?.child("solidFill"), theme)
                                ?: pDefaultColor
                            val highlight = PptxColorResolver.resolveColorNode(rPr?.child("highlight"), theme)
                            val fontRaw = rPr?.child("latin")?.attr("typeface")
                            val fontFamily = when (fontRaw) {
                                "+mj-lt" -> theme.majorFont
                                "+mn-lt" -> theme.minorFont
                                else -> fontRaw
                            }
                            runs.add(
                                TextRun(
                                    text = tText,
                                    fontSizePt = sz.coerceIn(6f, 160f),
                                    bold = bold,
                                    italic = italic,
                                    underline = underline,
                                    strikeThrough = strike,
                                    color = color,
                                    fontFamily = fontFamily,
                                    highlightColor = highlight
                                )
                            )
                        }
                    }
                    "br" -> {
                        runs.add(TextRun(text = "\n", fontSizePt = pDefaultSize, color = pDefaultColor))
                    }
                }
            }

            TextParagraph(
                runs = runs,
                alignment = align,
                spaceBeforePt = spcBef,
                spaceAfterPt = spcAft,
                lineSpacingMult = lnSpc,
                marginLeftPt = marL.coerceAtLeast(0f),
                indentPt = indent,
                bulletText = if (runs.any { it.text.isNotBlank() }) bulletText else null,
                level = level
            )
        }

        return TextBody(
            paragraphs = paragraphs,
            marginLeftPt = lIns,
            marginTopPt = tIns,
            marginRightPt = rIns,
            marginBottomPt = bIns,
            verticalAnchor = anchor
        )
    }

    private fun parseSpacingPt(node: XmlNode?, fontSizePt: Float): Float {
        if (node == null) return 0f
        node.child("spcPts")?.attr("val")?.toFloatOrNull()?.let { return it / 100f }
        node.child("spcPct")?.attr("val")?.toFloatOrNull()?.let { return (it / 100000f) * fontSizePt }
        return 0f
    }

    private fun parseAlign(algn: String?): TextAlign? = when (algn) {
        "ctr" -> TextAlign.CENTER
        "r" -> TextAlign.RIGHT
        "just", "justLow", "dist" -> TextAlign.JUSTIFY
        "l" -> TextAlign.LEFT
        else -> null
    }
}

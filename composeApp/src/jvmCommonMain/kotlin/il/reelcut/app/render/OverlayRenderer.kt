package il.reelcut.app.render

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import il.reelcut.app.model.AnimIn
import il.reelcut.app.model.AnimOut
import il.reelcut.app.model.CaptionAlign
import il.reelcut.app.model.CaptionLine
import il.reelcut.app.model.CaptionStyle
import il.reelcut.app.model.CaptionWord
import il.reelcut.app.model.HighlightMode
import il.reelcut.app.model.Project
import il.reelcut.app.model.TextBackground
import il.reelcut.app.model.TextDirectionMode
import il.reelcut.app.model.TextIcon
import il.reelcut.app.model.TextLayer
import kotlin.math.max
import kotlin.math.min

/**
 * Draws captions and text layers with Compose text, on Android AND desktop, for the live preview AND every
 * exported frame. One renderer = what you see is what you export, on every platform.
 *
 * Hebrew/RTL: Compose text runs the full Unicode bidi algorithm (Android text stack / Skia + ICU on desktop),
 * so Hebrew, punctuation, numbers, English and emoji keep their order. The paragraph direction is set
 * explicitly (Hebrew → RTL) so neutral characters such as "!" or ":" land on the correct side.
 */
class OverlayRenderer {

    companion object {
        private const val ANIM_MS = 350L
        private val HEBREW = Regex("[\\u0590-\\u05FF]")
        private val parser = PathParser()
        private val icons: Map<TextIcon, androidx.compose.ui.graphics.Path> = mapOf(
            TextIcon.LINK to "M10 13 a5 5 0 0 0 7.54 0.54 l3 -3 a5 5 0 0 0 -7.07 -7.07 l-1.72 1.71 M14 11 a5 5 0 0 0 -7.54 -0.54 l-3 3 a5 5 0 0 0 7.07 7.07 l1.71 -1.71",
            TextIcon.ARROW to "M19 12 H5 M11 6 l-6 6 l6 6",
            TextIcon.CART to "M2 3 h3 l2.6 12.4 a2 2 0 0 0 2 1.6 h8.8 a2 2 0 0 0 2 -1.6 L22 7 H6 M9 20.5 h0.01 M18 20.5 h0.01",
            TextIcon.BELL to "M6 8 a6 6 0 0 1 12 0 c0 7 3 9 3 9 H3 s3 -2 3 -9 M10.3 21 a1.94 1.94 0 0 0 3.4 0",
        ).mapValues { parser.parsePathString(it.value).toPath() }
    }

    /** Last drawn bounds of each text layer (unrotated), for tap/drag selection in the preview. */
    val layerBounds = HashMap<String, Rect>()
    /** Last drawn caption bounds, for dragging captions (anchor FREE). */
    var captionBounds: Rect? = null
        private set

    /** Last drawn caption's layout, so a double tap can find the word under the finger. */
    class CaptionHit(val lineId: String, val layout: TextLayoutResult, val origin: Offset, val wordRanges: List<Pair<IntRange, Int>>)
    var captionHit: CaptionHit? = null
        private set

    /** (caption line id, word index in line.words; -1 = the line has no word list). Ignores tilt/pop (small). */
    fun wordAt(pos: Offset): Pair<String, Int>? {
        val hit = captionHit ?: return null
        val off = hit.layout.getOffsetForPosition(pos - hit.origin)
        val idx = hit.wordRanges.firstOrNull { off in it.first }?.second
            ?: hit.wordRanges.firstOrNull { off - 1 in it.first }?.second
            ?: hit.wordRanges.minByOrNull { r -> minOf(kotlin.math.abs(r.first.first - off), kotlin.math.abs(r.first.last - off)) }?.second
            ?: return null
        return hit.lineId to idx
    }

    // ================================================================== public API

    fun draw(
        scope: DrawScope,
        measurer: TextMeasurer,
        project: Project,
        outputMs: Long,
        sourceMs: Long,
        showSafeZones: Boolean = false,
        selectedLayerId: String? = null,
        selectedCaption: Boolean = false,
    ) {
        layerBounds.clear(); captionBounds = null; captionHit = null
        if (project.bgRemoval != null) BgRemovalDraw.draw(scope, project, sourceMs, outputMs)   // new background behind the person
        if (project.bRolls.isNotEmpty()) BRollFrames.draw(scope, project, outputMs)   // cutaway under the text
        CutFrames.draw(scope, project, outputMs)   // smooth cut: outgoing frame fades over the new clip
        if (project.captionsEnabled) activeCaption(project, sourceMs)?.let {
            drawCaption(scope, measurer, project.styleOf(it), it, sourceMs, selectedCaption)
        }
        for (layer in project.textLayers) {
            if (outputMs < layer.startMs || outputMs >= layer.endMs) continue
            drawLayer(scope, measurer, layer, outputMs, layer.id == selectedLayerId)
        }
        if (showSafeZones) drawSafeZones(scope, measurer)
    }

    /** Changes only when the picture changes; the exporter re-uses the previous frame's overlay otherwise. */
    fun stateKey(project: Project, outputMs: Long, sourceMs: Long): String {
        val sb = StringBuilder()
        BRollFrames.active(project, outputMs)?.let { (b, i) -> sb.append('#').append(b.id).append(i) }
        CutFrames.stateKey(project, outputMs)?.let { sb.append(it) }
        BgRemovalDraw.frameIndex(project, sourceMs)?.let { sb.append('~').append(project.bgRemoval!!.mode).append(it).append('z').append((il.reelcut.app.engine.ExportMath.zoom(project, outputMs) * 100).toInt()) }
        if (project.captionsEnabled) activeCaption(project, sourceMs)?.let { c ->
            val st = project.styleOf(c)
            sb.append(c.id).append(':').append(c.words.indexOfLast { sourceMs >= it.startMs })
            val start = chunkStart(c, st, sourceMs)
            if (st.popIn && sourceMs - start < 260) sb.append('@').append(sourceMs / 16)
        }
        for (l in project.textLayers) {
            if (outputMs < l.startMs || outputMs >= l.endMs) continue
            sb.append('|').append(l.id)
            val animating = (l.animIn != AnimIn.NONE && outputMs - l.startMs < animInDuration(l)) ||
                (l.animOut != AnimOut.NONE && l.endMs - outputMs < ANIM_MS)
            if (animating) sb.append('@').append(outputMs / 16)
        }
        return sb.toString()
    }

    fun activeCaption(project: Project, sourceMs: Long): CaptionLine? =
        project.captions.firstOrNull { sourceMs >= it.startMs && sourceMs < it.endMs }

    // ================================================================== captions

    private data class Shown(val text: String, val activeRange: IntRange?, val startMs: Long, val firstWord: Int = 0, val words: List<String> = emptyList())

    /** Which words are on screen: the whole line, or N words at a time following speech (HEADLINE style). */
    private fun shownText(line: CaptionLine, st: CaptionStyle, sourceMs: Long): Shown {
        val words = line.words.ifEmpty { listOf(CaptionWord(line.text, line.startMs, line.endMs)) }
        val active = words.indexOfLast { sourceMs >= it.startMs }
        if (st.wordsPerChunk > 0) {
            val chunk = max(0, active) / st.wordsPerChunk
            val part = words.drop(chunk * st.wordsPerChunk).take(st.wordsPerChunk)
            val text = part.joinToString(" ") { it.text }
            val rel = active - chunk * st.wordsPerChunk
            val first = if (line.words.isEmpty()) -1 else chunk * st.wordsPerChunk
            return Shown(text, if (rel in part.indices) rangeOf(part.map { it.text }, text, rel) else null, part.first().startMs, first, part.map { it.text })
        }
        return Shown(line.text, if (active >= 0 && line.words.isNotEmpty()) rangeOf(line.words.map { it.text }, line.text, active) else null, line.startMs,
            if (line.words.isEmpty()) -1 else 0, line.words.map { it.text })
    }

    private fun chunkStart(line: CaptionLine, st: CaptionStyle, sourceMs: Long): Long = shownText(line, st, sourceMs).startMs

    /** The key word of what is on screen: the longest word that is not a common short word. */
    private fun keywordRange(shown: Shown): IntRange? {
        if (shown.words.isEmpty()) return null
        var best = -1; var score = 0
        shown.words.forEachIndexed { i, w ->
            val core = w.filter { it.isLetterOrDigit() }
            if (core.isEmpty() || core in STOP_WORDS) return@forEachIndexed
            val sc = core.length * 10 + (if (core.any { it.isDigit() }) 15 else 0) + i
            if (core.length >= 3 && sc > score) { score = sc; best = i }
        }
        return if (best < 0) null else rangeOf(shown.words, shown.text, best)
    }

    private fun rangeOf(words: List<String>, text: String, idx: Int): IntRange? {
        var from = 0
        for (i in words.indices) {
            val at = text.indexOf(words[i], from)
            if (at < 0) return null
            if (i == idx) return at until at + words[i].length
            from = at + words[i].length
        }
        return null
    }

    private fun direction(text: String, mode: TextDirectionMode = TextDirectionMode.AUTO) = when (mode) {
        TextDirectionMode.RTL -> TextDirection.Rtl
        TextDirectionMode.LTR -> TextDirection.Ltr
        TextDirectionMode.AUTO -> if (HEBREW.containsMatchIn(text)) TextDirection.Rtl else TextDirection.Ltr
    }

    private fun DrawScope.sp(px: Float): TextUnit = (px / density / fontScale).sp

    private fun drawCaption(scope: DrawScope, measurer: TextMeasurer, st: CaptionStyle, line: CaptionLine, sourceMs: Long, selected: Boolean) = with(scope) {
        val w = size.width; val h = size.height
        val shown = shownText(line, st, sourceMs)
        if (shown.text.isBlank()) return@with
        val sizePx = st.sizeFraction * h
        val textColor = Color(st.textColor).copy(alpha = st.textOpacity)
        val highlight = Color(st.highlightColor)
        val hlRange = if (st.highlightKeyword) keywordRange(shown) else if (st.highlightActiveWord) shown.activeRange else null
        val hlScale = if (st.highlightKeyword) st.keywordScale else 1.18f

        val fill = buildAnnotatedString {
            append(shown.text)
            if (hlRange != null) when (st.highlightMode) {
                HighlightMode.COLOR -> addStyle(SpanStyle(color = highlight), hlRange.first, hlRange.last + 1)
                HighlightMode.SCALE -> addStyle(SpanStyle(color = highlight, fontSize = hlScale.em), hlRange.first, hlRange.last + 1)
                HighlightMode.BOX -> {}
            }
        }
        val strokeText = buildAnnotatedString {
            append(shown.text)
            if (hlRange != null && st.highlightMode == HighlightMode.SCALE) addStyle(SpanStyle(fontSize = hlScale.em), hlRange.first, hlRange.last + 1)
        }
        val shadow = when {
            st.shadow <= 0.01f -> null
            st.dropShadow -> Shadow(Color.Black.copy(alpha = 0.42f * st.shadow), Offset(sizePx * 0.035f, sizePx * 0.06f), sizePx * 0.12f)
            else -> Shadow(Color.Black.copy(alpha = 0.85f * st.shadow), Offset(0f, sizePx * 0.04f), sizePx * 0.16f)
        }
        val align = when (st.align) { CaptionAlign.START -> TextAlign.Start; CaptionAlign.CENTER -> TextAlign.Center; CaptionAlign.END -> TextAlign.End }
        val style = TextStyle(
            fontFamily = AppFonts.family(st.fontId), fontWeight = AppFonts.weight(st.fontId), fontSize = sp(sizePx),
            color = textColor, textAlign = align, textDirection = direction(shown.text),
            lineHeight = 1.12.em, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
        )
        val maxW = (w * (CaptionStyle.SAFE_RIGHT - CaptionStyle.SAFE_LEFT)).toInt()
        val layout = measurer.measure(fill, style, constraints = Constraints(maxWidth = maxW))
        val lw = layout.size.width.toFloat(); val lh = layout.size.height.toFloat()
        val cx = (line.posX ?: st.centerX()) * w; val cy = (line.posY ?: st.centerY()) * h
        val pop = if (st.popIn) backOut(((sourceMs - shown.startMs) / 240f).coerceIn(0f, 1f)) else 1f
        captionBounds = Rect(cx - lw / 2 - sizePx * 0.3f, cy - lh / 2 - sizePx * 0.3f, cx + lw / 2 + sizePx * 0.3f, cy + lh / 2 + sizePx * 0.3f)
        captionHit = CaptionHit(line.id, layout, Offset(cx - lw / 2, cy - lh / 2),
            if (shown.firstWord < 0) listOf(0..shown.text.length to -1)
            else shown.words.indices.mapNotNull { k -> rangeOf(shown.words, shown.text, k)?.let { it to shown.firstWord + k } })

        rotate(st.tiltDeg, Offset(cx, cy)) {
            scale(pop, pop, Offset(cx, cy)) {
                translate(cx - lw / 2, cy - lh / 2) {
                    if (st.showBackground) {
                        lineBackgrounds(layout, Color(st.backgroundColor).copy(alpha = st.backgroundOpacity), sizePx * 0.32f, sizePx * 0.28f)
                    }
                    if (hlRange != null && st.highlightMode == HighlightMode.BOX) {
                        val b = layout.getPathForRange(hlRange.first, hlRange.last + 1).getBounds()
                        val p = sizePx * 0.14f
                        drawRoundRect(highlight, Offset(b.left - p, b.top - p * 0.4f), Size(b.width + 2 * p, b.height + p * 0.8f), CornerRadius(sizePx * 0.18f))
                    }
                    if (st.strokeWidth > 0f) {
                        val strokeLayout = measurer.measure(strokeText, style.copy(color = Color(st.strokeColor), shadow = shadow), constraints = Constraints(maxWidth = maxW))
                        drawText(strokeLayout, drawStyle = Stroke(width = st.strokeWidth * sizePx, join = StrokeJoin.Round, cap = StrokeCap.Round))
                        drawText(layout)
                    } else {
                        drawText(layout, shadow = shadow)
                    }
                }
            }
        }
        if (selected) captionBounds?.let { drawRect(Color.White, it.topLeft, it.size, style = Stroke(h / 400f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 9f)))) }
    }

    private fun DrawScope.lineBackgrounds(layout: TextLayoutResult, color: Color, padX: Float, radius: Float) {
        for (i in 0 until layout.lineCount) {
            val l = layout.getLineLeft(i); val r = layout.getLineRight(i)
            if (r - l < 1f) continue
            val t = layout.getLineTop(i); val b = layout.getLineBottom(i)
            drawRoundRect(color, Offset(min(l, r) - padX, t - padX * 0.35f), Size(kotlin.math.abs(r - l) + 2 * padX, b - t + padX * 0.7f), CornerRadius(radius))
        }
    }

    // ================================================================== text layers

    private fun animInDuration(l: TextLayer) = if (l.animIn == AnimIn.TYPEWRITER) min(1500L, 45L * l.text.length + 100) else ANIM_MS

    private fun drawLayer(scope: DrawScope, measurer: TextMeasurer, l: TextLayer, outputMs: Long, selected: Boolean) = with(scope) {
        if (l.text.isBlank()) return@with
        val w = size.width; val h = size.height
        val sinceStart = outputMs - l.startMs
        val untilEnd = l.endMs - outputMs
        var alpha = 1f; var scale = l.scale; var dy = 0f
        var visible = l.text
        if (l.animIn != AnimIn.NONE && sinceStart < animInDuration(l)) {
            val p = sinceStart.toFloat() / animInDuration(l)
            when (l.animIn) {
                AnimIn.FADE -> alpha *= p
                AnimIn.POP -> { scale *= backOut(p); alpha *= min(1f, p * 3) }
                AnimIn.SLIDE_UP -> { dy += (1 - easeOut(p)) * h * 0.05f; alpha *= p }
                AnimIn.TYPEWRITER -> visible = l.text.substring(0, (l.text.length * p).toInt().coerceIn(1, l.text.length))
                AnimIn.NONE -> {}
            }
        }
        if (l.animOut != AnimOut.NONE && untilEnd < ANIM_MS) {
            val p = 1f - untilEnd.toFloat() / ANIM_MS
            when (l.animOut) {
                AnimOut.FADE -> alpha *= 1 - p
                AnimOut.POP -> { scale *= 1 - easeIn(p); alpha *= 1 - p }
                AnimOut.SLIDE_DOWN -> { dy += easeIn(p) * h * 0.05f; alpha *= 1 - p }
                AnimOut.NONE -> {}
            }
        }
        if (alpha <= 0.01f || scale <= 0.01f) return@with

        val sizePx = l.sizeFraction * h
        val dir = direction(l.text, l.direction)
        val shadow = if (l.shadow) Shadow(Color.Black.copy(alpha = 0.67f), Offset(0f, sizePx * 0.05f), sizePx * 0.12f) else null
        val style = TextStyle(
            fontFamily = AppFonts.family(l.fontId), fontWeight = AppFonts.weight(l.fontId), fontSize = sp(sizePx),
            color = Color(l.color), textAlign = TextAlign.Center, textDirection = dir, lineHeight = 1.1.em,
        )
        val hasIcon = l.icon != TextIcon.NONE
        val iconSize = sizePx * 1.05f
        val gap = if (hasIcon) sizePx * 0.32f else 0f
        val maxW = (w * 0.86f / l.scale.coerceAtLeast(0.2f) - (if (hasIcon) iconSize + gap else 0f)).toInt().coerceAtLeast(10)
        val full = measurer.measure(AnnotatedString(l.text), style, constraints = Constraints(maxWidth = maxW))
        val layout = if (visible.length == l.text.length) full
        else measurer.measure(AnnotatedString(visible), style, constraints = Constraints.fixedWidth(full.size.width))
        val tw = full.size.width.toFloat(); val th = full.size.height.toFloat()
        val contentW = tw + (if (hasIcon) gap + iconSize else 0f)
        val cx = l.x * w; val cy = l.y * h + dy
        val pad = sizePx * 0.3f
        layerBounds[l.id] = Rect(cx - contentW / 2 * scale - pad, cy - th / 2 * scale - pad, cx + contentW / 2 * scale + pad, cy + th / 2 * scale + pad)

        drawIntoCanvas { c -> c.saveLayer(Rect(0f, 0f, w, h), Paint().apply { this.alpha = alpha }) }
        rotate(l.rotationDeg, Offset(cx, cy)) {
            scale(scale, scale, Offset(cx, cy)) {
                val left = cx - contentW / 2
                // Icon goes at the END of the text: left side for Hebrew, right side for English.
                val textLeft = if (hasIcon && dir == TextDirection.Rtl) left + iconSize + gap else left
                val iconLeft = if (dir == TextDirection.Rtl) left else left + tw + gap
                val top = cy - th / 2
                when (l.background) {
                    TextBackground.NONE -> {}
                    TextBackground.BOX -> drawRoundRect(Color(l.backgroundColor), Offset(left - pad, top - pad * 0.5f), Size(contentW + 2 * pad, th + pad), CornerRadius(sizePx * 0.08f))
                    TextBackground.ROUNDED -> if (hasIcon || full.lineCount == 1) {
                        drawRoundRect(Color(l.backgroundColor), Offset(left - pad * 1.4f, top - pad * 0.6f), Size(contentW + 2.8f * pad, th + 1.2f * pad), CornerRadius((th + 1.2f * pad) / 2))
                    } else translate(textLeft, top) { lineBackgrounds(full, Color(l.backgroundColor), pad, sizePx * 0.35f) }
                }
                translate(textLeft, top) {
                    if (l.outline) {
                        val sl = measurer.measure(AnnotatedString(visible), style.copy(color = Color(l.outlineColor)), constraints = Constraints.fixedWidth(full.size.width))
                        drawText(sl, drawStyle = Stroke(sizePx * 0.14f, join = StrokeJoin.Round))
                    }
                    drawText(layout, shadow = shadow)
                }
                if (hasIcon) icons[l.icon]?.let { path ->
                    translate(iconLeft, cy - iconSize / 2) {
                        scale(iconSize / 24f, iconSize / 24f, Offset.Zero) {
                            drawPath(path, Color(l.iconColor), style = Stroke(2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }
                }
                if (selected) drawRect(Color.White, Offset(left - pad, top - pad), Size(contentW + 2 * pad, th + 2 * pad),
                    style = Stroke(h / 400f / scale, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))))
            }
        }
        drawIntoCanvas { it.restore() }
    }

    // ================================================================== safe zones (preview only)

    private fun drawSafeZones(scope: DrawScope, measurer: TextMeasurer) = with(scope) {
        val w = size.width; val h = size.height
        val fill = Color(0x33FF3B5C)
        val zones = listOf(
            Rect(0f, 0f, w, h * 0.09f) to "סרגל עליון",
            Rect(w * 0.83f, h * 0.38f, w, h * 0.86f) to "",
            Rect(0f, h * 0.80f, w * 0.83f, h) to "שם משתמש וכיתוב",
        )
        val labelStyle = TextStyle(fontFamily = AppFonts.family("heebo_700"), fontWeight = FontWeightBold, fontSize = sp(h * 0.018f), color = Color(0xCCFFFFFF), textDirection = TextDirection.Rtl)
        for ((r, label) in zones) {
            drawRect(fill, r.topLeft, r.size)
            if (label.isNotEmpty()) {
                val t = measurer.measure(AnnotatedString(label), labelStyle)
                if (t.size.width < r.width) drawText(t, topLeft = Offset(r.center.x - t.size.width / 2, r.center.y - t.size.height / 2))
            }
        }
        drawRect(Color(0x99FFFFFF), Offset(w * CaptionStyle.SAFE_LEFT, h * 0.09f), Size(w * (0.83f - CaptionStyle.SAFE_LEFT), h * 0.71f),
            style = Stroke(h / 700f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))))
    }

    private val FontWeightBold = androidx.compose.ui.text.font.FontWeight.Bold

    // ================================================================== easing

    private fun easeOut(t: Float) = 1 - (1 - t) * (1 - t) * (1 - t)
    private fun easeIn(t: Float) = t * t * t
    private fun backOut(t: Float): Float { val c1 = 1.70158f; val c3 = c1 + 1; val x = t - 1; return 1 + c3 * x * x * x + c1 * x * x }
}

private val STOP_WORDS = setOf(
    "אני", "את", "אתה", "אתם", "אתן", "של", "שלי", "שלך", "שלנו", "שלכם", "זה", "זאת", "הזה", "הזאת", "על", "עם", "לא", "כן",
    "גם", "הוא", "היא", "הם", "הן", "אנחנו", "אז", "כי", "מה", "יש", "אין", "כל", "לכם", "לכן", "לי", "לך", "לו", "לה", "אם", "או",
    "רק", "עוד", "כמו", "מאוד", "ממש", "פשוט", "בעצם", "כאילו", "אבל", "וגם", "אותו", "אותה", "אותם", "היה", "היתה", "להיות", "שזה",
    "the", "and", "you", "for", "with", "this", "that",
)

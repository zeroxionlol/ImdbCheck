package app.imdbcheck.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.imdbcheck.Episode
import app.imdbcheck.formatRating
import kotlin.math.ceil
import kotlin.math.floor

/** Beschriftet und misst dabei jeden Text nur einmal je Zeichnen (viele Folgen haben dieselbe Wertung). */
private class Labels(private val tm: TextMeasurer) {
    private val measured = HashMap<Pair<String, TextStyle>, TextLayoutResult>()

    fun draw(scope: DrawScope, text: String, center: Offset, style: TextStyle, color: Color) {
        val l = measured.getOrPut(text to style) { tm.measure(text, style) }
        scope.drawText(l, color, Offset(center.x - l.size.width / 2f, center.y - l.size.height / 2f))
    }
}

fun seasonAverage(eps: List<Episode>): Double? {
    val r = eps.mapNotNull { it.rating }
    return if (r.isEmpty()) null else r.average()
}

private val CELL_W = 44.dp
private val CELL_H = 32.dp
private val GAP = 3.dp
private val AVG_GAP = 8.dp
private val HEAD_H = 26.dp

/**
 * Aufteilung der Heatmap. Senkrecht: Spalten = Staffeln, Zeilen = Folgen (+ Ø-Zeile).
 * Waagerecht: Zeilen = Staffeln, Spalten = Folgen (+ Ø-Spalte).
 */
private class HeatGrid(episodes: List<Episode>, val horizontal: Boolean) {
    private val byKey = episodes.associateBy { it.season to it.number }
    private val maxEp = episodes.maxOfOrNull { it.number } ?: 0
    private val bySeason = episodes.groupBy { it.season }.toSortedMap()
    val seasons = bySeason.keys.toList()
    val averages = bySeason.values.map(::seasonAverage)
    val cols = if (horizontal) maxEp else seasons.size
    val rows = if (horizontal) seasons.size else maxEp
    val labelW = if (horizontal) 40.dp else 38.dp
    val width = labelW + (CELL_W + GAP) * (cols + if (horizontal) 1 else 0) + if (horizontal) AVG_GAP else 0.dp
    val height = HEAD_H + (CELL_H + GAP) * (rows + if (horizontal) 0 else 1) + if (horizontal) 0.dp else AVG_GAP

    /** Folge an Zeile/Spalte (beides 0-basiert) */
    fun at(row: Int, col: Int): Episode? =
        if (horizontal) seasons.getOrNull(row)?.let { byKey[it to col + 1] }
        else seasons.getOrNull(col)?.let { byKey[it to row + 1] }

    fun rowOf(e: Episode) = if (horizontal) seasons.indexOf(e.season) else e.number - 1
    fun colOf(e: Episode) = if (horizontal) e.number - 1 else seasons.indexOf(e.season)
}

/** Heatmap wie bei seriesgraph, zusätzlich mit dem Durchschnitt je Staffel (Ø). */
@Composable
fun Heatmap(episodes: List<Episode>, selected: Episode?, horizontal: Boolean, onSelect: (Episode) -> Unit) {
    val grid = remember(episodes, horizontal) { HeatGrid(episodes, horizontal) }

    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Box(
            Modifier
                .size(grid.width, grid.height)
                .pointerInput(grid) {
                    detectTapGestures { p ->
                        val col = floor((p.x - grid.labelW.toPx()) / (CELL_W + GAP).toPx()).toInt()
                        val row = floor((p.y - HEAD_H.toPx()) / (CELL_H + GAP).toPx()).toInt()
                        if (col in 0 until grid.cols && row in 0 until grid.rows) grid.at(row, col)?.let(onSelect)
                    }
                }
        ) {
            HeatCells(grid)
            // Auswahl liegt darüber, damit beim Tippen nicht alle Zellen neu gezeichnet werden
            if (selected != null) Canvas(Modifier.fillMaxSize()) {
                val x = grid.labelW.toPx() + grid.colOf(selected) * (CELL_W + GAP).toPx()
                val y = HEAD_H.toPx() + grid.rowOf(selected) * (CELL_H + GAP).toPx()
                drawRoundRect(
                    Color.White, Offset(x, y), Size(CELL_W.toPx(), CELL_H.toPx()), CornerRadius(6.dp.toPx()),
                    style = Stroke(2.5f * density),
                )
            }
        }
    }
}

@Composable
private fun HeatCells(grid: HeatGrid) {
    val tm = rememberTextMeasurer()
    Canvas(Modifier.fillMaxSize().graphicsLayer()) { // eigene Ebene: bleibt beim Tippen und Scrollen unverändert
        val cw = CELL_W.toPx(); val ch = CELL_H.toPx(); val g = GAP.toPx()
        val lw = grid.labelW.toPx(); val hh = HEAD_H.toPx()
        val labels = Labels(tm)
        val headStyle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        val avgHead = headStyle.copy(fontSize = 14.sp)
        val cellStyle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold)
        val r = CornerRadius(6.dp.toPx())
        val avgStroke = Stroke(1.5f * density)

        fun cell(x: Float, y: Float, rating: Double?, avg: Boolean) {
            drawRoundRect(Cine.rating(rating), Offset(x, y), Size(cw, ch), r)
            if (avg) drawRoundRect(Cine.Gold, Offset(x, y), Size(cw, ch), r, style = avgStroke)
            labels.draw(this, formatRating(rating), Offset(x + cw / 2, y + ch / 2), cellStyle, Cine.onRating(rating))
        }

        // Kopfzeile
        for (c in 0 until grid.cols) {
            val label = if (grid.horizontal) "E${c + 1}" else "S${grid.seasons[c]}"
            labels.draw(this, label, Offset(lw + c * (cw + g) + cw / 2, hh / 2), headStyle, Cine.TextDim)
        }
        // Beschriftung links
        for (rr in 0 until grid.rows) {
            val label = if (grid.horizontal) "S${grid.seasons[rr]}" else "E${rr + 1}"
            labels.draw(this, label, Offset(lw / 2, hh + rr * (ch + g) + ch / 2), headStyle, Cine.TextDim)
        }
        // Zellen
        for (rr in 0 until grid.rows) for (c in 0 until grid.cols) {
            val ep = grid.at(rr, c) ?: continue
            cell(lw + c * (cw + g), hh + rr * (ch + g), ep.rating, avg = false)
        }
        // Durchschnitt
        if (grid.horizontal) {
            val x = lw + grid.cols * (cw + g) + AVG_GAP.toPx()
            labels.draw(this, "Ø", Offset(x + cw / 2, hh / 2), avgHead, Cine.Gold)
            grid.averages.forEachIndexed { rr, avg -> cell(x, hh + rr * (ch + g), avg, avg = true) }
        } else {
            val y = hh + grid.rows * (ch + g) + AVG_GAP.toPx()
            labels.draw(this, "Ø", Offset(lw / 2, y + ch / 2), avgHead, Cine.Gold)
            grid.averages.forEachIndexed { c, avg -> cell(lw + c * (cw + g), y, avg, avg = true) }
        }
    }
}

private val AXIS_W = 30.dp
private val STEP = 14.dp
private val CHART_H = 230.dp
private val BOTTOM_H = 24.dp
private val PAD_R = 12.dp
private val PAD_T = 10.dp

/** Eine Staffel im Verlauf: Lage auf der x-Achse, bewertete Folgen und Trendlinie (lineare Regression). */
private class SeasonLine(val season: Int, val color: Color, val first: Float, val last: Float, val x: FloatArray, val y: DoubleArray) {
    val trend: Pair<Double, Double>? = if (x.size < 2) null else {
        val mx = x.average(); val my = y.average()
        val den = x.sumOf { (it - mx) * (it - mx) }
        val slope = if (den == 0.0) 0.0 else x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / den
        my + slope * (x.first() - mx) to my + slope * (x.last() - mx)
    }
}

/** Vorab berechnete Werte des Verlaufs; x in Schritten, mit einer Lücke zwischen den Staffeln. */
private class GraphData(val episodes: List<Episode>) {
    val x = FloatArray(episodes.size)
    val slots: Float
    val lines: List<SeasonLine>
    val yMin = episodes.mapNotNull { it.rating }.minOrNull()?.let { floor((floor(it) - 0.5).coerceIn(0.0, 9.0)) } ?: 0.0
    val yMax = 10.0

    init {
        var idx = 0f
        episodes.forEachIndexed { i, e ->
            if (i > 0 && e.season != episodes[i - 1].season) idx += 1f
            x[i] = idx + 0.5f
            idx += 1f
        }
        slots = maxOf(idx, 1f)
        lines = episodes.indices.groupBy { episodes[it].season }.toSortedMap().entries.mapIndexed { n, (season, all) ->
            val rated = all.filter { episodes[it].rating != null }
            SeasonLine(
                season, Cine.seasons[n % Cine.seasons.size], x[all.first()], x[all.last()],
                FloatArray(rated.size) { x[rated[it]] }, DoubleArray(rated.size) { episodes[rated[it]].rating!! },
            )
        }
    }

    fun DrawScope.xOf(slot: Float) = AXIS_W.toPx() + (size.width - AXIS_W.toPx() - PAD_R.toPx()) / slots * slot
    fun DrawScope.yOf(r: Double) =
        PAD_T.toPx() + ((yMax - r) / (yMax - yMin)).toFloat() * (CHART_H.toPx() - PAD_T.toPx())
}

/** Verlauf aller Episoden: Punkte je Staffel + Trendlinie je Staffel. */
@Composable
fun EpisodeGraph(episodes: List<Episode>, selected: Episode?, onSelect: (Episode) -> Unit) {
    val data = remember(episodes) { GraphData(episodes) }
    if (data.lines.all { it.x.isEmpty() }) return

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val needed = AXIS_W + STEP * (episodes.size + data.lines.size) + PAD_R
        val width: Dp = maxOf(needed, maxWidth)

        Box(Modifier.horizontalScroll(rememberScrollState())) {
            Box(
                Modifier
                    .size(width, CHART_H + BOTTOM_H)
                    .pointerInput(data) {
                        detectTapGestures { p ->
                            val dx = (size.width - AXIS_W.toPx() - PAD_R.toPx()) / data.slots
                            var best = -1; var bestD = Float.MAX_VALUE
                            episodes.forEachIndexed { i, e ->
                                if (e.rating == null) return@forEachIndexed
                                val dist = kotlin.math.abs(AXIS_W.toPx() + dx * data.x[i] - p.x)
                                if (dist < bestD) { bestD = dist; best = i }
                            }
                            if (best >= 0 && bestD < dx * 2 + 20) onSelect(episodes[best])
                        }
                    }
            ) {
                GraphLines(data)
                val sel = selected?.let { s -> episodes.indexOfFirst { it.id == s.id && it.season == s.season && it.number == s.number } } ?: -1
                if (sel >= 0) Canvas(Modifier.fillMaxSize()) {
                    val rating = episodes[sel].rating ?: return@Canvas
                    val c = with(data) { Offset(xOf(x[sel]), yOf(rating)) }
                    drawCircle(Color.White, 7.dp.toPx(), c, style = Stroke(2f * density))
                }
            }
        }
    }
}

@Composable
private fun GraphLines(data: GraphData) {
    val tm = rememberTextMeasurer()
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        with(data) {
            val labels = Labels(tm)
            val label = TextStyle(fontSize = 11.sp)
            val seasonLabel = label.copy(fontWeight = FontWeight.Bold)
            val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))

            // Gitter
            var v = ceil(yMin)
            while (v <= yMax) {
                val y = yOf(v)
                drawLine(Cine.Line.copy(alpha = 0.6f), Offset(AXIS_W.toPx(), y), Offset(size.width - PAD_R.toPx(), y), 1f)
                labels.draw(this@Canvas, v.toInt().toString(), Offset(AXIS_W.toPx() / 2, y), label, Cine.TextDim)
                v += 1.0
            }

            lines.forEach { l ->
                val pts = List(l.x.size) { Offset(xOf(l.x[it]), yOf(l.y[it])) }
                // Verbindungslinie
                val soft = l.color.copy(alpha = 0.45f)
                for (k in 1 until pts.size) drawLine(soft, pts[k - 1], pts[k], 1.5f * density)
                l.trend?.let { (from, to) ->
                    drawLine(
                        l.color,
                        Offset(pts.first().x, yOf(from.coerceIn(yMin, yMax))),
                        Offset(pts.last().x, yOf(to.coerceIn(yMin, yMax))),
                        3f * density, pathEffect = dash,
                    )
                }
                pts.forEach { drawCircle(l.color, 4.dp.toPx(), it) }
                labels.draw(
                    this@Canvas, "S${l.season}",
                    Offset((xOf(l.first) + xOf(l.last)) / 2, (CHART_H + BOTTOM_H / 2).toPx()), seasonLabel, l.color,
                )
            }
        }
    }
}

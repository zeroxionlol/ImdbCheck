package app.imdbcheck.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.imdbcheck.Kinds
import app.imdbcheck.Repo
import app.imdbcheck.StreamOffer
import app.imdbcheck.formatRating
import app.imdbcheck.posterUrl
import coil.compose.AsyncImage
import coil.request.ImageRequest

private const val LIST_POSTER_PX = 130

@Composable
fun Poster(url: String?, width: Dp, modifier: Modifier = Modifier, title: String = "") {
    val h = width * 1.48f
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .size(width, h)
            .clip(shape)
            .background(Cine.PanelHigh),
        contentAlignment = Alignment.Center,
    ) {
        // Der Buchstabe liegt dahinter und ist zu sehen, bis das Poster da ist (oder falls es keins gibt)
        Text(
            title.take(1).uppercase().ifEmpty { "?" },
            color = Cine.TextDim,
            fontSize = (width.value / 2.6f).sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clearAndSetSemantics {},
        )
        val ctx = LocalContext.current
        val request = remember(url, width) {
            // Alle Listen nutzen dieselbe Bildgröße, so wird jedes Poster nur einmal geladen
            val small = posterUrl(url, LIST_POSTER_PX) ?: return@remember null
            if (width <= 60.dp) {
                ImageRequest.Builder(ctx).data(small).memoryCacheKey(small).build()
            } else {
                val large = posterUrl(url, (width.value * 2.5f).toInt().coerceIn(LIST_POSTER_PX, 600))
                ImageRequest.Builder(ctx).data(large).placeholderMemoryCacheKey(small).build()
            }
        }
        if (request != null) AsyncImage(
            model = request,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(width, h),
        )
    }
}

/** Hintergrund einer Listenzeile; der rechts geöffnete Titel ist golden umrandet. */
fun Modifier.titleCard(selected: Boolean): Modifier {
    val shape = RoundedCornerShape(14.dp)
    return clip(shape)
        .background(if (selected) Cine.PanelHigh else Cine.Panel.copy(alpha = 0.9f))
        .then(if (selected) Modifier.border(1.5.dp, Cine.Gold, shape) else Modifier)
}

/** Gelber Stern + Wertung. */
@Composable
fun StarRating(rating: Double?, big: Boolean = false, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Star, null, tint = Cine.Gold, modifier = Modifier.size(if (big) 30.dp else 18.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            formatRating(rating),
            color = Cine.Text,
            fontWeight = FontWeight.Bold,
            fontSize = if (big) 28.sp else 16.sp,
        )
        if (big && rating != null) Text(" /10", color = Cine.TextDim, fontSize = 15.sp)
    }
}

/** Farbige Wertungs-Kachel (Farbskala wie Heatmap). */
@Composable
fun RatingTile(rating: Double?, modifier: Modifier = Modifier, size: Dp = 46.dp) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(Cine.rating(rating)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            formatRating(rating),
            color = Cine.onRating(rating),
            fontWeight = FontWeight.Bold,
            fontSize = (size.value / 2.9f).sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun KindChip(kind: String, modifier: Modifier = Modifier) {
    val series = Kinds.isSeries(kind)
    val c = if (series) Color(0xFF9EC9FF) else Cine.Gold
    Text(
        Kinds.label(kind),
        color = c,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(c.copy(alpha = 0.14f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/** FSK-Kennzeichen in den offiziellen Farben. „“ = keine Angabe (nur auf der Detailseite gezeigt). */
@Composable
fun FskBadge(fsk: String?, modifier: Modifier = Modifier, big: Boolean = false) {
    if (fsk == null) return
    val (bg, fg) = when (fsk) {
        "0" -> Color.White to Color(0xFF111111)
        "6" -> Color(0xFFFFE500) to Color(0xFF111111)
        "12" -> Color(0xFF00A651) to Color.White
        "16" -> Color(0xFF0095DA) to Color.White
        "18" -> Color(0xFFE2001A) to Color.White
        else -> Cine.PanelHigh to Cine.TextDim
    }
    Text(
        if (fsk.isEmpty()) "FSK ?" else "FSK $fsk",
        color = fg,
        fontSize = if (big) 12.sp else 11.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Kennzeichen, Jahr usw. einer Listenzeile; bricht um, wenn die Spalte schmal ist. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetaRow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) { content() }
}

@Composable
fun MetaText(text: String) {
    Text(
        text, color = Cine.TextDim, style = MaterialTheme.typography.bodySmall,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 1.dp),
    )
}

/** FSK in einer Listenzeile. Zeichnet sich nur neu, wenn sich die Angabe zu diesem Titel ändert. */
@Composable
fun ListFsk(id: String) {
    val fsk by remember(id) { derivedStateOf { Repo.fskOf(id) } }
    FskBadge(fsk)
}

/** Anbieter in einer Listenzeile. Zeichnet sich nur neu, wenn sich die Angebote zu diesem Titel ändern. */
@Composable
fun ListStreams(id: String) {
    val offers by remember(id) { derivedStateOf { Repo.streams[id] } }
    StreamLine(offers)
}

@Composable
private fun ServiceIcon(url: String?, size: Dp) {
    if (url == null) return
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(size).clip(RoundedCornerShape(size / 4)).background(Cine.PanelHigh),
    )
}

/** Eine Zeile für die Listen: Dienste, bei denen der Titel ohne Einzelkauf läuft. */
@Composable
private fun StreamLine(offers: List<StreamOffer>?) {
    if (offers.isNullOrEmpty()) return
    val shown = remember(offers) {
        val watch = offers.filter { it.type != StreamOffer.Type.RENT }.distinctBy { it.name }
        watch.filterNot { it.isChannel }.ifEmpty { watch }
    }
    if (shown.isEmpty()) {
        Text("Nur leihen oder kaufen", color = Cine.TextDim, fontSize = 12.sp, maxLines = 1)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        shown.take(3).forEach { ServiceIcon(it.icon, 18.dp) }
        Text(
            shown.joinToString(", ") { it.name },
            color = Cine.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Alle Anbieter für die Detailseite, nach Abo / kostenlos / leihen gruppiert. null = wird noch geladen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StreamPanel(offers: List<StreamOffer>?, error: String?, onOpen: (String) -> Unit) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("Hier zu sehen", Modifier.weight(1f))
            Text("Deutschland · JustWatch", color = Cine.TextDim, style = MaterialTheme.typography.bodySmall)
        }
        when {
            offers == null && error != null -> Text(error, color = Cine.Red, style = MaterialTheme.typography.bodyMedium)
            offers == null -> Text("Anbieter werden gesucht …", color = Cine.TextDim, style = MaterialTheme.typography.bodyMedium)
            offers.isEmpty() -> Text(
                "Derzeit kein Streaming-Anbieter bekannt.",
                color = Cine.TextDim, style = MaterialTheme.typography.bodyMedium,
            )
            else -> StreamOffer.Type.entries.forEach { type ->
                val group = offers.filter { it.type == type }
                if (group.isEmpty()) return@forEach
                Text(
                    type.label,
                    color = if (type == StreamOffer.Type.RENT) Cine.TextDim else Cine.Gold,
                    style = MaterialTheme.typography.labelLarge,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { o ->
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Cine.PanelHigh)
                                .clickable(enabled = o.url != null) { o.url?.let(onOpen) }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ServiceIcon(o.icon, 26.dp)
                            Text(o.name, color = Cine.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, padding: Dp = 14.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Cine.Panel.copy(alpha = 0.92f))
            .border(1.dp, Cine.Line.copy(alpha = 0.6f), shape)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = Cine.Text, modifier = modifier)
}

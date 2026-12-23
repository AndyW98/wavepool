package app.stillwater.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stillwater.extract.LinkInfo
import app.stillwater.ingest.WebRequests
import app.stillwater.ui.components.formatDuration
import app.stillwater.ui.theme.Sw
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest

/** What is chosen to begin with: the page's likely items that aren't in the library yet. Positions in [entries]. */
internal fun suggestedItems(entries: List<LinkInfo.Entry>, alreadyHave: Set<String>): List<Int> =
    entries.indices.filter { entries[it].suggested && entries[it].url !in alreadyHave }

/** The videos and images found on a page, each to be chosen or left out. [chosen] holds positions in [entries]. */
@Composable
internal fun FoundOnPage(entries: List<LinkInfo.Entry>, alreadyHave: Set<String>, chosen: List<Int>, onChosen: (List<Int>) -> Unit) {
    val picked = remember(chosen) { chosen.toSet() }
    val (images, videos) = remember(entries) { entries.indices.partition { entries[it].media == LinkInfo.MediaType.IMAGE } }
    fun toggle(i: Int) = onChosen(if (i in picked) chosen - i else chosen + i)

    LazyVerticalGrid(
        GridCells.Adaptive(92.dp),
        // The sheet scrolls too, so the list needs a height of its own.
        Modifier.fillMaxWidth().heightIn(max = 340.dp).testTag("found-on-page"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        section("Videos", videos, entries, alreadyHave, picked, onChosen)
        items(videos.size, key = { "v${videos[it]}" }, span = { GridItemSpan(maxLineSpan) }) { n ->
            val i = videos[n]
            VideoRow(entries[i], i in picked, entries[i].url in alreadyHave) { toggle(i) }
        }
        section("Images", images, entries, alreadyHave, picked, onChosen)
        items(images.size, key = { "i${images[it]}" }) { n ->
            val i = images[n]
            ImageCell(entries[i], i in picked, entries[i].url in alreadyHave) { toggle(i) }
        }
    }
}

private fun LazyGridScope.section(
    name: String, members: List<Int>, entries: List<LinkInfo.Entry>, alreadyHave: Set<String>, picked: Set<Int>, onChosen: (List<Int>) -> Unit,
) {
    if (members.isEmpty()) return
    val open = members.filter { entries[it].url !in alreadyHave }
    item(key = name, span = { GridItemSpan(maxLineSpan) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$name · ${members.count { it in picked }} of ${members.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Sw.Text)
            if (open.isNotEmpty()) {
                val all = open.all { it in picked }
                TextButton(onClick = { onChosen(if (all) (picked - members.toSet()).toList() else (picked + open).toList()) }) {
                    Text(if (all) "Choose none" else "Choose all")
                }
            }
        }
    }
}

@Composable
private fun VideoRow(entry: LinkInfo.Entry, picked: Boolean, have: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).toggleable(picked, enabled = !have, role = Role.Checkbox) { onToggle() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(picked, onCheckedChange = null, enabled = !have, modifier = Modifier.padding(8.dp))
        Thumb(entry, Icons.Rounded.Movie, Modifier.width(80.dp).aspectRatio(16f / 9f))
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(entry.title ?: entry.url, style = MaterialTheme.typography.bodyMedium, color = Sw.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val about = if (have) "Already in your library" else formatDuration(entry.durationSec?.let { (it * 1000).toLong() }) ?: fileName(entry.url)
            Text(about, style = MaterialTheme.typography.bodySmall, color = if (have) Sw.Warning else Sw.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The end of an address, to tell apart videos that share the page's title. */
private fun fileName(url: String): String =
    url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/').ifBlank { url }

@Composable
private fun ImageCell(entry: LinkInfo.Entry, picked: Boolean, have: Boolean, onToggle: () -> Unit) {
    Box(
        Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.small)
            .border(2.dp, if (picked) Sw.Accent else Sw.Hairline, MaterialTheme.shapes.small)
            .toggleable(picked, enabled = !have, role = Role.Checkbox) { onToggle() }
            .semantics { contentDescription = (entry.title ?: "Image") + if (have) ", already in your library" else "" },
    ) {
        Thumb(entry, Icons.Rounded.Image, Modifier.fillMaxSize())
        if (have) {
            Text(
                "In library", Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Sw.Sidebar).padding(4.dp),
                style = MaterialTheme.typography.labelSmall, color = Sw.Warning, maxLines = 1,
            )
        }
        if (picked) {
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(CircleShape).background(Sw.AccentDeep), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = Sw.Text)
            }
        }
    }
}

@Composable
private fun Thumb(entry: LinkInfo.Entry, placeholder: ImageVector, modifier: Modifier) {
    val context = LocalContext.current
    Box(modifier.clip(MaterialTheme.shapes.small).background(Sw.CardHigh), contentAlignment = Alignment.Center) {
        // Under the picture, so it stays visible where the site refuses to serve it.
        Icon(placeholder, null, tint = Sw.TextMuted)
        val url = entry.thumbnailUrl ?: return@Box
        val request = remember(url, entry.referer) {
            val referer = WebRequests.refererFor(url, entry.referer)
            ImageRequest.Builder(context).data(url)
                .apply { if (referer != null) httpHeaders(NetworkHeaders.Builder().set("Referer", referer).build()) }
                .build()
        }
        AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

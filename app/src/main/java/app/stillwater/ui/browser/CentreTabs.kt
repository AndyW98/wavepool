package app.stillwater.ui.browser

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import app.stillwater.ui.shell.PanelCorner
import app.stillwater.ui.theme.Sw

@Composable
/** [first]: what the other tab shows, "Files" or, on the chat home (#89), "Chat". */
internal fun CentreTabs(browserSelected: Boolean, first: String = "Files", selectBrowser: (Boolean) -> Unit) {
    PrimaryTabRow(
        selectedTabIndex = if (browserSelected) 1 else 0,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = PanelCorner, topEnd = PanelCorner)),
        containerColor = Sw.Card,
        contentColor = Sw.Accent,
    ) {
        Tab(
            selected = !browserSelected, onClick = { selectBrowser(false) }, text = { Text(first) },
            selectedContentColor = Sw.Accent, unselectedContentColor = Sw.TextMuted,
        )
        Tab(
            selected = browserSelected, onClick = { selectBrowser(true) }, text = { Text("Browser") },
            selectedContentColor = Sw.Accent, unselectedContentColor = Sw.TextMuted,
        )
    }
}

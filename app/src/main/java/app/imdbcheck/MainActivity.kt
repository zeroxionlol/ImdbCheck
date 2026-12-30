package app.imdbcheck

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import app.imdbcheck.ui.Cine
import app.imdbcheck.ui.CineTheme
import app.imdbcheck.ui.DetailScreen
import app.imdbcheck.ui.ListScreen
import app.imdbcheck.ui.SearchScreen
import app.imdbcheck.ui.SearchState
import app.imdbcheck.ui.SettingsScreen
import app.imdbcheck.ui.TopScreen

/** Vorab bekannte Daten, damit die Detailseite sofort etwas zeigt. */
data class Seed(
    val title: String, val poster: String?, val kind: String, val yearText: String?,
    val rating: Double? = null, val votes: Int? = null,
)

sealed interface Screen {
    val key: String

    data class Detail(val id: String, val seed: Seed?) : Screen {
        override val key get() = "detail-$id"
    }

    data object Settings : Screen {
        override val key get() = "settings"
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Die App ist immer dunkel, also immer helle Symbole in Status- und Navigationsleiste
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(dark, dark)
        setContent { CineTheme { AppRoot() } }
    }
}

/** Ab dieser Fensterbreite (aufgeklapptes Fold, Tablet, Querformat) stehen Liste und Details nebeneinander. */
private const val TWO_PANE_MIN_WIDTH = 600

private class Tab(val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("Suche", Icons.Filled.Search),
    Tab("Top 50", Icons.Filled.Star),
    Tab("Meine Liste", Icons.AutoMirrored.Filled.List),
)

@Composable
private fun AppRoot() {
    var tab by rememberSaveable { mutableStateOf(if (Repo.items.isEmpty()) 0 else 2) }
    val stack = remember { mutableStateListOf<Screen>() }
    val search = remember { SearchState() }

    val window = LocalConfiguration.current
    val twoPane = window.screenWidthDp >= TWO_PANE_MIN_WIDTH
    val rail = twoPane && window.screenWidthDp > window.screenHeightDp

    // Merkt sich je Bildschirm die Scrollposition, damit „Zurück“ dort landet, wo man war
    val saved = rememberSaveableStateHolder()
    val back: () -> Unit = { if (stack.isNotEmpty()) saved.removeState(stack.removeAt(stack.lastIndex).key) }
    val open: (Screen) -> Unit = { next ->
        if (stack.lastOrNull()?.key != next.key) {
            // Nebeneinander ersetzt der neue Titel den alten, sonst müsste man sich durch alle zurücktippen
            if (twoPane) while (stack.isNotEmpty()) back()
            stack.add(next)
        }
    }

    BackHandler(enabled = stack.isNotEmpty()) { back() }

    val top = stack.lastOrNull()
    val showTabs = twoPane || top == null
    val bars = WindowInsets.systemBars

    // Beide Bereiche stehen immer an derselben Stelle im Aufbau: Beim Auf- und Zuklappen bleibt alles erhalten
    CompositionLocalProvider(LocalContentColor provides Cine.Text) {
        Column(Modifier.fillMaxSize()) {
            val bottomBar = showTabs && !rail
            Row(
                Modifier.weight(1f).fillMaxWidth()
                    .then(if (bottomBar) Modifier.consumeWindowInsets(bars.only(WindowInsetsSides.Bottom)) else Modifier)
            ) {
                if (rail) SideTabs(tab) { tab = it }
                if (showTabs) {
                    val listWidth = ((window.screenWidthDp - if (rail) 80 else 0) * if (rail) 0.46f else 0.5f).coerceIn(290f, 440f).dp
                    Box(
                        (if (twoPane) Modifier.width(listWidth) else Modifier.weight(1f)).fillMaxHeight()
                            .then(if (rail) Modifier.consumeWindowInsets(bars.only(WindowInsetsSides.Start)) else Modifier)
                            .windowInsetsPadding(
                                bars.only(WindowInsetsSides.Vertical + if (twoPane) WindowInsetsSides.Start else WindowInsetsSides.Horizontal)
                            )
                    ) {
                        val selected = (top as? Screen.Detail)?.id
                        saved.SaveableStateProvider("tab-$tab") {
                            when (tab) {
                                0 -> SearchScreen(search, selected, onOpen = open)
                                1 -> TopScreen(selected, onOpen = open)
                                else -> ListScreen(selected, onOpen = open, onSearch = { tab = 0 })
                            }
                        }
                    }
                }
                if (twoPane) VerticalDivider(color = Cine.Line.copy(alpha = 0.6f))
                if (twoPane || top != null) Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .then(if (twoPane) Modifier.consumeWindowInsets(bars.only(WindowInsetsSides.Start)) else Modifier)
                ) {
                    if (top == null) NothingSelected()
                    else saved.SaveableStateProvider(top.key) {
                        when (top) {
                            is Screen.Detail -> DetailScreen(top.id, top.seed, onBack = back)
                            Screen.Settings -> SettingsScreen(onBack = back)
                        }
                    }
                }
            }
            if (bottomBar) BottomTabs(tab) { tab = it }
        }
    }
}

@Composable
private fun NothingSelected() {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Star, null, tint = Cine.Line, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text("Tippe links auf einen Titel.", color = Cine.TextDim, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun BottomTabs(selected: Int, onSelect: (Int) -> Unit) {
    NavigationBar(containerColor = Cine.Deep.copy(alpha = 0.97f)) {
        TABS.forEachIndexed { i, t ->
            NavigationBarItem(
                selected = selected == i, onClick = { onSelect(i) },
                icon = { Icon(t.icon, null) },
                label = { Text(if (i == 2) "${t.label} (${Repo.ids.size})" else t.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Cine.Night, indicatorColor = Cine.Gold, selectedTextColor = Cine.Gold,
                    unselectedIconColor = Cine.TextDim, unselectedTextColor = Cine.TextDim,
                ),
            )
        }
    }
}

/** Reiter am linken Rand, spart im Querformat Höhe. */
@Composable
private fun SideTabs(selected: Int, onSelect: (Int) -> Unit) {
    NavigationRail(containerColor = Cine.Deep.copy(alpha = 0.97f)) {
        Spacer(Modifier.weight(1f))
        TABS.forEachIndexed { i, t ->
            NavigationRailItem(
                selected = selected == i, onClick = { onSelect(i) },
                icon = { Icon(t.icon, null) }, label = { Text(t.label, maxLines = 1) },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = Cine.Night, indicatorColor = Cine.Gold, selectedTextColor = Cine.Gold,
                    unselectedIconColor = Cine.TextDim, unselectedTextColor = Cine.TextDim,
                ),
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

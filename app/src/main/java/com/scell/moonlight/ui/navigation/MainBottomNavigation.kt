package com.scell.moonlight.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import com.scell.moonlight.ui.components.bounceClick
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.ui.components.MiniPlayer
import com.scell.moonlight.ui.theme.LocalTint

fun NavHostController.navigateToTab(tab: Routes) {
    if (currentDestination?.route == tab.route) return
    navigate(tab.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Pages that fill the screen with no mini-player and no dock (so they need no room reserved at the bottom). */
fun hidesBottomChrome(route: String?): Boolean =
    route == Routes.Settings.route || route == "podcasts" || route == "podcast/{id}" || route == "spotify-import" || route == "moonlight-import"

/**
 * Everything that floats at the bottom: the mini-player (hidden on Now playing, as in the page) above the
 * dock, over a transparent-to-black fade. Written from scratch rather than wrapping Material's NavigationBar.
 */
@Composable
fun BottomChrome(navController: NavHostController, modifier: Modifier = Modifier) {
    val backStack by navController.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    val state = PlayerController.state
    val tint = LocalTint.current
    if (hidesBottomChrome(current)) return      // a full page, like Spotui's settings: no dock

    Column(modifier = modifier.fillMaxWidth()) {
        // A short fade so lists dim out gradually instead of being cut off by the bar.
        Box(
            Modifier.fillMaxWidth().height(16.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, tint.bg.copy(alpha = 1f))))
        )
        // The bar itself is nearly solid, like the page's dock, so list text never shows through the labels.
        Column(Modifier.fillMaxWidth().background(tint.bg.copy(alpha = 1f)).navigationBarsPadding()) {
            val selection = com.scell.moonlight.ui.components.SelectionHost.active
            if (selection != null && current == Routes.Songs.route) {
                // Songs are selected: the action bar takes the mini player's place.
                com.scell.moonlight.ui.components.SelectionBar(selection)
            } else AnimatedVisibility(
                visible = state.currentTrack != null && current != Routes.NowPlaying.route,
                enter = androidx.compose.animation.slideInVertically(tween(260)) { it / 2 } + fadeIn(tween(220)),
                exit = androidx.compose.animation.slideOutVertically(tween(200)) { it / 2 } + fadeOut(tween(160)),
            ) {
                val dragScope = androidx.compose.runtime.rememberCoroutineScope()
                Box(
                    Modifier.draggable(
                        rememberDraggableState { d -> dragScope.launch { NowPlayingSheet.dragBy(d) } },
                        Orientation.Vertical,
                        onDragStopped = { v -> dragScope.launch { NowPlayingSheet.settle(v) } },
                    ),
                ) { MiniPlayer(state = state, onOpen = { NowPlayingSheet.show() }) }
            }

            Row(
                modifier = Modifier.fillMaxWidth().height(64.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Routes.tabs.forEach { tab ->
                    DockItem(tab = tab, selected = current == tab.route, onClick = { navController.navigateToTab(tab) })
                }
            }
        }
    }
}

@Composable
private fun RowScope.DockItem(tab: Routes, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalTint.current
    val base = palette.text
    // Selecting a tab: the colour fades up, the icon lifts with a little spring and an accent pill grows behind it.
    val lift by androidx.compose.animation.core.animateFloatAsState(
        if (selected) 1f else 0f,
        androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 380f), label = "dock-lift",
    )
    val tint by androidx.compose.animation.animateColorAsState(
        if (selected) base else base.copy(alpha = 0.6f), tween(200), label = "dock-tint",
    )
    Column(
        modifier = Modifier
            .weight(1f)
            .bounceClick(role = Role.Tab, scaleTo = 0.9f, onClick = onClick)
            .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            Modifier
                .size(width = 52.dp, height = 30.dp)
                .drawBehind {
                    val w = size.width * lift.coerceIn(0f, 1f)
                    drawRoundRect(
                        palette.accent.copy(alpha = 0.20f * lift.coerceIn(0f, 1f)),
                        topLeft = Offset((size.width - w) / 2f, 0f),
                        size = Size(w, size.height),
                        cornerRadius = CornerRadius(size.height / 2f),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                tab.icon, contentDescription = null, tint = tint,
                modifier = Modifier.size(24.dp).graphicsLayer {
                    val k = 1f + 0.1f * lift
                    scaleX = k; scaleY = k; translationY = -1.5.dp.toPx() * lift
                },
            )
        }
        Text(tab.label, color = tint, fontSize = 10.sp, maxLines = 1)
    }
}

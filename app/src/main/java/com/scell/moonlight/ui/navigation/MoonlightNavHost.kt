package com.scell.moonlight.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import android.content.Context
import android.content.Intent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.screens.DownloadScreen
import com.scell.moonlight.ui.screens.HomeScreen
import com.scell.moonlight.ui.screens.PlaceholderScreen
import com.scell.moonlight.ui.screens.SearchScreen
import com.scell.moonlight.ui.screens.SettingsScreen
import com.scell.moonlight.ui.screens.SongsScreen

private fun isPage(route: String?): Boolean =
    route != null && (route == "settings" || route == "podcasts" || route.startsWith("podcast/") || route == "spotify-import" || route == "moonlight-import")

@Composable
fun MoonlightNavHost(navController: NavHostController, modifier: Modifier = Modifier) {
    NavHost(
        navController = navController,
        startDestination = Routes.Home.route,
        modifier = modifier,
        // Tabs crossfade cleanly with no delay so rapid switching never flickers; pages slide in from the right.
        enterTransition = {
            if (isPage(targetState.destination.route)) slideInHorizontally(tween(240)) { it / 6 } + fadeIn(tween(200))
            else fadeIn(tween(150))
        },
        exitTransition = {
            fadeOut(tween(if (isPage(targetState.destination.route)) 180 else 120))
        },
        popEnterTransition = {
            fadeIn(tween(if (isPage(initialState.destination.route)) 200 else 150))
        },
        popExitTransition = {
            if (isPage(initialState.destination.route)) slideOutHorizontally(tween(220)) { it / 6 } + fadeOut(tween(180))
            else fadeOut(tween(120))
        },
    ) {
        composable(Routes.Home.route) {
            val vm = activityViewModel()
            HomeScreen(
                onOpenList = { name ->
                    vm.selectList(name)
                    navController.navigateToTab(Routes.Songs)
                },
                onOpenSettings = { navController.navigate(Routes.Settings.route) { launchSingleTop = true } },
                onOpenPodcasts = { id -> navController.navigate("podcast/$id") { launchSingleTop = true } },
            )
        }
        composable("moonlight-import") {
            com.scell.moonlight.ui.screens.MoonlightImportScreen(
                onBack = { navController.popBackStack() },
                onOpenDownloads = { navController.navigateToTab(Routes.Download) },
            )
        }
        composable("spotify-import") { com.scell.moonlight.ui.screens.SpotifyImportScreen(onBack = { navController.popBackStack() }) }
        composable("podcasts") {
            com.scell.moonlight.ui.screens.PodcastsScreen(
                onBack = { navController.popBackStack() },
                onOpen = { id -> navController.navigate("podcast/$id") { launchSingleTop = true } },
            )
        }
        composable("podcast/{id}") { entry ->
            com.scell.moonlight.ui.screens.PodcastChannelScreen(entry.arguments?.getString("id") ?: "", onBack = { navController.popBackStack() })
        }
        composable(Routes.Songs.route) { SongsScreen(onBack = { navController.navigateToTab(Routes.Home) }) }
        composable(Routes.Search.route) {
            val vm = activityViewModel()
            SearchScreen(onOpenList = { name ->
                vm.selectList(name)
                navController.navigateToTab(Routes.Songs)
            })
        }
        composable(Routes.Download.route) { DownloadScreen() }
        composable(Routes.Settings.route) { SettingsScreen(
            onBack = { navController.popBackStack() },
            onOpenPodcasts = { navController.navigate("podcasts") { launchSingleTop = true } },
            onOpenSpotify = { navController.navigate("spotify-import") { launchSingleTop = true } },
            onOpenDownloads = { navController.navigate(Routes.Download.route) { launchSingleTop = true } },
        ) }
    }
}


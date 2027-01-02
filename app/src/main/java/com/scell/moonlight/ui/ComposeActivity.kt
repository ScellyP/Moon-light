package com.scell.moonlight.ui

import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.player.PlayerViewModel
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.scell.moonlight.ui.components.Starfield
import com.scell.moonlight.ui.navigation.BottomChrome
import com.scell.moonlight.ui.navigation.LocalBottomChromeHeight
import com.scell.moonlight.ui.navigation.Routes
import com.scell.moonlight.ui.navigation.navigateToTab
import com.scell.moonlight.ui.navigation.MoonlightNavHost
import com.scell.moonlight.ui.theme.rememberTint
import com.scell.moonlight.ui.theme.MoonlightTheme

/**
 * Entry point of the native UI. Edge-to-edge with the navigation bar
 * contrast scrim off, then one Compose tree (theme -> nav host + bottom navigation).
 * Splash: core-splashscreen shows the moon on "ink" until the first library scan has finished (at most 3 s).
 */
class ComposeActivity : ComponentActivity() {
    private val playerVm: PlayerViewModel by viewModels()

    // "Sign in to YouTube" for downloads and online search that YouTube blocks with its bot check (YouTubeSignIn.kt).
    private val youTubeSignIn = com.scell.moonlight.YouTubeSignIn(this) { status, _ -> com.scell.moonlight.player.YtAccount.changed(status) }

    override fun onStart() {
        super.onStart()
        PlayerController.attachMediaButtons()   // notification / lock-screen Next and Previous drive our queue
    }

    override fun onResume() {
        super.onResume()
        playerVm.refresh()                       // also picks up access granted in Settings
        com.scell.moonlight.sync.LanSyncCoordinator.onAppForeground(applicationContext) {
            playerVm.refresh()
        }
    }

    private var downloaderAttached = false

    /** Downloads started from Search keep running through the app's own downloader; finished songs rescan the library. */
    private fun attachDownloader() {
        com.scell.moonlight.player.DownloadWizard.init(this)
        com.scell.moonlight.player.DownloadWizard.onPlaced = { path, folder -> playerVm.playAfterRescan(path, folder) }
        val downloader = com.scell.moonlight.SongDownloader.getInstance(applicationContext)
        val root = java.io.File("/storage/emulated/0/Moonlight")
        downloader.attach(
            library = {
                com.scell.moonlight.SongLibrary(
                    java.io.File("/storage/emulated/0/Novel/Audio"), java.io.File(root, "Songs"), java.io.File(root, "playlists"),
                )
            },
            onStatus = { id, status, message -> com.scell.moonlight.player.DownloadEvents.status(id, status, message) },
            onPage = { fn, args ->
                if (fn == "onPlaylistInfo") com.scell.moonlight.player.PlaylistLink.onInfo(args)
                if (fn == "onSongDownloadProgress") com.scell.moonlight.player.DownloadEvents.progress(args)
                if (fn == "onYtmBulkProgress") {
                    try {
                        val prog = org.json.JSONObject(args.substringAfter(", "))
                        val status = prog.optString("status")
                        if ((status == "done" || status == "cancelled") && prog.optInt("completed") > 0) playerVm.refresh()
                    } catch (e: Exception) { /* a progress line we cannot read changes nothing */ }
                }
            },
        )
        downloader.setBackgroundDownloadsEnabled(com.scell.moonlight.player.AppSettings.backgroundDownloads)
        downloader.consumeSyncStateJson()      // marks the screen ready: answers are delivered live from now on
        downloader.warmUp()
        downloaderAttached = true
    }

    // Android 13+: the playback and download notifications need this permission, asked once at the start.
    private val notificationPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.scell.moonlight.player.ShareIntake.handle(intent)
    }

    override fun onStop() {
        super.onStop()
        com.scell.moonlight.sync.LanSyncCoordinator.onAppBackground()
        val app = applicationContext
        Thread { com.scell.moonlight.player.SettingsBackup.write(app) }.start()      // the copy of settings and channels
    }

    override fun onDestroy() {
        com.scell.moonlight.player.YtAccount.unbind()
        if (downloaderAttached) {
            val downloader = com.scell.moonlight.SongDownloader.getInstance(applicationContext)
            if (downloader.shouldKeepAliveOnDestroy()) downloader.detach()
            else {
                downloader.release()                       // its jobs end here, so the wizard cannot wait for them
                com.scell.moonlight.player.DownloadWizard.leave()
            }
        }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        val launchedAt = SystemClock.elapsedRealtime()
        var sawScan = false
        splash.setKeepOnScreenCondition {
            val elapsed = SystemClock.elapsedRealtime() - launchedAt
            if (playerVm.scanning.value) sawScan = true
            val ready = if (!playerVm.hasAccess.value) elapsed > 300 else sawScan && !playerVm.scanning.value
            !ready && elapsed < 3000
        }
        CrashReporter.install(this)
        val crash = CrashReporter.pending(this)
        if (crash != null) {                      // last run crashed: show why instead of starting the UI
            super.onCreate(savedInstanceState)
            CrashReporter.show(this, crash)
            return
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        com.scell.moonlight.player.SettingsBackup.restoreIfFresh(this)
        com.scell.moonlight.player.AppSettings.init(this)
        com.scell.moonlight.player.PodcastHub.init(this)
        com.scell.moonlight.player.SettingsBackup.restoreChannelsIfFresh(this)
        com.scell.moonlight.player.YtAccount.bind(youTubeSignIn.status(), { youTubeSignIn.start() }, { youTubeSignIn.signOut() })
        com.scell.moonlight.player.AppUpdate.start(this)
        com.scell.moonlight.sync.LanSyncCoordinator.initBackgroundSupport(applicationContext)
        attachDownloader()
        com.scell.moonlight.player.ShareIntake.handle(intent)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)

        setContent {
            val tint = rememberTint(if (com.scell.moonlight.player.AppSettings.coverTint) PlayerController.state.currentTrack?.id else null)
            MoonlightTheme(tint) {
                val navController = rememberNavController()
                val density = LocalDensity.current
                val incoming = com.scell.moonlight.player.MoonlightFile.pending
                androidx.compose.runtime.LaunchedEffect(incoming) {
                    if (incoming != null) navController.navigate("moonlight-import") { launchSingleTop = true }
                }
                val sharedLink = com.scell.moonlight.player.ShareIntake.link
                androidx.compose.runtime.LaunchedEffect(sharedLink) {
                    if (sharedLink != null) {
                        navController.navigate(Routes.Download.route) { launchSingleTop = true }
                        com.scell.moonlight.player.DownloadWizard.pasteText(sharedLink)
                        com.scell.moonlight.player.ShareIntake.link = null
                    }
                }
                var chromeHeight by remember { mutableStateOf(0.dp) }
                var lastBackMs by remember { mutableLongStateOf(0L) }

                // Back: any other tab goes to Home first, then two presses within 2 s leave the app.
                // Dialogs and sheets added in later stages register their own BackHandler; Compose runs the
                // innermost enabled one first, which is the same priority chain window.handleBack walked in JS.
                BackHandler {
                    val route = navController.currentBackStackEntry?.destination?.route
                    if (route != Routes.Home.route) {
                        navController.navigateToTab(Routes.Home)
                    } else {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastBackMs < 2000L) {
                            finish()
                        } else {
                            lastBackMs = now
                            Toast.makeText(this@ComposeActivity, "Press back again to exit", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                // On the full pages the dock is not drawn, so no height is reserved for it (its last size would leave a gap).
                val navEntry by navController.currentBackStackEntryAsState()
                val noChrome = com.scell.moonlight.ui.navigation.hidesBottomChrome(navEntry?.destination?.route)
                CompositionLocalProvider(LocalBottomChromeHeight provides (if (noChrome) 0.dp else chromeHeight)) {
                    Scaffold(containerColor = tint.bg) { _ ->
                        // The bottom bar floats over the content, so content ignores Scaffold padding and
                        // lists use LocalBottomChromeHeight as their bottom padding.
                        Box(Modifier.fillMaxSize().background(tint.bg)) {
                            Starfield()
                            MoonlightNavHost(navController)
                            BottomChrome(
                                navController,
                                Modifier.align(Alignment.BottomCenter).onSizeChanged {
                                    chromeHeight = with(density) { it.height.toDp() }
                                },
                            )
                            com.scell.moonlight.ui.navigation.NowPlayingHost()
                            com.scell.moonlight.ui.components.StartupDialogs()
                        }
                    }
                }
            }
        }
    }
}

package uk.co.aaronburt.rtsp.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.first
import uk.co.aaronburt.rtsp.OpenCameraRequest
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.data.AppContainer
import uk.co.aaronburt.rtsp.ui.cameras.CamerasScreen
import uk.co.aaronburt.rtsp.ui.cameras.CamerasViewModel
import uk.co.aaronburt.rtsp.ui.form.CameraFormScreen
import uk.co.aaronburt.rtsp.ui.form.CameraFormViewModel
import uk.co.aaronburt.rtsp.ui.live.LiveScreen
import uk.co.aaronburt.rtsp.ui.live.LiveViewModel
import uk.co.aaronburt.rtsp.ui.live.PlaceholderPlayerSlot
import uk.co.aaronburt.rtsp.ui.live.PlayerSlot
import uk.co.aaronburt.rtsp.ui.live.LocalPictureInPicture
import uk.co.aaronburt.rtsp.ui.multiview.MultiviewScreen
import uk.co.aaronburt.rtsp.ui.playback.PlaceholderPlaybackVideo
import uk.co.aaronburt.rtsp.ui.playback.PlaybackScreen
import uk.co.aaronburt.rtsp.ui.playback.PlaybackVideoSlot
import uk.co.aaronburt.rtsp.ui.playback.PlaybackViewModel
import uk.co.aaronburt.rtsp.ui.recordings.RecordingsScreen
import uk.co.aaronburt.rtsp.ui.recordings.RecordingsViewModel
import uk.co.aaronburt.rtsp.ui.settings.SettingsScreen
import uk.co.aaronburt.rtsp.ui.theme.DarkVideoArea
import uk.co.aaronburt.rtsp.update.UpdatePrompt

object Routes {
    const val Cameras = "cameras"
    const val Multiview = "multiview"
    const val Recordings = "recordings"
    const val Settings = "settings"
    const val Live = "live/{id}"
    const val Add = "camera/add"
    const val Edit = "camera/{id}/edit"
    const val Playback = "playback/{id}"

    fun live(id: String) = "live/$id"

    fun edit(id: String) = "camera/$id/edit"

    fun playback(id: String) = "playback/$id"
}

private data class TopLevel(val route: String, val label: Int, val icon: Int)

private val topLevel = listOf(
    TopLevel(Routes.Cameras, R.string.nav_cameras, R.drawable.ic_videocam),
    TopLevel(Routes.Multiview, R.string.nav_multiview, R.drawable.ic_grid_view),
    TopLevel(Routes.Recordings, R.string.nav_recordings, R.drawable.ic_video_library),
    TopLevel(Routes.Settings, R.string.nav_settings, R.drawable.ic_settings),
)

private val barRoutes = setOf(Routes.Cameras, Routes.Recordings, Routes.Settings)

/** What to remember as the screen to reopen; [route] is null for the camera list. */
internal data class LastView(val route: String?)

/**
 * The screen to reopen next time for a destination, or null to leave the remembered one alone, as for
 * the camera form or playback, which are reached from a camera and should reopen that camera.
 */
internal fun lastViewOf(route: String?, id: String?): LastView? = when (route) {
    Routes.Live -> id?.let { LastView(Routes.live(it)) }
    Routes.Multiview -> LastView(Routes.Multiview)
    Routes.Cameras, Routes.Recordings, Routes.Settings -> LastView(null)
    else -> null
}

internal fun cameraIdOf(route: String): String? = route.removePrefix("live/").takeIf { route.startsWith("live/") && it.isNotEmpty() }

@Composable
fun RtspApp(
    container: AppContainer,
    modifier: Modifier = Modifier,
    playerSlot: PlayerSlot = PlaceholderPlayerSlot,
    playbackVideo: PlaybackVideoSlot = PlaceholderPlaybackVideo,
    openCamera: OpenCameraRequest? = null,
    onOpenCameraHandled: (OpenCameraRequest) -> Unit = {},
) {
    val navController = rememberNavController()
    val uiPreferences = container.uiPreferences
    // Read before the effect below starts recording the list as the current screen.
    val resumeTarget = remember { uiPreferences.lastView.takeIf { uiPreferences.resumeLastView.value } }
    var resumeHandled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (resumeHandled) return@LaunchedEffect
        resumeHandled = true
        val target = resumeTarget ?: return@LaunchedEffect
        // A widget, shortcut or tile asked for a camera, so that wins.
        if (openCamera != null) return@LaunchedEffect
        navController.currentBackStackEntryFlow.first()
        val cameraId = cameraIdOf(target)
        if (cameraId != null) {
            container.cameraRepository.loaded.first { it }
            if (container.cameraRepository.get(cameraId) == null) return@LaunchedEffect
        } else if (target != Routes.Multiview) {
            return@LaunchedEffect
        }
        navController.navigate(target) {
            popUpTo(Routes.Cameras)
            launchSingleTop = true
        }
    }
    LaunchedEffect(navController) {
        navController.currentBackStackEntryFlow.collect { entry ->
            lastViewOf(entry.destination.route, entry.arguments?.getString("id"))
                ?.let { uiPreferences.setLastView(it.route) }
        }
    }
    LaunchedEffect(openCamera) {
        val request = openCamera ?: return@LaunchedEffect
        // On a cold start (a widget tap with the app closed) this runs before the NavHost inside the
        // Scaffold has set its graph, and navigating then throws. The flow emits once the graph is set.
        navController.currentBackStackEntryFlow.first()
        // Back from the camera returns to the list, whatever was open before.
        navController.navigate(Routes.live(request.cameraId)) {
            popUpTo(Routes.Cameras)
            launchSingleTop = true
        }
        onOpenCameraHandled(request)
    }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination
    val showBar = destination?.route in barRoutes
    val showClock by container.displayPreferences.showClock.collectAsStateWithLifecycle()
    val allowRecording by container.displayPreferences.allowRecording.collectAsStateWithLifecycle()
    val pinchToZoom by container.displayPreferences.pinchToZoom.collectAsStateWithLifecycle()
    val autoPictureInPicture by container.displayPreferences.autoPictureInPicture.collectAsStateWithLifecycle()
    val multiviewMainStream by container.displayPreferences.multiviewMainStream.collectAsStateWithLifecycle()
    val multiviewCameraIds by container.displayPreferences.multiviewCameraIds.collectAsStateWithLifecycle()
    val refreshPreviews by container.displayPreferences.refreshPreviews.collectAsStateWithLifecycle()
    val pipState by LocalPictureInPicture.current.state.collectAsStateWithLifecycle()
    val stampSnapshots by uiPreferences.stampSnapshots.collectAsStateWithLifecycle()
    val subStreamOnMobileData by uiPreferences.subStreamOnMobileData.collectAsStateWithLifecycle()
    val recentlyDeleted by container.undoableDeletes.lastDeleted.collectAsStateWithLifecycle()

    UpdatePrompt()

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = if (pipState.videoOnly) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
        bottomBar = {
            if (showBar) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    topLevel.filter { it.route != Routes.Recordings || allowRecording }.forEach { item ->
                        val selected = destination?.hierarchy?.any { it.route == item.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(item.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = item.route != Routes.Multiview
                                }
                            },
                            icon = {
                                Icon(painter = painterResource(item.icon), contentDescription = null)
                            },
                            label = { Text(stringResource(item.label)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.Cameras,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
        ) {
            composable(Routes.Cameras) {
                CamerasScreen(
                    viewModel = viewModel(factory = CamerasViewModel.factory(container)),
                    refreshPreviews = refreshPreviews,
                    onOpenCamera = { navController.navigate(Routes.live(it)) },
                    onAddCamera = { navController.navigate(Routes.Add) },
                    onEditCamera = { navController.navigate(Routes.edit(it)) },
                    recentlyDeleted = recentlyDeleted,
                    onUndoDelete = container.undoableDeletes::undo,
                    onFinishDelete = container.undoableDeletes::commit,
                )
            }
            composable(Routes.Multiview) {
                // Read when the grid opens; switching network mid-view keeps the streams already playing.
                val onMobileData = remember { container.mobileData.onMobileData() }
                // The grid is all video, so it stays dark in the light theme too.
                DarkVideoArea {
                    MultiviewScreen(
                        viewModel = viewModel(factory = CamerasViewModel.factory(container)),
                        playerSlot = playerSlot,
                        onOpenCamera = { navController.navigate(Routes.live(it)) },
                        onExit = { navController.popBackStack() },
                        showClock = showClock,
                        useMainStream = multiviewMainStream && !(subStreamOnMobileData && onMobileData),
                        casting = container.casting,
                        chosenCameraIds = multiviewCameraIds,
                        onChooseCameras = container.displayPreferences::setMultiviewCameraIds,
                    )
                }
            }
            composable(Routes.Recordings) {
                RecordingsScreen(viewModel = viewModel(factory = RecordingsViewModel.factory(container)))
            }
            composable(Routes.Settings) {
                SettingsScreen(
                    preferences = container.displayPreferences,
                    uiPreferences = container.uiPreferences,
                    streamDefaults = container.streamDefaults,
                    cameraRepository = container.cameraRepository,
                    appLock = container.appLock,
                    recordingFolders = container.recordingFolders,
                    recordingRetention = container.recordingRetention,
                    offlineAlerts = container.offlineAlerts,
                )
            }
            composable(
                route = Routes.Live,
                arguments = listOf(navArgument("id") { type = NavType.StringType }),
            ) {
                LiveScreen(
                    viewModel = viewModel(factory = LiveViewModel.factory(container)),
                    playerSlot = playerSlot,
                    onBack = { navController.popBackStack() },
                    onEdit = { navController.navigate(Routes.edit(it)) },
                    onPlayback = { navController.navigate(Routes.playback(it)) },
                    showClock = showClock,
                    allowRecording = allowRecording,
                    replayStore = container.replayStore,
                    pinchToZoom = pinchToZoom,
                    stampSnapshots = stampSnapshots,
                    onSwitchCamera = { id ->
                        navController.navigate(Routes.live(id)) {
                            popUpTo(Routes.Live) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    zoomPresets = container.zoomPresets,
                    autoPictureInPicture = autoPictureInPicture,
                )
            }
            composable(
                route = Routes.Playback,
                arguments = listOf(navArgument("id") { type = NavType.StringType }),
            ) {
                PlaybackScreen(
                    viewModel = viewModel(factory = PlaybackViewModel.factory(container)),
                    video = playbackVideo,
                    onBack = { navController.popBackStack() },
                    onEditCamera = { navController.navigate(Routes.edit(it)) },
                    allowRecording = allowRecording,
                )
            }
            composable(Routes.Add) {
                CameraFormScreen(
                    viewModel = viewModel(factory = CameraFormViewModel.factory(container)),
                    onClose = { navController.popBackStack() },
                    onSaved = { navController.popBackStack() },
                    onDeleted = { navController.popBackStack() },
                )
            }
            composable(
                route = Routes.Edit,
                arguments = listOf(navArgument("id") { type = NavType.StringType }),
            ) {
                CameraFormScreen(
                    viewModel = viewModel(factory = CameraFormViewModel.factory(container)),
                    onClose = { navController.popBackStack() },
                    onSaved = { navController.popBackStack() },
                    onDeleted = { navController.popBackStack(Routes.Cameras, inclusive = false) },
                )
            }
        }
    }
}

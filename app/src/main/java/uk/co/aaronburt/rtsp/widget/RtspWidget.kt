package uk.co.aaronburt.rtsp.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.material3.ColorProviders
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.MainActivity
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.RtspApplication
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.snapshot.Snapshot
import uk.co.aaronburt.rtsp.ui.theme.DarkColors
import uk.co.aaronburt.rtsp.ui.theme.Danger
import uk.co.aaronburt.rtsp.ui.theme.StatusPending
import uk.co.aaronburt.rtsp.ui.theme.Success

/** What a tile shows. The bitmap is already downscaled for RemoteViews. */
class WidgetTile(
    val camera: Camera,
    val bitmap: Bitmap?,
    val capturedAt: Long?,
    /** True while the app lock hides camera images from the home screen. */
    val hidden: Boolean = false,
)

private val TileScrim = Color(0x99000000)
private val OnScrim = Color.White

/** The app is always dark, so before Android 12 the widget uses the app's own colours. */
private val AppGlanceColors = ColorProviders(light = DarkColors, dark = DarkColors)

class RtspWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val container = (context.applicationContext as RtspApplication).container
        val repository = container.cameraRepository
        val store = container.snapshotStore
        val appLock = container.appLock
        val initial = loadTiles(awaitLoadedCameras(repository), store.snapshots.value, appLock.enabled.value)
        provideContent {
            // A running session only recomposes on update; it does not call provideGlance again.
            // Reading the flows here means a refresh that lands while the session is open still shows.
            val cameras by repository.cameras.collectAsState()
            val snapshots by store.snapshots.collectAsState()
            val hideImages by appLock.enabled.collectAsState()
            val tiles by produceState(initial, cameras, snapshots, hideImages) {
                value = if (cameras.isEmpty() && !repository.loaded.value) initial else loadTiles(cameras, snapshots, hideImages)
            }
            GlanceTheme(colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else AppGlanceColors) {
                WidgetContent(tiles)
            }
        }
    }

    /** With [hideImages] (the app lock is on) no snapshot is decoded, so none can reach the home screen. */
    private suspend fun loadTiles(
        cameras: List<Camera>,
        snapshots: Map<String, Snapshot>,
        hideImages: Boolean,
    ): List<WidgetTile> =
        withContext(Dispatchers.IO) {
            orderForWidget(cameras).take(MAX_WIDGET_TILES).map { camera ->
                val snapshot = if (hideImages) null else snapshots[camera.id]
                WidgetTile(camera, snapshot?.file?.let(::decodeOrNull), snapshot?.capturedAt, hidden = hideImages)
            }
        }

    private fun decodeOrNull(file: File): Bitmap? = try {
        decodeForWidget(file)
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

@Composable
private fun WidgetContent(tiles: List<WidgetTile>) {
    val size = LocalSize.current
    val layout = layoutFor(size.width.value.toInt(), size.height.value.toInt())
    Box(
        modifier = GlanceModifier.fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(16.dp)
            .padding(4.dp),
    ) {
        if (tiles.isEmpty()) EmptyState() else Grid(tiles, layout)
        Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) { RefreshButton() }
    }
}

@Composable
private fun Grid(tiles: List<WidgetTile>, layout: WidgetLayout) {
    Column(modifier = GlanceModifier.fillMaxSize()) {
        tileRows(tiles, layout).forEach { row ->
            Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                row.forEach { tile ->
                    Tile(tile, layout.showTime, GlanceModifier.defaultWeight().fillMaxHeight().padding(2.dp))
                }
                // A short last row keeps every tile the same size.
                repeat(layout.columns - row.size) { Spacer(GlanceModifier.defaultWeight()) }
            }
        }
    }
}

@Composable
private fun Tile(tile: WidgetTile, showTime: Boolean, modifier: GlanceModifier) {
    val context = LocalContext.current
    val time = if (showTime) formatSnapshotTime(System.currentTimeMillis(), tile.capturedAt) else null
    Box(modifier = modifier) {
        Box(
            modifier = GlanceModifier.fillMaxSize()
                .background(GlanceTheme.colors.surfaceVariant)
                .cornerRadius(10.dp)
                .clickable(actionStartActivity(openCameraIntent(context, tile.camera.id))),
            contentAlignment = Alignment.BottomStart,
        ) {
            if (tile.bitmap != null) {
                Image(
                    provider = ImageProvider(tile.bitmap),
                    contentDescription = null,
                    modifier = GlanceModifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Image(
                        provider = ImageProvider(if (tile.hidden) R.drawable.ic_lock else R.drawable.ic_videocam_off),
                        contentDescription = null,
                        modifier = GlanceModifier.size(24.dp),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                    )
                }
            }
            Row(
                modifier = GlanceModifier.fillMaxWidth().background(TileScrim).padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.widget_status_dot),
                    contentDescription = null,
                    modifier = GlanceModifier.size(8.dp),
                    colorFilter = ColorFilter.tint(ColorProvider(statusColor(statusOf(tile.camera)))),
                )
                Spacer(GlanceModifier.width(5.dp))
                Text(
                    text = tile.camera.name,
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1,
                    style = TextStyle(color = ColorProvider(OnScrim), fontSize = 11.sp, fontWeight = FontWeight.Medium),
                )
                if (time != null) {
                    Spacer(GlanceModifier.width(4.dp))
                    Text(
                        text = time,
                        maxLines = 1,
                        style = TextStyle(color = ColorProvider(OnScrim), fontSize = 10.sp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyState() {
    val context = LocalContext.current
    Column(
        modifier = GlanceModifier.fillMaxSize().padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = context.getString(R.string.widget_empty_title),
            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium),
        )
        Spacer(GlanceModifier.size(6.dp))
        androidx.glance.Button(
            text = context.getString(R.string.widget_add_camera),
            onClick = actionStartActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)),
        )
    }
}

@Composable
private fun RefreshButton() {
    val context = LocalContext.current
    Box(
        modifier = GlanceModifier.padding(6.dp).size(28.dp)
            .background(TileScrim)
            .cornerRadius(14.dp)
            .clickable(actionRunCallback<RefreshWidgetAction>()),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_widget_refresh),
            contentDescription = context.getString(R.string.widget_refresh),
            modifier = GlanceModifier.size(16.dp),
            colorFilter = ColorFilter.tint(ColorProvider(OnScrim)),
        )
    }
}

private fun statusColor(status: WidgetStatus): Color = when (status) {
    WidgetStatus.Online -> Success
    WidgetStatus.Offline -> Danger
    WidgetStatus.Unknown -> StatusPending
}

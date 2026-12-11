package uk.co.aaronburt.rtsp.ui.live

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * A saved zoom: how far in, and which point of the picture sits in the middle of the view.
 * [centreX] and [centreY] are fractions of the picture's size from its centre (-0.5 to 0.5), so a preset
 * lands on the same spot whether the camera is shown in portrait, fullscreen or picture-in-picture.
 */
data class ZoomPreset(val scale: Float, val centreX: Float, val centreY: Float) {
    companion object {
        const val MAX_PER_CAMERA = 4
    }
}

/** Zoom presets for each camera, kept on this device. */
interface ZoomPresetStore {
    fun presets(cameraId: String): List<ZoomPreset>

    fun setPresets(cameraId: String, presets: List<ZoomPreset>)
}

object NoZoomPresets : ZoomPresetStore {
    override fun presets(cameraId: String): List<ZoomPreset> = emptyList()

    override fun setPresets(cameraId: String, presets: List<ZoomPreset>) = Unit
}

class InMemoryZoomPresetStore : ZoomPresetStore {
    private val byCamera = mutableMapOf<String, List<ZoomPreset>>()

    override fun presets(cameraId: String): List<ZoomPreset> = byCamera[cameraId].orEmpty()

    override fun setPresets(cameraId: String, presets: List<ZoomPreset>) {
        if (presets.isEmpty()) byCamera.remove(cameraId) else byCamera[cameraId] = presets.take(ZoomPreset.MAX_PER_CAMERA)
    }
}

class SharedZoomPresetStore(private val prefs: SharedPreferences) : ZoomPresetStore {
    override fun presets(cameraId: String): List<ZoomPreset> = ZoomPresetCodec.decode(prefs.getString(cameraId, null))

    override fun setPresets(cameraId: String, presets: List<ZoomPreset>) {
        prefs.edit().apply {
            if (presets.isEmpty()) remove(cameraId) else putString(cameraId, ZoomPresetCodec.encode(presets))
        }.apply()
    }

    companion object {
        private const val PREFS = "zoom_presets"

        fun create(context: Context) = SharedZoomPresetStore(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}

internal object ZoomPresetCodec {
    fun encode(presets: List<ZoomPreset>): String = presets.take(ZoomPreset.MAX_PER_CAMERA).joinToString(";") {
        String.format(Locale.US, "%.4f,%.5f,%.5f", it.scale, it.centreX, it.centreY)
    }

    /** Skips anything it can't read rather than failing, since a bad entry only loses a shortcut. */
    fun decode(text: String?): List<ZoomPreset> {
        if (text.isNullOrBlank()) return emptyList()
        return text.split(';').mapNotNull { entry ->
            val parts = entry.split(',').map { it.trim().toFloatOrNull() }
            if (parts.size != 3 || parts.any { it == null || !it.isFinite() }) return@mapNotNull null
            val (scale, x, y) = parts.map { it!! }
            if (scale <= 1f) null else ZoomPreset(scale.coerceAtMost(MAX_SCALE), x.coerceIn(-0.5f, 0.5f), y.coerceIn(-0.5f, 0.5f))
        }.take(ZoomPreset.MAX_PER_CAMERA)
    }
}

/** Converts between a view-specific pan in pixels and a preset that works at any view size. */
internal object ZoomPresetMath {
    fun toPreset(transform: VideoZoomTransform, videoWidth: Float, videoHeight: Float): ZoomPreset? {
        if (transform.scale <= 1f || videoWidth <= 0f || videoHeight <= 0f) return null
        return ZoomPreset(
            scale = transform.scale,
            centreX = (-transform.x / (transform.scale * videoWidth)).coerceIn(-0.5f, 0.5f),
            centreY = (-transform.y / (transform.scale * videoHeight)).coerceIn(-0.5f, 0.5f),
        )
    }

    fun toTransform(preset: ZoomPreset, videoWidth: Float, videoHeight: Float): VideoZoomTransform = VideoZoomTransform(
        scale = preset.scale,
        x = -preset.centreX * preset.scale * videoWidth,
        y = -preset.centreY * preset.scale * videoHeight,
    )
}

internal const val MAX_SCALE = 4f

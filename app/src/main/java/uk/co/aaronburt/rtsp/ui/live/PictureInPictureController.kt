package uk.co.aaronburt.rtsp.ui.live

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.util.Rational
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import uk.co.aaronburt.rtsp.diagnostics.AppLog
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

data class PictureInPictureState(val active: Boolean = false, val entering: Boolean = false) {
    val videoOnly: Boolean get() = active || entering
}

interface PictureInPictureController {
    val supported: Boolean
    val state: StateFlow<PictureInPictureState>
    fun enter(aspectRatio: Float, sourceBounds: Rect?): Boolean

    /**
     * Arms or disarms going into picture-in-picture by itself when the person leaves the app, for example by
     * going home. Pass null to disarm. Only the live screen arms it, and only while it is showing.
     */
    fun setAutoEnter(request: AutoEnterRequest?)
}

data class AutoEnterRequest(val aspectRatio: Float, val sourceBounds: Rect?)

object NoPictureInPicture : PictureInPictureController {
    override val supported = false
    override val state = MutableStateFlow(PictureInPictureState()).asStateFlow()
    override fun enter(aspectRatio: Float, sourceBounds: Rect?) = false
    override fun setAutoEnter(request: AutoEnterRequest?) = Unit
}

val LocalPictureInPicture = staticCompositionLocalOf<PictureInPictureController> { NoPictureInPicture }

class ActivityPictureInPicture(private val activity: Activity) : PictureInPictureController {
    private val mutable = MutableStateFlow(PictureInPictureState(active = activity.isInPictureInPictureMode))
    override val state = mutable.asStateFlow()
    override val supported: Boolean
        get() = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private var autoEnter: AutoEnterRequest? = null

    private fun params(aspectRatio: Float, sourceBounds: Rect?): PictureInPictureParams {
        val ratio = aspectRatio.takeIf { it.isFinite() && it > 0 }?.coerceIn(1f / 2.39f, 2.39f) ?: (16f / 9f)
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 10_000).roundToInt().coerceIn(4185, 23900), 10_000))
            .apply {
                if (sourceBounds != null && !sourceBounds.isEmpty) setSourceRectHint(sourceBounds)
                if (Build.VERSION.SDK_INT >= 31) {
                    setAutoEnterEnabled(autoEnter != null)
                    setSeamlessResizeEnabled(true)
                }
            }.build()
    }

    override fun setAutoEnter(request: AutoEnterRequest?) {
        if (request == autoEnter) return
        val wasArmed = autoEnter != null
        autoEnter = request
        if (!supported || activity.isFinishing) return
        // Android 12 and later enters by itself, with a smoother animation, once the params say so.
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                activity.setPictureInPictureParams(params(request?.aspectRatio ?: (16f / 9f), request?.sourceBounds))
            } catch (error: RuntimeException) {
                AppLog.w(TAG, "Could not update picture-in-picture settings", error)
            }
        }
        if (wasArmed != (request != null)) AppLog.i(TAG, if (request != null) "Auto picture-in-picture armed" else "Auto picture-in-picture off")
    }

    /** Older Android versions have no auto-enter, so the activity calls this when the person leaves. */
    fun onUserLeaveHint() {
        if (Build.VERSION.SDK_INT >= 31) return
        val request = autoEnter ?: return
        AppLog.i(TAG, "Entering picture-in-picture as the app was left")
        enter(request.aspectRatio, request.sourceBounds)
    }

    override fun enter(aspectRatio: Float, sourceBounds: Rect?): Boolean {
        if (!supported || activity.isFinishing || state.value.videoOnly) return false
        val params = params(aspectRatio, sourceBounds)
        mutable.value = PictureInPictureState(entering = true)
        return try {
            activity.enterPictureInPictureMode(params).also { entered ->
                if (!entered) mutable.value = PictureInPictureState()
            }
        } catch (error: RuntimeException) {
            AppLog.w(TAG, "Could not enter picture-in-picture", error)
            mutable.value = PictureInPictureState()
            false
        }
    }

    fun onModeChanged(active: Boolean) {
        mutable.value = PictureInPictureState(active = active)
    }

    private companion object {
        const val TAG = "PiP"
    }
}

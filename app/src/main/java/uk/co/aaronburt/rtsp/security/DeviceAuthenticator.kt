package uk.co.aaronburt.rtsp.security

import android.app.KeyguardManager
import android.content.Context
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** Asks the person to prove who they are with the phone's own fingerprint, face or screen lock. */
interface DeviceAuthenticator {
    /** False when the phone has no screen lock, so there is nothing to check against. */
    fun isAvailable(): Boolean

    /** Shows the system prompt. [onSuccess] runs only if the person unlocks it. */
    fun authenticate(title: String, onSuccess: () -> Unit)
}

object NoDeviceAuthenticator : DeviceAuthenticator {
    override fun isAvailable() = false
    override fun authenticate(title: String, onSuccess: () -> Unit) = Unit
}

val LocalDeviceAuthenticator = staticCompositionLocalOf<DeviceAuthenticator> { NoDeviceAuthenticator }

/**
 * Uses the system biometric prompt with the screen lock PIN, pattern or password as a fallback, so the
 * lock works on phones without a fingerprint or face sensor. Must be created in the activity's onCreate.
 */
class BiometricDeviceAuthenticator(
    private val activity: FragmentActivity,
    private val appLock: AppLock,
) : DeviceAuthenticator {
    private var pending: (() -> Unit)? = null

    private val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                appLock.authenticating = false
                pending?.invoke()
                pending = null
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                // Cancelled, too many attempts or the prompt was dismissed: stay as we were.
                appLock.authenticating = false
                pending = null
            }
        },
    )

    override fun isAvailable(): Boolean = activity.isDeviceSecure()

    override fun authenticate(title: String, onSuccess: () -> Unit) {
        if (appLock.authenticating) return
        pending = onSuccess
        appLock.authenticating = true
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build(),
        )
    }

    companion object {
        // BIOMETRIC_STRONG with DEVICE_CREDENTIAL is not supported on Android 9 and 10; WEAK works everywhere.
        private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    }
}

internal fun Context.isDeviceSecure(): Boolean =
    getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

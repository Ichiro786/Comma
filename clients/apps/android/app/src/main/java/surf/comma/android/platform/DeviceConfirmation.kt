package surf.comma.android.platform

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal

/**
 * Asks the person to unlock once more before a sensitive approval: a biometric or the screen lock, as the system's
 * own prompt shows it. It guards against someone holding an unlocked phone; the server still decides who may approve.
 *
 * A prompt that fails, is cancelled or cannot show confirms nothing. A phone with no screen lock has nothing to ask,
 * and confirms at once.
 */
internal object DeviceConfirmation {
    /** Replaced by tests, which have no system prompt. */
    @Volatile var ask: (Activity, String, (Boolean) -> Unit) -> Unit = ::systemPrompt

    fun confirm(activity: Activity, title: String, done: (Boolean) -> Unit) {
        if (activity.getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true) return done(true)
        ask(activity, title, done)
    }

    private fun systemPrompt(activity: Activity, title: String, done: (Boolean) -> Unit) {
        runCatching {
            BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
                .build()
                .authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = done(true)
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = done(false)
                })
        }.onFailure { done(false) }
    }
}

package com.office.app.data

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The optional app lock: a PIN (stored only as a salted PBKDF2 hash), optional fingerprint or face
 * unlock, and how long the app may stay in the background before it locks again. Read synchronously,
 * so a locked app never shows its content for a frame at start.
 */
class AppLock(context: Context) {

    enum class Timeout(val millis: Long) { IMMEDIATELY(0), ONE_MINUTE(60_000), FIVE_MINUTES(300_000), FIFTEEN_MINUTES(900_000) }

    private val prefs = context.getSharedPreferences("app_lock", Context.MODE_PRIVATE)

    val enabled: Boolean get() = prefs.contains(HASH)

    private val _locked = MutableStateFlow(enabled)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private val _version = MutableStateFlow(0)
    /** Changes whenever a setting changes, for screens that show them. */
    val version: StateFlow<Int> = _version.asStateFlow()

    var biometric: Boolean
        get() = prefs.getBoolean(BIOMETRIC, false)
        set(value) { prefs.edit().putBoolean(BIOMETRIC, value).apply(); _version.value++ }

    var timeout: Timeout
        get() = prefs.getString(TIMEOUT, null)?.let { runCatching { Timeout.valueOf(it) }.getOrNull() } ?: Timeout.IMMEDIATELY
        set(value) { prefs.edit().putString(TIMEOUT, value.name).apply(); _version.value++ }

    private var backgroundAt: Long? = null
    private var awayForResult = false

    /** Wrong tries and the wait after them outlast the app: closing it does not give new tries. */
    private var failures: Int
        get() = prefs.getInt(FAILURES, 0)
        set(value) { prefs.edit().putInt(FAILURES, value).commit() }
    private var blockedUntil: Long
        get() = prefs.getLong(BLOCKED, 0)
        set(value) { prefs.edit().putLong(BLOCKED, value).commit() }

    fun setPin(pin: String) {
        require(pin.length in PIN_LENGTH && pin.all(Char::isDigit))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString(SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(HASH, Base64.encodeToString(hash(pin, salt), Base64.NO_WRAP))
            .commit()
        _version.value++
    }

    fun disable() {
        prefs.edit().remove(HASH).remove(SALT).remove(BIOMETRIC).remove(FAILURES).remove(BLOCKED).commit()
        _locked.value = false
        _version.value++
    }

    /** Milliseconds until another try is allowed after too many wrong PINs; 0 when allowed now. */
    fun waitMillis(): Long {
        if (failures < FREE_TRIES) return 0
        // Setting the clock back must not make the wait longer than it was.
        return (blockedUntil - System.currentTimeMillis()).coerceIn(0, wait(failures))
    }

    private fun wait(failures: Int) = 30_000L * (failures - FREE_TRIES + 1).coerceIn(1, 20)

    /** Checks [pin] without unlocking. */
    fun check(pin: String): Boolean {
        if (waitMillis() > 0) return false
        val salt = prefs.getString(SALT, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return false
        val stored = prefs.getString(HASH, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return false
        val ok = MessageDigest.isEqual(stored, hash(pin, salt))
        if (ok) {
            if (failures != 0) failures = 0
        } else {
            failures++
            if (failures >= FREE_TRIES) blockedUntil = System.currentTimeMillis() + wait(failures)
        }
        return ok
    }

    fun unlockWithPin(pin: String): Boolean = check(pin).also { if (it) _locked.value = false }

    /** After a successful fingerprint or face check. */
    fun unlockWithBiometric() { _locked.value = false }

    /** The app's window went to the background. [forResult]: we opened a picker or another app ourselves. */
    fun onBackground(forResult: Boolean) {
        backgroundAt = SystemClock.elapsedRealtime()
        awayForResult = forResult
        // Without a grace period the content is covered before anyone can see it again.
        if (enabled && !forResult && timeout == Timeout.IMMEDIATELY) _locked.value = true
    }

    fun onForeground() {
        val since = backgroundAt ?: return
        backgroundAt = null
        if (!enabled) return
        val away = SystemClock.elapsedRealtime() - since
        // Coming back from a file picker or share sheet we opened ourselves does not lock right away.
        val limit = if (awayForResult) maxOf(timeout.millis, RESULT_GRACE) else timeout.millis
        if (away >= limit) _locked.value = true
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256))
            .encoded

    companion object {
        val PIN_LENGTH = 4..8
        private const val HASH = "pin_hash"
        private const val SALT = "pin_salt"
        private const val BIOMETRIC = "biometric"
        private const val TIMEOUT = "timeout"
        private const val FAILURES = "failures"
        private const val BLOCKED = "blocked_until"
        private const val FREE_TRIES = 5
        private const val ITERATIONS = 60_000
        private const val RESULT_GRACE = 5 * 60_000L
    }
}

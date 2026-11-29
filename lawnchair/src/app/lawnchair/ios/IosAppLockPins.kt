package app.lawnchair.ios

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The PINs of "Locked Apps": one Orchard PIN and, if the user wants, a different PIN for single
 * apps. Without any PIN, locked apps ask for the phone's own screen lock.
 *
 * A PIN is never stored: only a salted PBKDF2 hash and its length, in Orchard's private storage.
 * The phone's screen lock stays the master: it resets a forgotten PIN ([AppLockActivity]).
 */
object IosAppLockPins {

    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 8

    private const val FILE = "orchard_app_lock"
    private const val KEY_MAIN = "main"
    private const val KEY_APP = "app:"
    private const val KEY_FAILS = "fails"
    private const val KEY_WAIT_UNTIL = "wait_until"

    private const val ITERATIONS = 40_000
    private const val FREE_TRIES = 5
    private const val WAIT_MS = 30_000L

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun key(packageName: String?): String = if (packageName == null) KEY_MAIN else KEY_APP + packageName

    @JvmStatic
    fun hasMainPin(context: Context): Boolean = prefs(context).contains(KEY_MAIN)

    @JvmStatic
    fun hasOwnPin(context: Context, packageName: String): Boolean = prefs(context).contains(key(packageName))

    /**
     * Whose PIN opens [packageName] (null: Orchard's own pages): the app's own PIN if it has one,
     * otherwise the Orchard PIN. Returns the storage key, or null when no PIN applies.
     */
    private fun owner(context: Context, packageName: String?): String? {
        val prefs = prefs(context)
        if (packageName != null && prefs.contains(key(packageName))) return key(packageName)
        return if (prefs.contains(KEY_MAIN)) KEY_MAIN else null
    }

    /** Whether a PIN (its own or the Orchard PIN) is asked for [packageName]. */
    @JvmStatic
    fun guards(context: Context, packageName: String?): Boolean = owner(context, packageName) != null

    /** How many digits the PIN asked for [packageName] has; 0 when there is none. */
    @JvmStatic
    fun length(context: Context, packageName: String?): Int {
        val owner = owner(context, packageName) ?: return 0
        return prefs(context).getString(owner, null)?.substringBefore(':')?.toIntOrNull() ?: 0
    }

    /** Sets the Orchard PIN ([packageName] null) or an app's own PIN. */
    @JvmStatic
    fun set(context: Context, packageName: String?, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val value = pin.length.toString() + ":" + encode(salt) + ":" + encode(hash(pin, salt))
        prefs(context).edit().putString(key(packageName), value).remove(KEY_FAILS).remove(KEY_WAIT_UNTIL).apply()
    }

    /** Removes the Orchard PIN ([packageName] null) or an app's own PIN. */
    @JvmStatic
    fun clear(context: Context, packageName: String?) {
        prefs(context).edit().remove(key(packageName)).remove(KEY_FAILS).remove(KEY_WAIT_UNTIL).apply()
    }

    /** Removes the PIN that is asked for [packageName], whichever it is (after the master unlock). */
    @JvmStatic
    fun clearGuarding(context: Context, packageName: String?) {
        val owner = owner(context, packageName) ?: return
        prefs(context).edit().remove(owner).remove(KEY_FAILS).remove(KEY_WAIT_UNTIL).apply()
    }

    /** Own PINs of apps that are no longer locked are dropped. */
    @JvmStatic
    fun prune(context: Context, lockedPackages: Set<String>) {
        val prefs = prefs(context)
        val stale = prefs.all.keys.filter { it.startsWith(KEY_APP) && it.removePrefix(KEY_APP) !in lockedPackages }
        if (stale.isEmpty()) return
        prefs.edit().apply { stale.forEach { remove(it) } }.apply()
    }

    /** Milliseconds until the next try is allowed after too many wrong PINs; 0 when it is. */
    @JvmStatic
    fun waitMillis(context: Context): Long =
        (prefs(context).getLong(KEY_WAIT_UNTIL, 0L) - System.currentTimeMillis()).coerceIn(0L, WAIT_MS)

    /** Checks [pin] for [packageName]. A wrong one counts towards the wait. */
    @JvmStatic
    fun check(context: Context, packageName: String?, pin: String): Boolean {
        if (waitMillis(context) > 0L) return false
        val prefs = prefs(context)
        val owner = owner(context, packageName) ?: return true
        val parts = prefs.getString(owner, null)?.split(':') ?: return true
        val ok = parts.size == 3 && runCatching {
            MessageDigest.isEqual(hash(pin, decode(parts[1])), decode(parts[2]))
        }.getOrDefault(false)
        if (ok) {
            prefs.edit().remove(KEY_FAILS).remove(KEY_WAIT_UNTIL).apply()
        } else {
            val fails = prefs.getInt(KEY_FAILS, 0) + 1
            val edit = prefs.edit().putInt(KEY_FAILS, fails)
            if (fails >= FREE_TRIES) edit.putLong(KEY_WAIT_UNTIL, System.currentTimeMillis() + WAIT_MS)
            edit.apply()
        }
        return ok
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256))
            .encoded

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)
}

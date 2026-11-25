package app.lawnchair.ios.system

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast

/**
 * One-tap Wi-Fi and Bluetooth through "Orchard Switches", a tiny companion app.
 *
 * Android only lets apps built for Android 9 or older switch Wi-Fi with one call, and only apps
 * built for Android 12 or older switch Bluetooth. Orchard is built for current Android, so it
 * can't; the companion is built for Android 9 and can (checked on Android 17). Orchard asks it with
 * a broadcast that only apps signed with the same key may send (a signature permission), and it
 * answers whether Android accepted. No accessibility, no screens opening.
 *
 * The companion's APK ships inside Orchard ([ASSET]) and is installed from Settings > Control
 * Center. Mobile Data and Airplane Mode have no such door: those stay Android's own sheet.
 */
object OrchardSwitchesHelper {
    private const val TAG = "OrchardSwitches"
    const val PACKAGE = "app.orchard.switches"
    private const val RECEIVER = "app.orchard.switches.SwitchReceiver"
    private const val ACTION = "app.orchard.switches.SET"
    private const val PERMISSION = "app.orchard.switches.permission.SWITCH"
    private const val ASSET = "orchard-switches.apk"
    private const val ACTION_INSTALL_STATUS = "app.lawnchair.ios.SWITCHES_INSTALL_STATUS"

    enum class What(val key: String) { WIFI("wifi"), BLUETOOTH("bluetooth") }

    /** Installed, and signed with the same key as Orchard (so it will listen to Orchard). */
    @JvmStatic
    fun isInstalled(context: Context): Boolean = runCatching {
        val pm = context.packageManager
        pm.getPackageInfo(PACKAGE, 0)
        pm.checkSignatures(context.packageName, PACKAGE) == PackageManager.SIGNATURE_MATCH
    }.getOrDefault(false)

    /**
     * Asks the companion to switch [what]. Returns false when it isn't installed. [onResult] runs
     * on the main thread with whether Android accepted (false e.g. for Wi-Fi in Airplane Mode).
     */
    @JvmStatic
    fun set(context: Context, what: What, on: Boolean, onResult: (Boolean) -> Unit): Boolean {
        if (!isInstalled(context)) return false
        val intent = Intent(ACTION)
            .setClassName(PACKAGE, RECEIVER)
            .putExtra("what", what.key)
            .putExtra("on", on)
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
        val main = Handler(Looper.getMainLooper())
        var answered = false
        val result = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (answered) return
                answered = true
                val ok = resultCode == 1
                main.post { onResult(ok) }
            }
        }
        return runCatching {
            context.applicationContext.sendOrderedBroadcast(intent, null, result, main, 0, null, null)
            // Never leave the caller waiting.
            main.postDelayed({
                if (!answered) {
                    answered = true
                    onResult(false)
                }
            }, 2500L)
            true
        }.onFailure { Log.w(TAG, "Could not reach the companion", it) }.getOrDefault(false)
    }

    /**
     * Installs the companion from the copy inside Orchard. Android shows its own "Install this
     * app?" question (and, the first time, asks to let Orchard install apps).
     */
    @JvmStatic
    fun install(activity: Context) {
        retried = false
        startInstall(activity)
    }

    /** One automatic second go, after Android's "let Orchard install apps" question closed the first. */
    private var retried = true

    private fun startInstall(activity: Context) {
        runCatching {
            val installer = activity.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(PACKAGE)
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                activity.assets.open(ASSET).use { input ->
                    session.openWrite("base.apk", 0, -1).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                var flags = PendingIntent.FLAG_UPDATE_CURRENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
                val status = PendingIntent.getBroadcast(
                    activity,
                    id,
                    Intent(ACTION_INSTALL_STATUS).setClass(activity, InstallStatusReceiver::class.java),
                    flags,
                )
                session.commit(status.intentSender)
            }
        }.onFailure {
            Log.w(TAG, "Could not start the install", it)
            Toast.makeText(activity, "Couldn't install Orchard Switches", Toast.LENGTH_LONG).show()
        }
    }

    /** Android's answers to [install]: shows its "Install?" question, then the outcome. */
    class InstallStatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Log.i(TAG, "Install status " + intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -99))
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }

                PackageInstaller.STATUS_SUCCESS ->
                    Toast.makeText(context, "Orchard Switches installed", Toast.LENGTH_SHORT).show()

                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    // Allowing Orchard to install apps cancels the question that asked for it:
                    // ask again, once, now that it is allowed.
                    val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
                    if (!retried && allowed && !isInstalled(context)) {
                        retried = true
                        Handler(Looper.getMainLooper()).postDelayed({ startInstall(context.applicationContext) }, 600L)
                    }
                }

                else -> {
                    val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    Log.w(TAG, "Install failed: $message")
                    Toast.makeText(context, "Couldn't install Orchard Switches", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

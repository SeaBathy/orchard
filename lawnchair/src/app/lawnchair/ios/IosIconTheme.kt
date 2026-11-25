package app.lawnchair.ios

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Process
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.util.Log
import androidx.annotation.StringRes
import app.lawnchair.icons.CustomAdaptiveIconDrawable
import app.lawnchair.icons.isThemedIconsEnabled
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.R
import com.android.launcher3.icons.IconProvider
import com.android.launcher3.util.MainThreadInitializedObject
import com.android.launcher3.util.SafeCloseable

/**
 * Orchard's built-in icon theme: original Orchard icons (full-bleed gradient + simple glyph,
 * see `res/drawable/ios_icon_*.xml`) for the common system apps.
 *
 * Every icon also has a reference style dark variant (dark background, coloured glyph) in
 * `res/drawable-night`. Which variant is used follows the icon appearance ([IosIconAppearance]):
 * Light and Dark force one (through a resources object with that night mode, whatever the system
 * mode is), Automatic follows the system, Tinted and Clear derive their glyph from the dark
 * variant. The resolved appearance is part of the launcher's global icon state, so cached icons
 * are re-rendered when it changes (including the system dark mode while it is Automatic).
 *
 * Apps are matched by the role they fill rather than by package name only: the default handler
 * of the matching intent is resolved through the PackageManager (dialer, SMS app, browser, ...),
 * with a short list of well-known packages as fallback. The resolved mapping is cached and
 * refreshed by [app.lawnchair.icons.LawnchairIconProvider] when packages change.
 *
 * Priority (see LawnchairIconProvider.getIconWithOverrides): a per-app custom icon chosen by the
 * user, then the selected icon pack, then this theme, then the app's own icon.
 * The theme is controlled by [PreferenceManager.iosIconTheme] and steps aside while Material You
 * themed icons are enabled.
 *
 * While an app wears a themed icon it is also shown under the generic Orchard name of its role
 * ("Mail", "Music", ... see [getLabel] and `res/values/ios_labels.xml`), applied where titles are
 * loaded (app.lawnchair.LauncherActivityCachingLogic) so it is the same everywhere. A label set by
 * the user still wins. The role mapping also drives the curated first-run layout ([componentFor]).
 */
class IosIconTheme private constructor(private val context: Context) : SafeCloseable {

    /**
     * A themed role. [labelResId] is the generic Orchard name shown under the app while it wears
     * the themed icon (see [getLabel]); 0 keeps the app's own name (the browser, the store, ...: no
     * Apple product names).
     */
    enum class Icon(val key: String, val resId: Int, @StringRes val labelResId: Int = 0) {
        PHONE("phone", R.drawable.ios_icon_phone, R.string.ios_label_phone),
        MESSAGES("messages", R.drawable.ios_icon_messages, R.string.ios_label_messages),
        SETTINGS("settings", R.drawable.ios_icon_settings, R.string.ios_label_settings),
        CAMERA("camera", R.drawable.ios_icon_camera, R.string.ios_label_camera),
        PHOTOS("photos", R.drawable.ios_icon_photos, R.string.ios_label_photos),
        CLOCK("clock", R.drawable.ios_icon_clock, R.string.ios_label_clock),

        // Drawn at runtime with today's date, see IosCalendarIcon.
        CALENDAR("calendar", 0, R.string.ios_label_calendar),
        CONTACTS("contacts", R.drawable.ios_icon_contacts, R.string.ios_label_contacts),
        CALCULATOR("calculator", R.drawable.ios_icon_calculator, R.string.ios_label_calculator),
        FILES("files", R.drawable.ios_icon_files, R.string.ios_label_files),
        BROWSER("browser", R.drawable.ios_icon_browser),
        MAPS("maps", R.drawable.ios_icon_maps, R.string.ios_label_maps),
        MAIL("mail", R.drawable.ios_icon_mail, R.string.ios_label_mail),
        MUSIC("music", R.drawable.ios_icon_music, R.string.ios_label_music),
        STORE("store", R.drawable.ios_icon_store),
        WEATHER("weather", R.drawable.ios_icon_weather, R.string.ios_label_weather),
        NOTES("notes", R.drawable.ios_icon_notes, R.string.ios_label_notes),
        REMINDERS("reminders", R.drawable.ios_icon_reminders, R.string.ios_label_reminders),
        PODCASTS("podcasts", R.drawable.ios_icon_podcasts),
        WALLET("wallet", R.drawable.ios_icon_wallet, R.string.ios_label_wallet),
        HEALTH("health", R.drawable.ios_icon_health, R.string.ios_label_health),
        RECORDER("recorder", R.drawable.ios_icon_recorder, R.string.ios_label_voice_memos),
        ORCHARD("orchard", R.drawable.ios_icon_orchard),
    }

    /**
     * A role: the intents whose default handler fills it (most specific first) and well-known
     * packages used when there is no single default.
     */
    private class Role(
        val icon: Icon,
        val intents: List<Intent>,
        val packages: List<String>,
        val explicitDefault: (() -> String?)? = null,
    )

    /** A package claimed by a role, with the activity that matched the role's intent if known. */
    private class Claim(val icon: Icon, val packageName: String, val activity: ActivityInfo?) {
        fun matchIn(activities: List<ComponentName>): ComponentName? {
            val info = activity ?: return null
            return activities.firstOrNull {
                it.className == info.name || (info.targetActivity != null && it.className == info.targetActivity)
            }
        }
    }

    private class Mapping(
        val byComponent: Map<ComponentName, Icon>,
        val byPackage: Map<String, Icon>,
    ) {
        val packages: Set<String> = byPackage.keys + byComponent.keys.map { it.packageName }

        fun iconFor(component: ComponentName): Icon? = byComponent[component] ?: byPackage[component.packageName]

        /** Stable description of everything mapped for [packageName], used to detect changes. */
        fun entriesFor(packageName: String): List<String> {
            val entries = ArrayList<String>()
            byPackage[packageName]?.let { entries += it.key }
            byComponent.forEach { (cn, icon) ->
                if (cn.packageName == packageName) entries += "${cn.className}=${icon.key}"
            }
            entries.sort()
            return entries
        }

        fun packagesFor(icon: Icon): Set<String> {
            val result = HashSet<String>()
            byPackage.forEach { (pkg, i) -> if (i == icon) result += pkg }
            byComponent.forEach { (cn, i) -> if (i == icon) result += cn.packageName }
            return result
        }
    }

    private val prefs = PreferenceManager.getInstance(context)
    private val appearance = IosIconAppearance.INSTANCE.get(context)
    private val lock = Any()

    @Volatile
    private var mapping: Mapping? = null

    /** Whether themed icons should currently be served. */
    val isEnabled: Boolean
        get() = prefs.iosIconTheme.get() && !context.isThemedIconsEnabled()

    /**
     * Part of the launcher's global icon state ([IconProvider.getSystemIconState]): any change
     * (theme toggled, new artwork version) clears and rebuilds the whole icon cache.
     */
    val systemState: String
        get() = if (isEnabled) "ios:$ARTWORK_VERSION,labels:$LABELS_VERSION" else "ios:off"

    /**
     * Per-package addition to the icon cache state, so that cached icons are re-rendered when the
     * role mapping of a package changes and every day for the calendar. The icon appearance
     * (light / dark artwork, tint) is part of the global state instead ([IosIconAppearance]).
     */
    fun getPackageState(packageName: String): String {
        if (!isEnabled) return ""
        val entries = currentMapping().entriesFor(packageName)
        if (entries.isEmpty()) return ""
        val state = ",ios:" + entries.joinToString("+")
        return if (currentMapping().packagesFor(Icon.CALENDAR).contains(packageName)) {
            state + ",day:" + IconProvider.getDay()
        } else {
            state
        }
    }

    /**
     * Returns the themed icon of [component] with the icon appearance [look], or null if the theme
     * does not cover it.
     */
    fun getIcon(
        component: ComponentName,
        user: UserHandle,
        iconDpi: Int,
        look: IosIconAppearance.Look = appearance.current(),
    ): Drawable? {
        if (!isEnabled) return null
        val icon = currentMapping().iconFor(component) ?: return null
        return renderIcon(icon, iconDpi, look, live = user == Process.myUserHandle())
    }

    /**
     * Renders [icon] with the appearance [look]: the light or dark artwork as is, or (Tinted /
     * Clear) a glyph baked from the dark artwork. [live] makes the clock tick.
     */
    internal fun renderIcon(icon: Icon, iconDpi: Int, look: IosIconAppearance.Look, live: Boolean): Drawable? {
        val night = look.usesDarkArtwork
        return try {
            if (icon == Icon.CLOCK) {
                return IosClockIcon.create(context, appearance.resources(night), iconDpi, live, look)
            }
            val artwork: Drawable = if (icon == Icon.CALENDAR) {
                IosCalendarIcon.create(context, night)
            } else {
                requireNotNull(appearance.resources(night).getDrawableForDensity(icon.resId, iconDpi, null))
            }
            if (look.needsGlyph && artwork is AdaptiveIconDrawable) {
                IosIconBaker.bakedIcon(
                    context,
                    IconLayers(artwork.background, artwork.foreground, null, GlyphSource.ORCHARD),
                    look,
                )
            } else {
                CustomAdaptiveIconDrawable.wrapNonNull(artwork)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to load the ${icon.key} icon", e)
            null
        }
    }

    /**
     * The generic Orchard name of [component] (e.g. "Mail" for the mail app) while the theme
     * covers it, or null to keep the app's own name: theme off, app not covered, or a role that
     * keeps the app's name ([Icon.labelResId] 0).
     *
     * Only meaningful while the themed icon is the one actually shown: callers must check that no
     * custom icon or icon pack entry takes priority (see LawnchairIconProvider.getIosThemeLabel).
     * Labels are cached with the icons, so they follow the same invalidation: the mapping entries
     * are part of [getPackageState] and toggling the theme changes [systemState].
     */
    fun getLabel(component: ComponentName): String? {
        if (!isEnabled) return null
        val icon = currentMapping().iconFor(component) ?: return null
        if (icon.labelResId == 0) return null
        return try {
            context.getString(icon.labelResId)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to load the ${icon.key} label", e)
            null
        }
    }

    /**
     * The launcher activity (current user) of the app that fills [icon]'s role, e.g. the default
     * dialer for [Icon.PHONE], or null if no installed app fills it. Unlike the icons this does not
     * depend on [isEnabled]: it is also used to lay out the first-run home screen
     * ([IosFirstRunSetup]). May resolve the roles (binder calls): call it off the main thread.
     */
    fun componentFor(icon: Icon): ComponentName? {
        val current = currentMapping()
        current.byComponent.entries.firstOrNull { it.value == icon }?.let { return it.key }
        val pkg = current.byPackage.entries.firstOrNull { it.value == icon }?.key ?: return null
        val activities = try {
            context.getSystemService(LauncherApps::class.java)
                ?.getActivityList(pkg, Process.myUserHandle())
                ?.map { it.componentName }
                .orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        if (activities.size <= 1) return activities.firstOrNull()
        val main = try {
            context.packageManager.getLaunchIntentForPackage(pkg)?.component
        } catch (e: Exception) {
            null
        }
        return main?.takeIf { it in activities } ?: activities.first()
    }

    /** Packages that currently get the (date dependent) calendar icon. */
    fun calendarPackages(): Set<String> =
        if (isEnabled) currentMapping().packagesFor(Icon.CALENDAR) else emptySet()

    /**
     * Re-resolves the role mapping. Returns the packages whose themed icon changed (empty when
     * the mapping had not been loaded yet, as nothing was rendered with it).
     */
    fun refresh(): Set<String> {
        val newMapping = buildMapping()
        val oldMapping = synchronized(lock) {
            val old = mapping
            mapping = newMapping
            old
        } ?: return emptySet()
        return (oldMapping.packages + newMapping.packages)
            .filterTo(HashSet()) { oldMapping.entriesFor(it) != newMapping.entriesFor(it) }
    }

    private fun currentMapping(): Mapping {
        mapping?.let { return it }
        return synchronized(lock) {
            mapping ?: buildMapping().also { mapping = it }
        }
    }

    private fun buildMapping(): Mapping {
        val pm = context.packageManager
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val user = Process.myUserHandle()
        val activityCache = HashMap<String, List<ComponentName>>()
        val launcherActivities: (String) -> List<ComponentName> = { pkg ->
            activityCache.getOrPut(pkg) {
                try {
                    launcherApps?.getActivityList(pkg, user)?.map { it.componentName }.orEmpty()
                } catch (e: Exception) {
                    emptyList()
                }
            }
        }

        // Claims per package, in role priority order.
        val claims = LinkedHashMap<String, MutableList<Claim>>()
        for (role in roles()) {
            try {
                val claim = resolveRole(pm, role, launcherActivities) ?: continue
                claims.getOrPut(claim.packageName) { ArrayList() }.add(claim)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to resolve the ${role.icon.key} app", e)
            }
        }
        if (launcherActivities(context.packageName).isNotEmpty()) {
            claims.getOrPut(context.packageName) { ArrayList() }.add(Claim(Icon.ORCHARD, context.packageName, null))
        }

        val byComponent = HashMap<ComponentName, Icon>()
        val byPackage = HashMap<String, Icon>()
        for ((pkg, pkgClaims) in claims) {
            val activities = launcherActivities(pkg)
            if (activities.size <= 1) {
                byPackage[pkg] = pkgClaims.first().icon
                continue
            }
            // Several launcher entries in one package (e.g. "Phone" and "Contacts"): theme the
            // entries that match a role, or only the main entry if none can be matched.
            var matched = false
            for (claim in pkgClaims) {
                val component = claim.matchIn(activities) ?: continue
                if (component !in byComponent) {
                    byComponent[component] = claim.icon
                    matched = true
                }
            }
            if (!matched) {
                val main = pm.getLaunchIntentForPackage(pkg)?.component?.takeIf { it in activities }
                    ?: activities.first()
                byComponent[main] = pkgClaims.first().icon
            }
        }
        if (DEBUG) Log.d(TAG, "Role mapping: packages=$byPackage components=$byComponent")
        return Mapping(byComponent, byPackage)
    }

    private fun resolveRole(
        pm: PackageManager,
        role: Role,
        launcherActivities: (String) -> List<ComponentName>,
    ): Claim? {
        fun usable(info: ActivityInfo?): Boolean = info != null &&
            info.packageName != context.packageName &&
            !isResolver(info) &&
            launcherActivities(info.packageName).isNotEmpty()

        // 1. An explicit default (e.g. the default SMS app).
        role.explicitDefault?.invoke()?.let { pkg ->
            if (pkg != context.packageName && launcherActivities(pkg).isNotEmpty()) {
                return Claim(role.icon, pkg, null)
            }
        }
        // 2. The default handler chosen by the user / system (the browser role, default dialer...).
        for (intent in role.intents) {
            val info = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
            if (usable(info)) return Claim(role.icon, info!!.packageName, info)
        }
        // 3. No single default: pick a well-known package, then a preinstalled app. Third-party
        //    apps keep their own icons unless the user made them the default handler.
        for (intent in role.intents) {
            val candidates = pm.queryIntentActivities(intent, 0)
                .mapNotNull { it.activityInfo }
                .filter { usable(it) }
                .distinctBy { it.packageName }
            if (candidates.isEmpty()) continue
            role.packages.firstNotNullOfOrNull { pkg -> candidates.firstOrNull { it.packageName == pkg } }
                ?.let { return Claim(role.icon, it.packageName, it) }
            candidates.firstOrNull { (it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }
                ?.let { return Claim(role.icon, it.packageName, it) }
        }
        // 4. Well-known packages that do not declare the intent.
        return role.packages
            .firstOrNull { it != context.packageName && launcherActivities(it).isNotEmpty() }
            ?.let { Claim(role.icon, it, null) }
    }

    private fun isResolver(info: ActivityInfo): Boolean =
        info.packageName == "android" || info.name.endsWith(".ResolverActivity") ||
            info.name.endsWith(".ChooserActivity")

    /** Roles in priority order: a package claimed by an earlier role keeps that icon. */
    private fun roles(): List<Role> {
        fun main(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)
        return listOf(
            Role(
                Icon.SETTINGS,
                listOf(Intent(Settings.ACTION_SETTINGS)),
                listOf("com.android.settings"),
            ),
            Role(
                Icon.PHONE,
                listOf(Intent(Intent.ACTION_DIAL, Uri.parse("tel:")), Intent(Intent.ACTION_DIAL)),
                listOf(
                    "com.google.android.dialer",
                    "com.android.dialer",
                    "com.samsung.android.dialer",
                ),
            ),
            Role(
                Icon.MESSAGES,
                listOf(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")), main(Intent.CATEGORY_APP_MESSAGING)),
                listOf(
                    "com.google.android.apps.messaging",
                    "com.android.messaging",
                    "com.samsung.android.messaging",
                    "com.android.mms",
                ),
                explicitDefault = { runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull() },
            ),
            Role(
                Icon.CONTACTS,
                listOf(main(Intent.CATEGORY_APP_CONTACTS)),
                listOf(
                    "com.google.android.contacts",
                    "com.android.contacts",
                    "com.samsung.android.app.contacts",
                ),
            ),
            Role(
                Icon.CAMERA,
                listOf(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), Intent(MediaStore.ACTION_IMAGE_CAPTURE)),
                listOf(
                    "com.google.android.GoogleCamera",
                    "com.android.camera2",
                    "com.android.camera",
                    "com.sec.android.app.camera",
                ),
            ),
            Role(
                Icon.PHOTOS,
                listOf(main(Intent.CATEGORY_APP_GALLERY)),
                listOf(
                    "com.google.android.apps.photos",
                    "com.google.android.apps.photosgo",
                    "com.android.gallery3d",
                    "com.sec.android.gallery3d",
                    "com.miui.gallery",
                ),
            ),
            Role(
                Icon.CLOCK,
                listOf(Intent(AlarmClock.ACTION_SHOW_ALARMS)),
                listOf(
                    "com.google.android.deskclock",
                    "com.android.deskclock",
                    "com.sec.android.app.clockpackage",
                ),
            ),
            Role(
                Icon.CALENDAR,
                listOf(main(Intent.CATEGORY_APP_CALENDAR)),
                listOf(
                    "com.google.android.calendar",
                    "com.android.calendar",
                    "com.samsung.android.calendar",
                ),
            ),
            Role(
                Icon.CALCULATOR,
                listOf(main(Intent.CATEGORY_APP_CALCULATOR)),
                listOf(
                    "com.google.android.calculator",
                    "com.android.calculator2",
                    "com.sec.android.app.popupcalculator",
                    "com.miui.calculator",
                ),
            ),
            Role(
                Icon.FILES,
                listOf(main(CATEGORY_APP_FILES)),
                listOf(
                    "com.google.android.apps.nbu.files",
                    "com.google.android.documentsui",
                    "com.android.documentsui",
                    "com.sec.android.app.myfiles",
                ),
            ),
            Role(
                Icon.BROWSER,
                listOf(
                    Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")).addCategory(Intent.CATEGORY_BROWSABLE),
                    main(Intent.CATEGORY_APP_BROWSER),
                ),
                listOf(
                    "com.android.chrome",
                    "org.chromium.chrome",
                    "com.android.browser",
                    "com.sec.android.app.sbrowser",
                ),
            ),
            Role(
                Icon.MAPS,
                listOf(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=")), main(Intent.CATEGORY_APP_MAPS)),
                listOf("com.google.android.apps.maps"),
            ),
            Role(
                Icon.MAIL,
                listOf(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")), main(Intent.CATEGORY_APP_EMAIL)),
                listOf(
                    "com.google.android.gm",
                    "com.android.email",
                    "com.samsung.android.email.provider",
                ),
            ),
            Role(
                Icon.MUSIC,
                listOf(main(Intent.CATEGORY_APP_MUSIC)),
                listOf(
                    "com.google.android.apps.youtube.music",
                    "com.android.music",
                    "com.sec.android.app.music",
                ),
            ),
            Role(
                Icon.STORE,
                listOf(main(Intent.CATEGORY_APP_MARKET), Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=android"))),
                listOf("com.android.vending"),
            ),
            Role(
                Icon.WEATHER,
                listOf(main(CATEGORY_APP_WEATHER)),
                listOf(
                    "com.google.android.apps.weather",
                    "com.sec.android.daemonapp",
                    "com.miui.weather2",
                    "net.oneplus.weather",
                ),
            ),
            Role(
                Icon.NOTES,
                listOf(Intent(ACTION_CREATE_NOTE)),
                listOf(
                    "com.google.android.keep",
                    "com.samsung.android.app.notes",
                    "com.miui.notes",
                ),
            ),
            Role(
                Icon.RECORDER,
                listOf(Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)),
                listOf(
                    "com.google.android.apps.recorder",
                    "com.sec.android.app.voicenote",
                    "com.android.soundrecorder",
                    "com.miui.soundrecorder",
                ),
            ),
            // No standard intents for the roles below: well-known packages only.
            Role(
                Icon.REMINDERS,
                emptyList(),
                listOf(
                    "com.google.android.apps.tasks",
                    "com.samsung.android.app.reminder",
                ),
            ),
            Role(
                Icon.WALLET,
                emptyList(),
                listOf(
                    "com.google.android.apps.walletnfcrel",
                    "com.samsung.android.spay",
                ),
            ),
            Role(
                Icon.HEALTH,
                emptyList(),
                listOf(
                    "com.google.android.apps.fitness",
                    "com.sec.android.app.shealth",
                    "com.google.android.apps.healthdata",
                    "com.fitbit.FitbitMobile",
                ),
            ),
            Role(
                Icon.PODCASTS,
                emptyList(),
                listOf("com.google.android.apps.podcasts"),
            ),
        )
    }

    override fun close() {}

    companion object {
        private const val TAG = "IosIconTheme"
        private const val DEBUG = false

        /** Bump when the artwork changes so that cached icons are re-rendered. */
        private const val ARTWORK_VERSION = 2

        /**
         * Bump when the Orchard labels change (see [Icon.labelResId]): the labels are cached with
         * the icons, so this rebuilds the icon cache too.
         */
        private const val LABELS_VERSION = 1

        // Intent constants added after the min SDK, spelled out.
        private const val CATEGORY_APP_FILES = "android.intent.category.APP_FILES"
        private const val CATEGORY_APP_WEATHER = "android.intent.category.APP_WEATHER"
        private const val ACTION_CREATE_NOTE = "android.intent.action.CREATE_NOTE"

        @JvmField
        val INSTANCE = MainThreadInitializedObject(::IosIconTheme)
    }
}

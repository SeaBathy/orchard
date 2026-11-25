package app.lawnchair.ios.widgets

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.BaseColumns
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import com.android.launcher3.R
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Orchard small Photos widget (2x2): a "Featured Photo" from the phone's pictures, filling the
 * card, with its date as caption ("On This Day" for a photo taken on today's date in an earlier
 * year). [IosPhotosMediumWidgetProvider] is the medium (4x2) variant with one wide photo; both
 * share everything below. Tapping the photo opens it in the gallery app.
 *
 * Photos: MediaStore images (screenshots left out when there are other pictures), newest first.
 * Every 4 hours (00:00, 04:00, 08:00... local time) each widget picks another one; on even slots
 * of a day with "On This Day" photos it picks one of those. The pick is remembered per widget and
 * slot ([IosPhotosStore]), so re-renders in between (resize, locale change, reboot) keep it.
 *
 * Access: READ_MEDIA_IMAGES (Android 13+), the "Selected photos" partial access of Android 14+
 * (READ_MEDIA_VISUAL_USER_SELECTED: MediaStore then only returns the chosen pictures) or
 * READ_EXTERNAL_STORAGE (Android 12 and lower). It's never requested automatically: without it
 * (or with partial access but nothing selected) the widget shows "Tap to choose photos", which
 * opens [IosPhotosPermissionActivity]; that's also the widgets' optional configure activity.
 *
 * Bitmaps: decoded off the main thread (goAsync + a dedicated thread) with a sample size close to
 * the target, then centre-cropped to the card's proportions at no more than 600 px on the longest
 * side (at most ~1.4 MB, far below the RemoteViews bitmap limit of 1.5x the screen area).
 * The refresh is an inexact, non-wakeup alarm at the next 4 hour slot, re-armed after each update
 * and cancelled once the last photo widget is removed.
 */
open class IosPhotosWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            Intent.ACTION_LOCALE_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            ACTION_REFRESH,
            -> enqueueUpdate(this, context)

            else -> super.onReceive(context, intent)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        IosPhotosStore(context).delete(appWidgetIds)
    }

    override fun onDisabled(context: Context) {
        // The last widget of this size is gone: the update cancels the refresh alarm unless
        // widgets of the other size still exist.
        enqueueUpdate(this, context)
    }

    internal enum class PhotoAccess { NONE, PARTIAL, FULL }

    private class Photo(val id: Long, val takenAt: Long, val orientation: Int)

    companion object {
        private const val TAG = "IosPhotosWidget"

        private const val ACTION_REFRESH = "app.lawnchair.ios.widgets.action.REFRESH_PHOTOS"

        private const val REQUEST_REFRESH = 0x105CF070
        private const val REQUEST_OPEN_PHOTO = 0x105CF071
        private const val REQUEST_PERMISSION = 0x105CF072
        private const val REQUEST_OPEN_GALLERY = 0x105CF073

        /** A new featured photo every this many hours, aligned to local midnight. */
        private const val SLOT_HOURS = 4
        private const val SLOTS_PER_DAY = 24 / SLOT_HOURS

        /** Newest photos considered (keeps the query and the memory use bounded). */
        private const val MAX_CANDIDATES = 3000

        /** Photos tried per widget before giving up (deleted or undecodable files). */
        private const val MAX_ATTEMPTS = 3

        /** Longest side of the rendered photo; well under the RemoteViews bitmap memory limit. */
        private const val MAX_BITMAP_SIDE_PX = 600
        private const val MIN_BITMAP_SIDE_PX = 200

        /** Nominal card sizes (dp) the photo is rendered for, see the widget layouts. */
        private const val SMALL_CARD_DP = 170f
        private const val MEDIUM_CARD_WIDTH_DP = 364f

        /** Proportions of the medium card (ios_widget_card_bounds_medium). */
        private const val MEDIUM_ASPECT = 2.1f

        /** Card corner radius (ios_widget_corner_radius), only drawn into the photo before API 31. */
        private const val CORNER_DP = 22f

        private const val MIN_REFRESH_DELAY_MS = 60_000L

        /**
         * How long a broadcast is kept alive (goAsync) while its update runs. Kept under the
         * 10 s limit of foreground broadcasts; a slow decode simply finishes afterwards.
         */
        private const val BROADCAST_HOLD_MS = 8_000L

        /** Serial, so updates never overlap; not a launcher executor, as decoding blocks. */
        private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "IosPhotosWidget").apply { isDaemon = true }
        }

        /** True while an update is queued but hasn't started yet (it covers later requests). */
        private val updateQueued = AtomicBoolean(false)

        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        /** Re-renders all photo widgets (e.g. after photo access changed). */
        fun requestUpdate(context: Context) {
            context.sendBroadcast(
                Intent(context, IosPhotosWidgetProvider::class.java).setAction(ACTION_REFRESH),
            )
        }

        /** The photo access the app has right now. */
        internal fun photoAccess(context: Context): PhotoAccess {
            fun granted(permission: String) =
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            return when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    when {
                        granted(Manifest.permission.READ_MEDIA_IMAGES) -> PhotoAccess.FULL
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                            granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> PhotoAccess.PARTIAL
                        else -> PhotoAccess.NONE
                    }
                granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> PhotoAccess.FULL
                else -> PhotoAccess.NONE
            }
        }

        /** The permissions to request for photo access on this Android version. */
        internal fun permissionsToRequest(): Array<String> = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        private fun enqueueUpdate(receiver: BroadcastReceiver, context: Context) {
            if (!updateQueued.compareAndSet(false, true)) return
            val appContext = context.applicationContext
            val pendingResult = receiver.goAsync()
            val finished = AtomicBoolean(false)
            val finish = Runnable {
                if (finished.compareAndSet(false, true)) pendingResult?.finish()
            }
            mainHandler.postDelayed(finish, BROADCAST_HOLD_MS)
            executor.execute {
                updateQueued.set(false)
                try {
                    updateAll(appContext)
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Failed to update photo widgets", e)
                } finally {
                    mainHandler.removeCallbacks(finish)
                    finish.run()
                }
            }
        }

        @WorkerThread
        private fun updateAll(context: Context) {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val smallIds = IosWidgetUtils.appWidgetIds(context, IosPhotosWidgetProvider::class.java)
            val mediumIds = IosWidgetUtils.appWidgetIds(context, IosPhotosMediumWidgetProvider::class.java)
            val store = IosPhotosStore(context)
            if (smallIds.isEmpty() && mediumIds.isEmpty()) {
                alarmManager?.cancel(refreshPendingIntent(context))
                store.clear()
                return
            }

            val access = photoAccess(context)
            val photos = if (access == PhotoAccess.NONE) emptyList() else queryPhotos(context)
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val slot = slotOf(now, zone)
            val manager = AppWidgetManager.getInstance(context)
            for ((ids, medium) in listOf(smallIds to false, mediumIds to true)) {
                for (id in ids) {
                    val views = renderWidget(context, store, id, medium, access, photos, slot, zone)
                    try {
                        manager.updateAppWidget(id, views)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Couldn't update photo widget $id", e)
                    }
                }
            }

            if (photos.isEmpty()) {
                // Nothing to rotate until access is granted or photos appear (re-checked by the
                // next update: tapping the widget, the permission screen, locale or boot).
                alarmManager?.cancel(refreshPendingIntent(context))
                return
            }
            val triggerAt = nextSlotStart(now, zone).coerceAtLeast(now + MIN_REFRESH_DELAY_MS)
            alarmManager?.set(AlarmManager.RTC, triggerAt, refreshPendingIntent(context))
        }

        @WorkerThread
        private fun renderWidget(
            context: Context,
            store: IosPhotosStore,
            appWidgetId: Int,
            medium: Boolean,
            access: PhotoAccess,
            photos: List<Photo>,
            slot: Long,
            zone: ZoneId,
        ): RemoteViews {
            if (photos.isNotEmpty()) {
                for (attempt in 0 until MAX_ATTEMPTS) {
                    val photo = choose(store, appWidgetId, photos, slot, zone, attempt)
                    val bitmap = decode(context, photo, medium) ?: continue
                    store.save(appWidgetId, slot, photo.id)
                    return photoViews(context, medium, photo, bitmap, zone)
                }
            }
            return emptyViews(context, medium, access, photos.isEmpty())
        }

        /** The photo of [appWidgetId] for this slot: the remembered one, else a new pick. */
        private fun choose(
            store: IosPhotosStore,
            appWidgetId: Int,
            photos: List<Photo>,
            slot: Long,
            zone: ZoneId,
            attempt: Int,
        ): Photo {
            if (attempt == 0) {
                val remembered = store.chosen(appWidgetId)
                if (remembered != null && remembered.first == slot) {
                    photos.firstOrNull { it.id == remembered.second }?.let { return it }
                }
            }
            // Deterministic per widget and slot, different for each widget.
            val random = Random(slot * 7_919L + appWidgetId * 31L + attempt)
            val today = LocalDate.now(zone)
            val onThisDay = if (attempt == 0 && slot % 2 == 0L) photos.filter { isOnThisDay(it, today, zone) } else emptyList()
            val pool = onThisDay.ifEmpty { photos }
            return pool[random.nextInt(pool.size)]
        }

        private fun isOnThisDay(photo: Photo, today: LocalDate, zone: ZoneId): Boolean {
            if (photo.takenAt <= 0L) return false
            val date = Instant.ofEpochMilli(photo.takenAt).atZone(zone).toLocalDate()
            return date.year < today.year && date.monthValue == today.monthValue && date.dayOfMonth == today.dayOfMonth
        }

        /** Index of the 4 hour slot containing [now], counted from the epoch in local time. */
        private fun slotOf(now: Long, zone: ZoneId): Long {
            val time = Instant.ofEpochMilli(now).atZone(zone)
            return time.toLocalDate().toEpochDay() * SLOTS_PER_DAY + time.hour / SLOT_HOURS
        }

        private fun nextSlotStart(now: Long, zone: ZoneId): Long {
            val time = Instant.ofEpochMilli(now).atZone(zone)
            val nextSlotHour = (time.hour / SLOT_HOURS + 1) * SLOT_HOURS
            return time.toLocalDate().atStartOfDay(zone).plusHours(nextSlotHour.toLong()).toInstant().toEpochMilli()
        }

        @WorkerThread
        private fun queryPhotos(context: Context): List<Photo> {
            val bucket = MediaStore.MediaColumns.BUCKET_DISPLAY_NAME
            val notScreenshots = "($bucket IS NULL OR $bucket NOT LIKE '%screenshot%')"
            return readPhotos(context, notScreenshots).ifEmpty { readPhotos(context, null) }
        }

        @WorkerThread
        private fun readPhotos(context: Context, selection: String?): List<Photo> {
            val projection = arrayOf(
                BaseColumns._ID,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.ORIENTATION,
            )
            val result = ArrayList<Photo>()
            try {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    null,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC",
                )?.use { cursor ->
                    while (result.size < MAX_CANDIDATES && cursor.moveToNext()) {
                        val taken = if (cursor.isNull(1)) 0L else cursor.getLong(1)
                        val added = if (cursor.isNull(2)) 0L else cursor.getLong(2) * 1000L
                        result += Photo(
                            id = cursor.getLong(0),
                            takenAt = if (taken > 0L) taken else added,
                            orientation = if (cursor.isNull(3)) 0 else cursor.getInt(3),
                        )
                    }
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Photo access revoked", e)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to query photos", e)
            }
            return result
        }

        /** Width and height (px) the photo is rendered at. */
        private fun targetSize(context: Context, medium: Boolean): Pair<Int, Int> {
            val density = context.resources.displayMetrics.density
            return if (medium) {
                val width = (MEDIUM_CARD_WIDTH_DP * density).roundToInt().coerceIn(MIN_BITMAP_SIDE_PX, MAX_BITMAP_SIDE_PX)
                width to (width / MEDIUM_ASPECT).roundToInt()
            } else {
                val side = (SMALL_CARD_DP * density).roundToInt().coerceIn(MIN_BITMAP_SIDE_PX, MAX_BITMAP_SIDE_PX)
                side to side
            }
        }

        @WorkerThread
        private fun decode(context: Context, photo: Photo, medium: Boolean): Bitmap? {
            val (width, height) = targetSize(context, medium)
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photo.id)
            val decoded = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    decodeWithImageDecoder(context, uri, width, height)
                } else {
                    decodeLegacy(context, uri, photo.orientation, width, height)
                }
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't decode photo ${photo.id}: ${e.message}")
                null
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't decode photo ${photo.id}", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Photo ${photo.id} too large to decode")
                null
            } ?: return null

            // Before API 31 the card doesn't clip its content: round the photo's corners to match.
            val cardHeightDp = if (medium) MEDIUM_CARD_WIDTH_DP / MEDIUM_ASPECT else SMALL_CARD_DP
            val cornerPx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0f else CORNER_DP / cardHeightDp * height
            return try {
                cropToCard(decoded, width, height, cornerPx)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't render photo ${photo.id}", e)
                null
            } finally {
                decoded.recycle()
            }
        }

        @RequiresApi(Build.VERSION_CODES.P)
        private fun decodeWithImageDecoder(context: Context, uri: Uri, width: Int, height: Int): Bitmap {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            // ImageDecoder applies the EXIF orientation itself.
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                decoder.setTargetSampleSize(sampleSize(info.size.width, info.size.height, width, height))
            }
        }

        private fun decodeLegacy(context: Context, uri: Uri, orientation: Int, width: Int, height: Int): Bitmap? {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsStream = resolver.openInputStream(uri) ?: return null
            boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, width, height)
            }
            val stream = resolver.openInputStream(uri) ?: return null
            val bitmap = stream.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
            if (orientation % 360 == 0) return bitmap
            val matrix = Matrix().apply { postRotate(orientation.toFloat()) }
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        }

        /**
         * Largest power of two that keeps the decoded image at least as big as the target in both
         * directions, whatever the orientation (short side against the target's long side).
         */
        private fun sampleSize(width: Int, height: Int, targetWidth: Int, targetHeight: Int): Int {
            val shortSide = min(width, height)
            val needed = max(targetWidth, targetHeight).coerceAtLeast(1)
            var sample = 1
            while (shortSide / (sample * 2) >= needed) sample *= 2
            return sample
        }

        /** [source] scaled and centre-cropped to exactly [width] x [height], corners rounded. */
        private fun cropToCard(source: Bitmap, width: Int, height: Int, cornerPx: Float): Bitmap {
            val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val scale = max(width.toFloat() / source.width, height.toFloat() / source.height)
            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate((width - source.width * scale) / 2f, (height - source.height * scale) / 2f)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val canvas = Canvas(output)
            if (cornerPx > 0f) {
                paint.shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(matrix)
                }
                canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), cornerPx, cornerPx, paint)
            } else {
                canvas.drawBitmap(source, matrix, paint)
            }
            return output
        }

        private fun photoViews(context: Context, medium: Boolean, photo: Photo, bitmap: Bitmap, zone: ZoneId): RemoteViews {
            val views = RemoteViews(context.packageName, layoutOf(medium))
            // Always set every state explicitly: hosts re-apply updates onto the existing views.
            views.setViewVisibility(R.id.ios_widget_photos_empty, View.GONE)
            views.setViewVisibility(R.id.ios_widget_photos_image, View.VISIBLE)
            views.setViewVisibility(R.id.ios_widget_photos_scrim, View.VISIBLE)
            views.setViewVisibility(R.id.ios_widget_photos_caption, View.VISIBLE)
            views.setImageViewBitmap(R.id.ios_widget_photos_image, bitmap)

            val title = context.getString(
                if (isOnThisDay(photo, LocalDate.now(zone), zone)) {
                    R.string.ios_widget_photos_on_this_day
                } else {
                    R.string.ios_widget_photos_featured
                },
            )
            views.setTextViewText(R.id.ios_widget_photos_title, title)
            if (photo.takenAt > 0L) {
                val date = DateUtils.formatDateTime(
                    context,
                    photo.takenAt,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR,
                )
                views.setViewVisibility(R.id.ios_widget_photos_date, View.VISIBLE)
                views.setTextViewText(R.id.ios_widget_photos_date, date)
                views.setContentDescription(
                    android.R.id.background,
                    context.getString(R.string.ios_widget_photos_content_description, title, date),
                )
            } else {
                views.setViewVisibility(R.id.ios_widget_photos_date, View.GONE)
                views.setContentDescription(android.R.id.background, title)
            }
            val open = openPhotoPendingIntent(context, photo) ?: galleryPendingIntent(context)
            open?.let { views.setOnClickPendingIntent(android.R.id.background, it) }
            return views
        }

        /** "Tap to choose photos" without access (or nothing selected), else "No Photos". */
        private fun emptyViews(context: Context, medium: Boolean, access: PhotoAccess, noPhotos: Boolean): RemoteViews {
            val views = RemoteViews(context.packageName, layoutOf(medium))
            views.setViewVisibility(R.id.ios_widget_photos_image, View.GONE)
            views.setViewVisibility(R.id.ios_widget_photos_scrim, View.GONE)
            views.setViewVisibility(R.id.ios_widget_photos_caption, View.GONE)
            views.setViewVisibility(R.id.ios_widget_photos_empty, View.VISIBLE)
            val chooseMore = access != PhotoAccess.FULL && noPhotos
            val message = context.getString(
                if (chooseMore || access == PhotoAccess.NONE) R.string.ios_widget_photos_choose else R.string.ios_widget_photos_empty,
            )
            views.setTextViewText(R.id.ios_widget_photos_message, message)
            views.setContentDescription(android.R.id.background, message)
            val click = if (chooseMore || access == PhotoAccess.NONE) {
                permissionPendingIntent(context)
            } else {
                galleryPendingIntent(context) ?: permissionPendingIntent(context)
            }
            views.setOnClickPendingIntent(android.R.id.background, click)
            return views
        }

        private fun layoutOf(medium: Boolean) =
            if (medium) R.layout.ios_widget_photos_medium else R.layout.ios_widget_photos

        private fun openPhotoPendingIntent(context: Context, photo: Photo): PendingIntent? {
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photo.id)
            val view = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            return IosWidgetUtils.activityPendingIntent(context, REQUEST_OPEN_PHOTO, view)
        }

        private fun galleryPendingIntent(context: Context): PendingIntent? = IosWidgetUtils.activityPendingIntent(
            context,
            REQUEST_OPEN_GALLERY,
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY),
        )

        private fun permissionPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_PERMISSION,
            Intent(context, IosPhotosPermissionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun refreshPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_REFRESH,
            Intent(context, IosPhotosWidgetProvider::class.java).setAction(ACTION_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** Orchard medium Photos widget (4x2): [IosPhotosWidgetProvider] with one wide photo. */
class IosPhotosMediumWidgetProvider : IosPhotosWidgetProvider()

/** The photo each widget shows and the 4 hour slot it was picked for, in private preferences. */
internal class IosPhotosStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** (slot, photo id) of the widget's current photo, if any. */
    fun chosen(appWidgetId: Int): Pair<Long, Long>? {
        val parts = prefs.getString(key(appWidgetId), null)?.split(':') ?: return null
        if (parts.size != 2) return null
        val slot = parts[0].toLongOrNull() ?: return null
        val photoId = parts[1].toLongOrNull() ?: return null
        return slot to photoId
    }

    fun save(appWidgetId: Int, slot: Long, photoId: Long) {
        val value = "$slot:$photoId"
        if (prefs.getString(key(appWidgetId), null) == value) return
        prefs.edit { putString(key(appWidgetId), value) }
    }

    fun delete(appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        prefs.edit { appWidgetIds.forEach { remove(key(it)) } }
    }

    fun clear() {
        if (prefs.all.isEmpty()) return
        prefs.edit { clear() }
    }

    private companion object {
        const val PREFS_NAME = "ios_widget_photos"

        fun key(appWidgetId: Int) = "widget_$appWidgetId"
    }
}

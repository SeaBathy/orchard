package app.lawnchair.ios.settings

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import android.util.Log
import androidx.annotation.WorkerThread

/** Internal storage as shown on Orchard's Storage page. */
class IosStorageSummary(
    val total: Long,
    val free: Long,
    /** Categories and per-app sizes are only known with usage access. */
    val detailed: Boolean,
    val apps: Long,
    val photosVideos: Long,
    val audio: Long,
    /** Package name to bytes (app + data + cache), biggest first. */
    val topApps: List<Pair<String, Long>>,
) {
    val used: Long get() = (total - free).coerceAtLeast(0L)
    val systemOther: Long get() = (used - apps - photosVideos - audio).coerceAtLeast(0L)
}

/**
 * StorageStatsManager: total and free bytes are open to every app; the media categories and other
 * apps' sizes need usage access.
 */
object IosStorageStats {
    private const val TAG = "IosStorageStats"

    @WorkerThread
    fun totalAndFree(context: Context): Pair<Long, Long> {
        val stats = context.getSystemService(StorageStatsManager::class.java)
        return runCatching {
            stats!!.getTotalBytes(StorageManager.UUID_DEFAULT) to stats.getFreeBytes(StorageManager.UUID_DEFAULT)
        }.getOrNull() ?: runCatching {
            val fs = StatFs(Environment.getDataDirectory().path)
            fs.totalBytes to fs.availableBytes
        }.getOrDefault(0L to 0L)
    }

    @WorkerThread
    fun read(context: Context, detailed: Boolean): IosStorageSummary {
        val (total, free) = totalAndFree(context)
        if (!detailed) return IosStorageSummary(total, free, false, 0L, 0L, 0L, emptyList())
        val stats = context.getSystemService(StorageStatsManager::class.java)
            ?: return IosStorageSummary(total, free, false, 0L, 0L, 0L, emptyList())
        val user = Process.myUserHandle()
        val external = runCatching { stats.queryExternalStatsForUser(StorageManager.UUID_DEFAULT, user) }
            .onFailure { Log.w(TAG, "No media sizes", it) }
            .getOrNull()
        @Suppress("DEPRECATION")
        val packages = runCatching { context.packageManager.getInstalledApplications(0) }.getOrDefault(emptyList())
        val sizes = packages.mapNotNull { info ->
            if (info.storageUuid != StorageManager.UUID_DEFAULT) return@mapNotNull null
            runCatching {
                val s = stats.queryStatsForPackage(StorageManager.UUID_DEFAULT, info.packageName, user)
                info.packageName to (s.appBytes + s.dataBytes)
            }.getOrNull()
        }.sortedByDescending { it.second }
        val appsBytes = sizes.sumOf { it.second }
        return IosStorageSummary(
            total = total,
            free = free,
            detailed = sizes.isNotEmpty() || external != null,
            apps = appsBytes,
            photosVideos = external?.let { it.imageBytes + it.videoBytes } ?: 0L,
            audio = external?.audioBytes ?: 0L,
            topApps = sizes.take(25),
        )
    }
}

package org.vpet.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Foreground service that downloads (or imports) the animation pack and installs it, so it goes
 * on while the app is in the background or the screen is off.
 */
class AssetDownloadService : Service() {

    /** One run of the worker; [pause] and [discard] ask it to end. */
    private class Job(val allowMetered: Boolean, val import: Uri?) {
        @Volatile var pause = false
        @Volatile var discard = false
        @Volatile var reason: String? = null
        val stopped get() = pause || discard
    }

    private var job: Job? = null
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(Job(intent.getBooleanExtra(EXTRA_METERED, false), intent.data))
            ACTION_PAUSE -> job?.apply { pause = true } ?: stopSelf()
            ACTION_DISCARD -> {
                val running = job
                if (running != null) {
                    running.discard = true
                } else {
                    discardDownload()
                    getSystemService(NotificationManager::class.java).cancel(RESULT_ID)
                    AssetState.post(AssetState.of(applicationContext))
                    stopSelf()
                }
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start(next: Job) {
        try {
            foreground("Preparing…", 0, 0)
        } catch (e: Exception) {
            // Android 15 refuses once the day's dataSync allowance is used up.
            AssetState.post(AssetState.Failed("Android does not allow a download right now: ${e.message}"))
            stopSelf()
            return
        }
        val previous = worker
        if (job?.stopped == false) return // already running
        job = next
        getSystemService(NotificationManager::class.java).cancel(RESULT_ID)
        AssetState.post(AssetState.Connecting)
        worker = thread(name = "vpet-assets") {
            previous?.join()
            val wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vpet:assets")
            wakeLock.acquire(2 * 60 * 60 * 1000L)
            try {
                val finished = if (next.import != null) import(next, next.import) else download(next)
                if (finished) {
                    AssetState.post(AssetState.Ready)
                    result("Animations ready", "Loris can come out to play.")
                }
            } catch (e: Exception) {
                android.util.Log.e("VPetMobile", "Asset setup failed", e)
                if (!next.stopped) {
                    val message = e.message ?: e.javaClass.simpleName
                    AssetState.post(AssetState.Failed(message))
                    result("Animation setup stopped", message)
                }
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
                finishStopped(next)
                android.os.Handler(mainLooper).post {
                    if (job === next) {
                        job = null
                        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun finishStopped(done: Job) {
        if (done.import != null && done.stopped) {
            // A stopped import leaves any unfinished download alone.
            AssetState.post(if (AssetInstaller.isReady(this)) AssetState.Ready else AssetState.Missing)
        } else if (done.discard) {
            discardDownload()
            AssetState.post(if (AssetInstaller.isReady(this)) AssetState.Ready else AssetState.Missing)
        } else if (done.pause) {
            val saved = SegmentedDownload.savedBytes(AssetState.zipFile(this))
            val zip = AssetState.zipFile(this)
            val bytes = saved ?: zip.length().let { it to it }
            AssetState.post(AssetState.Paused(bytes.first, bytes.second, done.reason))
            result("Download paused", done.reason ?: "Tap Resume to continue.", resume = true)
        }
    }

    private fun discardDownload() {
        val zip = AssetState.zipFile(this)
        SegmentedDownload("", zip).discard()
    }

    // ── Download ─────────────────────────────────────────────────────────────

    private class Manifest(val url: String, val size: Long, val sha256: String)

    private fun manifest(): Manifest {
        val address = BuildConfig.ASSET_MANIFEST_URL
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        try {
            val code = connection.responseCode
            if (code == 404) throw IOException("The animation pack is not published yet (HTTP 404)")
            if (code != 200) throw IOException("HTTP $code while asking for the animation pack")
            val json = JSONObject(connection.inputStream.bufferedReader().readText())
            return Manifest(
                URL(URL(address), json.getString("file")).toString(),
                json.getLong("size"),
                json.getString("sha256")
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun download(job: Job): Boolean {
        val zip = AssetState.zipFile(this)
        val manifest = manifest()
        val saved = SegmentedDownload.savedBytes(zip)?.first ?: zip.length()
        // The zip plus the unpacked files (about the same size) must fit.
        requireSpace(manifest.size * 2 - saved + 200_000_000)

        val connectivity = getSystemService(ConnectivityManager::class.java)
        var shownAt = 0L
        var sampledAt = System.nanoTime()
        var sampled = -1L
        var speed = 0L
        val finished = SegmentedDownload(manifest.url, zip).run({ job.stopped }) { done, total ->
            val now = System.nanoTime()
            if (sampled < 0) sampled = done
            if (now - sampledAt >= 1_000_000_000) {
                speed = (done - sampled) * 1_000_000_000 / (now - sampledAt)
                sampled = done
                sampledAt = now
            }
            if (now - shownAt >= 500_000_000) {
                shownAt = now
                if (!job.allowMetered && connectivity.isActiveNetworkMetered) {
                    job.reason = "Paused on mobile data. Open VPet to continue."
                    job.pause = true
                }
                AssetState.post(AssetState.Downloading(done, total, speed))
                foreground(
                    "${formatBytes(done)} / ${formatBytes(total)} · ${formatBytes(speed)}/s " +
                        formatEta(total - done, speed),
                    done, total
                )
            }
        }
        if (!finished || job.stopped) return false

        AssetState.post(AssetState.Verifying)
        foreground("Checking the download…", 0, 0)
        val actual = sha256(job, zip) ?: return false
        if (zip.length() != manifest.size || !actual.equals(manifest.sha256, ignoreCase = true)) {
            zip.delete()
            throw IOException("The download is damaged. Download it again.")
        }
        if (!install(job, FileInputStream(zip), zip.length())) return false
        zip.delete()
        return true
    }

    private fun sha256(job: Job, file: File): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        file.inputStream().use { input ->
            while (true) {
                if (job.stopped) return null
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun import(job: Job, uri: Uri): Boolean {
        val size = contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1
        if (size > 0) requireSpace(size + 200_000_000)
        val input = contentResolver.openInputStream(uri) ?: throw IOException("Cannot open the file")
        val ok = install(job, input, size)
        if (ok) discardDownload()
        return ok
    }

    private fun requireSpace(bytes: Long) {
        if (filesDir.usableSpace < bytes) {
            throw IOException("Not enough space: ${formatBytes(bytes)} must be free")
        }
    }

    private fun install(job: Job, input: java.io.InputStream, total: Long): Boolean {
        var shownAt = 0L
        // Replacing the files under a running pet would break its animations.
        stopService(Intent(this, PetOverlayService::class.java))
        AssetState.post(AssetState.Installing(0, total))
        return input.use {
            AssetInstaller.install(this, it, { job.stopped }) { done ->
                val now = System.nanoTime()
                if (now - shownAt >= 500_000_000) {
                    shownAt = now
                    AssetState.post(AssetState.Installing(done, total))
                    foreground("Unpacking animations…", done, total)
                }
            }
        }
    }

    // ── Notifications ────────────────────────────────────────────────────────

    private fun builder(title: String, text: String): NotificationCompat.Builder {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Animation download", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
    }

    private fun pending(action: String, code: Int): PendingIntent {
        val intent = Intent(this, AssetDownloadService::class.java).setAction(action)
        // Resume keeps the "Wi-Fi only" choice: a metered connection is asked about in the app.
        return if (action == ACTION_START) {
            PendingIntent.getForegroundService(this, code, intent, PendingIntent.FLAG_IMMUTABLE)
        } else {
            PendingIntent.getService(this, code, intent, PendingIntent.FLAG_IMMUTABLE)
        }
    }

    private fun foreground(text: String, done: Long, total: Long) {
        val notification: Notification = builder("Getting Loris ready", text)
            .setOngoing(true)
            .setProgress(1000, if (total > 0) (done * 1000 / total).toInt() else 0, total <= 0)
            .addAction(0, "Pause", pending(ACTION_PAUSE, 1))
            .addAction(0, "Cancel", pending(ACTION_DISCARD, 2))
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, PROGRESS_ID, notification, type)
    }

    private fun result(title: String, text: String, resume: Boolean = false) {
        val notification = builder(title, text).setAutoCancel(true)
        if (resume) {
            notification.addAction(0, "Resume", pending(ACTION_START, 3))
                .addAction(0, "Cancel", pending(ACTION_DISCARD, 2))
        }
        getSystemService(NotificationManager::class.java).notify(RESULT_ID, notification.build())
    }

    /** Android 15 limits how long a dataSync service may run in a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        job?.apply {
            reason = "Android paused the download. Tap Resume to continue."
            pause = true
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        job?.pause = true
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "org.vpet.mobile.assets.START"
        private const val ACTION_PAUSE = "org.vpet.mobile.assets.PAUSE"
        private const val ACTION_DISCARD = "org.vpet.mobile.assets.DISCARD"
        private const val EXTRA_METERED = "allow_metered"
        private const val CHANNEL = "vpet_assets"
        private const val PROGRESS_ID = 2001
        private const val RESULT_ID = 2002

        private fun intent(context: Context, action: String) =
            Intent(context, AssetDownloadService::class.java).setAction(action)

        fun download(context: Context, allowMetered: Boolean) = ContextCompat.startForegroundService(
            context, intent(context, ACTION_START).putExtra(EXTRA_METERED, allowMetered)
        )

        fun import(context: Context, uri: Uri) = ContextCompat.startForegroundService(
            context,
            intent(context, ACTION_START).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )

        fun pause(context: Context) {
            context.startService(intent(context, ACTION_PAUSE))
        }

        fun discard(context: Context) {
            context.startService(intent(context, ACTION_DISCARD))
        }
    }
}

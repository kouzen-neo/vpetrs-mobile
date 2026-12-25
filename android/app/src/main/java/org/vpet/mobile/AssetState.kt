package org.vpet.mobile

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File

/** What the animations are doing, shared by the download service and the activity. */
sealed class AssetState {
    object Missing : AssetState()
    object Connecting : AssetState()
    class Downloading(val done: Long, val total: Long, val speed: Long) : AssetState()
    class Paused(val done: Long, val total: Long, val reason: String? = null) : AssetState()
    object Verifying : AssetState()
    class Installing(val done: Long, val total: Long) : AssetState()
    object Ready : AssetState()
    class Failed(val message: String) : AssetState()

    val busy get() = this is Connecting || this is Downloading || this is Verifying || this is Installing

    companion object {
        private val main = Handler(Looper.getMainLooper())

        @Volatile
        var current: AssetState? = null
            private set

        /** Set by the visible activity; called on the main thread. */
        var listener: (() -> Unit)? = null

        fun post(state: AssetState) {
            current = state
            main.post { listener?.invoke() }
        }

        fun zipFile(context: Context) = File(context.filesDir, "content/download/0000_core.zip")

        /** The live state, or what is on disk when nothing is running. */
        fun of(context: Context): AssetState {
            current?.takeIf { it.busy || it is Failed || it is Paused }?.let { return it }
            SegmentedDownload.savedBytes(zipFile(context))?.let { (done, total) -> return Paused(done, total) }
            return if (AssetInstaller.isReady(context)) Ready else Missing
        }
    }
}

fun formatBytes(bytes: Long) =
    if (bytes >= 1_000_000_000) "%.2f GB".format(bytes / 1e9) else "%.0f MB".format(bytes / 1e6)

fun formatEta(remaining: Long, speed: Long): String {
    if (speed <= 0) return ""
    val seconds = remaining / speed
    return if (seconds < 60) "${seconds}s left" else "${seconds / 60}m ${seconds % 60}s left"
}

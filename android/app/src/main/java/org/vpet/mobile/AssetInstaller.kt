package org.vpet.mobile

import android.content.Context
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Unpacks a `0000_core.zip` (downloaded or picked by the user). Blocking. */
object AssetInstaller {
    private const val PREF_VERSION = "assets_version"

    private val requiredFiles = listOf(
        "info.lps",
        "pet/vup/SideHide_Left_Main",
        "pet/vup/Gift",
        "photo",
        "image/food/三明治.png"
    )

    fun coreDir(context: Context) = File(context.filesDir, "content/0000_core")

    fun isReady(context: Context) =
        prefs(context).getInt(PREF_VERSION, 0) >= BuildConfig.ASSETS_VERSION &&
            isComplete(coreDir(context))

    private fun isComplete(dir: File) = requiredFiles.all { File(dir, it).exists() }

    /**
     * Unpacks into a staging folder and swaps it in only when complete, so a stopped or broken
     * install never damages the files in use. Returns false when [stopped] ended it.
     * [progress] gets the number of zip bytes read so far.
     */
    @Synchronized
    fun install(context: Context, zip: InputStream, stopped: () -> Boolean, progress: (Long) -> Unit): Boolean {
        val target = coreDir(context)
        val staging = File(target.path + ".new")
        staging.deleteRecursively()
        try {
            if (!extract(zip, staging, stopped, progress)) return false
            if (!isComplete(staging)) throw IOException("This is not a complete VPet 0000_core zip")
            // Forget the old version first, so a half finished swap never counts as ready.
            prefs(context).edit().remove(PREF_VERSION).commit()
            target.deleteRecursively()
            if (!staging.renameTo(target)) throw IOException("Cannot move the animations into place")
            prefs(context).edit().putInt(PREF_VERSION, BuildConfig.ASSETS_VERSION).commit()
            return true
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun extract(source: InputStream, dir: File, stopped: () -> Boolean, progress: (Long) -> Unit): Boolean {
        var read = 0L
        var reported = 0L
        val counted = object : FilterInputStream(source) {
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it > 0) read += it }
        }
        dir.mkdirs()
        val root = dir.canonicalPath + File.separator
        ZipInputStream(counted.buffered(64 * 1024)).use { zip ->
            while (true) {
                if (stopped()) return false
                val entry = zip.nextEntry ?: break
                // A picked zip may wrap everything in a 0000_core folder.
                val name = entry.name.removePrefix("0000_core/")
                if (name.isEmpty() || entry.isDirectory) continue
                val out = File(dir, name)
                if (!out.canonicalPath.startsWith(root)) throw IOException("Unsafe path in zip: ${entry.name}")
                out.parentFile?.mkdirs()
                out.outputStream().use { zip.copyTo(it) }
                if (read - reported > 1_000_000) {
                    reported = read
                    progress(read)
                }
            }
        }
        return true
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("vpet_prefs", Context.MODE_PRIVATE)
}

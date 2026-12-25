package org.vpet.mobile

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/** Unpacks the bundled `0000_core.zip`. Blocking: call [install] from a background thread. */
object AssetInstaller {
    private const val CURRENT_VERSION = 15
    private const val PREF_VERSION = "assets_version"

    private val requiredFiles = listOf(
        "info.lps",
        "pet/vup/SideHide_Left_Main",
        "pet/vup/Gift",
        "image/food/三明治.png"
    )

    @Volatile
    private var installing = false

    fun coreDir(context: Context) = File(context.filesDir, "content/0000_core")

    fun isReady(context: Context): Boolean {
        val dir = coreDir(context)
        return !installing &&
            prefs(context).getInt(PREF_VERSION, 0) >= CURRENT_VERSION &&
            requiredFiles.all { File(dir, it).exists() }
    }

    /** Waits for an installation already in progress instead of extracting twice. */
    @Synchronized
    fun install(context: Context, force: Boolean = false) {
        if (!force && isReady(context)) return
        installing = true
        try {
            // Forget the old version first, so an interrupted extraction never counts as ready.
            prefs(context).edit().remove(PREF_VERSION).commit()
            extract(context, coreDir(context))
            prefs(context).edit().putInt(PREF_VERSION, CURRENT_VERSION).commit()
        } finally {
            installing = false
        }
    }

    private fun extract(context: Context, coreDir: File) {
        coreDir.mkdirs()
        ZipInputStream(context.assets.open("0000_core.zip").buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val outFile = File(coreDir, entry.name)
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { zip.copyTo(it) }
                }
            }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("vpet_prefs", Context.MODE_PRIVATE)
}

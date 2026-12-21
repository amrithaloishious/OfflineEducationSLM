package com.offlineeducationslm.pack

import android.content.Context
import java.io.File

class PackLoader(private val context: Context) {

    fun getPacksDirectory(): File {
        return File(context.filesDir, "packs").apply { mkdirs() }
    }

    fun getAvailablePacks(): List<String> {
        val assetPacks = context.assets.list("packs")
            ?.filter { it.endsWith(".sqlite") }
            ?.filter { fileName ->
                runCatching {
                    context.assets.open("packs/$fileName").use { it.read() != -1 }
                }.getOrDefault(false)
            }
            ?.map { it.removeSuffix(".sqlite") }
            ?: emptyList()
        val localPacks = getPacksDirectory().listFiles()
            ?.filter { it.isFile && it.name.endsWith(".sqlite") }
            ?.onEach { if (it.length() == 0L) it.delete() }
            ?.filter { it.length() > 0L }
            ?.map { it.name.removeSuffix(".sqlite") }
            ?: emptyList()
        return (assetPacks + localPacks).distinct().sorted()
    }

    fun getPackFile(packName: String): File {
        val fileName = if (packName.endsWith(".sqlite")) packName else "$packName.sqlite"
        return File(getPacksDirectory(), fileName)
    }

    /**
     * Copies `assets/packs/<packId>.sqlite` to internal storage if not already copied.
     */
    fun ensurePackCopied(packId: String): File {
        val dest = getPackFile(packId)
        if (dest.exists() && dest.length() > 0L) return dest

        val fileName = dest.name
        val assetPacks = context.assets.list("packs") ?: emptyArray()
        if (fileName in assetPacks) {
            val tmp = File(dest.parentFile, "$fileName.tmp")
            context.assets.open("packs/$fileName").use { input ->
                tmp.outputStream().buffered().use { output ->
                    input.copyTo(output, bufferSize = 1024 * 1024)
                }
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        }
        return dest
    }
}

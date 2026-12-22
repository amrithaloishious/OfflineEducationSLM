package com.offlineeducationslm.pack

import android.content.Context
import com.education.offlineslm.adapters.sqlite.SqlitePackRepository
import com.education.offlineslm.pack.PackLoadResult
import com.education.offlineslm.pack.PackLoadStatus
import com.education.offlineslm.pack.PackValidationReport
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

    /**
     * Returns available packs preferring `*_v3` whenever both `<base>_v3` and `<base>` exist.
     * Falls back cleanly to v1 when no `_v3` pack is present.
     */
    fun getPreferredAvailablePacks(): List<String> {
        val all = getAvailablePacks()
        val byBase = linkedMapOf<String, String>()
        for (id in all) {
            val isV3 = id.endsWith("_v3")
            val base = if (isV3) id.removeSuffix("_v3") else id
            val existing = byBase[base]
            if (existing == null || (isV3 && !existing.endsWith("_v3"))) {
                byBase[base] = id
            }
        }
        return byBase.values.sorted()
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

    /**
     * Opens, validates (v3) or adapts (v1), and returns a [PackLoadResult].
     * Never throws/crashes on damaged or invalid packs.
     */
    fun openRepository(packId: String): PackLoadResult {
        val file = try {
            ensurePackCopied(packId)
        } catch (t: Throwable) {
            return PackLoadResult(
                sourceFileName = "$packId.sqlite",
                status = PackLoadStatus.INVALID,
                meta = null,
                repository = null,
                validation = PackValidationReport(
                    errors = listOf("Failed to copy pack '$packId': ${t.message ?: t::class.simpleName}"),
                ),
            )
        }
        if (!file.exists() || file.length() == 0L) {
            return PackLoadResult(
                sourceFileName = file.name,
                status = PackLoadStatus.INVALID,
                meta = null,
                repository = null,
                validation = PackValidationReport(
                    errors = listOf("Pack file '${file.name}' is missing or empty."),
                ),
            )
        }
        return SqlitePackRepository.openAndValidateFile(
            filePath = file.absolutePath,
            sourceFileName = file.name,
        )
    }
}

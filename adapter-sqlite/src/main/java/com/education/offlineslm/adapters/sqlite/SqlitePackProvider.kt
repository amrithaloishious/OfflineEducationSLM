package com.education.offlineslm.adapters.sqlite

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.education.offlineslm.contracts.LoadedPack
import com.education.offlineslm.contracts.PackProvider
import com.vector.BruteforceIndex
import com.vector.VectorEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * [PackProvider] that opens `<packDirectory>/<packId>.sqlite` using [BundledSQLiteDriver]
 * (for guaranteed FTS5 support across Android and desktop JVM) and loads `chunk_vec`
 * embeddings into an in-memory [BruteforceIndex].
 *
 * Keeps only one active pack in memory at a time to stay lightweight on mobile.
 */
class SqlitePackProvider(
    private val packDirectory: File,
    private val driver: SQLiteDriver = BundledSQLiteDriver()
) : PackProvider, AutoCloseable {

    private val providerMutex = Mutex()
    private var activeConnection: SQLiteConnection? = null
    private var activePack: LoadedPack? = null

    override suspend fun getPack(packId: String): LoadedPack = withContext(Dispatchers.IO) {
        providerMutex.withLock {
            activePack?.let { current ->
                if (current.packId == packId) return@withContext current
            }

            closeActiveInternal()

            val packFile = File(packDirectory, "$packId.sqlite")
            require(packFile.exists()) {
                "Pack file not found: ${packFile.absolutePath}"
            }

            val connection = driver.open(packFile.absolutePath)
            val connectionMutex = Mutex()

            val vectorIndex = loadVectorIndex(connection)
            val packStore = SqlitePackStore(connection, connectionMutex)
            val keywordIndex = SqliteKeywordIndex(connection, connectionMutex)

            val loaded = LoadedPack(
                packId = packId,
                packStore = packStore,
                keywordIndex = keywordIndex,
                vectorIndex = vectorIndex
            )

            activeConnection = connection
            activePack = loaded
            loaded
        }
    }

    private fun loadVectorIndex(connection: SQLiteConnection): BruteforceIndex {
        val entries = ArrayList<VectorEntry>()
        connection.prepare("SELECT chunk_id, embedding FROM chunk_vec").use { stmt ->
            while (stmt.step()) {
                val chunkId = stmt.getText(0)
                val blob = stmt.getBlob(1)
                val vector = BruteforceIndex.floatArrayFromLittleEndianBytes(blob)
                entries.add(VectorEntry(chunkId = chunkId, embedding = vector))
            }
        }
        return BruteforceIndex(entries)
    }

    override fun close() {
        closeActiveInternal()
    }

    private fun closeActiveInternal() {
        activePack = null
        activeConnection?.close()
        activeConnection = null
    }
}

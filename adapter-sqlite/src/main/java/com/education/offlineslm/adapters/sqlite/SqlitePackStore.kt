package com.education.offlineslm.adapters.sqlite

import com.education.offlineslm.contracts.PackStore
import com.education.offlineslm.contracts.TextbookChunk

class SqlitePackStore : PackStore {

    override suspend fun getChunk(
        chunkId: String
    ): TextbookChunk? {
        TODO("Implement SQLite chunk lookup")
    }

    override suspend fun getChunks(
        chunkIds: List<String>
    ): List<TextbookChunk> {
        TODO("Implement SQLite multi-chunk lookup")
    }
}

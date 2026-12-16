package com.education.offlineslm.contracts

/**
 * Bundle of open search/storage handles for a single loaded textbook pack.
 */
data class LoadedPack(
    val packId: String,
    val packStore: PackStore,
    val keywordIndex: KeywordIndex,
    val vectorIndex: VectorIndex
)

/**
 * Resolves a [packId] to an open [LoadedPack].
 *
 * On mobile, implementations should keep only the active pack (or a small cache)
 * in memory and close/release previous packs when switching subjects.
 */
interface PackProvider {

    suspend fun getPack(packId: String): LoadedPack
}

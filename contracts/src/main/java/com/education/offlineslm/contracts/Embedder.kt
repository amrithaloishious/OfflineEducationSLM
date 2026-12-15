package com.education.offlineslm.contracts

interface Embedder {

    suspend fun embed(text: String): FloatArray

}
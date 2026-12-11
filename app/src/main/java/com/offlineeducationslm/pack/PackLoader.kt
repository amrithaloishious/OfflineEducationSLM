package com.offlineeducationslm.pack

import android.content.Context
import java.io.File

class PackLoader(private val context: Context) {

    fun getAvailablePacks(): List<String> {
        return context.assets.list("packs")?.toList() ?: emptyList()
    }

    fun getPackFile(packName: String): File {
        return File(context.filesDir, packName)
    }
}
package com.offlineeducationslm.pack

import android.content.Context
import org.json.JSONObject
import java.io.File

data class ModelConfig(
    val id: String,
    val file: String,
    val sha256: String,
    val contextSize: Int
)

class PackLoader(private val context: Context) {

    fun getAvailablePacks(): List<File> {
        val dirs = listOfNotNull(
            context.getExternalFilesDir("packs"),
            File(context.filesDir, "packs")
        )
        return dirs
            .flatMap { dir -> dir.listFiles { f -> f.isFile && f.extension == "sqlite" }?.toList() ?: emptyList() }
            .distinctBy { it.name }
    }

    fun getPackFile(packName: String): File? {
        return getAvailablePacks().firstOrNull { it.name == packName }
    }

    fun findLlmModelFile(fileName: String = "qwen3-0.6b-q5.gguf"): File? {
        val candidates = listOfNotNull(
            context.getExternalFilesDir("models/llm")?.let { File(it, fileName) },
            File(context.filesDir, "models/llm/$fileName")
        )
        return candidates.firstOrNull { it.exists() && it.length() > 0L }
    }

    fun findEmbedderFiles(): Pair<File, File>? {
        val roots = listOfNotNull(
            context.getExternalFilesDir("models/embedder"),
            File(context.filesDir, "models/embedder")
        )
        for (root in roots) {
            val onnx = File(root, "model_quint8_avx2.onnx")
            val tok = File(root, "tokenizer.json")
            if (onnx.exists() && tok.exists()) {
                return onnx to tok
            }
        }
        return null
    }

    fun readModelsJson(): List<ModelConfig> {
        return try {
            val json = context.assets.open("models.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(json).getJSONArray("models")
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        ModelConfig(
                            id = obj.getString("id"),
                            file = obj.getString("file"),
                            sha256 = obj.optString("sha256", ""),
                            contextSize = obj.optInt("context_size", 4096)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

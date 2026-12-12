package com.dreamorigin.virtualprint.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 网页通过 LODOP 指令生成的一页，html 为该页完整渲染结果 */
data class LodopPage(
    val widthMm: Float,
    val heightMm: Float,
    val html: String
)

data class LodopJob(
    val name: String,
    val createdAt: Long,
    val pages: List<LodopPage>,
    val file: File
)

object LodopJobStore {

    private const val MAX_JOBS = 20

    fun save(context: Context, rawJson: String): File? {
        val parsed = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val pages = parsed.optJSONArray("pages") ?: return null
        if (pages.length() == 0) return null

        val directory = File(context.cacheDir, "lodop").apply { mkdirs() }
        val file = File(directory, "job_" + System.currentTimeMillis() + ".json")
        file.writeText(rawJson)
        cleanup(directory)
        return file
    }

    fun load(file: File): LodopJob? {
        if (!file.exists()) return null
        val raw = runCatching { file.readText() }.getOrNull() ?: return null
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val array = parsed.optJSONArray("pages") ?: return null
        val pages = ArrayList<LodopPage>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val html = item.optString("html")
            if (html.isEmpty()) continue
            pages.add(
                LodopPage(
                    widthMm = item.optDouble("w", 210.0).toFloat(),
                    heightMm = item.optDouble("h", 297.0).toFloat(),
                    html = html
                )
            )
        }
        if (pages.isEmpty()) return null
        return LodopJob(
            name = parsed.optString("name", "网页打印"),
            createdAt = parsed.optLong("created", file.lastModified()),
            pages = pages,
            file = file
        )
    }

    fun recent(context: Context): List<File> {
        val directory = File(context.cacheDir, "lodop")
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }
    }

    private fun cleanup(directory: File) {
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?: return
        files.sortedByDescending { it.lastModified() }.drop(MAX_JOBS).forEach { it.delete() }
    }

    /** 供日志页展示调用清单 */
    fun calls(file: File): JSONArray {
        val raw = runCatching { file.readText() }.getOrNull() ?: return JSONArray()
        return runCatching { JSONObject(raw).optJSONArray("calls") }.getOrNull() ?: JSONArray()
    }
}

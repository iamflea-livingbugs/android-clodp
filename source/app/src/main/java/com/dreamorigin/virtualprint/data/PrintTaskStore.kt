package com.dreamorigin.virtualprint.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 一次已完成接收的打印内容，PDF 暂存在应用缓存目录。
 */
data class PrintTask(
    val filePath: String,
    val name: String,
    val createdAt: Long,
    val sizeBytes: Long
)

object PrintTaskStore {

    private const val PREF_NAME = "print_tasks"
    private const val KEY_TASKS = "tasks"
    private const val MAX_TASKS = 30

    @Synchronized
    fun add(context: Context, task: PrintTask) {
        val list = recent(context).toMutableList()
        list.removeAll { it.filePath == task.filePath }
        list.add(0, task)
        while (list.size > MAX_TASKS) {
            val removed = list.removeAt(list.size - 1)
            runCatching { File(removed.filePath).delete() }
        }
        persist(context, list)
    }

    fun recent(context: Context): List<PrintTask> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TASKS, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val result = ArrayList<PrintTask>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val path = item.optString("path")
            if (path.isEmpty() || !File(path).exists()) continue
            result.add(
                PrintTask(
                    filePath = path,
                    name = item.optString("name", "打印任务"),
                    createdAt = item.optLong("time"),
                    sizeBytes = item.optLong("size")
                )
            )
        }
        return result
    }

    @Synchronized
    fun remove(context: Context, task: PrintTask) {
        runCatching { File(task.filePath).delete() }
        persist(context, recent(context).filter { it.filePath != task.filePath })
    }

    private fun persist(context: Context, tasks: List<PrintTask>) {
        val array = JSONArray()
        tasks.forEach { task ->
            array.put(
                JSONObject().apply {
                    put("path", task.filePath)
                    put("name", task.name)
                    put("time", task.createdAt)
                    put("size", task.sizeBytes)
                }
            )
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TASKS, array.toString())
            .apply()
    }
}

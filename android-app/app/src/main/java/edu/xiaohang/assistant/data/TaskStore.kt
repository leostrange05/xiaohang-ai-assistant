package edu.xiaohang.assistant.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import edu.xiaohang.assistant.workflow.StageResult
import edu.xiaohang.assistant.workflow.TaskInput
import org.json.JSONArray
import org.json.JSONObject

data class TaskRecord(
    val id: String,
    val input: TaskInput,
    val stages: List<StageResult>,
    val feedback: String,
    val debugResult: String,
    val debugHistory: String,
    val rememberContext: Boolean,
    val updated: Long,
)

class TaskStore(context: Context) : SQLiteOpenHelper(context, "tasks.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE tasks (id TEXT PRIMARY KEY, payload TEXT NOT NULL, updated INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun save(task: TaskRecord) {
        val input = task.input
        val json = JSONObject().put("requirement", input.requirement).put("language", input.language)
            .put("constraints", input.constraints).put("existingCode", input.existingCode).put("examples", input.examples)
            .put("showThoughtFirst", input.showThoughtFirst).put("feedback", task.feedback)
            .put("debugResult", task.debugResult).put("debugHistory", task.debugHistory).put("rememberContext", task.rememberContext)
        val stages = JSONArray()
        task.stages.forEach { s ->
            stages.put(JSONObject().put("title", s.title).put("content", s.content).put("role", s.role)
                .put("subtitle", s.subtitle).put("roleCode", s.roleCode).put("status", s.status).put("raw", s.raw))
        }
        json.put("stages", stages)
        writableDatabase.insertWithOnConflict("tasks", null, ContentValues().apply {
            put("id", task.id); put("payload", json.toString()); put("updated", task.updated)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun list(): List<TaskRecord> {
        val items = mutableListOf<TaskRecord>()
        readableDatabase.query("tasks", arrayOf("id", "payload", "updated"), null, null, null, null, "updated DESC").use { c ->
            while (c.moveToNext()) {
                try {
                    val json = JSONObject(c.getString(1))
                    val input = TaskInput(json.optString("requirement"), json.optString("language"), json.optString("constraints"),
                        json.optString("existingCode"), json.optString("examples"), json.optBoolean("showThoughtFirst", true))
                    val arr = json.optJSONArray("stages") ?: JSONArray()
                    val stages = (0 until arr.length()).map { i ->
                        val s = arr.getJSONObject(i)
                        val status = s.optString("status")
                        StageResult(s.optString("title"), if (status == "running") "上次任务中断，请重试" else s.optString("content"), s.optString("role"), s.optString("subtitle"), s.optString("roleCode"), if (status == "running") "failed" else status, s.optString("raw"))
                    }
                    items.add(TaskRecord(c.getString(0), input, stages, json.optString("feedback"), json.optString("debugResult"), json.optString("debugHistory", "[]"), json.optBoolean("rememberContext", true), c.getLong(2)))
                } catch (_: Exception) { /* Skip corrupt rows without crashing the rest of the history. */ }
            }
        }
        return items
    }

    fun delete(id: String) { writableDatabase.delete("tasks", "id = ?", arrayOf(id)) }
}

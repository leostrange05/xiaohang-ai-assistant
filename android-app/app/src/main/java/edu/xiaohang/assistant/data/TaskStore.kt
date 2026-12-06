package edu.xiaohang.assistant.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import edu.xiaohang.assistant.workflow.StageResult
import edu.xiaohang.assistant.workflow.TaskInput
import org.json.JSONArray
import org.json.JSONObject

data class DebugTurn(
    val feedback: String,
    val answer: String,
    val status: String,
    val createdAt: Long,
    val codeLabel: String = "",
    val code: String = "",
)

data class TaskRecord(
    val id: String,
    val input: TaskInput,
    val stages: List<StageResult>,
    val feedback: String,
    val debugResult: String,
    val debugHistory: String,
    val rememberContext: Boolean,
    val updated: Long,
    val debugConversation: List<DebugTurn> = emptyList(),
    val debugCode: String = "",
    val debugCodeLabel: String = "",
    val title: String = "",
)

data class TaskListResult(val records: List<TaskRecord>, val unreadableCount: Int)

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
        val conversation = JSONArray()
        task.debugConversation.forEach { turn ->
            conversation.put(JSONObject().put("feedback", turn.feedback).put("answer", turn.answer)
                .put("status", turn.status).put("createdAt", turn.createdAt).put("codeLabel", turn.codeLabel).put("code", turn.code))
        }
        json.put("debugConversation", conversation)
        json.put("debugCode", task.debugCode).put("debugCodeLabel", task.debugCodeLabel).put("title", task.title)
        writableDatabase.insertWithOnConflict("tasks", null, ContentValues().apply {
            put("id", task.id); put("payload", json.toString()); put("updated", task.updated)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun list(): TaskListResult {
        val items = mutableListOf<TaskRecord>()
        var unreadableCount = 0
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
                    val updated = c.getLong(2)
                    val conversation = if (json.has("debugConversation")) {
                        val turns = json.optJSONArray("debugConversation") ?: JSONArray()
                        (0 until turns.length()).mapNotNull { i ->
                            val t = turns.optJSONObject(i) ?: return@mapNotNull null
                            val status = t.optString("status", "succeeded")
                            DebugTurn(t.optString("feedback"), if (status == "running") "上次请求中断，请重新提交。" else t.optString("answer"),
                                if (status == "running") "failed" else status, t.optLong("createdAt", updated), t.optString("codeLabel"), t.optString("code"))
                        }
                    } else {
                        // Older records stored only the recent model context, without timestamps.
                        val history = try { JSONArray(json.optString("debugHistory", "[]")) } catch (_: Exception) { JSONArray() }
                        val turns = (0 until history.length()).mapNotNull { i ->
                            val t = history.optJSONObject(i) ?: return@mapNotNull null
                            DebugTurn(t.optString("feedback"), t.optString("answer"), "succeeded", 0L)
                        }
                        if (turns.isEmpty() && json.optString("debugResult").isNotBlank())
                            listOf(DebugTurn(json.optString("feedback"), json.optString("debugResult"), "succeeded", 0L)) else turns
                    }
                    items.add(TaskRecord(c.getString(0), input, stages, json.optString("feedback"), json.optString("debugResult"), json.optString("debugHistory", "[]"), json.optBoolean("rememberContext", true), updated, conversation, json.optString("debugCode"), json.optString("debugCodeLabel"), json.optString("title")))
                } catch (_: Exception) { unreadableCount++ }
            }
        }
        return TaskListResult(items, unreadableCount)
    }

    fun delete(id: String) { writableDatabase.delete("tasks", "id = ?", arrayOf(id)) }
    fun rename(id: String, title: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.query("tasks", arrayOf("payload"), "id = ?", arrayOf(id), null, null, null).use { cursor ->
                if (cursor.moveToFirst()) {
                    val payload = JSONObject(cursor.getString(0)).put("title", title).toString()
                    db.update("tasks", ContentValues().apply { put("payload", payload); put("updated", System.currentTimeMillis()) }, "id = ?", arrayOf(id))
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
}

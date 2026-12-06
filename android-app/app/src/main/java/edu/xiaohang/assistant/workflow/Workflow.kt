package edu.xiaohang.assistant.workflow

import edu.xiaohang.assistant.network.ModelRequest
import edu.xiaohang.assistant.network.ModelServiceClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Temporary UI contract: the team must agree it before replacing the example gateway. */
data class TaskInput(
    val requirement: String,
    val language: String,
    val constraints: String,
    val existingCode: String = "",
    val examples: String = "",
    val showThoughtFirst: Boolean = true,
)

data class StageResult(
    val title: String,
    val content: String,
    val role: String = "",
    val subtitle: String = "",
    val roleCode: String = "",
    val status: String = "pending",
    val raw: String = "",
)

interface WorkflowGateway {
    suspend fun run(input: TaskInput, initial: List<StageResult>, startAt: Int, onUpdate: (List<StageResult>) -> Unit): List<StageResult>
}

fun emptyStages() = listOf(
    StageResult("需求分析", "", subtitle = "明确输入、输出和边界", roleCode = "analyst"),
    StageResult("代码生成", "", subtitle = "根据分析构思实现", roleCode = "generator"),
    StageResult("代码审查", "", subtitle = "检查边界与潜在问题", roleCode = "reviewer"),
    StageResult("代码修改", "", subtitle = "结合审查意见完善代码", roleCode = "reviser"),
)

fun contextFor(input: TaskInput, stages: List<StageResult>, code: String? = null, feedback: String? = null): JSONObject {
    val prior = JSONObject()
    stages.filter { it.status == "succeeded" && it.raw.isNotBlank() }.forEach { prior.put(it.roleCode, JSONObject(it.raw)) }
    return JSONObject().put("requirement", input.requirement).put("language", input.language)
        .put("constraints", input.constraints).put("existing_code", input.existingCode)
        .put("examples", input.examples).put("previous_stages", prior)
        .apply { if (code != null) put("current_code", code); if (feedback != null) put("feedback", feedback) }
}

fun validateStage(role: String, raw: String): JSONObject {
    val obj = try { JSONObject(raw) } catch (_: Exception) { throw IOException("模型回答格式有误，请重试") }
    val fields = when (role) {
        "analyst" -> listOf("goal", "inputs_outputs", "constraints", "open_questions")
        "generator" -> listOf("code", "explanation", "key_points", "assumptions")
        "reviewer" -> listOf("issues")
        "reviser" -> listOf("code", "changes")
        "debugger" -> listOf("evidence", "possible_causes", "suggestions", "verification_steps", "needs_more_info")
        else -> throw IOException("未知角色")
    }
    if (fields.any { !obj.has(it) || obj.isNull(it) }) throw IOException("模型回答不完整，请重试")
    val arrays = when (role) {
        "analyst" -> listOf("constraints", "open_questions")
        "generator" -> listOf("key_points", "assumptions")
        "reviewer" -> listOf("issues")
        "reviser" -> listOf("changes")
        else -> listOf("evidence", "possible_causes", "suggestions", "verification_steps")
    }
    if (arrays.any { obj.optJSONArray(it) == null }) throw IOException("模型回答格式有误，请重试")
    if (role == "debugger" && obj.opt("needs_more_info") !is Boolean) throw IOException("调试回答格式有误，请重试")
    if (role in setOf("generator", "reviser")) {
        if (obj.opt("code") !is String) throw IOException("模型返回的代码格式无效")
        val code = obj.optString("code").trim()
        if (code.isEmpty() || code.startsWith("```") || Regex("\\b(TODO|FIXME)\\b|代码省略|此处省略", RegexOption.IGNORE_CASE).containsMatchIn(code)) throw IOException("模型返回的代码明显不完整")
    }
    return obj
}

fun displayStage(role: String, obj: JSONObject): String {
    fun text(key: String) = obj.optString(key).takeUnless { it == "null" }.orEmpty()
    fun array(key: String): String {
        val a = obj.optJSONArray(key) ?: return ""
        return (0 until a.length()).joinToString("\n") { "• ${a.opt(it)}" }
    }
    return when (role) {
        "analyst" -> "目标：${text("goal")}\n\n输入与输出：${text("inputs_outputs")}\n\n约束：\n${array("constraints")}\n\n待澄清：\n${array("open_questions")}"
        "generator" -> "思路：${text("explanation")}\n\n关键点：\n${array("key_points")}\n\n假设：\n${array("assumptions")}"
        "reviewer" -> {
            val issues = obj.optJSONArray("issues") ?: JSONArray()
            if (issues.length() == 0) "本次审查在生成版中未发现问题。仍可运行测试核对结果。" else (0 until issues.length()).joinToString("\n\n") { i ->
                val item = issues.optJSONObject(i)
                if (item == null) "• ${issues.opt(i)}" else "位置：${item.optString("location")}\n依据：${item.optString("evidence")}\n原因：${item.optString("reason")}\n建议：${item.optString("suggestion")}"
            }
        }
        "reviser" -> array("changes").ifBlank { "模型未列出相对生成版的改动。" }
        "debugger" -> "定位依据：\n${array("evidence")}\n\n可能原因：\n${array("possible_causes")}\n\n修复建议：\n${array("suggestions")}\n\n验证步骤：\n${array("verification_steps")}" + if (obj.optBoolean("needs_more_info")) "\n\n信息不足，请补充代码或完整报错。" else ""
        else -> ""
    }
}

class RealWorkflow(private val client: ModelServiceClient) : WorkflowGateway {
    override suspend fun run(input: TaskInput, initial: List<StageResult>, startAt: Int, onUpdate: (List<StageResult>) -> Unit): List<StageResult> {
        val stages = initial.toMutableList()
        for (i in startAt until stages.size) {
            if (stages.take(i).any { it.status != "succeeded" }) throw IOException("前序阶段未完成")
            stages[i] = stages[i].copy(status = "running", content = "正在处理…", raw = "")
            onUpdate(stages.toList())
            try {
                val stage = stages[i]
                val response = client.request(ModelRequest(stage.roleCode, input.language, stage.title, contextFor(input, stages.take(i)).toString()))
                val result = validateStage(stage.roleCode, response.content)
                stages[i] = stage.copy(status = "succeeded", raw = result.toString(), content = displayStage(stage.roleCode, result))
                onUpdate(stages.toList())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                stages[i] = stages[i].copy(status = "failed", content = e.message ?: "调用失败，请重试", raw = "")
                onUpdate(stages.toList())
                break
            }
        }
        return stages.toList()
    }
}

object CourseExamples {
    const val C_TITLE = "数组求最大值"
    const val C_REQUIREMENT = "用数组存放一组整数并输出最大值；当没有数据时给出提示。"
    const val C_CONSTRAINTS = "使用标准 C；不使用全局变量。"
    const val PYTHON_TITLE = "成绩平均值"
    const val PYTHON_REQUIREMENT = "输入一组成绩并计算平均值；没有输入时给出提示。"
    const val PYTHON_CONSTRAINTS = "使用 Python 标准库，清楚处理空输入。"

    val cCode = """#include <stdio.h>

int main(void) {
    int n, values[100], max;
    printf("请输入整数个数：");
    if (scanf("%d", &n) != 1 || n < 0 || n > 100) {
        printf("请输入 0 到 100 之间的数量。\n");
        return 1;
    }
    if (n == 0) {
        printf("没有可处理的数据。\n");
        return 0;
    }
    for (int i = 0; i < n; i++) {
        if (scanf("%d", &values[i]) != 1) {
            printf("输入无效。\n");
            return 1;
        }
    }
    max = values[0];
    for (int i = 1; i < n; i++) {
        if (values[i] > max) max = values[i];
    }
    printf("最大值：%d\n", max);
    return 0;
}"""

    val pythonCode = """raw = input("请输入成绩，以空格分隔：").strip()

if not raw:
    print("没有可处理的数据。")
else:
    try:
        scores = [float(item) for item in raw.split()]
        average = sum(scores) / len(scores)
        print(f"平均值：{average:.2f}")
    except ValueError:
        print("请输入有效的数字。")"""

    data class Exercise(val id: String, val language: String, val title: String, val topic: String,
                        val requirement: String, val constraints: String, val code: String = "", val example: String = "")
    val exercises: List<Exercise> by lazy { listOf(
        Exercise("c_array", "C", C_TITLE, "数组与循环 · 处理空输入", C_REQUIREMENT, C_CONSTRAINTS, cCode, "输入：3 1 5 2\n输出：请输入整数个数：最大值：5"),
        Exercise("c_function", "C", "函数求阶乘", "函数 · 递归与边界", "编写函数计算非负整数阶乘，处理 0 与负数输入。", "使用标准 C，并说明整数范围限制。", example = "输入：5\n输出：120"),
        Exercise("c_pointer", "C", "指针交换整数", "指针 · 函数参数", "使用指针参数编写交换两个整数的函数。", "使用标准 C；考虑指针参数的有效性。", example = "输入：a=3，b=5\n交换后：a=5，b=3"),
        Exercise("c_string", "C", "统计字符", "字符数组 · 循环", "读取一行文本，统计其中英文字母的个数。", "注意输入长度和大小写。", example = "输入：Hi 123!\n输出：2"),
        Exercise("py_average", "Python", PYTHON_TITLE, "列表与函数 · 理解空输入", PYTHON_REQUIREMENT, PYTHON_CONSTRAINTS, pythonCode, "输入：60 80 100\n输出：请输入成绩，以空格分隔：平均值：80.00"),
        Exercise("py_list", "Python", "列表去重", "列表 · 顺序与边界", "读取一行以空格分隔的整数，去重并保持原始顺序。", "处理空输入和无效数字；仅使用标准库。", example = "输入：2 1 2 3 1\n输出：2 1 3"),
        Exercise("py_string", "Python", "字符串统计", "字符串 · 字典", "统计输入文本中每个字符出现的次数。", "处理空字符串，说明输出顺序。", example = "输入：aba\n输出：a 出现 2 次，b 出现 1 次"),
        Exercise("py_function", "Python", "函数与除零", "函数 · 异常处理", "实现一个计算平均值的函数，并处理没有数据的情况。", "不使用第三方库；说明空列表的处理。", example = "输入：[60, 80, 100]\n输出：80")
    ) }
    fun find(id: String): Exercise? = exercises.firstOrNull { it.id == id }
}

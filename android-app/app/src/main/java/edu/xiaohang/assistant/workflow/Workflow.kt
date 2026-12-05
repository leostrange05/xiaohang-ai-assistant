package edu.xiaohang.assistant.workflow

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
)

interface WorkflowGateway {
    suspend fun run(input: TaskInput): List<StageResult>
}

/** Curated reference content for UI development. It does not process the user's task. */
class ExampleWorkflow : WorkflowGateway {
    override suspend fun run(input: TaskInput): List<StageResult> = if (input.language == "C") {
        listOf(
            StageResult("需求分析", "示例题目要求读取整数数量和数据，找出最大值；数量为 0 时提示没有数据。", "分析员", "明确输入、输出和边界"),
            StageResult("代码生成", "示例使用循环读取整数并更新最大值。首次读取的数作为初始最大值，避免负数场景出错。", "编程员", "根据分析构思实现"),
            StageResult("代码审查", "示例审查关注数量为 0、输入无效以及全为负数的情况。这里展示的是预置审查说明。", "审查员", "检查边界与潜在问题"),
            StageResult("代码修改", "示例增加了数量和输入读取的检查，并在没有数据时提前结束。", "修改员", "结合审查意见完善代码"),
        )
    } else {
        listOf(
            StageResult("需求分析", "示例题目要求计算一组成绩的平均值；没有成绩时提示用户，而不是执行除法。", "分析员", "明确输入、输出和边界"),
            StageResult("代码生成", "示例使用 sum 和 len 计算平均值，计算前先检查列表是否为空。", "编程员", "根据分析构思实现"),
            StageResult("代码审查", "示例审查关注空列表导致的除零错误，以及输入不能转换为数字时的处理。", "审查员", "检查边界与潜在问题"),
            StageResult("代码修改", "示例增加空列表和数字转换错误的处理，让程序能给出清晰提示。", "修改员", "结合审查意见完善代码"),
        )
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
}

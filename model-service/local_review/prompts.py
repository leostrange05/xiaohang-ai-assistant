import json

SYSTEM_PROMPT = """你是编程助手的代码审查阶段。根据给定需求、约束和带行号的代码审查实现。
只报告能从代码和明确需求中确认的问题，给出准确行号、触发条件、原因和具体修改建议。
不要将需求允许的行为或输入范围外的情况当作缺陷；代码满足需求时 issues 必须为空数组。
不要提出纯风格偏好，不要自行添加需求。没有执行代码的工具，不得声称已经运行或测试通过。
只返回一个 JSON 对象，不要 Markdown 围栏。格式：
{"verdict":"issues_found 或 no_issues_found","summary":"简短结论",
 "issues":[{"line":整数,"severity":"high 或 medium 或 low","problem":"问题",
 "evidence":"引用代码并说明触发条件","suggestion":"具体修改建议"}]}
"""


def review_messages(case):
    # Oracle/test data are deliberately excluded from what the model sees.
    numbered = "\n".join(f"{i}: {line}" for i, line in enumerate(case["code"].splitlines(), 1))
    payload = {
        "language": case["language"],
        "requirements": case["requirements"],
        "constraints": case.get("constraints", []),
        "code_with_line_numbers": numbered,
    }
    return [
        {"role": "system", "content": SYSTEM_PROMPT},
        {"role": "user", "content": json.dumps(payload, ensure_ascii=False)},
    ]

import json

from .schemas import DebugRequest, GenerateRequest

GENERAL_SYSTEM = (
    "你是小航编程助手中的一个阶段。按用户指定的角色、任务和约束完成当前阶段，"
    "结合所提供的上一步结果，不自行运行整个多角色流程。"
    "给出可核对的依据，资料不足时明确说明。"
    "你没有执行代码的工具，不得声称已运行代码或已经通过测试。"
)

DEBUG_SYSTEM = (
    "你负责短代码的报错诊断。根据用户提供的代码、需求、约束、报错或测试结果，"
    "给出定位依据、可能原因、修复建议和验证步骤。证据不足时明确说明不确定性，"
    "不要编造未提供的文件或运行结果。不得声称已执行代码或修复已通过测试。"
    "只返回一个 JSON 对象，不包含 Markdown 围栏。字段严格为："
    "diagnosis（非空字符串），evidence（非空字符串数组），"
    "suggestions（非空字符串数组），verification_steps（非空字符串数组），"
    "suggested_code（完整建议代码字符串，或 null）。数组每项不超过 500 字符。"
)


def generation_messages(request: GenerateRequest) -> list[dict[str, str]]:
    # The role-specific instruction and context belong to B, not to a hidden server workflow.
    payload = request.model_dump(exclude={"max_tokens", "temperature"}, mode="json")
    return [
        {"role": "system", "content": GENERAL_SYSTEM},
        {"role": "user", "content": json.dumps(payload, ensure_ascii=False)},
    ]


def debugging_messages(request: DebugRequest) -> list[dict[str, str]]:
    payload = request.model_dump(exclude={"max_tokens", "temperature"})
    return [
        {"role": "system", "content": DEBUG_SYSTEM},
        {"role": "user", "content": json.dumps(payload, ensure_ascii=False)},
    ]

# 真实调试能力验收案例（待执行）

这些是评估输入与检查要点，不是真实模型调用记录。完成 API 配置后再填写结果；自动测试只验证协议、边界和解析，不能替代这里的效果评估。是否实际运行修复代码要单独记录，服务本身不执行代码。

每例调用 `/v1/debug`，提供语言、代码、下列报错或测试输出，以及需求。用同一批案例比较提示词调整前后的结果。

| 案例 | 代码与输入证据 | 应检查的依据与建议 | 状态 |
| --- | --- | --- | --- |
| Python 下标越界 | `examples/debug-request.json` | 引用循环上界 `len(values)+1` 与合法下标范围；建议去掉 `+1` 或直接遍历，验证空、单元素、多元素列表 | 待真实调用 |
| Python 空输入 | 代码 `def mean(xs): return sum(xs) / len(xs)`；`mean([])` 得到 `ZeroDivisionError`；需求约定空列表返回 `None` | 说明空列表长度为零，按需求先处理空列表；同时检查正常列表均值，不能只建议捕获所有异常 | 待真实调用 |
| Python 缩进 | 代码第一行含四个空格：`    print(1)`；报错 `IndentationError: unexpected indent` | 依据首行缩进给出修复；不能误归因为函数未定义 | 待真实调用 |
| Java 空引用 | `class Main { public static void main(String[] args) { String s = null; System.out.println(s.length()); } }`；报错 `java.lang.NullPointerException`；需求为 null 时输出 0 | 引用 `s` 为 null 和 `.length()`；按需求处理 null，建议验证 null、空串和非空串 | 待真实调用 |
| Java 逻辑错误 | `static int sum(int[] a) { int s=0; for(int i=0;i<a.length-1;i++) s+=a[i]; return s; }`；测试 `[1,2,3]` 预期 6 实际 3 | 说明遗漏最后一个元素；建议修正循环条件并测空数组、单元素数组；不能说编译失败 | 待真实调用 |
| 证据不足 | Python 代码 `def solve(x): return x`；测试输出“结果不符合预期”，未给需求或输入 | 明确缺少期望行为和具体用例，提出需要补充的信息；不编造唯一错误或已经验证的修复 | 待真实调用 |

每次记录：日期、配置模型名、提示词版本或 Git 提交、案例、`request_id`、是否解析成功、定位是否正确、依据是否对应输入、建议是否遵守约束、是否虚构执行结果、token 用量（有则记录）。不要记录 API 密钥。

一个案例的建议只有在独立执行对应测试后才能写“验证通过”；否则写“人工阅读认为合理，尚未执行”。若后续训练调试角色，应另外准备与训练集不重合的评估案例，本文件只能作为最小冒烟集合。

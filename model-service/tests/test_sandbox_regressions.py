"""Real-container regressions; build xiaohang-runner:local before opting in."""

import os

import pytest

from sandbox import run_code

pytestmark = pytest.mark.skipif(
    os.environ.get("XH_RUN_DOCKER_TESTS") != "1",
    reason="requires Docker and xiaohang-runner:local",
)


@pytest.mark.parametrize(
    ("code", "stdin", "expected"),
    [
        ("print('你好，' + input())", "小航\n", "你好，小航\n"),
        (
            "import sys\nprint(sum(map(int, sys.stdin.buffer.read().split())))",
            "19 23\n",
            "42\n",
        ),
        ("import os\nprint(os.read(0, 100).decode().strip())", "hello\n", "hello\n"),
        ("import sys\nprint(repr(sys.stdin.buffer.read()))", "", "b''\n"),
    ],
)
def test_python_standard_input_behaves_like_a_script(code, stdin, expected):
    result = run_code({"language": "Python", "code": code, "stdin": stdin})
    assert result["status"] == "finished"
    assert result["exit_code"] == 0
    assert result["stdout"] == expected
    assert result["stderr"] == ""


def test_c_links_math_library_with_runtime_input():
    code = """#include <stdio.h>
#include <math.h>
int main(void) {
    double x;
    if (scanf("%lf", &x) != 1) return 1;
    printf("%.1f\\n", sqrt(x));
    return 0;
}
"""
    result = run_code({"language": "C", "code": code, "stdin": "9\n"})
    assert result["status"] == "finished"
    assert result["exit_code"] == 0
    assert result["stdout"] == "3.0\n"


@pytest.mark.parametrize(
    ("code", "exit_code", "error"),
    [
        ("print(1 / 0)", 1, "ZeroDivisionError"),
        ("def broken(:", 1, "SyntaxError"),
        ("import sys\nprint('details', file=sys.stderr)\nsys.exit(7)", 7, "details"),
    ],
)
def test_python_errors_and_exit_codes_are_returned(code, exit_code, error):
    result = run_code({"language": "Python", "code": code})
    assert result["status"] == "finished"
    assert result["exit_code"] == exit_code
    assert error in result["stderr"]


def test_timeout_preserves_python_progress_and_allows_next_execution():
    result = run_code({"language": "Python", "code": "print('started')\nwhile True: pass"})
    assert result["status"] == "timeout"
    assert result["exit_code"] is None
    assert result["stdout"] == "started\n"
    after = run_code({"language": "Python", "code": "print(42)"})
    assert after["exit_code"] == 0
    assert after["stdout"] == "42\n"

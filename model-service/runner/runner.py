"""Runs inside a disposable container with no network or host mounts."""
import io
import json
import subprocess
import sys
import tempfile
from pathlib import Path


def main():
    request = json.load(sys.stdin)
    language, code, stdin = request["language"], request["code"], request.get("stdin", "")
    if language == "Python":
        sys.stdin = io.StringIO(stdin)
        namespace = {"__name__": "__main__", "__file__": "main.py"}
        exec(compile(code, "main.py", "exec"), namespace)
    elif language == "C":
        with tempfile.TemporaryDirectory(dir="/tmp") as path:
            source, binary = Path(path) / "main.c", Path(path) / "main"
            source.write_text(code, encoding="utf-8")
            result = subprocess.run(["gcc", "-std=c11", "-Wall", "-Wextra", str(source), "-o", str(binary)])
            if result.returncode:
                return result.returncode
            return subprocess.run([str(binary)], input=stdin.encode("utf-8")).returncode
    else:
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())

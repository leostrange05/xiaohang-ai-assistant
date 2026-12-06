"""Runs inside a disposable container with no network or host mounts."""
import json
import subprocess
import sys
import tempfile
from pathlib import Path


def main():
    request = json.load(sys.stdin)
    language, code, stdin = request["language"], request["code"], request.get("stdin", "")
    with tempfile.TemporaryDirectory(dir="/tmp") as path:
        if language == "Python":
            source = Path(path) / "main.py"
            source.write_text(code, encoding="utf-8")
            # Use a real stdin pipe for input(), sys.stdin.buffer, and os.read(0, ...).
            # Unbuffered output preserves progress printed before a timeout.
            return subprocess.run(
                [sys.executable, "-I", "-u", str(source)],
                input=stdin.encode("utf-8"),
                cwd=path,
            ).returncode
        if language == "C":
            source, binary = Path(path) / "main.c", Path(path) / "main"
            source.write_text(code, encoding="utf-8")
            result = subprocess.run(
                ["gcc", "-std=c11", "-Wall", "-Wextra", str(source), "-o", str(binary), "-lm"]
            )
            if result.returncode:
                return result.returncode
            return subprocess.run(
                [str(binary)], input=stdin.encode("utf-8"), cwd=path
            ).returncode
    return 2


if __name__ == "__main__":
    sys.exit(main())

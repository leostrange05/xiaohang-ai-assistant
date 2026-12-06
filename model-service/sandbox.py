"""Execute untrusted examples only inside the dedicated, restricted Docker image."""
from __future__ import annotations

import json
import os
import subprocess
import threading
import time
import uuid

IMAGE = "xiaohang-runner:local"
MAX_CODE = 16_000
MAX_STDIN = 8_000
MAX_OUTPUT = 32_768
TIMEOUT_SECONDS = 10
DOCKER_CHECK_TIMEOUT_SECONDS = 15
PROCESS_FLAGS = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
_slots = threading.BoundedSemaphore(2)


class ExecutionError(Exception):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


def docker_command(*arguments, distribution=None, executable="docker"):
    if distribution is None:
        distribution = os.environ.get("XH_DOCKER_WSL_DISTRIBUTION", "")
    if os.name == "nt" and distribution:
        return ["wsl.exe", "--distribution", distribution, "--exec", "docker", *arguments]
    return [executable, *arguments]


def run_code(body: dict, *, docker_distribution=None) -> dict:
    language, code, stdin = body.get("language"), body.get("code"), body.get("stdin", "")
    if not isinstance(language, str) or language not in {"C", "Python"} or not isinstance(code, str) or not code.strip() or not isinstance(stdin, str):
        raise ExecutionError("请选择 C 或 Python，并填写代码")
    if len(code.encode("utf-8")) > MAX_CODE or len(stdin.encode("utf-8")) > MAX_STDIN:
        raise ExecutionError("代码或输入超过大小限制")
    if not _slots.acquire(blocking=False):
        raise ExecutionError("执行环境繁忙，请稍后重试", 429)
    name = "xiaohang-" + uuid.uuid4().hex
    command = docker_command(
        "run", "--rm", "-i", "--name", name, "--pull=never", "--network=none",
        "--memory=192m", "--memory-swap=192m", "--cpus=0.5", "--pids-limit=32",
        "--read-only", "--tmpfs", "/tmp:rw,exec,nosuid,nodev,size=32m,mode=1777",
        "--cap-drop=ALL", "--security-opt=no-new-privileges", "--user=65534:65534",
        "--ulimit", "nofile=64:64", "--ulimit", "fsize=4194304:4194304",
        "--log-driver=none", IMAGE, distribution=docker_distribution,
    )
    proc = None
    buffers = {"stdout": bytearray(), "stderr": bytearray()}
    limit_hit = threading.Event()
    try:
        try:
            available = subprocess.run(
                docker_command("image", "inspect", IMAGE, distribution=docker_distribution),
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                timeout=DOCKER_CHECK_TIMEOUT_SECONDS,
                check=False,
                creationflags=PROCESS_FLAGS,
            )
            if available.returncode != 0:
                raise ExecutionError("隔离环境不可用：请启动 Docker 并构建 xiaohang-runner:local 镜像", 503)
            proc = subprocess.Popen(
                command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                creationflags=PROCESS_FLAGS,
            )
        except subprocess.TimeoutExpired:
            raise ExecutionError("Docker 响应超时，请稍后重试或在控制台检查运行环境", 503) from None
        except OSError:
            raise ExecutionError("Docker 不可用，请先启动引擎并准备隔离镜像", 503) from None

        def read_stream(stream, target):
            while True:
                chunk = stream.read(4096)
                if not chunk:
                    return
                remaining = MAX_OUTPUT - len(target)
                target.extend(chunk[:max(0, remaining)])
                if len(chunk) > remaining:
                    limit_hit.set()
                    return

        readers = [threading.Thread(target=read_stream, args=(proc.stdout, buffers["stdout"]), daemon=True), threading.Thread(target=read_stream, args=(proc.stderr, buffers["stderr"]), daemon=True)]
        for thread in readers:
            thread.start()
        payload = json.dumps({"language": language, "code": code, "stdin": stdin}, ensure_ascii=False).encode("utf-8")
        def write_input():
            try:
                proc.stdin.write(payload)
                proc.stdin.close()
            except (BrokenPipeError, OSError, ValueError):
                pass
        threading.Thread(target=write_input, daemon=True).start()
        deadline = time.monotonic() + TIMEOUT_SECONDS
        timed_out = False
        while proc.poll() is None:
            if limit_hit.is_set() or time.monotonic() >= deadline:
                timed_out = not limit_hit.is_set()
                try:
                    subprocess.run(
                        docker_command("kill", name, distribution=docker_distribution),
                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                        timeout=3, check=False, creationflags=PROCESS_FLAGS,
                    )
                except (OSError, subprocess.TimeoutExpired):
                    pass
                proc.kill()
                break
            time.sleep(0.05)
        proc.wait(timeout=5)
        for thread in readers:
            thread.join(timeout=1)
        proc.stdout.close()
        proc.stderr.close()
        stdout = buffers["stdout"].decode("utf-8", "replace")
        stderr = buffers["stderr"].decode("utf-8", "replace")
        if timed_out or limit_hit.is_set():
            return {"success": True, "status": "timeout" if timed_out else "output_limit", "stdout": stdout, "stderr": stderr, "exit_code": None, "limits": limits()}
        if proc.returncode == 125 and (stderr.lstrip().startswith("docker:") or "docker daemon" in stderr.lower()):
            raise ExecutionError("隔离环境不可用：请启动 Docker 并构建 xiaohang-runner:local 镜像", 503)
        return {"success": True, "status": "finished", "stdout": stdout, "stderr": stderr, "exit_code": proc.returncode, "limits": limits()}
    finally:
        if proc and proc.poll() is None:
            proc.kill()
            proc.wait(timeout=5)
        _slots.release()


def limits() -> dict:
    return {"timeout_seconds": TIMEOUT_SECONDS, "memory_mb": 192, "cpu": 0.5, "pids": 32, "output_bytes_per_stream": MAX_OUTPUT, "network": "none"}

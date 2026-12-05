"""Run hand-authored fixtures, then collect model reviews without executing model output."""

import argparse
import json
import platform
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Literal

import httpx
from pydantic import BaseModel, ConfigDict, Field, ValidationError

from .model_config import MODEL_ID
from .prompts import SYSTEM_PROMPT, review_messages


class Issue(BaseModel):
    model_config = ConfigDict(extra="forbid")
    line: int = Field(ge=1)
    severity: Literal["high", "medium", "low"]
    problem: str = Field(min_length=1)
    evidence: str = Field(min_length=1)
    suggestion: str = Field(min_length=1)


class Review(BaseModel):
    model_config = ConfigDict(extra="forbid")
    verdict: Literal["issues_found", "no_issues_found"]
    summary: str = Field(min_length=1)
    issues: list[Issue]


def run_fixture(case):
    # Only our checked-in code and oracle run here. Model text is never executed.
    with tempfile.TemporaryDirectory(prefix="xiaohang-oracle-") as directory:
        folder = Path(directory)
        if case["language"] == "Python":
            filename = folder / "fixture.py"
            filename.write_text(case["code"] + "\n\n" + case["oracle"], encoding="utf-8")
            command = [sys.executable, "-I", str(filename)]
        else:
            filename = folder / "Main.java"
            filename.write_text(
                "public class Main {\n"
                + case["code"]
                + "\npublic static void main(String[] args) {\n"
                + case["oracle"]
                + "\n}\n}",
                encoding="utf-8",
            )
            compile_result = subprocess.run(
                ["javac", "-encoding", "UTF-8", str(filename)],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=30,
            )
            if compile_result.returncode:
                raise RuntimeError(
                    f"Fixture does not compile: {case['id']}: {compile_result.stderr}"
                )
            command = ["java", "-cp", str(folder), "Main"]
        run = subprocess.run(
            command, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=15
        )
    result = {
        "exit_code": run.returncode,
        "stdout": run.stdout,
        "stderr": run.stderr,
        "matches_expected_bug_status": (run.returncode != 0) == case["has_bug"],
    }
    if not result["matches_expected_bug_status"]:
        raise RuntimeError(f"Fixture ground truth mismatch: {case['id']}")
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--url", default="http://127.0.0.1:18081")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--metadata", type=Path)
    parser.add_argument("--oracle-only", action="store_true")
    args = parser.parse_args()
    cases = json.loads(Path(__file__).with_name("cases.json").read_text(encoding="utf-8"))
    if args.output.exists():
        parser.error("Choose a new output path to preserve previous results.")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    record = {
        "created_at": datetime.now(timezone(timedelta(hours=8))).isoformat(),
        "python": platform.python_version(),
        "system_prompt": SYSTEM_PROMPT,
        "sampling": {"temperature": 0.7, "top_p": 0.8, "seed": 42, "max_tokens": 1536},
        "cases": [],
    }
    if args.metadata:
        record["model_artifact"] = json.loads(args.metadata.read_text(encoding="utf-8"))

    def save():
        args.output.write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")

    for case in cases:
        record["cases"].append({"case": case, "fixture_execution": run_fixture(case)})
    save()
    print(f"Ground-truth fixtures verified: {len(cases)}", flush=True)
    if args.oracle_only:
        return
    with httpx.Client(base_url=args.url, timeout=240, trust_env=False) as client:
        response = client.get("/health")
        response.raise_for_status()
        record["server"] = response.json()
        warmup = client.post(
            "/v1/chat/completions",
            json={
                "model": MODEL_ID,
                "messages": [{"role": "user", "content": "只回复：就绪"}],
                "max_tokens": 16,
                "temperature": 0,
            },
        )
        warmup.raise_for_status()
        record["warmup"] = warmup.json()
        save()
        for item in record["cases"]:
            case = item["case"]
            start = time.perf_counter()
            response = client.post(
                "/v1/chat/completions",
                json={
                    "model": MODEL_ID,
                    "messages": review_messages(case),
                    **record["sampling"],
                },
            )
            item["http_status"] = response.status_code
            item["client_elapsed_seconds"] = round(time.perf_counter() - start, 3)
            item["response"] = response.json()
            if response.is_success:
                raw = item["response"]["choices"][0]["message"]["content"]
                try:
                    review = Review.model_validate_json(raw)
                    item["parsed_review"] = review.model_dump()
                    item["schema_valid"] = bool(review.issues) == (
                        review.verdict == "issues_found"
                    ) and all(i.line <= len(case["code"].splitlines()) for i in review.issues)
                    # Only a coarse flag; semantic correctness is assessed separately by a human.
                    item["bug_presence_matches"] = bool(review.issues) == case["has_bug"]
                except (ValueError, ValidationError):
                    item["schema_valid"] = False
            save()
            print(
                json.dumps(
                    {
                        "id": case["id"],
                        "status": response.status_code,
                        "schema_valid": item.get("schema_valid"),
                        "bug_presence_matches": item.get("bug_presence_matches"),
                        "seconds": item["client_elapsed_seconds"],
                    },
                    ensure_ascii=False,
                ),
                flush=True,
            )
    print(f"Raw results saved: {args.output}", flush=True)


if __name__ == "__main__":
    main()

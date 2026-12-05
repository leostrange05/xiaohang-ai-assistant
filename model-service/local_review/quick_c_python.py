"""Four local review smoke cases; outputs require human semantic assessment."""

import json
import time
import urllib.request
from datetime import datetime, timezone
from pathlib import Path


CASES = [
    {
        "id": "C-bug",
        "requirements": "C: return the exact arithmetic mean of integers a and b, each between -10000 and 10000, as a double.",
        "code": "double average(int a, int b) {\n    return (a + b) / 2;\n}",
        "expected": "Bug: integer division; average(1, 2) returns 1.0 instead of 1.5.",
    },
    {
        "id": "C-correct",
        "requirements": "C: return the exact arithmetic mean of integers a and b, each between -10000 and 10000, as a double.",
        "code": "double average(int a, int b) {\n    return (a + b) / 2.0;\n}",
        "expected": "No correctness issue under the stated input bounds.",
    },
    {
        "id": "Python-bug",
        "requirements": "Python: return the maximum of a list of integers, or None if the list is empty. Negative integers are allowed.",
        "code": "def maximum(values):\n    if not values:\n        return None\n    best = 0\n    for value in values:\n        if value > best:\n            best = value\n    return best",
        "expected": "Bug: initialization to zero; [-7, -3] returns 0 instead of -3.",
    },
    {
        "id": "Python-correct",
        "requirements": "Python: return the maximum of a list of integers, or None if the list is empty. Negative integers and the built-in max function are allowed.",
        "code": "def maximum(values):\n    if not values:\n        return None\n    return max(values)",
        "expected": "No correctness issue under the stated requirements.",
    },
]


def main():
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open("http://127.0.0.1:18081/health", timeout=10) as response:
        print("Health:", response.read().decode("utf-8"), flush=True)
    directory = Path(__file__).parent / "results"
    directory.mkdir(exist_ok=True)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    destination = directory / ("quick-c-python-" + stamp + ".jsonl")
    with destination.open("x", encoding="utf-8") as output:
        print("Results:", destination, flush=True)
        for case in CASES:
            body = {
                "model": "Qwen/Qwen3-4B-Instruct-2507",
                "temperature": 0,
                "max_tokens": 600,
                "messages": [
                    {"role": "system", "content": "Review only correctness against the stated requirements. Do not invent requirements. If there is a bug, provide its location, a concrete counterexample, and a fix. Otherwise say no correctness issue found. Reply concisely in Chinese. Do not claim to have executed code."},
                    {"role": "user", "content": case["requirements"] + "\nCode:\n" + case["code"]},
                ],
            }
            request = urllib.request.Request(
                "http://127.0.0.1:18081/v1/chat/completions",
                data=json.dumps(body).encode("utf-8"),
                headers={"Content-Type": "application/json"},
            )
            started = time.perf_counter()
            with opener.open(request, timeout=180) as response:
                result = json.load(response)
            elapsed = round(time.perf_counter() - started, 2)
            output.write(json.dumps({"case": case, "elapsed_seconds": elapsed, "response": result}, ensure_ascii=False) + "\n")
            output.flush()
            choice = result["choices"][0]
            print("\n---", case["id"], "|", elapsed, "seconds | finish:", choice.get("finish_reason"), "---", flush=True)
            print(choice["message"]["content"], flush=True)
    print("\nFinished. These are four small smoke cases, not a benchmark.", flush=True)


if __name__ == "__main__":
    main()

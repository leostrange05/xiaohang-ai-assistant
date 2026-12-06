"""Bounded, metadata-only activity for the local operator console."""

from collections import deque
from datetime import UTC, datetime
from time import monotonic


class Activity:
    def __init__(self, secrets=()):
        self.rows = deque(maxlen=200)
        self.secrets = [value for value in secrets if value]

    def clean(self, value):
        text = str(value or "")
        for secret in self.secrets:
            text = text.replace(secret, "[hidden]")
        return text[:160]

    async def track(self, request_id, role, profile, language, action, device=None):
        row = {
            "id": request_id,
            "at": datetime.now(UTC).isoformat(),
            "role": str(role),
            "profile": profile,
            "language": language,
            "status": "running",
            "model": "",
            "elapsed_ms": 0,
            "error_code": "",
        }
        if device:
            row.update(device_id=device["id"], device_name=self.clean(device["name"]))
        self.rows.appendleft(row)
        started = monotonic()
        try:
            result = await action()
            if isinstance(result, dict):
                execution_status = result.get("status")
                row["status"] = (
                    "success"
                    if execution_status == "finished" and result.get("exit_code") == 0
                    else "failed"
                )
                row["error_code"] = "" if row["status"] == "success" else execution_status
            else:
                row.update(
                    status="success",
                    model=self.clean(getattr(result, "model", "")),
                    source=getattr(result, "source", ""),
                    provider=getattr(result, "provider", ""),
                )
                usage = getattr(result, "usage", None)
                if usage:
                    row["tokens"] = usage.total_tokens
            return result
        except BaseException as exc:
            row.update(status="failed", error_code=self.clean(getattr(exc, "code", "interrupted")))
            raise
        finally:
            row["elapsed_ms"] = round((monotonic() - started) * 1000)

    def snapshot(self):
        return [dict(row) for row in self.rows]

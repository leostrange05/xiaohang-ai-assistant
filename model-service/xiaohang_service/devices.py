"""Persistent per-device grants. Raw device tokens and pairing codes are never stored."""

import hashlib
import secrets
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from uuid import uuid4

from .errors import ServiceError


def digest(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


class DeviceStore:
    def __init__(self, path: Path):
        self.path = path
        path.parent.mkdir(parents=True, exist_ok=True)
        with self.connection() as db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS devices (
                    id TEXT PRIMARY KEY, name TEXT NOT NULL, token_hash TEXT UNIQUE NOT NULL,
                    profile TEXT NOT NULL, quota INTEGER NOT NULL, used INTEGER NOT NULL DEFAULT 0,
                    enabled INTEGER NOT NULL DEFAULT 1, revision INTEGER NOT NULL DEFAULT 1,
                    created REAL NOT NULL, last_seen REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS pairing (
                    code_hash TEXT PRIMARY KEY, expires REAL NOT NULL, profile TEXT NOT NULL,
                    quota INTEGER NOT NULL
                );
            """)

    @contextmanager
    def connection(self):
        db = sqlite3.connect(self.path, timeout=3)
        db.row_factory = sqlite3.Row
        try:
            with db:
                yield db
        finally:
            db.close()

    @staticmethod
    def validate_policy(profile, quota):
        if not isinstance(profile, str) or profile not in {"cloud", "hybrid"}:
            raise ServiceError("invalid_policy", "请选择普通 DeepSeek 或 4B 审查。", 400)
        if type(quota) is not int or not 1 <= quota <= 100000:
            raise ServiceError("invalid_quota", "设备额度应为 1–100000 次。", 400)

    @staticmethod
    def public(row):
        return {key: row[key] for key in row.keys() if key != "token_hash"}

    def issue(self, profile="cloud", quota=100, *, ttl=300):
        self.validate_policy(profile, quota)
        code = secrets.token_urlsafe(32)
        expires = time.time() + ttl
        with self.connection() as db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("DELETE FROM pairing")
            db.execute(
                "INSERT INTO pairing VALUES (?, ?, ?, ?)", (digest(code), expires, profile, quota)
            )
        return {"code": code, "expires_at": expires}

    def cancel_pairing(self):
        with self.connection() as db:
            db.execute("DELETE FROM pairing")

    def pairing_active(self):
        with self.connection() as db:
            return (
                db.execute("SELECT 1 FROM pairing WHERE expires > ?", (time.time(),)).fetchone()
                is not None
            )

    def pair(self, code, name, existing_token=""):
        if not isinstance(code, str) or not 32 <= len(code) <= 128:
            raise ServiceError("pairing_invalid", "配对码无效或已过期，请在电脑上重新生成。", 401)
        if (
            not isinstance(name, str)
            or not name.strip()
            or len(name) > 60
            or any(ord(c) < 32 for c in name)
        ):
            raise ServiceError("invalid_name", "请填写 1–60 字的设备名称。", 400)
        now, token = time.time(), "xh_device_" + secrets.token_urlsafe(32)
        with self.connection() as db:
            db.execute("BEGIN IMMEDIATE")
            pending = db.execute(
                "SELECT * FROM pairing WHERE code_hash = ? AND expires > ?", (digest(code), now)
            ).fetchone()
            if pending is None:
                raise ServiceError(
                    "pairing_invalid", "配对码已使用、过期或被更新，请重新扫码。", 401
                )
            existing = (
                db.execute(
                    "SELECT * FROM devices WHERE token_hash = ? AND enabled = 1",
                    (digest(existing_token),),
                ).fetchone()
                if existing_token
                else None
            )
            if existing:
                device_id = existing["id"]
                db.execute(
                    "UPDATE devices SET name=?,token_hash=?,last_seen=? WHERE id=?",
                    (name.strip(), digest(token), now, device_id),
                )
            else:
                device_id = uuid4().hex
                db.execute(
                    """INSERT INTO devices
                    (id,name,token_hash,profile,quota,created,last_seen) VALUES (?,?,?,?,?,?,?)""",
                    (
                        device_id,
                        name.strip(),
                        digest(token),
                        pending["profile"],
                        pending["quota"],
                        now,
                        now,
                    ),
                )
            db.execute("DELETE FROM pairing WHERE code_hash = ?", (digest(code),))
            device = self.public(
                db.execute("SELECT * FROM devices WHERE id=?", (device_id,)).fetchone()
            )
        return {"device_token": token, "device": device}

    def authenticate(self, token):
        if not token or len(token) > 256:
            raise ServiceError("unauthorized", "手机尚未授权，请扫码绑定电脑。", 401)
        with self.connection() as db:
            row = db.execute(
                "SELECT * FROM devices WHERE token_hash=?", (digest(token),)
            ).fetchone()
            if row is None:
                raise ServiceError("device_revoked", "设备授权已解除，请重新扫码绑定。", 401)
            if not row["enabled"]:
                raise ServiceError("device_disabled", "管理员已停用这台手机，请联系管理员。", 403)
            db.execute("UPDATE devices SET last_seen=? WHERE id=?", (time.time(), row["id"]))
            return self.public(row)

    def reserve(self, token, revision=None):
        with self.connection() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute(
                "SELECT * FROM devices WHERE token_hash=?", (digest(token),)
            ).fetchone()
            if row is None or not row["enabled"]:
                raise ServiceError("device_disabled", "设备授权已停用或解除。", 403)
            if revision is not None and revision != row["revision"]:
                raise ServiceError("policy_changed", "管理员已更换模型方案，请重新开始任务。", 409)
            if row["used"] >= row["quota"]:
                raise ServiceError(
                    "device_quota_exceeded", "这台手机的调用额度已用完，请联系管理员。", 429
                )
            db.execute(
                "UPDATE devices SET used=used+1,last_seen=? WHERE id=?", (time.time(), row["id"])
            )
            return self.public(row)

    def list(self):
        with self.connection() as db:
            return [
                self.public(row)
                for row in db.execute("SELECT * FROM devices ORDER BY created DESC")
            ]

    def update(self, device_id, values):
        if not values or set(values) - {"name", "profile", "quota", "enabled", "reset_usage"}:
            raise ServiceError("invalid_policy", "设备设置字段无效。", 400)
        with self.connection() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT * FROM devices WHERE id=?", (device_id,)).fetchone()
            if row is None:
                raise ServiceError("device_not_found", "设备不存在，可能已经解除绑定。", 404)
            data = dict(row)
            data.update({k: v for k, v in values.items() if k != "reset_usage"})
            self.validate_policy(data["profile"], data["quota"])
            if (
                not isinstance(data["name"], str)
                or not data["name"].strip()
                or len(data["name"]) > 60
                or any(ord(c) < 32 for c in data["name"])
            ):
                raise ServiceError("invalid_name", "设备名称应为 1–60 字。", 400)
            if "enabled" in values and type(values["enabled"]) is not bool:
                raise ServiceError("invalid_policy", "设备启用设置无效。", 400)
            if "reset_usage" in values and type(values["reset_usage"]) is not bool:
                raise ServiceError("invalid_policy", "重置额度设置无效。", 400)
            changed = data["profile"] != row["profile"] or bool(data["enabled"]) != bool(
                row["enabled"]
            )
            db.execute(
                """UPDATE devices SET name=?,profile=?,quota=?,enabled=?,used=?,revision=?
                          WHERE id=?""",
                (
                    data["name"].strip(),
                    data["profile"],
                    data["quota"],
                    int(data["enabled"]),
                    0 if values.get("reset_usage") else row["used"],
                    row["revision"] + int(changed),
                    device_id,
                ),
            )
        return self.list()

    def revoke(self, device_id):
        with self.connection() as db:
            db.execute("DELETE FROM devices WHERE id=?", (device_id,))

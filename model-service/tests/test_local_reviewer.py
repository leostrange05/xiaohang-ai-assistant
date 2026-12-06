import asyncio
import hashlib
import json
from unittest.mock import AsyncMock, Mock, patch

import pytest

from xiaohang_console.config_store import ConsoleError
from xiaohang_console.local_reviewer import LocalReviewer


def installation(tmp_path):
    package = tmp_path / "handoff"
    (package / "deploy").mkdir(parents=True)
    (package / "adapter").mkdir()
    base = tmp_path / "base.gguf"
    base.write_bytes(b"test-base")
    adapter = package / "deploy/code-review-final-lora-f16.gguf"
    adapter.write_bytes(b"test-adapter")
    server = tmp_path / "llama-server.exe"
    server.write_bytes(b"fixture-only")
    for name, file in (("gguf-base.json", base), ("conversion.json", adapter)):
        (package / "deploy" / name).write_text(json.dumps({"file": file.name, "bytes": file.stat().st_size,
                                                        "sha256": hashlib.sha256(file.read_bytes()).hexdigest()}))
    (package / "adapter/chat_template.jinja").write_text("template")
    (package / "deploy/reviewer_bridge.py").write_text("# fixture")
    directory = tmp_path / "console"
    directory.mkdir()
    (directory / "local-review.json").write_text(json.dumps({"package_dir": str(package), "base_path": str(base),
                                                          "server_exe": str(server), "device": "Vulkan1"}))
    return LocalReviewer(directory), base


def test_missing_or_modified_model_cannot_start(tmp_path):
    reviewer, base = installation(tmp_path)
    assert reviewer.installation()[1] == base
    base.write_bytes(b"tampered!")
    with pytest.raises(ConsoleError, match="校验失败"):
        reviewer.installation()


def test_reject_busy_port_without_touching_its_owner(tmp_path):
    async def run():
        server = await asyncio.start_server(lambda r, w: w.close(), "127.0.0.1", 0)
        async with server:
            port = server.sockets[0].getsockname()[1]
            reviewer = LocalReviewer(tmp_path)
            with pytest.raises(ConsoleError, match="已被占用"):
                await reviewer.free_port(port)
            assert not reviewer.state()["running"]
            reader, writer = await asyncio.open_connection("127.0.0.1", port)
            writer.close()
            await writer.wait_closed()
    asyncio.run(run())


def test_backend_startup_failure_cleans_up_owned_process(tmp_path):
    reviewer, _ = installation(tmp_path)
    process = Mock()
    process.poll.return_value = None
    reviewer.free_port = AsyncMock()
    reviewer.wait_ready = AsyncMock(side_effect=ConsoleError("load failed"))
    with patch("xiaohang_console.local_reviewer.subprocess.Popen", return_value=process):
        with pytest.raises(ConsoleError, match="load failed"):
            asyncio.run(reviewer.start())
    process.terminate.assert_called_once()
    assert not reviewer.state()["running"]


def test_start_loads_lora_then_checks_bridge_and_stop_owns_both(tmp_path):
    reviewer, _ = installation(tmp_path)
    model, bridge = Mock(), Mock()
    model.poll.return_value = bridge.poll.return_value = None
    reviewer.free_port = AsyncMock()
    reviewer.wait_ready = AsyncMock()
    with patch("xiaohang_console.local_reviewer.subprocess.Popen", side_effect=[model, bridge]) as spawn:
        asyncio.run(reviewer.start())
        assert "--lora" in spawn.call_args_list[0].args[0]
        assert reviewer.state()["ready"]
        assert reviewer.wait_ready.call_args_list[-1].kwargs == {"adapter": True}
        asyncio.run(reviewer.start())
        assert spawn.call_count == 2
        asyncio.run(reviewer.stop())
    model.terminate.assert_called_once()
    bridge.terminate.assert_called_once()
    assert not reviewer.state()["running"]


def test_partial_process_death_is_not_reported_as_ready(tmp_path):
    reviewer = LocalReviewer(tmp_path)
    reviewer.model = Mock()
    reviewer.model.poll.return_value = None
    reviewer.bridge = Mock()
    reviewer.bridge.poll.return_value = 1
    reviewer.ready = True
    assert reviewer.state()["running"]
    assert not reviewer.state()["ready"]

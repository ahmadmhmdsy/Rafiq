"""R3: worktree diff safety (symlinks, path escapes, vanished files) and git process limits."""

from __future__ import annotations

import asyncio
import builtins
import json
import os
import subprocess
from pathlib import Path

import pytest
from structlog.testing import capture_logs

from rafiq.agents import worktrees
from rafiq.agents.worktrees import GitError, WorktreeManager, run_git, untracked_file
from rafiq.config import Settings

GIT_ID = ["-c", "user.name=Test", "-c", "user.email=test@example.invalid"]


def git(repo: Path, *args: str) -> str:
    return subprocess.run(
        ["git", *GIT_ID, *args], cwd=repo, check=True, capture_output=True, text=True, encoding="utf-8"
    ).stdout


@pytest.fixture
def worktree(tmp_path: Path):
    repo = tmp_path / "my repo"
    repo.mkdir()
    git(repo, "init", "-q", "-b", "main")
    (repo / "README.md").write_text("hello\n", encoding="utf-8")
    git(repo, "add", "README.md")
    git(repo, "commit", "-q", "-m", "init")
    settings = Settings(data_dir=tmp_path / "data", repos={"test": repo})
    manager = WorktreeManager(settings)
    wt = asyncio.run(manager.create("tsk_test", "test"))
    return manager, wt


def test_untracked_symlink_is_not_followed(worktree):
    manager, wt = worktree
    outside = wt.path.parent / "outside-secret.txt"
    outside.write_text("OUTSIDE-SECRET-CONTENT\n", encoding="utf-8")
    link = wt.path / "link.txt"
    try:
        os.symlink(outside, link)
    except (OSError, NotImplementedError):
        pytest.skip("symlinks are not permitted here")
    with capture_logs() as logs:
        result = untracked_file(wt.path, "link.txt")
    assert result is not None
    assert result.patch == "" and result.additions == 0 and result.deletions == 0
    assert any(e["event"] == "diff_skip_link" and e["path"] == "link.txt" for e in logs)
    diff = asyncio.run(manager.diff("tsk_test", wt.path, wt.base_commit))
    assert "OUTSIDE-SECRET-CONTENT" not in json.dumps(diff.model_dump())


def test_untracked_parent_escape_is_not_opened(worktree):
    manager, wt = worktree
    outside = wt.path.parent / "outside.txt"
    outside.write_text("OUTSIDE-ESCAPE-CONTENT\n", encoding="utf-8")
    rel = os.path.join("..", "outside.txt")
    with capture_logs() as logs:
        result = untracked_file(wt.path, rel)
    assert result is not None and result.patch == ""
    assert any(e["event"] == "diff_skip_link" and e["path"] == rel for e in logs)
    diff = asyncio.run(manager.diff("tsk_test", wt.path, wt.base_commit))
    assert "OUTSIDE-ESCAPE-CONTENT" not in json.dumps(diff.model_dump())


def test_untracked_vanished_file_is_skipped(worktree, monkeypatch):
    manager, wt = worktree
    gone = wt.path / "ghost.txt"
    gone.write_text("ghost\n", encoding="utf-8")
    target = gone.resolve()
    real_open = builtins.open

    def deny(file, *args, **kwargs):  # type: ignore[no-untyped-def]
        if isinstance(file, (str, os.PathLike)) and Path(file).resolve() == target:
            raise FileNotFoundError(str(file))
        return real_open(file, *args, **kwargs)

    monkeypatch.setattr(builtins, "open", deny)
    with capture_logs() as logs:
        diff = asyncio.run(manager.diff("tsk_test", wt.path, wt.base_commit))
    assert diff.files == []
    assert any(
        e["event"] == "diff_file_vanished" and e["path"] == "ghost.txt"
        and e["error"] == "FileNotFoundError"
        for e in logs
    )


def test_run_git_env_is_minimal(monkeypatch):
    monkeypatch.setenv("RAFIQ_FAKE_SECRET", "x")
    monkeypatch.setenv("DEEPSEEK_API_KEY", "y")
    captured: dict = {}

    class FakeProc:
        returncode = 0

        async def communicate(self) -> tuple[bytes, bytes]:
            return b"out", b""

    async def fake_exec(*args, **kwargs):  # type: ignore[no-untyped-def]
        captured.update(kwargs)
        return FakeProc()

    monkeypatch.setattr(worktrees.asyncio, "create_subprocess_exec", fake_exec)
    code, out, err = asyncio.run(run_git(Path.cwd(), "status"))
    assert code == 0 and out == "out" and err == ""
    env = captured["env"]
    names = {k.upper() for k in env}
    assert "RAFIQ_FAKE_SECRET" not in names and "DEEPSEEK_API_KEY" not in names
    assert env["GIT_TERMINAL_PROMPT"] == "0" and env["GIT_OPTIONAL_LOCKS"] == "0"
    assert "PATH" in names


def test_run_git_timeout_kills_and_logs(monkeypatch):
    class SlowProc:
        returncode = None

        def __init__(self) -> None:
            self.killed = False
            self.waited = False

        async def communicate(self) -> tuple[bytes, bytes]:
            await asyncio.sleep(10)
            return b"", b""

        def kill(self) -> None:
            self.killed = True

        async def wait(self) -> None:
            self.waited = True
            self.returncode = -9

    proc = SlowProc()

    async def fake_exec(*args, **kwargs):  # type: ignore[no-untyped-def]
        return proc

    monkeypatch.setattr(worktrees.asyncio, "create_subprocess_exec", fake_exec)
    monkeypatch.setattr(worktrees, "GIT_TIMEOUT_S", 0.1)
    with capture_logs() as logs:
        with pytest.raises(GitError, match=r"git status timed out after 0.1s"):
            asyncio.run(run_git(Path.cwd(), "status"))
    assert proc.killed and proc.waited
    entry = next(e for e in logs if e["event"] == "git_timeout")
    assert entry["subcommand"] == "status" and entry["cwd"] == str(Path.cwd())


def test_run_git_timeout_clock_is_used_with_cancel(monkeypatch):
    class SlowProc:
        returncode = None

        def __init__(self) -> None:
            self.killed = False
            self.waited = False

        async def communicate(self) -> tuple[bytes, bytes]:
            await asyncio.sleep(10)
            return b"", b""

        def kill(self) -> None:
            self.killed = True

        async def wait(self) -> None:
            self.waited = True

    proc = SlowProc()

    async def fake_exec(*args, **kwargs):  # type: ignore[no-untyped-def]
        return proc

    monkeypatch.setattr(worktrees.asyncio, "create_subprocess_exec", fake_exec)

    async def main() -> None:
        task = asyncio.create_task(run_git(Path.cwd(), "status"))
        await asyncio.sleep(0.05)
        task.cancel()
        with pytest.raises(asyncio.CancelledError):
            await task

    asyncio.run(main())
    assert proc.killed and proc.waited


def test_run_git_failure_logs_short_stderr_not_stdout(monkeypatch):
    class FailProc:
        returncode = 2

        async def communicate(self) -> tuple[bytes, bytes]:
            return b"OUT-SHOULD-NOT-BE-LOGGED", b"fatal: " + b"x" * 400

    async def fake_exec(*args, **kwargs):  # type: ignore[no-untyped-def]
        return FailProc()

    monkeypatch.setattr(worktrees.asyncio, "create_subprocess_exec", fake_exec)
    with capture_logs() as logs:
        with pytest.raises(GitError, match="git status failed"):
            asyncio.run(run_git(Path.cwd(), "status"))
    entry = next(e for e in logs if e["event"] == "git_failed")
    assert entry["subcommand"] == "status" and entry["exit_code"] == 2
    assert len(entry["stderr"]) <= 200
    assert "OUT-SHOULD-NOT-BE-LOGGED" not in json.dumps(logs, default=str)

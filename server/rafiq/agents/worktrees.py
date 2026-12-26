"""Git worktrees for tasks, and the task diff.

git is run with an argument list (never a shell). Only repos listed in config can be used.
Worktrees are never deleted automatically: `rafiqsham worktree prune --done` removes them on request.
"""

from __future__ import annotations

import asyncio
import codecs
import os
import re
import stat
from dataclasses import dataclass
from pathlib import Path

import structlog

from rafiq.config import Settings
from rafiq.contracts.models import DiffFile, TaskDiff
from rafiq.errors import invalid

log = structlog.get_logger("rafiq.agents.worktrees")

DIFF_CAP_BYTES = 512 * 1024
_UNTRACKED_READ_CAP = DIFF_CAP_BYTES + 1
GIT_ENV_KEYS = (
    "PATH", "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "TEMP", "TMP", "HOME", "USERPROFILE",
    "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA", "PROGRAMDATA", "LANG", "LC_ALL",
)
GIT_TIMEOUT_S = 60


class GitError(Exception):
    pass


@dataclass(frozen=True)
class Worktree:
    path: Path
    branch: str
    base_commit: str


def _git_env() -> dict[str, str]:
    allowed = {key.upper() for key in GIT_ENV_KEYS}
    env = {key: value for key, value in os.environ.items() if key.upper() in allowed}
    env["GIT_TERMINAL_PROMPT"] = "0"
    env["GIT_OPTIONAL_LOCKS"] = "0"
    return env


async def run_git(cwd: Path, *args: str, check: bool = True) -> tuple[int, str, str]:
    proc = await asyncio.create_subprocess_exec(
        "git", *args, cwd=str(cwd), env=_git_env(),
        stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE,
    )
    try:
        out, err = await asyncio.wait_for(proc.communicate(), GIT_TIMEOUT_S)
    except TimeoutError:
        proc.kill()
        await proc.wait()
        log.warning("git_timeout", subcommand=args[0], cwd=str(cwd))
        raise GitError(f"git {args[0]} timed out after {GIT_TIMEOUT_S}s") from None
    except asyncio.CancelledError:
        proc.kill()
        await proc.wait()
        raise
    code = proc.returncode or 0
    text_out = out.decode("utf-8", errors="replace")
    text_err = err.decode("utf-8", errors="replace").strip()
    if check and code != 0:
        log.warning("git_failed", subcommand=args[0], exit_code=code, stderr=text_err[:200])
        raise GitError(f"git {args[0]} failed: {text_err[:500] or f'exit code {code}'}")
    return code, text_out, text_err


class WorktreeManager:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings

    @property
    def root(self) -> Path:
        return self.settings.data_dir / "worktrees"

    def repo_path(self, repo_id: str) -> Path:
        path = self.settings.repos.get(repo_id)
        if path is None:
            raise invalid(f"Unknown repo '{repo_id}'. Only repos listed in config.yaml can be used.")
        return Path(path).expanduser()

    async def check_repo(self, repo_id: str) -> Path:
        """The repo's path if it is a git repo with at least one commit; else 400 invalid."""
        path = self.repo_path(repo_id)
        if not path.is_dir():
            raise invalid(f"Repo '{repo_id}' path does not exist: {path}")
        code, _, _ = await run_git(path, "rev-parse", "--verify", "--quiet", "HEAD^{commit}", check=False)
        if code != 0:
            raise invalid(f"Repo '{repo_id}' is not a git repository with at least one commit.")
        return path

    async def create(self, task_id: str, repo_id: str) -> Worktree:
        repo = await self.check_repo(repo_id)
        _, head, _ = await run_git(repo, "rev-parse", "HEAD")
        base = head.strip()
        path = self.root / task_id
        branch = f"rafiq/{task_id}"
        self.root.mkdir(parents=True, exist_ok=True)
        await run_git(repo, "worktree", "add", "-b", branch, str(path), base)
        return Worktree(path=path, branch=branch, base_commit=base)

    async def has_changes(self, path: Path, base: str | None) -> bool:
        """Uncommitted changes (incl. untracked files), or new commits on top of the base."""
        _, status, _ = await run_git(path, "status", "--porcelain")
        if status.strip():
            return True
        if base:
            _, head, _ = await run_git(path, "rev-parse", "HEAD")
            return head.strip() != base
        return False

    async def remove(self, repo_id: str, path: Path) -> None:
        await run_git(self.repo_path(repo_id), "worktree", "remove", "--force", str(path))

    async def diff(self, task_id: str, path: Path | None, base: str | None) -> TaskDiff:
        if path is None or base is None or not path.is_dir():
            return TaskDiff(task_id=task_id, files=[])
        _, text, _ = await run_git(
            path, "-c", "core.quotePath=false", "diff", "--no-color", "--no-ext-diff", "-M",
            "--src-prefix=a/", "--dst-prefix=b/", base,
        )
        files = parse_diff(text)
        _, others, _ = await run_git(path, "ls-files", "--others", "--exclude-standard", "-z")
        for rel in sorted(p for p in others.split("\0") if p):
            file = untracked_file(path, rel)
            if file is not None:
                files.append(file)
        return cap_diff(task_id, files)


def cap_diff(task_id: str, files: list[DiffFile], cap: int = DIFF_CAP_BYTES) -> TaskDiff:
    kept: list[DiffFile] = []
    total = 0
    for f in files:
        size = len(f.patch.encode("utf-8"))
        if total + size > cap:
            room = cap - total
            if room > 0:
                cut = f.patch.encode("utf-8")[:room].decode("utf-8", errors="ignore")
                cut = cut[: cut.rfind("\n") + 1] if "\n" in cut else ""
                kept.append(f.model_copy(update={"patch": cut}))
            return TaskDiff(task_id=task_id, files=kept, truncated=True)
        kept.append(f)
        total += size
    return TaskDiff(task_id=task_id, files=kept)


def _is_link(path: Path, st: os.stat_result) -> bool:
    if stat.S_ISLNK(st.st_mode):
        return True
    isjunction = getattr(os.path, "isjunction", None)
    if isjunction is not None:
        try:
            if isjunction(path):
                return True
        except OSError:
            pass
    attrs = getattr(st, "st_file_attributes", 0)
    reparse = getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0)
    return bool(reparse and attrs & reparse)


def _empty_untracked(rel: str) -> DiffFile:
    return DiffFile(path=rel, status="added", additions=0, deletions=0, patch="")


def untracked_file(worktree: Path, rel: str) -> DiffFile | None:
    root = worktree.resolve()
    path = worktree / rel
    try:
        resolved = path.resolve()
    except OSError:
        # Can't prove the path stays inside the worktree: fail closed, never open it.
        log.info("diff_skip_link", path=rel)
        return _empty_untracked(rel)
    if not resolved.is_relative_to(root):
        log.info("diff_skip_link", path=rel)
        return _empty_untracked(rel)
    try:
        st = os.lstat(path)
    except (FileNotFoundError, PermissionError, IsADirectoryError) as exc:
        log.info("diff_file_vanished", path=rel, error=type(exc).__name__)
        return None
    if _is_link(path, st):
        # Never follow a link or reparse point: the agent could point at ~/.rafiq/.env.
        log.info("diff_skip_link", path=rel)
        return _empty_untracked(rel)
    try:
        with open(path, "rb") as fh:
            data = fh.read(_UNTRACKED_READ_CAP)
    except (FileNotFoundError, PermissionError, IsADirectoryError) as exc:
        log.info("diff_file_vanished", path=rel, error=type(exc).__name__)
        return None
    if b"\0" in data:
        return _empty_untracked(rel)
    lines = data.decode("utf-8", errors="replace").splitlines()
    if not lines:
        return _empty_untracked(rel)
    body = "".join(f"+{line}\n" for line in lines)
    return DiffFile(path=rel, status="added", additions=len(lines), deletions=0,
                    patch=f"@@ -0,0 +1,{len(lines)} @@\n{body}")


_BLOCK = re.compile(r"^(?=diff --git )", re.MULTILINE)


def _unquote(name: str) -> str:
    name = name.rstrip("\t")
    if len(name) >= 2 and name.startswith('"') and name.endswith('"'):
        raw = codecs.escape_decode(name[1:-1].encode("utf-8"))[0]
        return raw.decode("utf-8", errors="replace")  # type: ignore[union-attr]
    return name


def _strip_prefix(name: str) -> str | None:
    name = _unquote(name)
    if name == "/dev/null":
        return None
    return name[2:] if name[:2] in ("a/", "b/") else name


def parse_diff(text: str) -> list[DiffFile]:
    """Parse `git diff` output (a/ b/ prefixes) into DiffFile entries; patch starts at the first @@."""
    files: list[DiffFile] = []
    for block in _BLOCK.split(text):
        if not block.startswith("diff --git "):
            continue
        lines = block.split("\n")
        if lines and lines[-1] == "":
            lines.pop()
        status = "modified"
        old: str | None = None
        new: str | None = None
        hunk_start = len(lines)
        for i, line in enumerate(lines[1:], start=1):
            if line.startswith("@@"):
                hunk_start = i
                break
            if line.startswith("new file mode"):
                status = "added"
            elif line.startswith("deleted file mode"):
                status = "deleted"
            elif line.startswith("rename from "):
                status, old = "renamed", _unquote(line[len("rename from "):])
            elif line.startswith("rename to "):
                status, new = "renamed", _unquote(line[len("rename to "):])
            elif line.startswith("--- ") and old is None:
                old = _strip_prefix(line[4:])
            elif line.startswith("+++ ") and new is None:
                new = _strip_prefix(line[4:])
        path = new or old or _path_from_header(lines[0])
        hunk = lines[hunk_start:]
        additions = sum(1 for ln in hunk if ln.startswith("+"))
        deletions = sum(1 for ln in hunk if ln.startswith("-"))
        patch = "".join(f"{ln}\n" for ln in hunk)
        files.append(DiffFile(path=path, status=status, additions=additions,  # type: ignore[arg-type]
                              deletions=deletions, patch=patch))
    return files


def _path_from_header(header: str) -> str:
    # "diff --git a/X b/X" with no ---/+++ lines (mode-only or binary change): both halves are equal.
    rest = header[len("diff --git "):]
    half = (len(rest) - 1) // 2
    return _strip_prefix(rest[half + 1:]) or rest

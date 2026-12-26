"""`rafiqsham setup`: writes a usable config once, and never touches existing files, .env or the network."""

from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

import pytest
from typer.testing import CliRunner

from rafiq import cli, doctor
from rafiq import setup as steps
from rafiq.config import Settings, get_settings

STATUS = {"Self": {"DNSName": "my-pc.tail-net.ts.net."}}


@pytest.fixture
def pc(tmp_path, monkeypatch):
    """A PC with Claude Code, Git and Tailscale on PATH. Returns the commands that were run."""
    data = tmp_path / "data dir"
    monkeypatch.setenv("RAFIQ_DATA_DIR", str(data))
    monkeypatch.setenv("APPDATA", str(tmp_path / "Roaming"))
    get_settings.cache_clear()
    installed = {"claude-agent-acp", "git", "tailscale"}
    calls: list[list[str]] = []

    def run(argv: list[str], timeout: float) -> tuple[int, str]:
        calls.append(argv)
        if Path(argv[0]).stem == "tailscale":
            return 0, json.dumps(STATUS)
        return (0, "true") if (Path(argv[2]) / ".git").exists() else (128, "fatal")

    monkeypatch.setattr(cli.shutil, "which", lambda n: f"C:\\Tools\\{n}.exe" if n in installed else None)
    monkeypatch.setattr(doctor, "run_command", run)
    yield type("Pc", (), {"data": data, "calls": calls, "installed": installed, "tmp": tmp_path})
    get_settings.cache_clear()


def project(pc, name: str = "my project") -> Path:
    path = pc.tmp / name
    (path / ".git").mkdir(parents=True)
    return path


def setup(*args: str):
    return CliRunner().invoke(cli.app, ["setup", *args])


def test_writes_a_config_the_server_can_load(pc) -> None:
    repo = project(pc, "مشروع one")
    result = setup("--repo", str(repo))
    assert result.exit_code == 0, result.output
    get_settings.cache_clear()
    settings = Settings()
    assert settings.repos == {"مشروع one": repo.resolve()}
    assert list(settings.agents) == ["claude"]
    assert settings.agents["claude"].session_mode == "default"  # every action asks
    assert settings.public_url == "https://my-pc.tail-net.ts.net"
    assert settings.bind_host == "127.0.0.1"
    assert [p.name for p in pc.data.iterdir()] == ["config.yaml"]  # no .env


def test_only_reads_from_tailscale(pc) -> None:
    setup("--repo", str(project(pc)))
    assert [c[1:] for c in pc.calls if Path(c[0]).stem == "tailscale"] == [["status", "--json"]]


def test_never_overwrites_a_config(pc) -> None:
    pc.data.mkdir()
    (pc.data / "config.yaml").write_text("port: 9001\n", encoding="utf-8")
    result = setup("--repo", str(project(pc)))
    assert result.exit_code == 0
    assert "--repo was not used" in result.output
    assert "tailscale serve --bg 9001" in result.output
    assert (pc.data / "config.yaml").read_text(encoding="utf-8") == "port: 9001\n"


@pytest.mark.parametrize("case", ["no agent", "no repo", "not git", "missing", "same name"])
def test_writes_nothing_when_something_is_missing(pc, case: str) -> None:
    args = ["--repo", str(project(pc))]
    if case == "no agent":
        pc.installed.discard("claude-agent-acp")
    elif case == "no repo":
        args = []
    elif case == "not git":
        (pc.tmp / "plain").mkdir()
        args += ["--repo", str(pc.tmp / "plain")]
    elif case == "missing":
        args += ["--repo", str(pc.tmp / "nowhere")]
    else:
        args += ["--repo", str(project(pc, "other/my project"))]
    result = setup(*args, *(["--autostart"] if sys.platform == "win32" else []))
    assert result.exit_code == 1
    assert "Nothing was changed" in result.output
    assert not pc.data.exists()
    assert not (pc.tmp / "Roaming").exists()


@pytest.mark.parametrize("raw", ["", "[]", "{}", '{"Self": null}', '{"Self": {"DNSName": ""}}',
                                 '{"Self": {"DNSName": "bad name.x"}}'])
def test_no_phone_address_without_a_tailnet_name(raw: str) -> None:
    assert steps.tailscale_url(lambda n: n, lambda argv, t: (0, raw)) is None
    assert steps.tailscale_url(lambda n: None, lambda argv, t: (0, json.dumps(STATUS))) is None


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_autostart_is_opt_in_and_keeps_an_existing_file(pc) -> None:
    link = steps.startup_folder(str(pc.tmp / "Roaming")) / "rafiq.cmd"
    setup("--repo", str(project(pc)))
    assert not link.exists()
    assert setup("--autostart").exit_code == 0
    assert "serve.ps1" in link.read_text(encoding="utf-8")
    link.write_text("mine", encoding="utf-8")
    assert "Kept the existing login start file" in setup("--autostart").output
    assert link.read_text(encoding="utf-8") == "mine"


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_autostart_file_really_starts_the_script(tmp_path) -> None:
    folder = tmp_path / "100% رفيق الشام (x)"
    folder.mkdir()
    probe = folder / "serve.ps1"
    body = 'Set-Content -Encoding UTF8 "$PSScriptRoot\\ran.txt" $env:RAFIQ_DATA_DIR'
    probe.write_text(body, encoding="utf-8")
    text = steps.autostart_script(probe, str(folder)).replace('start ""', 'start "" /wait')
    cmd = tmp_path / "rafiq.cmd"
    cmd.write_bytes(text.encode("utf-8"))
    subprocess.run(["cmd.exe", "/c", str(cmd)], check=True, timeout=60, stdin=subprocess.DEVNULL)
    assert (folder / "ran.txt").read_text(encoding="utf-8-sig").strip() == str(folder)

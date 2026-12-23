#!/usr/bin/env python3
"""Walks through docs/LOCAL-WINDOWS.md with the real one-file jar, the way a person would on their own computer.

    python scripts/local_smoke.py feature-intelligence-local.jar

Starts the jar with --local under a throw-away home folder, finds and adds a repository, connects an AI tool, records
progress in Chinese, checks that a colleague's push is noticed without pulling, then kills the server and checks that it
starts again with its data. CI runs it on Windows. Python standard library only.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request
from pathlib import Path

PORT = 18080
URL = f"http://localhost:{PORT}"
SUMMARY = "功能进度表完成：对账单 ✓"


def call(method: str, path: str, body: dict | None = None):
    request = urllib.request.Request(URL + path, method=method, headers={"Content-Type": "application/json"},
                                     data=None if body is None else json.dumps(body).encode())
    with urllib.request.urlopen(request, timeout=120) as response:
        return json.loads(response.read() or b"null")


def git(cwd: Path, *args: str, who: str = "me") -> None:
    subprocess.run(["git", "-c", f"user.name={who}", "-c", f"user.email={who}@example.com", "-c", "commit.gpgsign=false",
                    "-C", str(cwd), *args], check=True, capture_output=True)


def commit(cwd: Path, file: str, message: str, who: str = "me") -> None:
    path = cwd / file
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(f"{message}\n", encoding="utf-8")
    git(cwd, "add", ".", who=who)
    git(cwd, "commit", "-q", "-m", message, who=who)


def start(jar: str, home: Path, log: Path) -> subprocess.Popen:
    process = subprocess.Popen(["java", f"-Duser.home={home}", "-jar", jar, "--local", f"--server.port={PORT}"],
                               stdout=log.open("ab"), stderr=subprocess.STDOUT)
    deadline = time.time() + 150
    while time.time() < deadline:
        if process.poll() is not None:
            break
        try:
            if call("GET", "/actuator/health")["status"] == "UP":
                return process
        except OSError:
            time.sleep(1)
    process.kill()
    raise SystemExit("The server did not start. Its log:\n" + log.read_text(encoding="utf-8", errors="replace")[-6000:])


def check(condition: bool, what: str) -> None:
    print(("ok   " if condition else "FAIL ") + what, flush=True)
    if not condition:
        raise SystemExit(1)


def main(jar: str) -> None:
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    # Not mkdtemp: on Windows it makes a folder that PostgreSQL, which gives up administrator rights, cannot open.
    base = Path(tempfile.gettempdir()).resolve() / f"fi smoke {os.getpid()}-{int(time.time())}"
    base.mkdir()
    home, own = base / "home", base / "own"
    home.mkdir()
    origin, colleague, mine = base / "origin.git", base / "colleague", own / "pay"
    subprocess.run(["git", "init", "-q", "--bare", "-b", "main", str(origin)], check=True)
    subprocess.run(["git", "clone", "-q", str(origin), str(colleague)], check=True, capture_output=True)
    commit(colleague, "ledger/Ledger.java", "FI-1 ledger", who="bob")
    git(colleague, "push", "-q", "origin", "HEAD:main")
    subprocess.run(["git", "clone", "-q", str(origin), str(mine)], check=True, capture_output=True)
    git(mine, "config", "user.email", "me@example.com")
    git(mine, "checkout", "-q", "-b", "feature/FI-2-对账单")
    commit(mine, "ledger/Statement.java", "FI-2 对账单")

    env = {**os.environ, "HOME": str(home), "USERPROFILE": str(home), "FI_HOME": str(home / ".feature-intelligence")}
    log = base / "server.log"
    server = start(jar, home, log)
    try:
        check(call("GET", "/api/v1/session")["local"], "the server runs in local mode")
        with urllib.request.urlopen(URL, timeout=30) as page:
            check(b"<div id=" in page.read(), "the web page is served")
        found = call("GET", "/api/v1/local/repositories?folder=" + urllib.parse.quote(str(own)))
        check([r["name"] for r in found] == ["pay"], "the repository is found under its folder")
        call("POST", "/api/v1/projects", {"key": "mine", "name": "我的项目"})
        call("POST", "/api/v1/projects/mine/repositories", {"name": "pay", "location": found[0]["path"],
                                                           "integrationBranches": found[0]["integrationBranches"]})
        reports = call("POST", "/api/v1/projects/mine/scan")
        check(reports[0]["error"] is None and reports[0]["newCommits"] == 2, "it is scanned")

        script = base / "fi-hook.py"
        with urllib.request.urlopen(URL + "/api/v1/harness/fi-hook.py", timeout=30) as response:
            script.write_bytes(response.read())
        install = subprocess.run([sys.executable, str(script), "install", "--tool", "claude-code", "--url", URL,
                                  "--repo", str(mine)], env=env, capture_output=True, encoding="utf-8")
        check(install.returncode == 0 and "FI-2" in install.stdout, "the AI tool is connected and sees the feature")

        # Exactly what Claude Code does: start the server named in .mcp.json and talk UTF-8 to it.
        mcp = json.loads((mine / ".mcp.json").read_text(encoding="utf-8"))["mcpServers"]["feature-intelligence"]
        message = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                   "params": {"name": "record_progress", "arguments": {"summary": SUMMARY}}}
        answer = subprocess.run([mcp["command"], *mcp["args"]], cwd=mine, env=env, capture_output=True,
                                input=(json.dumps(message, ensure_ascii=False) + "\n").encode())
        check(not json.loads(answer.stdout)["result"]["isError"], "progress is recorded from the AI tool")

        commit(colleague, "ledger/Ledger.java", "FI-3 change the ledger", who="bob")
        git(colleague, "push", "-q", "origin", "HEAD:main")
        call("POST", "/api/v1/projects/mine/scan")
        changes = call("GET", "/api/v1/projects/mine/changes")
        check(any("FI-3" in json.dumps(c) for c in changes), "a colleague's push is noticed without pulling")
        impacts = subprocess.run([sys.executable, str(script), "impacts"], cwd=mine, env=env, capture_output=True,
                                 encoding="utf-8")
        check("FI-3" in impacts.stdout, "and the AI tool lists it as affecting me")
    finally:
        server.kill()  # like ending the task or losing power: the database gets no chance to stop
        server.wait()

    server = start(jar, home, log)
    try:
        overview = json.dumps(call("GET", "/api/v1/projects/mine/overview"), ensure_ascii=False)
        check(SUMMARY in overview, "after a crash it starts again with its data, Chinese text intact")
    finally:
        server.terminate()
        server.wait()
    print("All good.")


if __name__ == "__main__":
    main(sys.argv[1])

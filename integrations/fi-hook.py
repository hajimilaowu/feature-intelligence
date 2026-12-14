#!/usr/bin/env python3
"""Feature Intelligence hook adapter for AI coding tools (Claude Code, Codex, OpenCode, Pi).

Install in a repository (run inside the repository):

    FI_TOKEN=<api token> python3 fi-hook.py install --tool claude-code --url http://fi.example.internal:8080
    FI_TOKEN=<api token> python3 fi-hook.py install --tool codex --url http://fi.example.internal:8080
    FI_TOKEN=<api token> python3 fi-hook.py install --tool opencode --url http://fi.example.internal:8080
    FI_TOKEN=<api token> python3 fi-hook.py install --tool pi --url http://fi.example.internal:8080

The API token comes from your Feature Intelligence administrator. It is stored in .git/feature-intelligence.json
(readable only by you, never committed). ``--token`` works too, but leaves the token in your shell history.

Other commands:

    python3 fi-hook.py context     # show the context a new AI session on this branch would get
    python3 fi-hook.py uninstall --tool claude-code

The tool calls ``fi-hook.py hook <tool>`` on SessionStart, PostToolUse, Stop and SessionEnd. Claude Code and Codex
call it from their hook settings; OpenCode and Pi load a small generated plugin (``.opencode/plugins/`` or
``.pi/extensions/``) that translates their events into the same calls and adds the returned context to the system
prompt. The adapter sends only
repository metadata (path, remote, branch, HEAD, git user email) and the paths of edited files. Prompts, replies and
transcripts are never read or sent. A hook never fails the AI tool: every error exits 0 and is logged locally.

Only the Python 3 standard library is used.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

VERSION = "0.4.0"
HOME_DIR = Path(os.environ.get("FI_HOME", Path.home() / ".feature-intelligence"))
CONFIG_NAME = "feature-intelligence.json"
MARKER = "fi-hook.py"
TOOLS = ("claude-code", "codex", "opencode", "pi")
PLUGIN_TOOLS = ("opencode", "pi")

CLAUDE_EDIT_TOOLS = "Edit|Write|MultiEdit|NotebookEdit"
CODEX_EDIT_TOOLS = "apply_patch|Edit|Write"
PATCH_FILE_RE = re.compile(r"^\*\*\* (?:Add|Update|Delete) File: (.+?)\s*$|^\*\*\* Move to: (.+?)\s*$", re.MULTILINE)


# ---------------------------------------------------------------- git helpers

def git(cwd: str, *args: str) -> str | None:
    try:
        out = subprocess.run(["git", "-C", cwd, *args], capture_output=True, text=True, timeout=3)
    except (OSError, subprocess.SubprocessError):
        return None
    if out.returncode != 0:
        return None
    value = out.stdout.strip()
    return value or None


def repo_info(cwd: str) -> dict | None:
    root = git(cwd, "rev-parse", "--show-toplevel")
    if not root:
        return None
    return {
        "root": root,
        "remoteUrl": git(root, "remote", "get-url", "origin"),
        "branch": git(root, "branch", "--show-current"),
        "headSha": git(root, "rev-parse", "HEAD"),
    }


def git_dir(cwd: str) -> Path | None:
    common = git(cwd, "rev-parse", "--path-format=absolute", "--git-common-dir")
    return Path(common) if common else None


# ---------------------------------------------------------------- config

def load_config(cwd: str) -> dict:
    """Repository config (in .git, never committed) wins over the user config; env vars win over both."""
    config: dict = {}
    for path in (HOME_DIR / "config.json", (git_dir(cwd) or Path("/nonexistent")) / CONFIG_NAME):
        try:
            config.update(json.loads(path.read_text(encoding="utf-8")))
        except (OSError, ValueError):
            pass
    if os.environ.get("FI_URL"):
        config["url"] = os.environ["FI_URL"]
    if os.environ.get("FI_PROJECT"):
        config["project"] = os.environ["FI_PROJECT"]
    if os.environ.get("FI_TOKEN"):
        config["token"] = os.environ["FI_TOKEN"]
    return config


def log(message: str) -> None:
    try:
        HOME_DIR.mkdir(parents=True, exist_ok=True)
        path = HOME_DIR / "hook.log"
        if path.exists() and path.stat().st_size > 256_000:
            path.replace(path.with_suffix(".log.1"))
        with path.open("a", encoding="utf-8") as f:
            f.write(f"{time.strftime('%Y-%m-%dT%H:%M:%S')} {message}\n")
    except OSError:
        pass


def post(url: str, path: str, payload: dict, timeout: float, token: str | None = None) -> dict:
    headers = {"Content-Type": "application/json", "User-Agent": f"fi-hook/{VERSION}"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(
        url.rstrip("/") + path,
        data=json.dumps(payload).encode("utf-8"),
        headers=headers,
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as res:
        return json.loads(res.read().decode("utf-8") or "{}")


# ---------------------------------------------------------------- event mapping

def relative_to_root(path: str, root: str, cwd: str) -> str | None:
    if not path:
        return None
    p = Path(path)
    if not p.is_absolute():
        p = Path(cwd) / p
    try:
        rel = os.path.relpath(os.path.normpath(str(p)), os.path.normpath(root))
    except ValueError:  # different drive on Windows
        return None
    if rel.startswith(".."):
        return None
    return rel.replace(os.sep, "/")


def edited_files(event: dict, root: str) -> list[str]:
    """Paths changed by a tool call, relative to the repository root."""
    cwd = event.get("cwd") or root
    tool_input = event.get("tool_input") or {}
    candidates: list[str] = []
    if isinstance(tool_input, dict):
        for key in ("file_path", "notebook_path", "path"):
            if isinstance(tool_input.get(key), str):
                candidates.append(tool_input[key])
        for key in ("command", "input", "patch"):
            text = tool_input.get(key)
            if isinstance(text, list):
                text = "\n".join(str(t) for t in text)
            if isinstance(text, str) and "*** Begin Patch" in text:
                for added, moved in PATCH_FILE_RE.findall(text):
                    candidates.append(added or moved)
    elif isinstance(tool_input, str) and "*** Begin Patch" in tool_input:
        candidates += [a or m for a, m in PATCH_FILE_RE.findall(tool_input)]
    result: list[str] = []
    for c in candidates:
        rel = relative_to_root(c, root, cwd)
        if rel and rel not in result:
            result.append(rel)
    return result


def build_request(tool: str, event: dict, repo: dict, config: dict, cwd: str) -> dict:
    name = event.get("hook_event_name", "")
    return {
        "tool": tool,
        "event": name,
        "sessionId": event.get("session_id"),
        "project": config.get("project"),
        "repository": repo,
        "userEmail": git(cwd, "config", "user.email"),
        "model": event.get("model") if isinstance(event.get("model"), str) else None,
        "source": event.get("source"),
        "toolName": event.get("tool_name"),
        "files": edited_files(event, repo["root"]) if name == "PostToolUse" else [],
        "reason": event.get("reason"),
    }


def run_hook(tool: str, stdin_text: str) -> str:
    """Handles one hook call and returns what to print on stdout ('' for nothing)."""
    try:
        event = json.loads(stdin_text or "{}")
    except ValueError:
        log(f"{tool}: invalid hook input")
        return ""
    name = event.get("hook_event_name")
    cwd = event.get("cwd") or os.getcwd()
    if name not in ("SessionStart", "PostToolUse", "Stop", "SessionEnd") or not event.get("session_id"):
        return ""
    config = load_config(cwd)
    if not config.get("url"):
        return ""  # not installed for this repository
    repo = repo_info(cwd)
    if not repo:
        return ""
    if name == "PostToolUse" and not edited_files(event, repo["root"]):
        return ""
    timeout = 0.8 if name == "SessionEnd" else float(config.get("timeoutSeconds", 3))
    try:
        response = post(config["url"], "/api/v1/harness/hooks", build_request(tool, event, repo, config, cwd), timeout,
                        config.get("token"))
    except (urllib.error.URLError, OSError, ValueError) as e:
        log(f"{tool} {name}: {e}")
        return ""
    if name == "SessionStart" and response.get("context"):
        return json.dumps({"hookSpecificOutput": {"hookEventName": "SessionStart",
                                                  "additionalContext": response["context"]}}, ensure_ascii=False)
    if not response.get("recognized") and response.get("message"):
        log(f"{tool} {name}: {response['message']}")
    return ""


# ---------------------------------------------------------------- install

def installed_script() -> Path:
    """Copies this script to ~/.feature-intelligence so hooks keep working if the download is deleted."""
    HOME_DIR.mkdir(parents=True, exist_ok=True)
    target = HOME_DIR / "fi-hook.py"
    source = Path(__file__).resolve()
    if source != target.resolve():
        shutil.copyfile(source, target)
    return target


def hook_command(tool: str, script: Path) -> str:
    return f'"{sys.executable}" "{script}" hook {tool}'


def hook_entries(tool: str, command: str) -> dict:
    def entry(matcher: str | None, timeout: int) -> dict:
        group: dict = {"hooks": [{"type": "command", "command": command, "timeout": timeout}]}
        if matcher:
            group["matcher"] = matcher
        return group

    edits = CLAUDE_EDIT_TOOLS if tool == "claude-code" else CODEX_EDIT_TOOLS
    return {
        "SessionStart": [entry(None, 10)],
        "PostToolUse": [entry(edits, 5)],
        "Stop": [entry(None, 5)],
        "SessionEnd": [entry(None, 1 if tool == "codex" else 2)],
    }


def is_ours(group: dict) -> bool:
    return any(MARKER in str(h.get("command", "")) for h in group.get("hooks", []))


def merge_hooks(settings: dict, entries: dict) -> dict:
    """Replaces our previous entries and keeps everything else the user configured."""
    hooks = settings.setdefault("hooks", {})
    for event, groups in entries.items():
        kept = [g for g in hooks.get(event, []) if not is_ours(g)]
        hooks[event] = kept + groups
    return settings


def remove_hooks(settings: dict) -> dict:
    hooks = settings.get("hooks", {})
    for event in list(hooks):
        hooks[event] = [g for g in hooks[event] if not is_ours(g)]
        if not hooks[event]:
            del hooks[event]
    if not hooks:
        settings.pop("hooks", None)
    return settings


def settings_path(tool: str, root: Path) -> Path:
    return root / ".claude" / "settings.local.json" if tool == "claude-code" else root / ".codex" / "hooks.json"


def read_json(path: Path) -> dict:
    if not path.exists():
        return {}
    text = path.read_text(encoding="utf-8").strip()
    return json.loads(text) if text else {}


def write_json(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def exclude_locally(gdir: Path, relative: str) -> None:
    """Keeps the personal hook file out of commits without touching the shared .gitignore."""
    exclude = gdir / "info" / "exclude"
    try:
        lines = exclude.read_text(encoding="utf-8").splitlines() if exclude.exists() else []
        if relative not in lines and "/" + relative not in lines:
            exclude.parent.mkdir(parents=True, exist_ok=True)
            with exclude.open("a", encoding="utf-8") as f:
                f.write(("\n" if lines and lines[-1] else "") + "/" + relative + "\n")
    except OSError:
        pass


# ---------------------------------------------------------------- OpenCode and Pi plugins

PLUGIN_RUNNER = """\
// Generated by fi-hook.py (Feature Intelligence). Personal file, excluded from commits; remove it with
// `python3 fi-hook.py uninstall --tool __TOOL__`. Sends only repository metadata and edited file paths, never
// prompts, replies or transcripts. Every failure is silent: the AI tool keeps working without Feature Intelligence.
import { spawn } from "node:child_process";

const PYTHON = __PYTHON__;
const SCRIPT = __SCRIPT__;
const TOOL = "__TOOL__";

function fiHook(event, timeoutMs) {
  return new Promise((resolve) => {
    let out = "";
    let done = false;
    let timer;
    const finish = (value) => {
      if (!done) {
        done = true;
        clearTimeout(timer);
        resolve(value);
      }
    };
    let child;
    try {
      child = spawn(PYTHON, [SCRIPT, "hook", TOOL], { stdio: ["pipe", "pipe", "ignore"] });
    } catch {
      return resolve("");
    }
    timer = setTimeout(() => {
      try { child.kill(); } catch {}
      finish("");
    }, timeoutMs);
    child.on("error", () => finish(""));
    child.stdout.on("data", (chunk) => { out += chunk; });
    child.on("close", () => finish(out));
    child.stdin.on("error", () => {});
    child.stdin.end(JSON.stringify(event));
  });
}

function contextFrom(out) {
  try {
    return JSON.parse(out).hookSpecificOutput?.additionalContext ?? null;
  } catch {
    return null;
  }
}

/** Edit-tool arguments in the shape fi-hook.py reads: a file path or an apply_patch text. */
function editedInput(args) {
  if (!args || typeof args !== "object") return null;
  const file = args.filePath ?? args.file_path ?? args.path;
  if (typeof file === "string") return { file_path: file };
  const patch = args.patchText ?? args.patch ?? args.input;
  if (typeof patch === "string" && patch.includes("*** Begin Patch")) return { patch };
  return null;
}
"""

OPENCODE_PLUGIN = PLUGIN_RUNNER + """
const EDIT_TOOLS = new Set(["edit", "write", "multiedit", "patch", "apply_patch"]);

export const FeatureIntelligence = async ({ directory }) => {
  const contexts = new Map();
  const send = (name, sessionID, extra = {}, timeoutMs = 3000) =>
    fiHook({ hook_event_name: name, session_id: sessionID, cwd: directory, ...extra }, timeoutMs);
  return {
    event: async ({ event }) => {
      const info = event.properties?.info;
      if (event.type === "session.created" && info?.id) {
        const context = contextFrom(await send("SessionStart", info.id, { source: "startup" }, 10000));
        if (context) contexts.set(info.id, context);
      } else if (event.type === "session.idle" && event.properties?.sessionID) {
        send("Stop", event.properties.sessionID);
      } else if (event.type === "session.deleted" && info?.id) {
        contexts.delete(info.id);
        await send("SessionEnd", info.id, { reason: "deleted" }, 2000);
      }
    },
    "experimental.chat.system.transform": async (input, output) => {
      const context = input.sessionID ? contexts.get(input.sessionID) : null;
      if (context) output.system.push(context);
    },
    "tool.execute.after": async (input) => {
      const toolInput = EDIT_TOOLS.has(input.tool) ? editedInput(input.args) : null;
      if (toolInput) send("PostToolUse", input.sessionID, { tool_name: input.tool, tool_input: toolInput });
    },
  };
};
"""

PI_EXTENSION = PLUGIN_RUNNER + """
const EDIT_TOOLS = new Set(["edit", "write"]);

export default function featureIntelligence(pi) {
  let sessionId = null;
  let context = null;
  let cwd = process.cwd();
  const send = (name, extra = {}, timeoutMs = 3000) =>
    sessionId ? fiHook({ hook_event_name: name, session_id: sessionId, cwd, ...extra }, timeoutMs) : Promise.resolve("");

  pi.on("session_start", async (event, ctx) => {
    context = null;
    cwd = ctx.cwd ?? cwd;
    try {
      sessionId = ctx.sessionManager.getSessionId();
    } catch {
      sessionId = null;
    }
    context = contextFrom(await send("SessionStart", { source: event.reason }, 10000));
  });
  pi.on("before_agent_start", async (event) => {
    if (context) return { systemPrompt: event.systemPrompt + "\\n\\n" + context };
  });
  pi.on("tool_result", async (event) => {
    const toolInput = !event.isError && EDIT_TOOLS.has(event.toolName) ? editedInput(event.input) : null;
    if (toolInput) send("PostToolUse", { tool_name: event.toolName, tool_input: toolInput });
  });
  pi.on("agent_settled", async () => {
    send("Stop");
  });
  pi.on("session_shutdown", async (event) => {
    await send("SessionEnd", { reason: event.reason }, 1500);
  });
}
"""


def plugin_path(tool: str, root: Path) -> Path:
    if tool == "opencode":
        return root / ".opencode" / "plugins" / "feature-intelligence.js"
    return root / ".pi" / "extensions" / "feature-intelligence.js"


def plugin_source(tool: str, script: Path) -> str:
    template = OPENCODE_PLUGIN if tool == "opencode" else PI_EXTENSION
    return (template.replace("__PYTHON__", json.dumps(sys.executable))
            .replace("__SCRIPT__", json.dumps(str(script)))
            .replace("__TOOL__", tool))


def cmd_install(args: argparse.Namespace) -> int:
    cwd = os.getcwd()
    repo = repo_info(cwd)
    gdir = git_dir(cwd)
    if not repo or not gdir:
        print("Run this inside a git repository.", file=sys.stderr)
        return 1
    root = Path(repo["root"])
    config_file = gdir / CONFIG_NAME
    config = read_json(config_file)
    if args.url:
        config["url"] = args.url.rstrip("/")
    if args.project:
        config["project"] = args.project
    token = args.token or os.environ.get("FI_TOKEN")
    if token:
        config["token"] = token.strip()
    if not config.get("url"):
        print("Pass --url with the Feature Intelligence server address.", file=sys.stderr)
        return 1
    write_json(config_file, config)
    try:
        os.chmod(config_file, 0o600)  # the file may hold the API token
    except OSError:
        pass

    script = installed_script()
    if args.tool in PLUGIN_TOOLS:
        path = plugin_path(args.tool, root)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(plugin_source(args.tool, script), encoding="utf-8")
    else:
        path = settings_path(args.tool, root)
        write_json(path, merge_hooks(read_json(path), hook_entries(args.tool, hook_command(args.tool, script))))
    exclude_locally(gdir, path.relative_to(root).as_posix())
    print(f"Installed Feature Intelligence hooks for {args.tool} in {path}")
    if args.tool == "opencode":
        print(f"{path.relative_to(root).as_posix()} is personal and excluded from commits. Restart OpenCode to load it.")
    elif args.tool == "pi":
        print(f"{path.relative_to(root).as_posix()} is personal and excluded from commits. Pi loads project extensions")
        print("only after you trust the project; start pi here and accept, or run /reload in a running session.")
    elif args.tool == "codex":
        print(".codex/hooks.json is excluded from commits. Codex runs project hooks only after you trust them:")
        print("start codex in this repository and run /hooks.")
    else:
        print(".claude/settings.local.json is personal and excluded from commits. Start a new Claude Code session to use it.")
    preview = fetch_context(cwd, config)
    if preview:
        print("\n" + preview)
    return 0


def cmd_uninstall(args: argparse.Namespace) -> int:
    repo = repo_info(os.getcwd())
    if not repo:
        print("Run this inside a git repository.", file=sys.stderr)
        return 1
    if args.tool in PLUGIN_TOOLS:
        path = plugin_path(args.tool, Path(repo["root"]))
        # Only remove the file we generated, never one the user wrote under the same name.
        if path.exists() and MARKER in path.read_text(encoding="utf-8", errors="replace"):
            path.unlink()
    else:
        path = settings_path(args.tool, Path(repo["root"]))
        if path.exists():
            write_json(path, remove_hooks(read_json(path)))
    print(f"Removed Feature Intelligence hooks for {args.tool} from {path}")
    return 0


def fetch_context(cwd: str, config: dict) -> str | None:
    repo = repo_info(cwd)
    if not repo or not config.get("url"):
        return None
    try:
        response = post(config["url"], "/api/v1/harness/context",
                        {"tool": "cli", "event": "Preview", "sessionId": "preview", "project": config.get("project"),
                         "repository": repo}, 5, config.get("token"))
    except urllib.error.HTTPError as e:
        if e.code == 401:
            return ("The server needs an API token. Ask your Feature Intelligence administrator for one and run "
                    "install again with FI_TOKEN=<token>.")
        return f"Could not reach {config['url']}: {e}"
    except (urllib.error.URLError, OSError, ValueError) as e:
        return f"Could not reach {config['url']}: {e}"
    return response.get("context") or response.get("message")


def cmd_context(_: argparse.Namespace) -> int:
    cwd = os.getcwd()
    config = load_config(cwd)
    if not config.get("url"):
        print("Not configured. Run: fi-hook.py install --tool claude-code --url <server>", file=sys.stderr)
        return 1
    print(fetch_context(cwd, config) or "")
    return 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(prog="fi-hook.py", description="Feature Intelligence hook adapter")
    sub = parser.add_subparsers(dest="command", required=True)
    hook = sub.add_parser("hook", help="handle one hook call (used by the AI tool)")
    hook.add_argument("tool", choices=TOOLS)
    install = sub.add_parser("install", help="install hooks in the current repository")
    install.add_argument("--tool", choices=TOOLS, required=True)
    install.add_argument("--url", help="Feature Intelligence server, e.g. http://localhost:8080")
    install.add_argument("--project", help="project key, only needed if the repository is in several projects")
    install.add_argument("--token", help="API token (prefer the FI_TOKEN environment variable)")
    uninstall = sub.add_parser("uninstall", help="remove hooks from the current repository")
    uninstall.add_argument("--tool", choices=TOOLS, required=True)
    sub.add_parser("context", help="print the context a new session on this branch would get")
    sub.add_parser("version")
    args = parser.parse_args(argv)

    if args.command == "hook":
        try:
            out = run_hook(args.tool, sys.stdin.read())
        except Exception as e:  # noqa: BLE001 - a hook must never break the AI tool
            log(f"{args.tool}: unexpected error {type(e).__name__}: {e}")
            out = ""
        if out:
            sys.stdout.write(out)
        return 0
    if args.command == "install":
        return cmd_install(args)
    if args.command == "uninstall":
        return cmd_uninstall(args)
    if args.command == "context":
        return cmd_context(args)
    print(VERSION)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

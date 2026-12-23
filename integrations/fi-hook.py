#!/usr/bin/env python3
"""Feature Intelligence hook adapter for AI coding tools (Claude Code, Codex, OpenCode, Pi).

Install in a repository (run inside the repository):

    FI_TOKEN=<api token> python3 fi-hook.py install --tool claude-code --url http://fi.example.internal:8080
    FI_TOKEN=<api token> python3 fi-hook.py install --tool codex --url http://fi.example.internal:8080
    FI_TOKEN=<api token> python3 fi-hook.py install --tool opencode --url http://fi.example.internal:8080
    FI_TOKEN=<api token> python3 fi-hook.py install --tool pi --url http://fi.example.internal:8080

The API token comes from your Feature Intelligence administrator. It is stored in .git/feature-intelligence.json
(readable only by you, never committed). ``--token`` works too, but leaves the token in your shell history.

Find who to message about something, from any terminal or inside the AI tool:

    python3 fi-hook.py who 岗位管理                # a business or feature name, as people say it
    python3 fi-hook.py who PositionService         # a class, file or module
    python3 fi-hook.py who GET /api/positions/42   # an API path
    pbpaste | python3 fi-hook.py who               # a pasted stack trace

See and follow up on changes others merged that affect you (impact notifications):

    python3 fi-hook.py impacts                                   # what still needs you
    python3 fi-hook.py impacts --set 12 resolved --note "adapted the rounding call"
    python3 fi-hook.py impacts --set 13 ignored --note "only touches the report job"

Write down progress and requirement changes (the AI tool does this for you through the MCP tools):

    python3 fi-hook.py progress "对账单列表接口完成" --next "补分页" --blockers "等 fx-quote 的新字段"
    python3 fi-hook.py requirement "对账单增加币种筛选" --reason "客户要求" --by "产品 王芳" --version v1.2

``install`` also makes these available inside the AI tool: the MCP tools ``find_owner``, ``list_impacts``,
``update_impact``, ``record_progress`` and ``record_requirement_change``, and the ``/who`` and ``/impacts`` commands for Claude Code, Codex and OpenCode
(``--no-agent-tools`` skips that). New AI sessions also start with your open impact notifications in their context. ``--chat <handle>`` saves your own work-chat
handle, so colleagues who look you up see how to message you.

Other commands:

    python3 fi-hook.py context     # show the context a new AI session on this branch would get
    python3 fi-hook.py mcp         # run the MCP server (started by the AI tool, not by you)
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
import locale
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

VERSION = "0.8.1"
HOME_DIR = Path(os.environ.get("FI_HOME", Path.home() / ".feature-intelligence"))
CONFIG_NAME = "feature-intelligence.json"
MARKER = "fi-hook.py"
TOOLS = ("claude-code", "codex", "opencode", "pi")
PLUGIN_TOOLS = ("opencode", "pi")

CLAUDE_EDIT_TOOLS = "Edit|Write|MultiEdit|NotebookEdit"
CODEX_EDIT_TOOLS = "apply_patch|Edit|Write"
PATCH_FILE_RE = re.compile(r"^\*\*\* (?:Add|Update|Delete) File: (.+?)\s*$|^\*\*\* Move to: (.+?)\s*$", re.MULTILINE)


# ---------------------------------------------------------------- text in and out

def use_utf8() -> None:
    """AI tools speak UTF-8 on every platform, while Python on a Chinese Windows would read and write pipes as GBK."""
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    if hasattr(sys.stdin, "reconfigure"):
        sys.stdin.reconfigure(encoding="utf-8", errors="replace")


def read_piped_text() -> str:
    """Text a person piped in, e.g. a log file: UTF-8, or else whatever this computer's own encoding is."""
    data = sys.stdin.buffer.read()
    try:
        text = data.decode("utf-8-sig")
    except UnicodeDecodeError:
        text = data.decode(locale.getpreferredencoding(False), errors="replace")
    return text.replace("\r\n", "\n")


# ---------------------------------------------------------------- git helpers

def git(cwd: str, *args: str) -> str | None:
    try:
        out = subprocess.run(["git", "-C", cwd, *args], capture_output=True, encoding="utf-8",
                             errors="replace", timeout=3)
    except (OSError, subprocess.SubprocessError):
        return None
    if out.returncode != 0:
        return None
    value = out.stdout.strip()
    return value or None


def without_credentials(url: str | None) -> str | None:
    """Some clones keep a user name and token in the remote URL (https://user:token@host/...); never send those."""
    return re.sub(r"^(https?://)[^/]*@", r"\1", url, flags=re.IGNORECASE) if url else url


def repo_info(cwd: str) -> dict | None:
    root = git(cwd, "rev-parse", "--show-toplevel")
    if not root:
        return None
    return {
        "root": root,
        "remoteUrl": without_credentials(git(root, "remote", "get-url", "origin")),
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
        # The same folder can have two names: a symbolic link, or a Windows short name such as C:\\Users\\ZHANGW~1.
        try:
            rel = os.path.relpath(os.path.realpath(str(p)), os.path.realpath(root))
        except (OSError, ValueError):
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
        "chatHandle": config.get("chatHandle"),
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
    if not args.repo:
        return install_in(os.getcwd(), args)
    failed = 0
    for path in args.repo:
        print(f"== {path}")
        failed += install_in(path, args) != 0
        print()
    return 1 if failed else 0


def install_in(cwd: str, args: argparse.Namespace) -> int:
    repo = repo_info(cwd)
    gdir = git_dir(cwd)
    if not repo or not gdir:
        print(f"Not a git repository: {cwd}" if args.repo else "Run this inside a git repository.", file=sys.stderr)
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
    if args.chat:
        user_file = HOME_DIR / "config.json"
        user_config = read_json(user_file)
        user_config["chatHandle"] = args.chat.strip()
        write_json(user_file, user_config)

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
    if not args.no_agent_tools:
        for line in install_agent_tools(args.tool, root, gdir, script):
            print(line)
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
    for line in uninstall_agent_tools(args.tool, Path(repo["root"])):
        print(line)
    return 0


def fetch_context(cwd: str, config: dict) -> str | None:
    repo = repo_info(cwd)
    if not repo or not config.get("url"):
        return None
    try:
        response = post(config["url"], "/api/v1/harness/context",
                        {"tool": "cli", "event": "Preview", "sessionId": "preview", "project": config.get("project"),
                         "repository": repo, "userEmail": git(cwd, "config", "user.email")}, 5, config.get("token"))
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


# ---------------------------------------------------------------- who: find the person to message

MCP_NAME = "feature-intelligence"
MCP_PROTOCOLS = ("2025-06-18", "2025-03-26", "2024-11-05")
FIND_OWNER_TOOL = {
    "name": "find_owner",
    "title": "找负责人 / Find the owner",
    "description": (
        "Find who to message about part of this company's software: a feature or business name as people say it "
        "(e.g. 岗位管理, 工资条导出), a class, file or module, an API path (GET /api/positions/42), a ticket id, or a "
        "pasted stack trace. Returns the responsible developer and a backup with their work-chat handle and email, "
        "what the feature is, and the evidence from git history. Use it when someone asks whose code, feature or bug "
        "something is, or who to ask about it. Show the answer to the user as returned; do not message anyone."),
    "inputSchema": {
        "type": "object",
        "properties": {
            "question": {"type": "string",
                         "description": "What to look up, in the user's words, or the stack trace / error text."},
            "directory": {"type": "string",
                          "description": "Absolute path of the repository the question is about. Optional; "
                                         "defaults to the directory the tool runs in."},
        },
        "required": ["question"],
    },
}


def lookup(question: str, cwd: str) -> tuple[bool, str]:
    """Asks the server who to message. Returns (ok, text to show)."""
    config = load_config(cwd)
    if not config.get("url"):
        return False, ("Feature Intelligence is not set up here. Run: fi-hook.py install --tool <tool> --url <server> "
                       "inside a repository, or set FI_URL.")
    payload = {"project": config.get("project"), "repository": repo_info(cwd), "question": question}
    try:
        response = post(config["url"], "/api/v1/harness/lookup", payload, float(config.get("lookupTimeoutSeconds", 15)),
                        config.get("token"))
    except urllib.error.HTTPError as e:
        if e.code == 401:
            return False, "服务器需要 API token：请向 Feature Intelligence 管理员要一个，然后用 FI_TOKEN=<token> 重新运行 install。"
        try:
            detail = json.loads(e.read().decode("utf-8")).get("detail")
        except (ValueError, OSError, AttributeError):
            detail = None
        return False, detail or f"{config['url']} 返回了 {e.code}"
    except (urllib.error.URLError, OSError, ValueError) as e:
        return False, f"连不上 {config['url']}：{e}"
    return True, response.get("text") or "没有找到。"


LIST_IMPACTS_TOOL = {
    "name": "list_impacts",
    "title": "需要我跟进的上游变更 / Impacts to follow up",
    "description": (
        "List changes other people merged into the integration branch (e.g. develop) that affect the current developer: "
        "their features, modules or branches. Each item has an id, what changed and who changed it, and why it matters "
        "to this developer, with evidence. Use it when the developer asks what changed upstream, what they need to "
        "follow up on, or before changing code in a module that others recently changed."),
    "inputSchema": {
        "type": "object",
        "properties": {
            "directory": {"type": "string",
                          "description": "Absolute path of the repository. Optional; defaults to the directory the tool "
                                         "runs in."},
        },
    },
}

UPDATE_IMPACT_TOOL = {
    "name": "update_impact",
    "title": "更新影响通知状态 / Update an impact notification",
    "description": (
        "Move one of the developer's own impact notifications (ids from list_impacts or the session context) to "
        "IN_PROGRESS, RESOLVED, IGNORED, or back to PENDING. Only call it after the developer agreed. RESOLVED needs a "
        "note saying how the code was adapted; IGNORED needs a note saying why it is safe to ignore. The note is "
        "shown to the team in the notification history."),
    "inputSchema": {
        "type": "object",
        "properties": {
            "id": {"type": "integer", "description": "Notification id, e.g. 12 for #12."},
            "status": {"type": "string", "enum": ["IN_PROGRESS", "RESOLVED", "IGNORED", "PENDING"]},
            "note": {"type": "string", "description": "How it was handled, or why it is ignored. One or two sentences."},
            "directory": {"type": "string", "description": "Absolute path of the repository. Optional."},
        },
        "required": ["id", "status"],
    },
}


RECORD_PROGRESS_TOOL = {
    "name": "record_progress",
    "title": "记录开发进度 / Record progress",
    "description": (
        "Write a short progress note for the feature on the current branch: what was done, what comes next, what "
        "blocks, and key decisions. Call it after finishing a meaningful piece of work or when the developer wraps up, "
        "so the next session (in any AI tool) and colleagues who depend on this feature see where it stands. A few "
        "sentences each; never paste the conversation or code."),
    "inputSchema": {
        "type": "object",
        "properties": {
            "summary": {"type": "string", "description": "What was done, in one to three sentences."},
            "next_steps": {"type": "string", "description": "What comes next. Optional."},
            "blockers": {"type": "string", "description": "What blocks progress and on whom it waits. Optional."},
            "decisions": {"type": "string", "description": "Key design or business decisions made. Optional."},
            "directory": {"type": "string", "description": "Absolute path of the repository. Optional."},
        },
        "required": ["summary"],
    },
}

RECORD_REQUIREMENT_TOOL = {
    "name": "record_requirement_change",
    "title": "记录需求变更 / Record a requirement change",
    "description": (
        "Record that a feature's requirement changed: what changed, why, and who asked. Only call it after the "
        "developer confirmed the wording. Owners of features that depend on this one are notified. Defaults to the "
        "feature of the current branch."),
    "inputSchema": {
        "type": "object",
        "properties": {
            "summary": {"type": "string", "description": "What changed in the requirement, in one or two sentences."},
            "reason": {"type": "string", "description": "Why it changed. Optional."},
            "requested_by": {"type": "string", "description": "Who asked for it (e.g. 产品 王芳, customer). Optional."},
            "requirement_version": {"type": "string", "description": "New requirement version, if there is one."},
            "feature_key": {"type": "string", "description": "Feature id, e.g. PAY-201. Optional."},
            "directory": {"type": "string", "description": "Absolute path of the repository. Optional."},
        },
        "required": ["summary"],
    },
}


def record_progress(cwd: str, summary: str, next_steps: str | None = None, blockers: str | None = None,
                    decisions: str | None = None, tool: str = "cli") -> tuple[bool, str]:
    return server_call(cwd, "/api/v1/harness/progress",
                       {"userEmail": git(cwd, "config", "user.email"), "tool": tool, "summary": summary,
                        "nextSteps": next_steps, "blockers": blockers, "decisions": decisions})


def record_requirement(cwd: str, summary: str, reason: str | None = None, requested_by: str | None = None,
                       version: str | None = None, feature: str | None = None, tool: str = "cli") -> tuple[bool, str]:
    return server_call(cwd, "/api/v1/harness/requirement-changes",
                       {"userEmail": git(cwd, "config", "user.email"), "tool": tool, "summary": summary,
                        "reason": reason, "requestedBy": requested_by, "requirementVersion": version,
                        "featureKey": feature})


def text_arg(arguments: dict, key: str) -> str | None:
    value = arguments.get(key)
    return value.strip() or None if isinstance(value, str) else None


def cmd_progress(args: argparse.Namespace) -> int:
    summary = " ".join(args.summary).strip()
    if not summary:
        print("写一句做完了什么：fi-hook.py progress \"对账单列表接口完成\" --next \"补分页\"", file=sys.stderr)
        return 1
    ok, text = record_progress(os.getcwd(), summary, args.next, args.blockers, args.decisions)
    print(text, file=sys.stdout if ok else sys.stderr)
    return 0 if ok else 1


def cmd_requirement(args: argparse.Namespace) -> int:
    summary = " ".join(args.summary).strip()
    if not summary:
        print("写一句需求改了什么：fi-hook.py requirement \"增加币种筛选\" --reason \"客户要求\"", file=sys.stderr)
        return 1
    ok, text = record_requirement(os.getcwd(), summary, args.reason, args.by, args.version, args.feature)
    print(text, file=sys.stdout if ok else sys.stderr)
    return 0 if ok else 1


def server_call(cwd: str, path: str, payload: dict) -> tuple[bool, str]:
    """POSTs to the server and returns (ok, text to show)."""
    config = load_config(cwd)
    if not config.get("url"):
        return False, ("Feature Intelligence is not set up here. Run: fi-hook.py install --tool <tool> --url <server> "
                       "inside a repository, or set FI_URL.")
    body = {"project": config.get("project"), "repository": repo_info(cwd), **payload}
    try:
        response = post(config["url"], path, body, float(config.get("lookupTimeoutSeconds", 15)), config.get("token"))
    except urllib.error.HTTPError as e:
        if e.code == 401:
            return False, "服务器需要 API token：请向 Feature Intelligence 管理员要一个，然后用 FI_TOKEN=<token> 重新运行 install。"
        try:
            detail = json.loads(e.read().decode("utf-8")).get("detail")
        except (ValueError, OSError, AttributeError):
            detail = None
        return False, detail or f"{config['url']} 返回了 {e.code}"
    except (urllib.error.URLError, OSError, ValueError) as e:
        return False, f"连不上 {config['url']}：{e}"
    return True, response.get("text") or ""


def list_impacts(cwd: str) -> tuple[bool, str]:
    return server_call(cwd, "/api/v1/harness/impacts", {"userEmail": git(cwd, "config", "user.email")})


def update_impact(cwd: str, notification_id: int, status: str, note: str | None) -> tuple[bool, str]:
    return server_call(cwd, f"/api/v1/harness/impacts/{int(notification_id)}",
                       {"userEmail": git(cwd, "config", "user.email"), "status": status, "note": note})


def cmd_impacts(args: argparse.Namespace) -> int:
    cwd = os.getcwd()
    if args.set:
        notification_id, status = args.set
        if not notification_id.lstrip("#").isdigit():
            print("用法：fi-hook.py impacts --set <编号> <in_progress|resolved|ignored|pending> --note <说明>",
                  file=sys.stderr)
            return 1
        ok, text = update_impact(cwd, int(notification_id.lstrip("#")), status, args.note)
    else:
        ok, text = list_impacts(cwd)
    print(text, file=sys.stdout if ok else sys.stderr)
    return 0 if ok else 1


def cmd_who(args: argparse.Namespace) -> int:
    question = " ".join(args.question).strip()
    if not question and not sys.stdin.isatty():
        question = read_piped_text().strip()
    if not question:
        print("说一个功能、类名、接口路径或工单号，或者把报错粘贴进来：fi-hook.py who 岗位管理", file=sys.stderr)
        return 1
    ok, text = lookup(question, os.getcwd())
    print(text, file=sys.stdout if ok else sys.stderr)
    return 0 if ok else 1


def mcp_response(message: dict, cwd: str) -> dict | None:
    """Answers one MCP (JSON-RPC 2.0) message; None for notifications."""
    method = message.get("method")
    msg_id = message.get("id")
    if msg_id is None:
        return None
    params = message.get("params") or {}
    if method == "initialize":
        requested = params.get("protocolVersion")
        result = {"protocolVersion": requested if requested in MCP_PROTOCOLS else MCP_PROTOCOLS[0],
                  "capabilities": {"tools": {}},
                  "serverInfo": {"name": MCP_NAME, "version": VERSION}}
    elif method == "ping":
        result = {}
    elif method == "tools/list":
        result = {"tools": [FIND_OWNER_TOOL, LIST_IMPACTS_TOOL, UPDATE_IMPACT_TOOL, RECORD_PROGRESS_TOOL,
                            RECORD_REQUIREMENT_TOOL]}
    elif method == "tools/call":
        arguments = params.get("arguments") or {}
        name = params.get("name")
        directory = arguments.get("directory")
        where = directory if isinstance(directory, str) and os.path.isdir(directory) else cwd
        if name == FIND_OWNER_TOOL["name"]:
            question = str(arguments.get("question") or "").strip()
            ok, text = lookup(question, where) if question else (False, "question is empty")
        elif name == LIST_IMPACTS_TOOL["name"]:
            ok, text = list_impacts(where)
        elif name == UPDATE_IMPACT_TOOL["name"]:
            raw_id = str(arguments.get("id", "")).lstrip("#")
            status = str(arguments.get("status") or "").strip()
            note = arguments.get("note")
            if not raw_id.isdigit() or not status:
                ok, text = False, "id and status are required"
            else:
                ok, text = update_impact(where, int(raw_id), status, note if isinstance(note, str) else None)
        elif name in (RECORD_PROGRESS_TOOL["name"], RECORD_REQUIREMENT_TOOL["name"]):
            summary = text_arg(arguments, "summary")
            if not summary:
                ok, text = False, "summary is required"
            elif name == RECORD_PROGRESS_TOOL["name"]:
                ok, text = record_progress(where, summary, text_arg(arguments, "next_steps"),
                                           text_arg(arguments, "blockers"), text_arg(arguments, "decisions"), "mcp")
            else:
                ok, text = record_requirement(where, summary, text_arg(arguments, "reason"),
                                              text_arg(arguments, "requested_by"),
                                              text_arg(arguments, "requirement_version"),
                                              text_arg(arguments, "feature_key"), "mcp")
        else:
            return {"jsonrpc": "2.0", "id": msg_id, "error": {"code": -32602, "message": "Unknown tool"}}
        result = {"content": [{"type": "text", "text": text}], "isError": not ok}
    else:
        return {"jsonrpc": "2.0", "id": msg_id, "error": {"code": -32601, "message": f"Method not found: {method}"}}
    return {"jsonrpc": "2.0", "id": msg_id, "result": result}


def cmd_mcp(_: argparse.Namespace) -> int:
    """A minimal MCP server over stdio: one JSON-RPC message per line."""
    cwd = os.getcwd()
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except ValueError:
            reply = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Parse error"}}
        else:
            try:
                reply = mcp_response(message, cwd) if isinstance(message, dict) else None
            except Exception as e:  # noqa: BLE001 - keep serving
                log(f"mcp: {type(e).__name__}: {e}")
                reply = {"jsonrpc": "2.0", "id": message.get("id"), "error": {"code": -32603, "message": "Internal error"}}
        if reply is not None:
            sys.stdout.write(json.dumps(reply, ensure_ascii=False) + "\n")
            sys.stdout.flush()
    return 0


# ---------------------------------------------------------------- make `who` available inside the AI tools

WHO_PROMPT = """\
---
description: 找负责人：功能、业务名称、类、接口或报错是谁负责的
argument-hint: <功能名 / 类名 / 接口路径 / 工单号 / 报错>
---
<!-- generated by fi-hook.py; edit freely, `fi-hook.py uninstall` removes it only while this line is here -->
Use the `find_owner` tool from the feature-intelligence MCP server to find who to message about:

$ARGUMENTS

Pass that text as `question`, and this repository's absolute path as `directory`. Show the result as it comes back,
including the person's work-chat handle and email. Do not message anyone yourself. If the tool is not available, run
`__PYTHON__ __SCRIPT__ who` with the text on standard input (for example with a quoted heredoc) and show its output.
"""


IMPACTS_PROMPT = """\
---
description: 需要我跟进的上游变更：别人合入的改动对我的影响
argument-hint: [可选：要处理的编号和打算怎么处理]
---
<!-- generated by fi-hook.py; edit freely, `fi-hook.py uninstall` removes it only while this line is here -->
Use the `list_impacts` tool from the feature-intelligence MCP server (pass this repository's absolute path as
`directory`) and show the developer what still needs them, grouped by how urgent it looks.

$ARGUMENTS

For each item, say in one sentence whether the current code on this branch is likely affected, after reading the
changed files it names. Do not change any code or any notification status until the developer says so. When they decide,
use `update_impact` with IN_PROGRESS, RESOLVED (note: how it was adapted) or IGNORED (note: why it is safe). If the tools
are not available, run `__PYTHON__ __SCRIPT__ impacts` and show its output.
"""


def impacts_prompt(script: Path) -> str:
    return IMPACTS_PROMPT.replace("__PYTHON__", sys.executable).replace("__SCRIPT__", str(script))


def who_prompt(script: Path) -> str:
    return WHO_PROMPT.replace("__PYTHON__", sys.executable).replace("__SCRIPT__", str(script))


def mcp_command(script: Path) -> list[str]:
    return [sys.executable, str(script), "mcp"]


def is_tracked(root: Path, relative: str) -> bool:
    return git(str(root), "ls-files", "--error-unmatch", relative) is not None


def write_ours(path: Path, text: str) -> bool:
    """Writes a generated file unless the user has their own file there."""
    if path.exists() and MARKER not in path.read_text(encoding="utf-8", errors="replace"):
        return False
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    return True


def remove_ours(path: Path) -> bool:
    if path.exists() and MARKER in path.read_text(encoding="utf-8", errors="replace"):
        path.unlink()
        return True
    return False


def codex_home() -> Path:
    return Path(os.environ.get("CODEX_HOME", Path.home() / ".codex"))


def opencode_config() -> Path:
    base = Path(os.environ.get("XDG_CONFIG_HOME", Path.home() / ".config"))
    return base / "opencode" / "opencode.json"


CODEX_BEGIN = "# >>> feature-intelligence (generated by fi-hook.py)"
CODEX_END = "# <<< feature-intelligence"


def toml_string(value: str) -> str:
    return json.dumps(value, ensure_ascii=False)


def install_agent_tools(tool: str, root: Path, gdir: Path, script: Path) -> list[str]:
    """Registers the find_owner MCP tool and a /who command. Returns what was done, for the user to read."""
    done: list[str] = []
    command = mcp_command(script)
    if tool == "claude-code":
        relative = ".mcp.json"
        if is_tracked(root, relative):
            done.append(".mcp.json is shared in this repository, so it was left alone. Add the lookup tool for "
                        "yourself with:")
            done.append("  claude mcp add --scope local " + MCP_NAME + " -- " + " ".join(f'"{c}"' for c in command))
        else:
            path = root / relative
            data = read_json(path)
            data.setdefault("mcpServers", {})[MCP_NAME] = {"type": "stdio", "command": command[0], "args": command[1:]}
            write_json(path, data)
            exclude_locally(gdir, relative)
            done.append("Added the find_owner tool in .mcp.json (personal, excluded from commits). Claude Code asks "
                        "once whether to use it.")
        if write_ours(root / ".claude" / "commands" / "who.md", who_prompt(script)):
            exclude_locally(gdir, ".claude/commands/who.md")
            done.append("Added the /who command for Claude Code.")
        if write_ours(root / ".claude" / "commands" / "impacts.md", impacts_prompt(script)):
            exclude_locally(gdir, ".claude/commands/impacts.md")
            done.append("Added the /impacts command for Claude Code.")
    elif tool == "codex":
        config = codex_home() / "config.toml"
        text = config.read_text(encoding="utf-8") if config.exists() else ""
        if f"[mcp_servers.{MCP_NAME}]" in text and CODEX_BEGIN not in text:
            done.append(f"{config} already has a {MCP_NAME} MCP server; left as it is.")
        else:
            if CODEX_BEGIN in text:
                start = text.index(CODEX_BEGIN)
                end = text.index(CODEX_END, start) + len(CODEX_END) if CODEX_END in text[start:] else len(text)
                text = (text[:start] + text[end:]).rstrip("\n")
            block = "\n".join([CODEX_BEGIN, f"[mcp_servers.{MCP_NAME}]", f"command = {toml_string(command[0])}",
                               "args = [" + ", ".join(toml_string(a) for a in command[1:]) + "]", CODEX_END])
            config.parent.mkdir(parents=True, exist_ok=True)
            config.write_text((text + "\n\n" if text.strip() else "") + block + "\n", encoding="utf-8")
            done.append(f"Added the find_owner MCP tool to {config}.")
        if write_ours(codex_home() / "prompts" / "who.md", who_prompt(script)):
            done.append("Added the /prompts:who command for Codex.")
        if write_ours(codex_home() / "prompts" / "impacts.md", impacts_prompt(script)):
            done.append("Added the /prompts:impacts command for Codex.")
    elif tool == "opencode":
        config = opencode_config()
        try:
            data = read_json(config)
        except ValueError:
            data = None
        entry = {"type": "local", "command": command, "enabled": True}
        if data is None:
            done.append(f"{config} is not plain JSON, so it was left alone. Add this under \"mcp\":")
            done.append("  " + json.dumps({MCP_NAME: entry}, ensure_ascii=False))
        else:
            data.setdefault("mcp", {})[MCP_NAME] = entry
            write_json(config, data)
            done.append(f"Added the find_owner MCP tool to {config}.")
        if write_ours(root / ".opencode" / "command" / "who.md", who_prompt(script)):
            exclude_locally(gdir, ".opencode/command/who.md")
            done.append("Added the /who command for OpenCode.")
        if write_ours(root / ".opencode" / "command" / "impacts.md", impacts_prompt(script)):
            exclude_locally(gdir, ".opencode/command/impacts.md")
            done.append("Added the /impacts command for OpenCode.")
    else:
        done.append(f"In pi, ask it to run: {sys.executable} {script} who <question>")
        done.append(f"  and, for changes that affect you: {sys.executable} {script} impacts")
    return done


def uninstall_agent_tools(tool: str, root: Path) -> list[str]:
    done: list[str] = []
    if tool == "claude-code":
        path = root / ".mcp.json"
        if path.exists() and not is_tracked(root, ".mcp.json"):
            data = read_json(path)
            if data.get("mcpServers", {}).pop(MCP_NAME, None) is not None:
                if data["mcpServers"] or len(data) > 1:
                    write_json(path, data)
                else:
                    path.unlink()
                done.append("Removed the find_owner tool from .mcp.json.")
        if remove_ours(root / ".claude" / "commands" / "who.md"):
            done.append("Removed the /who command.")
        if remove_ours(root / ".claude" / "commands" / "impacts.md"):
            done.append("Removed the /impacts command.")
    elif tool == "codex":
        config = codex_home() / "config.toml"
        text = config.read_text(encoding="utf-8") if config.exists() else ""
        if CODEX_BEGIN in text and CODEX_END in text:
            start = text.index(CODEX_BEGIN)
            end = text.index(CODEX_END, start) + len(CODEX_END)
            config.write_text((text[:start].rstrip("\n") + "\n" + text[end:].lstrip("\n")).lstrip("\n"), encoding="utf-8")
            done.append(f"Removed the find_owner MCP tool from {config}.")
        if remove_ours(codex_home() / "prompts" / "who.md"):
            done.append("Removed the /prompts:who command.")
        if remove_ours(codex_home() / "prompts" / "impacts.md"):
            done.append("Removed the /prompts:impacts command.")
    elif tool == "opencode":
        config = opencode_config()
        try:
            data = read_json(config)
        except ValueError:
            data = {}
        if data.get("mcp", {}).pop(MCP_NAME, None) is not None:
            write_json(config, data)
            done.append(f"Removed the find_owner MCP tool from {config}.")
        if remove_ours(root / ".opencode" / "command" / "who.md"):
            done.append("Removed the /who command.")
        if remove_ours(root / ".opencode" / "command" / "impacts.md"):
            done.append("Removed the /impacts command.")
    return done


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
    install.add_argument("--chat", help="your own work-chat handle, shown to colleagues who look you up")
    install.add_argument("--repo", action="append", metavar="PATH",
                         help="install in this repository instead of the current one; repeat for several")
    install.add_argument("--no-agent-tools", action="store_true",
                         help="do not add the find_owner MCP tool and the /who command")
    uninstall = sub.add_parser("uninstall", help="remove hooks from the current repository")
    uninstall.add_argument("--tool", choices=TOOLS, required=True)
    sub.add_parser("context", help="print the context a new session on this branch would get")
    who = sub.add_parser("who", help="find who to message about a feature, class, API path, ticket or stack trace")
    who.add_argument("question", nargs="*", help="what to look up; reads standard input when empty")
    impacts = sub.add_parser("impacts", help="list changes others merged that affect you, or update one")
    impacts.add_argument("--set", nargs=2, metavar=("ID", "STATUS"),
                         help="move notification ID to in_progress, resolved, ignored or pending")
    impacts.add_argument("--note", help="how it was handled (needed for resolved and ignored)")
    prog = sub.add_parser("progress", help="write a progress note for the feature on the current branch")
    prog.add_argument("summary", nargs="*", help="what was done")
    prog.add_argument("--next", help="what comes next")
    prog.add_argument("--blockers", help="what blocks, and on whom it waits")
    prog.add_argument("--decisions", help="key decisions made")
    req = sub.add_parser("requirement", help="record a requirement change of the current branch's feature")
    req.add_argument("summary", nargs="*", help="what changed in the requirement")
    req.add_argument("--reason", help="why it changed")
    req.add_argument("--by", help="who asked for it")
    req.add_argument("--version", help="new requirement version")
    req.add_argument("--feature", help="feature id, when not the current branch's")
    sub.add_parser("mcp", help="run the MCP server that gives AI tools the find_owner, impact and progress tools")
    sub.add_parser("version")
    use_utf8()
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
    if args.command == "who":
        return cmd_who(args)
    if args.command == "progress":
        return cmd_progress(args)
    if args.command == "requirement":
        return cmd_requirement(args)
    if args.command == "impacts":
        return cmd_impacts(args)
    if args.command == "mcp":
        return cmd_mcp(args)
    print(VERSION)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

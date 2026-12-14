"""Tests for fi-hook.py. Run: python3 -m unittest discover -s integrations -p 'test_*.py'"""

import importlib.util
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("fi_hook", HERE / "fi-hook.py")
fi_hook = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fi_hook)


def git(cwd, *args):
    subprocess.run(["git", "-C", str(cwd), *args], check=True, capture_output=True)


class FakeServer:
    """Records POSTs and answers like the Feature Intelligence hook endpoint."""

    def __init__(self):
        self.requests = []
        self.headers = []
        self.required_token = None
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                outer.requests.append((self.path, body))
                outer.headers.append(dict(self.headers))
                if outer.required_token and self.headers.get("Authorization") != f"Bearer {outer.required_token}":
                    self.send_response(401)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                answer = {"recognized": True, "featureKey": "FT-002",
                          "context": "# Feature FT-002" if body.get("event") in ("SessionStart", "Preview") else None}
                data = json.dumps(answer).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *args):
                pass

        self.httpd = HTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.httpd.server_port}"
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()

    def close(self):
        self.httpd.shutdown()


class FiHookTest(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        base = Path(self.tmp.name)
        self.home = base / "home"
        self.repo = base / "treasury"
        self.repo.mkdir()
        git(self.repo, "init", "-q", "-b", "develop")
        git(self.repo, "config", "user.email", "zhang.wei@demo.local")
        git(self.repo, "config", "user.name", "Zhang Wei")
        git(self.repo, "config", "commit.gpgsign", "false")
        git(self.repo, "remote", "add", "origin", "git@git.example.internal:fintrade/treasury.git")
        (self.repo / "README.md").write_text("x")
        git(self.repo, "add", ".")
        git(self.repo, "commit", "-q", "-m", "init")
        git(self.repo, "checkout", "-q", "-b", "feature/FT-002-cashflow-rounding")
        self.server = FakeServer()
        self.env = {**os.environ, "FI_HOME": str(self.home)}
        self.env.pop("FI_URL", None)
        self.env.pop("FI_PROJECT", None)
        self.env.pop("FI_TOKEN", None)

    def tearDown(self):
        self.server.close()
        self.tmp.cleanup()

    def run_script(self, *args, stdin=""):
        return subprocess.run([sys.executable, str(HERE / "fi-hook.py"), *args], cwd=self.repo, env=self.env,
                              input=stdin, capture_output=True, text=True, timeout=30)

    def install(self, tool):
        r = self.run_script("install", "--tool", tool, "--url", self.server.url, "--project", "fintrade")
        self.assertEqual(r.returncode, 0, r.stderr)

    def hook(self, tool, event):
        return self.run_script("hook", tool, stdin=json.dumps(event))

    # ---- parsing

    def test_claude_edit_paths_are_made_repository_relative(self):
        root = str(self.repo)
        event = {"cwd": root + "/cashflow", "tool_input": {"file_path": root + "/cashflow/src/A.java"}}
        self.assertEqual(fi_hook.edited_files(event, root), ["cashflow/src/A.java"])
        event = {"cwd": root, "tool_input": {"file_path": "/etc/passwd"}}
        self.assertEqual(fi_hook.edited_files(event, root), [])
        event = {"cwd": root, "tool_input": {"notebook_path": "analysis/n.ipynb"}}
        self.assertEqual(fi_hook.edited_files(event, root), ["analysis/n.ipynb"])

    def test_codex_apply_patch_lists_every_touched_file(self):
        patch = "\n".join(["*** Begin Patch", "*** Update File: cashflow/src/A.java", "@@", "-a", "+b",
                           "*** Add File: ledger/src/New.java", "+class New {}",
                           "*** Update File: old/Name.java", "*** Move to: new/Name.java",
                           "*** Delete File: ../outside.txt", "*** End Patch"])
        files = fi_hook.edited_files({"cwd": str(self.repo), "tool_input": {"command": patch}}, str(self.repo))
        self.assertEqual(files, ["cashflow/src/A.java", "ledger/src/New.java", "old/Name.java", "new/Name.java"])

    # ---- install / uninstall

    def test_install_merges_with_user_hooks_and_is_idempotent(self):
        settings = self.repo / ".claude" / "settings.local.json"
        settings.parent.mkdir()
        mine = {"matcher": "Bash", "hooks": [{"type": "command", "command": "echo mine"}]}
        settings.write_text(json.dumps({"permissions": {"allow": ["Bash(ls)"]}, "hooks": {"PostToolUse": [mine]}}))

        self.install("claude-code")
        self.install("claude-code")
        data = json.loads(settings.read_text())
        self.assertEqual(data["permissions"], {"allow": ["Bash(ls)"]})
        self.assertEqual(sorted(data["hooks"]), ["PostToolUse", "SessionEnd", "SessionStart", "Stop"])
        post = data["hooks"]["PostToolUse"]
        self.assertEqual(len(post), 2)
        self.assertEqual(post[0], mine)
        self.assertEqual(post[1]["matcher"], fi_hook.CLAUDE_EDIT_TOOLS)
        self.assertIn("hook claude-code", post[1]["hooks"][0]["command"])
        self.assertTrue((self.home / "fi-hook.py").exists())
        exclude = (self.repo / ".git" / "info" / "exclude").read_text().splitlines()
        self.assertEqual(exclude.count("/.claude/settings.local.json"), 1)
        status = subprocess.run(["git", "-C", str(self.repo), "status", "--porcelain"], capture_output=True, text=True)
        self.assertEqual(status.stdout.strip(), "")
        config = json.loads((self.repo / ".git" / "feature-intelligence.json").read_text())
        self.assertEqual(config, {"url": self.server.url, "project": "fintrade"})

        r = self.run_script("uninstall", "--tool", "claude-code")
        self.assertEqual(r.returncode, 0, r.stderr)
        data = json.loads(settings.read_text())
        self.assertEqual(data["hooks"], {"PostToolUse": [mine]})

    def test_codex_install_uses_codex_file_and_short_session_end(self):
        self.install("codex")
        data = json.loads((self.repo / ".codex" / "hooks.json").read_text())
        self.assertEqual(data["hooks"]["PostToolUse"][0]["matcher"], fi_hook.CODEX_EDIT_TOOLS)
        self.assertEqual(data["hooks"]["SessionEnd"][0]["hooks"][0]["timeout"], 1)

    def test_opencode_and_pi_get_a_generated_plugin_that_uninstall_removes(self):
        for tool, relative in (("opencode", ".opencode/plugins/feature-intelligence.js"),
                               ("pi", ".pi/extensions/feature-intelligence.js")):
            self.install(tool)
            plugin = self.repo / relative
            source = plugin.read_text()
            self.assertIn(json.dumps(str(self.home / "fi-hook.py")), source)
            self.assertIn(json.dumps(sys.executable), source)
            self.assertIn(f'const TOOL = "{tool}"', source)
            exclude = (self.repo / ".git" / "info" / "exclude").read_text().splitlines()
            self.assertIn("/" + relative, exclude)
            r = self.run_script("uninstall", "--tool", tool)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertFalse(plugin.exists())
        status = subprocess.run(["git", "-C", str(self.repo), "status", "--porcelain"], capture_output=True, text=True)
        self.assertEqual(status.stdout.strip(), "")

        mine = self.repo / ".opencode" / "plugins" / "feature-intelligence.js"
        mine.write_text("export const Mine = async () => ({});\n")
        self.run_script("uninstall", "--tool", "opencode")
        self.assertTrue(mine.exists(), "a file the user wrote is never deleted")

    @unittest.skipUnless(shutil.which("node"), "node is needed to run the generated plugins")
    def test_generated_plugins_report_sessions_and_edits_and_add_context(self):
        self.install("opencode")
        self.install("pi")
        repo = json.dumps(str(self.repo))
        driver = self.repo.parent / "driver.mjs"
        driver.write_text(f"""
import {{ pathToFileURL }} from "node:url";
const repo = {repo};
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const oc = await import(pathToFileURL(repo + "/.opencode/plugins/feature-intelligence.js").href);
const hooks = await oc.FeatureIntelligence({{ directory: repo, worktree: repo }});
await hooks.event({{ event: {{ type: "session.created", properties: {{ info: {{ id: "oc-1" }} }} }} }});
const out = {{ system: ["base"] }};
await hooks["experimental.chat.system.transform"]({{ sessionID: "oc-1" }}, out);
await hooks["tool.execute.after"]({{ tool: "edit", sessionID: "oc-1", callID: "c1", args: {{ filePath: repo + "/cashflow/src/A.java" }} }}, {{}});
await hooks["tool.execute.after"]({{ tool: "read", sessionID: "oc-1", callID: "c2", args: {{ filePath: repo + "/README.md" }} }}, {{}});
await sleep(1500);
await hooks.event({{ event: {{ type: "session.deleted", properties: {{ info: {{ id: "oc-1" }} }} }} }});

const handlers = {{}};
const pi = {{ on: (name, fn) => {{ handlers[name] = fn; }} }};
const ext = await import(pathToFileURL(repo + "/.pi/extensions/feature-intelligence.js").href);
ext.default(pi);
const ctx = {{ cwd: repo, sessionManager: {{ getSessionId: () => "pi-1" }} }};
await handlers.session_start({{ reason: "startup" }}, ctx);
const turn = await handlers.before_agent_start({{ systemPrompt: "base" }}, ctx);
await handlers.tool_result({{ toolName: "write", input: {{ path: "ledger/New.java" }}, isError: false }}, ctx);
await sleep(1500);
await handlers.session_shutdown({{ reason: "quit" }}, ctx);
console.log(JSON.stringify({{ opencodeSystem: out.system, piSystem: turn.systemPrompt }}));
""")
        self.server.requests.clear()
        r = subprocess.run(["node", str(driver)], cwd=self.repo, env=self.env, capture_output=True, text=True, timeout=60)
        self.assertEqual(r.returncode, 0, r.stderr)
        result = json.loads(r.stdout.strip().splitlines()[-1])
        self.assertEqual(result["opencodeSystem"], ["base", "# Feature FT-002"])
        self.assertEqual(result["piSystem"], "base\n\n# Feature FT-002")

        calls = [(b["tool"], b["sessionId"], b["event"], b["files"]) for _, b in self.server.requests]
        self.assertEqual(calls, [
            ("opencode", "oc-1", "SessionStart", []),
            ("opencode", "oc-1", "PostToolUse", ["cashflow/src/A.java"]),
            ("opencode", "oc-1", "SessionEnd", []),
            ("pi", "pi-1", "SessionStart", []),
            ("pi", "pi-1", "PostToolUse", ["ledger/New.java"]),
            ("pi", "pi-1", "SessionEnd", []),
        ])

    # ---- hook calls

    def test_session_start_prints_context_and_sends_only_metadata(self):
        self.install("claude-code")
        self.server.requests.clear()
        r = self.hook("claude-code", {"session_id": "abc", "hook_event_name": "SessionStart", "cwd": str(self.repo),
                                      "source": "startup", "model": "claude-x", "transcript_path": "/secret/t.jsonl",
                                      "prompt": "do not send me"})
        self.assertEqual(r.returncode, 0, r.stderr)
        out = json.loads(r.stdout)
        self.assertEqual(out["hookSpecificOutput"]["hookEventName"], "SessionStart")
        self.assertEqual(out["hookSpecificOutput"]["additionalContext"], "# Feature FT-002")

        path, body = self.server.requests[-1]
        self.assertEqual(path, "/api/v1/harness/hooks")
        self.assertEqual(body["repository"]["branch"], "feature/FT-002-cashflow-rounding")
        self.assertEqual(body["repository"]["remoteUrl"], "git@git.example.internal:fintrade/treasury.git")
        self.assertEqual(body["userEmail"], "zhang.wei@demo.local")
        self.assertEqual(body["project"], "fintrade")
        self.assertNotIn("do not send me", json.dumps(body))
        self.assertNotIn("/secret/t.jsonl", json.dumps(body))

    def test_post_tool_use_without_files_sends_nothing(self):
        self.install("codex")
        self.server.requests.clear()
        r = self.hook("codex", {"session_id": "abc", "hook_event_name": "PostToolUse", "cwd": str(self.repo),
                                "tool_name": "Bash", "tool_input": {"command": "ls"}})
        self.assertEqual((r.returncode, r.stdout), (0, ""))
        self.assertEqual(self.server.requests, [])

    def test_not_installed_or_server_down_never_breaks_the_tool(self):
        r = self.hook("claude-code", {"session_id": "abc", "hook_event_name": "SessionStart", "cwd": str(self.repo)})
        self.assertEqual((r.returncode, r.stdout), (0, ""))

        self.install("claude-code")
        self.server.close()
        r = self.hook("claude-code", {"session_id": "abc", "hook_event_name": "SessionStart", "cwd": str(self.repo)})
        self.assertEqual((r.returncode, r.stdout), (0, ""))
        self.assertIn("SessionStart", (self.home / "hook.log").read_text())

        r = self.run_script("hook", "claude-code", stdin="not json")
        self.assertEqual(r.returncode, 0)

    def test_token_is_stored_privately_and_sent_as_bearer(self):
        self.server.required_token = "fi_secret"
        r = self.run_script("install", "--tool", "claude-code", "--url", self.server.url)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("needs an API token", r.stdout)

        self.env["FI_TOKEN"] = "fi_secret"
        self.install("claude-code")
        self.env.pop("FI_TOKEN")
        config_file = self.repo / ".git" / "feature-intelligence.json"
        self.assertEqual(json.loads(config_file.read_text())["token"], "fi_secret")
        if os.name == "posix":
            self.assertEqual(config_file.stat().st_mode & 0o777, 0o600)

        self.server.headers.clear()
        r = self.hook("claude-code", {"session_id": "abc", "hook_event_name": "SessionStart", "cwd": str(self.repo)})
        self.assertEqual(json.loads(r.stdout)["hookSpecificOutput"]["additionalContext"], "# Feature FT-002")
        self.assertEqual(self.server.headers[-1]["Authorization"], "Bearer fi_secret")
        self.assertNotIn("fi_secret", r.stdout + r.stderr)

    def test_context_command_prints_preview(self):
        self.install("claude-code")
        r = self.run_script("context")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("# Feature FT-002", r.stdout)


if __name__ == "__main__":
    unittest.main()

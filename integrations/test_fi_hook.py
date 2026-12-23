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
                if self.path == "/api/v1/harness/lookup":
                    answer = {"project": "fintrade", "text": "找 张伟：FT-002 负责人\n  企业微信：zhangwei",
                              "result": {}}
                elif self.path == "/api/v1/harness/impacts":
                    answer = {"project": "fintrade", "text": "张伟 有 1 条需要跟进的上游变更：\n- #12 [待处理] cashflow",
                              "notifications": []}
                elif self.path in ("/api/v1/harness/progress", "/api/v1/harness/requirement-changes"):
                    answer = {"project": "fintrade", "featureKey": "FT-002", "text": f"已记录 {body.get('summary')}", "id": 1}
                elif self.path.startswith("/api/v1/harness/impacts/"):
                    answer = {"project": "fintrade", "text": f"已把通知 #{self.path.rsplit('/', 1)[1]} 改为「{body.get('status')}」",
                              "notifications": []}
                else:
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
        self.user_home = base / "user-home"
        self.user_home.mkdir()
        # Never touch the real home directory: agent configs (Codex, OpenCode) live under these.
        self.env = {**os.environ, "FI_HOME": str(self.home), "HOME": str(self.user_home),
                    "CODEX_HOME": str(self.user_home / ".codex"), "XDG_CONFIG_HOME": str(self.user_home / ".config")}
        self.env.pop("FI_URL", None)
        self.env.pop("FI_PROJECT", None)
        self.env.pop("FI_TOKEN", None)

    def tearDown(self):
        self.server.close()
        self.tmp.cleanup()

    def run_script(self, *args, stdin=""):
        return subprocess.run([sys.executable, str(HERE / "fi-hook.py"), *args], cwd=self.repo, env=self.env,
                              input=stdin, capture_output=True, encoding="utf-8", timeout=30)

    def install(self, tool):
        r = self.run_script("install", "--tool", tool, "--url", self.server.url, "--project", "fintrade")
        self.assertEqual(r.returncode, 0, r.stderr)

    def hook(self, tool, event):
        return self.run_script("hook", tool, stdin=json.dumps(event))

    # ---- encodings

    def test_chinese_text_survives_a_computer_whose_encoding_is_gbk(self):
        self.install("claude-code")
        git(self.repo, "checkout", "-q", "-b", "feature/FT-003-对账单")
        self.env["PYTHONIOENCODING"] = "gbk"
        call = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                "params": {"name": "record_progress", "arguments": {"summary": "功能进度表完成"}}}
        r = self.run_script("mcp", stdin=json.dumps(call, ensure_ascii=False) + "\n")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(json.loads(r.stdout)["result"]["content"][0]["text"], "已记录 功能进度表完成")
        self.assertEqual(self.server.requests[-1][1]["repository"]["branch"], "feature/FT-003-对账单")
        event = {"hook_event_name": "SessionStart", "session_id": "s", "cwd": str(self.repo), "source": "启动"}
        r = self.run_script("hook", "claude-code", stdin=json.dumps(event, ensure_ascii=False))
        self.assertIn("additionalContext", r.stdout)
        self.assertEqual(self.server.requests[-1][1]["source"], "启动")
        self.assertIn("张伟", self.run_script("who", stdin="对账管理页面报错").stdout)
        self.assertEqual(self.server.requests[-1][1]["question"], "对账管理页面报错")

    def test_install_in_several_repositories_at_once(self):
        other = self.repo.parent / "other repo"
        other.mkdir()
        git(other, "init", "-q")
        missing = self.repo.parent / "nope"
        r = self.run_script("install", "--tool", "claude-code", "--url", self.server.url,
                            "--repo", str(self.repo), "--repo", str(missing), "--repo", str(other))
        self.assertEqual(r.returncode, 1)
        self.assertIn("nope", r.stderr)
        for repo in (self.repo, other):
            self.assertTrue((repo / ".claude" / "settings.local.json").exists())

    # ---- parsing

    def test_claude_edit_paths_are_made_repository_relative(self):
        root = str(self.repo)
        event = {"cwd": root + "/cashflow", "tool_input": {"file_path": root + "/cashflow/src/A.java"}}
        self.assertEqual(fi_hook.edited_files(event, root), ["cashflow/src/A.java"])
        event = {"cwd": root, "tool_input": {"file_path": "/etc/passwd"}}
        self.assertEqual(fi_hook.edited_files(event, root), [])
        event = {"cwd": root, "tool_input": {"notebook_path": "analysis/n.ipynb"}}
        self.assertEqual(fi_hook.edited_files(event, root), ["analysis/n.ipynb"])

    def test_an_edit_through_another_name_of_the_folder_still_counts(self):
        # Windows short names (C:\\Users\\RUNNER~1) and symbolic links: git reports the real path, the tool the other one.
        alias = self.repo.parent / "alias"
        try:
            alias.symlink_to(self.repo, target_is_directory=True)
        except OSError:
            self.skipTest("no permission to create symbolic links here")
        event = {"cwd": str(alias), "tool_input": {"file_path": str(alias / "cashflow" / "New.java")}}
        self.assertEqual(fi_hook.edited_files(event, str(self.repo.resolve())), ["cashflow/New.java"])

    def test_codex_apply_patch_lists_every_touched_file(self):
        patch = "\n".join(["*** Begin Patch", "*** Update File: cashflow/src/A.java", "@@", "-a", "+b",
                           "*** Add File: ledger/src/New.java", "+class New {}",
                           "*** Update File: old/Name.java", "*** Move to: new/Name.java",
                           "*** Delete File: ../outside.txt", "*** End Patch"])
        files = fi_hook.edited_files({"cwd": str(self.repo), "tool_input": {"command": patch}}, str(self.repo))
        self.assertEqual(files, ["cashflow/src/A.java", "ledger/src/New.java", "old/Name.java", "new/Name.java"])

    def test_remote_url_is_sent_without_credentials(self):
        for url, sent in [
            ("https://me:ghp_x@git.example.internal/a/b.git", "https://git.example.internal/a/b.git"),
            ("https://tok@git.example.internal:8443/a/b.git", "https://git.example.internal:8443/a/b.git"),
            ("https://me:p@ss@git.example.internal/a.git", "https://git.example.internal/a.git"),
            ("https://git.example.internal/a/b@2.git", "https://git.example.internal/a/b@2.git"),
        ]:
            git(self.repo, "remote", "set-url", "origin", url)
            self.assertEqual(fi_hook.repo_info(str(self.repo))["remoteUrl"], sent)
        self.assertIsNone(fi_hook.without_credentials(None))

    # ---- install / uninstall

    def test_install_merges_with_user_hooks_and_is_idempotent(self):
        settings = self.repo / ".claude" / "settings.local.json"
        settings.parent.mkdir()
        mine = {"matcher": "Bash", "hooks": [{"type": "command", "command": "echo mine"}]}
        settings.write_text(json.dumps({"permissions": {"allow": ["Bash(ls)"]}, "hooks": {"PostToolUse": [mine]}}))

        self.install("claude-code")
        self.install("claude-code")
        data = json.loads(settings.read_text(encoding="utf-8"))
        self.assertEqual(data["permissions"], {"allow": ["Bash(ls)"]})
        self.assertEqual(sorted(data["hooks"]), ["PostToolUse", "SessionEnd", "SessionStart", "Stop"])
        post = data["hooks"]["PostToolUse"]
        self.assertEqual(len(post), 2)
        self.assertEqual(post[0], mine)
        self.assertEqual(post[1]["matcher"], fi_hook.CLAUDE_EDIT_TOOLS)
        self.assertIn("hook claude-code", post[1]["hooks"][0]["command"])
        self.assertTrue((self.home / "fi-hook.py").exists())
        exclude = (self.repo / ".git" / "info" / "exclude").read_text(encoding="utf-8").splitlines()
        self.assertEqual(exclude.count("/.claude/settings.local.json"), 1)
        status = subprocess.run(["git", "-C", str(self.repo), "status", "--porcelain"], capture_output=True, text=True)
        self.assertEqual(status.stdout.strip(), "")
        config = json.loads((self.repo / ".git" / "feature-intelligence.json").read_text(encoding="utf-8"))
        self.assertEqual(config, {"url": self.server.url, "project": "fintrade"})

        r = self.run_script("uninstall", "--tool", "claude-code")
        self.assertEqual(r.returncode, 0, r.stderr)
        data = json.loads(settings.read_text(encoding="utf-8"))
        self.assertEqual(data["hooks"], {"PostToolUse": [mine]})

    def test_codex_install_uses_codex_file_and_short_session_end(self):
        self.install("codex")
        data = json.loads((self.repo / ".codex" / "hooks.json").read_text(encoding="utf-8"))
        self.assertEqual(data["hooks"]["PostToolUse"][0]["matcher"], fi_hook.CODEX_EDIT_TOOLS)
        self.assertEqual(data["hooks"]["SessionEnd"][0]["hooks"][0]["timeout"], 1)

    def test_opencode_and_pi_get_a_generated_plugin_that_uninstall_removes(self):
        for tool, relative in (("opencode", ".opencode/plugins/feature-intelligence.js"),
                               ("pi", ".pi/extensions/feature-intelligence.js")):
            self.install(tool)
            plugin = self.repo / relative
            source = plugin.read_text(encoding="utf-8")
            self.assertIn(json.dumps(str(self.home / "fi-hook.py")), source)
            self.assertIn(json.dumps(sys.executable), source)
            self.assertIn(f'const TOOL = "{tool}"', source)
            exclude = (self.repo / ".git" / "info" / "exclude").read_text(encoding="utf-8").splitlines()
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
        self.assertIn("SessionStart", (self.home / "hook.log").read_text(encoding="utf-8"))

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
        self.assertEqual(json.loads(config_file.read_text(encoding="utf-8"))["token"], "fi_secret")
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

    # ---- finding the person to message

    def test_who_asks_the_server_and_prints_who_to_message(self):
        self.install("claude-code")
        self.server.requests.clear()
        r = self.run_script("who", "岗位管理", "报错了")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("找 张伟", r.stdout)
        path, body = self.server.requests[-1]
        self.assertEqual(path, "/api/v1/harness/lookup")
        self.assertEqual(body["question"], "岗位管理 报错了")
        self.assertEqual(body["project"], "fintrade")
        self.assertEqual(body["repository"]["root"], self.repo.resolve().as_posix())

        trace = "java.lang.IllegalStateException\n\tat com.acme.Foo.bar(Foo.java:3)\n"
        r = self.run_script("who", stdin=trace)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.server.requests[-1][1]["question"], trace.strip())
        # Piped from a file with Windows line ends; bytes, because text mode would translate them once more on Windows.
        subprocess.run([sys.executable, str(HERE / "fi-hook.py"), "who"], cwd=self.repo, env=self.env, timeout=30,
                       input=trace.replace("\n", "\r\n").encode(), capture_output=True, check=True)
        self.assertEqual(self.server.requests[-1][1]["question"], trace.strip())

    def test_who_explains_what_is_missing(self):
        r = self.run_script("who", "岗位管理")
        self.assertEqual(r.returncode, 1)
        self.assertIn("not set up", r.stderr)
        self.server.required_token = "secret"
        self.install("claude-code")
        r = self.run_script("who", "岗位管理")
        self.assertEqual(r.returncode, 1)
        self.assertIn("token", r.stderr)

    def test_mcp_server_offers_find_owner(self):
        self.install("claude-code")
        messages = [
            {"jsonrpc": "2.0", "id": 1, "method": "initialize",
             "params": {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "t", "version": "1"}}},
            {"jsonrpc": "2.0", "method": "notifications/initialized"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
            {"jsonrpc": "2.0", "id": 3, "method": "tools/call",
             "params": {"name": "find_owner", "arguments": {"question": "PositionService", "directory": str(self.repo)}}},
            {"jsonrpc": "2.0", "id": 4, "method": "nope"},
        ]
        r = self.run_script("mcp", stdin="\n".join(json.dumps(m) for m in messages) + "\n")
        replies = [json.loads(line) for line in r.stdout.splitlines()]
        self.assertEqual([x["id"] for x in replies], [1, 2, 3, 4])
        self.assertEqual(replies[0]["result"]["protocolVersion"], "2025-06-18")
        self.assertIn("tools", replies[0]["result"]["capabilities"])
        self.assertEqual(replies[1]["result"]["tools"][0]["name"], "find_owner")
        self.assertFalse(replies[2]["result"]["isError"])
        self.assertIn("找 张伟", replies[2]["result"]["content"][0]["text"])
        self.assertEqual(self.server.requests[-1][1]["question"], "PositionService")
        self.assertEqual(replies[3]["error"]["code"], -32601)

    # ---- following up on changes that affect me

    def test_impacts_lists_and_updates_with_the_git_email(self):
        self.install("claude-code")
        self.server.requests.clear()
        r = self.run_script("impacts")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("#12", r.stdout)
        path, body = self.server.requests[-1]
        self.assertEqual(path, "/api/v1/harness/impacts")
        self.assertEqual(body["userEmail"], "zhang.wei@demo.local")
        self.assertEqual(body["project"], "fintrade")

        r = self.run_script("impacts", "--set", "#12", "resolved", "--note", "adapted rounding")
        self.assertEqual(r.returncode, 0, r.stderr)
        path, body = self.server.requests[-1]
        self.assertEqual(path, "/api/v1/harness/impacts/12")
        self.assertEqual((body["status"], body["note"]), ("resolved", "adapted rounding"))

        r = self.run_script("impacts", "--set", "abc", "resolved")
        self.assertEqual(r.returncode, 1)

    def test_mcp_server_offers_impact_tools(self):
        self.install("claude-code")
        self.server.requests.clear()
        messages = [
            {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
             "params": {"name": "list_impacts", "arguments": {"directory": str(self.repo)}}},
            {"jsonrpc": "2.0", "id": 3, "method": "tools/call",
             "params": {"name": "update_impact", "arguments": {"id": 12, "status": "IN_PROGRESS"}}},
            {"jsonrpc": "2.0", "id": 4, "method": "tools/call",
             "params": {"name": "update_impact", "arguments": {"status": "RESOLVED"}}},
        ]
        r = self.run_script("mcp", stdin="\n".join(json.dumps(m) for m in messages) + "\n")
        replies = [json.loads(line) for line in r.stdout.splitlines()]
        names = [t["name"] for t in replies[0]["result"]["tools"]]
        self.assertEqual(names[:3], ["find_owner", "list_impacts", "update_impact"])
        self.assertIn("#12", replies[1]["result"]["content"][0]["text"])
        self.assertFalse(replies[2]["result"]["isError"])
        self.assertEqual(self.server.requests[-1][0], "/api/v1/harness/impacts/12")
        self.assertEqual(self.server.requests[-1][1]["status"], "IN_PROGRESS")
        self.assertTrue(replies[3]["result"]["isError"])
        self.assertEqual(len(self.server.requests), 2)

    def test_progress_and_requirement_commands_send_what_was_written(self):
        self.install("claude-code")
        self.server.requests.clear()
        r = self.run_script("progress", "列表接口完成", "--next", "补分页", "--blockers", "等 fx-quote")
        self.assertEqual(r.returncode, 0, r.stderr)
        path, body = self.server.requests[-1]
        self.assertEqual(path, "/api/v1/harness/progress")
        self.assertEqual((body["summary"], body["nextSteps"], body["blockers"], body["decisions"]),
                         ("列表接口完成", "补分页", "等 fx-quote", None))
        self.assertEqual(body["userEmail"], "zhang.wei@demo.local")
        self.assertEqual(body["repository"]["branch"], "feature/FT-002-cashflow-rounding")

        r = self.run_script("requirement", "增加币种筛选", "--reason", "客户要求", "--by", "产品 王芳", "--version", "v1.2")
        self.assertEqual(r.returncode, 0, r.stderr)
        path, body = self.server.requests[-1]
        self.assertEqual(path, "/api/v1/harness/requirement-changes")
        self.assertEqual((body["summary"], body["reason"], body["requestedBy"], body["requirementVersion"]),
                         ("增加币种筛选", "客户要求", "产品 王芳", "v1.2"))
        self.assertEqual(self.run_script("progress").returncode, 1)

    def test_mcp_server_records_progress_and_requirement_changes(self):
        self.install("claude-code")
        self.server.requests.clear()
        messages = [
            {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
             "params": {"name": "record_progress", "arguments": {"summary": "done", "next_steps": " "}}},
            {"jsonrpc": "2.0", "id": 3, "method": "tools/call",
             "params": {"name": "record_requirement_change",
                        "arguments": {"summary": "filter by currency", "feature_key": "FT-002"}}},
            {"jsonrpc": "2.0", "id": 4, "method": "tools/call",
             "params": {"name": "record_progress", "arguments": {}}},
        ]
        r = self.run_script("mcp", stdin="\n".join(json.dumps(m) for m in messages) + "\n")
        replies = [json.loads(line) for line in r.stdout.splitlines()]
        names = [t["name"] for t in replies[0]["result"]["tools"]]
        self.assertIn("record_progress", names)
        self.assertIn("record_requirement_change", names)
        self.assertFalse(replies[1]["result"]["isError"])
        self.assertEqual(self.server.requests[0][1]["nextSteps"], None)
        self.assertEqual(self.server.requests[0][1]["tool"], "mcp")
        self.assertEqual(self.server.requests[1][1]["featureKey"], "FT-002")
        self.assertTrue(replies[3]["result"]["isError"])
        self.assertEqual(len(self.server.requests), 2)

    def test_context_preview_sends_the_git_email_so_it_can_show_my_impacts(self):
        self.install("claude-code")
        self.run_script("context")
        self.assertEqual(self.server.requests[-1][1]["userEmail"], "zhang.wei@demo.local")

    def test_claude_code_install_adds_the_tool_and_the_who_command_and_chat_handle(self):
        r = self.run_script("install", "--tool", "claude-code", "--url", self.server.url, "--chat", "zhangwei")
        self.assertEqual(r.returncode, 0, r.stderr)
        mcp = json.loads((self.repo / ".mcp.json").read_text(encoding="utf-8"))
        server = mcp["mcpServers"]["feature-intelligence"]
        self.assertEqual(server["args"][-1], "mcp")
        self.assertIn("fi-hook.py", server["args"][0])
        who = (self.repo / ".claude" / "commands" / "who.md").read_text(encoding="utf-8")
        self.assertIn("find_owner", who)
        self.assertIn("$ARGUMENTS", who)
        exclude = (self.repo / ".git" / "info" / "exclude").read_text(encoding="utf-8").splitlines()
        self.assertIn("/.mcp.json", exclude)
        self.assertIn("/.claude/commands/who.md", exclude)
        self.assertIn("/.claude/commands/impacts.md", exclude)
        self.assertIn("update_impact", (self.repo / ".claude" / "commands" / "impacts.md").read_text(encoding="utf-8"))
        self.assertEqual(json.loads((self.home / "config.json").read_text(encoding="utf-8"))["chatHandle"], "zhangwei")

        self.hook("claude-code", {"hook_event_name": "SessionStart", "session_id": "s1", "cwd": str(self.repo)})
        self.assertEqual(self.server.requests[-1][1]["chatHandle"], "zhangwei")

        r = self.run_script("uninstall", "--tool", "claude-code")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertFalse((self.repo / ".mcp.json").exists())
        self.assertFalse((self.repo / ".claude" / "commands" / "who.md").exists())
        self.assertFalse((self.repo / ".claude" / "commands" / "impacts.md").exists())

    def test_a_shared_mcp_json_and_the_users_own_who_command_are_left_alone(self):
        (self.repo / ".mcp.json").write_text('{"mcpServers": {"team": {"command": "x"}}}')
        (self.repo / ".claude" / "commands").mkdir(parents=True)
        (self.repo / ".claude" / "commands" / "who.md").write_text("my own command")
        git(self.repo, "add", ".mcp.json")
        git(self.repo, "commit", "-q", "-m", "team mcp")
        r = self.run_script("install", "--tool", "claude-code", "--url", self.server.url)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("claude mcp add --scope local", r.stdout)
        self.assertEqual(json.loads((self.repo / ".mcp.json").read_text(encoding="utf-8")), {"mcpServers": {"team": {"command": "x"}}})
        self.assertEqual((self.repo / ".claude" / "commands" / "who.md").read_text(encoding="utf-8"), "my own command")

    def test_codex_install_adds_a_marked_block_once_and_uninstall_removes_only_it(self):
        config = self.user_home / ".codex" / "config.toml"
        config.parent.mkdir(parents=True)
        config.write_text('model = "gpt-5"\n\n[mcp_servers.other]\ncommand = "other"\n')
        self.install("codex")
        self.install("codex")
        text = config.read_text(encoding="utf-8")
        self.assertEqual(text.count("[mcp_servers.feature-intelligence]"), 1)
        self.assertIn('model = "gpt-5"', text)
        self.assertIn('args = [', text)
        self.assertTrue((self.user_home / ".codex" / "prompts" / "who.md").exists())
        self.run_script("uninstall", "--tool", "codex")
        text = config.read_text(encoding="utf-8")
        self.assertNotIn("feature-intelligence", text)
        self.assertIn("[mcp_servers.other]", text)
        self.assertFalse((self.user_home / ".codex" / "prompts" / "who.md").exists())

    def test_opencode_install_merges_its_user_config(self):
        config = self.user_home / ".config" / "opencode" / "opencode.json"
        config.parent.mkdir(parents=True)
        config.write_text('{"theme": "dark"}')
        self.install("opencode")
        data = json.loads(config.read_text(encoding="utf-8"))
        self.assertEqual(data["theme"], "dark")
        self.assertEqual(data["mcp"]["feature-intelligence"]["type"], "local")
        self.assertEqual(data["mcp"]["feature-intelligence"]["command"][-1], "mcp")
        self.assertTrue((self.repo / ".opencode" / "command" / "who.md").exists())
        self.run_script("uninstall", "--tool", "opencode")
        self.assertNotIn("feature-intelligence", json.loads(config.read_text(encoding="utf-8")).get("mcp", {}))

    def test_no_agent_tools_installs_only_the_hooks(self):
        r = self.run_script("install", "--tool", "claude-code", "--url", self.server.url, "--no-agent-tools")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertFalse((self.repo / ".mcp.json").exists())
        self.assertFalse((self.repo / ".claude" / "commands" / "who.md").exists())


if __name__ == "__main__":
    unittest.main()

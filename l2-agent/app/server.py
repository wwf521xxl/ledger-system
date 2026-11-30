"""Stdlib HTTP server for the L2 chat UI (no FastAPI dependency)."""
import json
import os
import sys
import threading
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from app.agent import answer  # noqa: E402
from app.db import connect, init_db, USING_PG  # noqa: E402
from app.periods import latest_period  # noqa: E402
from app.trace_log import rotate_if_needed  # noqa: E402

PORT = int(os.getenv("L2_PORT", "8787"))
WEB = ROOT / "web" / "index.html"
TRACE_LOG = ROOT / "data" / "traces.jsonl"
SESSIONS = {}
SESSION_LOCK = threading.Lock()
MAX_TURNS = 6


def _session_id(raw):
    value = str(raw or "").strip()[:80]
    return value or "default"


def _history(session_id):
    with SESSION_LOCK:
        return list(SESSIONS.get(session_id, []))


def _remember(session_id, question, answer):
    with SESSION_LOCK:
        turns = SESSIONS.setdefault(session_id, [])
        turns.append({"role": "user", "content": question})
        turns.append({"role": "assistant", "content": answer})
        if len(turns) > MAX_TURNS * 2:
            del turns[:-MAX_TURNS * 2]

def build_questions():
    conn = connect()
    try:
        init_db(conn)
        row = latest_period(conn)
    finally:
        conn.close()
    if not row:
        return [
            "本期 GMV 多少？",
            "哪个店退款率最高？",
            "哪些店没上传？",
            "本期和上期对比？",
        ]
    code = row
    month = code[:7]
    part = {"P1": "上旬", "P2": "中旬", "P3": "下旬"}.get(code[-2:], "本期")
    return [
        f"{month} {part} GMV 多少？",
        f"{month} {part}哪个店退款率最高？",
        f"{month} {part}缺哪些店？",
        f"{month} {part}和上旬对比？",
        "哪个店净额为负？",
    ]


def save_trace(result):
    # Always append JSONL so the ops panel can read both SQLite and PG modes.
    rotate_if_needed(TRACE_LOG, max_bytes=int(os.getenv("L2_TRACE_MAX_BYTES", str(5 * 1024 * 1024))),
                     keep=int(os.getenv("L2_TRACE_KEEP", "10")))
    TRACE_LOG.parent.mkdir(parents=True, exist_ok=True)
    with TRACE_LOG.open("a", encoding="utf-8") as f:
        f.write(json.dumps({
            "id": result["id"], "question": result["question"],
            "answer": result["answer"], "coverage": result.get("coverage"),
            "status": result["status"], "mode": result.get("mode"),
            "latency_ms": result["latency_ms"],
            "session_id": result.get("session_id", ""),
            "related_stores": result.get("related_stores", []),
            "trace": result.get("trace") or [], "created_at": result["created_at"],
        }, ensure_ascii=False) + "\n")
    if USING_PG:
        # 生产：只追加 trace 文件，不写 PostgreSQL（AI 用户只读）。
        return
    conn = connect()
    try:
        init_db(conn)
        conn.execute(
            """INSERT OR REPLACE INTO traces
               (id,question,steps_json,answer,coverage_json,status,latency_ms,tokens_in,tokens_out,cost,created_at)
               VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
            (
                result["id"], result["question"],
                json.dumps(result.get("trace") or [], ensure_ascii=False),
                result["answer"],
                json.dumps(result.get("coverage"), ensure_ascii=False),
                result["status"], result["latency_ms"],
                0, 0, 0, result["created_at"],
            ),
        )
        conn.commit()
    finally:
        conn.close()


class Handler(BaseHTTPRequestHandler):
    def _cors(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")

    def _send(self, code, body, ctype="application/json; charset=utf-8"):
        if isinstance(body, str):
            body = body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self._cors()
        self.end_headers()
        self.wfile.write(body)

    def _json(self, code, obj):
        self._send(code, json.dumps(obj, ensure_ascii=False))

    def do_OPTIONS(self):
        self.send_response(204)
        self._cors()
        self.end_headers()

    def do_GET(self):
        path = self.path.split("?")[0]
        if path in ("/", "/index.html"):
            if not WEB.exists():
                self._json(404, {"error": "web/index.html 不存在"})
                return
            self._send(200, WEB.read_text(encoding="utf-8"), "text/html; charset=utf-8")
        elif path == "/health":
            self._json(200, {"ok": True, "key": bool(os.getenv("DEEPSEEK_API_KEY"))})
        elif path == "/api/questions":
            self._json(200, {"questions": build_questions()})
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        if self.path.split("?")[0] != "/api/chat":
            self._json(404, {"error": "not found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > 100000:
                self._json(400, {"error": "body empty or too large"})
                return
            body = json.loads(self.rfile.read(length).decode("utf-8"))
            question = str(body.get("question") or "").strip()
            if not question:
                self._json(400, {"error": "question required"})
                return
            session_id = _session_id(body.get("session_id"))
            result = answer(question, history=_history(session_id))
            result["session_id"] = session_id
            _remember(session_id, question, result.get("answer") or "")
            save_trace(result)
            self._json(200, result)
        except Exception as e:
            self._json(500, {"error": str(e)})

    def log_message(self, fmt, *args):
        sys.stdout.write("%s - %s\n" % (self.address_string(), fmt % args))


def main():
    conn = connect()
    init_db(conn)
    conn.close()
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    url = f"http://127.0.0.1:{PORT}/"
    print(f"L2 agent: {url}  model={os.getenv('DEEPSEEK_MODEL', 'deepseek-chat')}  key={'yes' if os.getenv('DEEPSEEK_API_KEY') else 'no (rule fallback)'}")
    if "--no-browser" not in sys.argv:
        threading.Timer(1.0, lambda: webbrowser.open(url)).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()

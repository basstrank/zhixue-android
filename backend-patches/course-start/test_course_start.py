"""Regression tests. Run only in the disposable test_fixture PostgreSQL environment."""
import asyncio
import json
import os
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch

if os.getenv("MAIN_DB_NAME") != "test_fixture" or os.getenv("MAIN_DB_HOST") != "127.0.0.1":
    raise RuntimeError("Disposable local test_fixture database required")

from fastapi import HTTPException
from starlette.requests import Request
from app.db.session import get_db_session
from app.services import course_intake, worker_affinity as affinity, worker_forward as forward
from app.services import worker_registry, worker_release


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path != "/health":
            self.send_error(404)
            return
        self.server.probes += 1
        if self.server.barrier:
            try:
                self.server.barrier.wait(timeout=1.5)
            except threading.BrokenBarrierError:
                self.send_error(503)
                return
        status = self.server.states.pop(0) if self.server.states else 200
        if status == -1:
            self.close_connection = True
            return
        self.send_response(status)
        self.end_headers()

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.posts.append((self.path, body["course_ids"]))
        self.server.entered.set()
        self.server.release.wait(4)
        status = self.server.result
        if status == -1:
            self.close_connection = True
            return
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        if status == 200:
            payload = {"status": "started", "task_id": "fixture-%s-%d" %
                       (self.server.server_port, len(self.server.posts)), "progress": {}}
        else:
            payload = {"detail": "rejected"}
        self.wfile.write(json.dumps(payload).encode())


class Servers:
    def node(self, name, **kwargs):
        s = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        s.states, s.probes, s.posts, s.result, s.barrier = [], 0, [], 200, None
        s.entered, s.release = threading.Event(), threading.Event()
        s.release.set()
        threading.Thread(target=s.serve_forever, args=(0.03,), daemon=True).start()
        self.addCleanup(s.server_close)
        self.addCleanup(s.shutdown)
        self.addCleanup(s.release.set)
        s.row = dict(node_id=name, endpoint="http://127.0.0.1:%s" % s.server_port,
                     accepts_tasks=True, last_heartbeat=time.time(), active_tasks=0, max_tasks=10)
        s.row.update(kwargs)
        self.rows.append(s.row)
        return s

    def setUp(self):
        self.rows = []
        self.enterContext(patch.object(worker_registry, "list_nodes", lambda: self.rows))
        self.enterContext(patch.dict(forward._PROBE_CACHE, clear=True))
        self.enterContext(patch.dict(forward._BREAKER, clear=True))


class Selection(Servers, unittest.TestCase):
    def select(self):
        try:
            return forward.node_for(None)
        except HTTPException as exc:
            return exc.status_code

    def test_recovers_after_transient_drop(self):
        a = self.node("a")
        a.states = [-1, 200]
        self.assertEqual(self.select(), a.row["endpoint"])
        self.assertEqual(a.probes, 2)

    def test_does_not_wait_serially_for_unrelated_nodes(self):
        a, b = self.node("a"), self.node("b")
        a.barrier = b.barrier = threading.Barrier(2)
        a.states = [503, 503]
        self.assertEqual(self.select(), b.row["endpoint"])

    def test_failure_not_cached_for_fifteen_seconds(self):
        a = self.node("a")
        a.states = [503, 503]
        self.assertEqual(self.select(), 503)
        a.states.clear()
        time.sleep(2.2)
        self.assertEqual(self.select(), a.row["endpoint"])

    def test_ineligible_nodes_never_receive_traffic(self):
        disabled = self.node("disabled", accepts_tasks=False)
        stale = self.node("stale", last_heartbeat=time.time() - 90)
        broken = self.node("broken")
        forward.mark_unhealthy("broken")
        self.assertEqual(self.select(), 503)
        self.assertEqual([disabled.probes, stale.probes, broken.probes], [0, 0, 0])

    def test_concurrent_calls_share_inflight_probes(self):
        from concurrent.futures import ThreadPoolExecutor
        a = self.node("a")
        with ThreadPoolExecutor(12) as pool:
            results = list(pool.map(lambda _: self.select(), range(12)))
        self.assertEqual(results, [a.row["endpoint"]] * 12)
        self.assertEqual(a.probes, 1)

def query(sql, args=()):
    with get_db_session() as conn, conn.cursor() as cur:
        cur.execute(sql, args)
        if cur.description:
            return cur.fetchall()


class CourseStarts(Servers, unittest.IsolatedAsyncioTestCase):
    @classmethod
    def setUpClass(cls):
        query("CREATE TABLE worker_nodes (node_id text primary key)")
        query("INSERT INTO worker_nodes VALUES ('first'),('second')")
        query(affinity.DDL)
        from app.services import course_start_guard
        course_start_guard.install()
        query("CREATE TABLE course_task_store (task_id text PRIMARY KEY, user_id text, task_kind text, status text)")

    def setUp(self):
        super().setUp()
        self.first = self.node("first")
        self.second = self.node("second")
        self.target = self.first
        self.enterContext(patch.object(course_intake, "read_intake", lambda: (False, "")))
        self.enterContext(patch.object(worker_release, "check_start", lambda *a: None))
        self.enterContext(patch.object(forward, "resolve_node", lambda *a: self.target.row["endpoint"]))

    async def start(self, uid, ids=("1_2_3", "2_3_4"), path="/api/v1/course/start", **options):
        data = json.dumps(dict(platform="chaoxing", course_ids=ids, username="fixture",
                               password="fixture", **options)).encode()

        async def receive():
            return {"type": "http.request", "body": data, "more_body": False}

        req = Request({"type": "http", "method": "POST", "scheme": "http", "path": path,
                       "headers": [(b"content-type", b"application/json")],
                       "query_string": b"", "server": ("localhost", 80)}, receive)
        try:
            response = await affinity._dispatch(req, uid)
            self.last_body = json.loads(response.body)
            return response.status_code, self.last_body.get("task_id")
        except HTTPException as exc:
            return exc.status_code, None

    async def test_concurrent_retry_across_workers(self):
        self.first.release.clear()
        pending = asyncio.create_task(self.start(31))
        try:
            self.assertTrue(await asyncio.to_thread(self.first.entered.wait, 2))
            self.target = self.second
            code, _ = await self.start(31, ids=("2_3_4", "1_2_3"))
        finally:
            self.first.release.set()
            started = await pending
        self.assertEqual(started[0], 200)
        self.assertEqual(code, 409)
        self.assertEqual(self.second.posts, [])
        self.assertEqual(await self.start(31), started)
        self.assertTrue(self.last_body.get("reused"))
        self.assertEqual(self.second.posts, [])
        self.assertEqual(affinity.get(31, "chaoxing", "learning_v3", started[1]), "first")

    async def test_disconnected_client_cannot_replay_post(self):
        self.first.release.clear()
        pending = asyncio.create_task(self.start(32))
        try:
            self.assertTrue(await asyncio.to_thread(self.first.entered.wait, 2))
            pending.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await pending
            self.target = self.second
            self.assertEqual((await self.start(32))[0], 409)
            self.assertEqual(self.second.posts, [])
        finally:
            self.first.release.set()

        for _ in range(30):
            await asyncio.sleep(.04)
            if query("SELECT task_id FROM course_start_guard WHERE user_id=32 AND task_id IS NOT NULL"):
                break
        code, ident = await self.start(32)
        self.assertEqual(code, 200)
        self.assertEqual(affinity.get(32, "chaoxing", "learning_v3", ident), "first")
        self.assertEqual(self.second.posts, [])


    async def test_unknown_outcome_does_not_resubmit(self):
        self.first.result = -1
        self.assertIn((await self.start(33))[0], (502, 503))
        self.first.result = 200
        self.assertEqual((await self.start(33))[0], 409)
        self.assertEqual(len(self.first.posts), 1)

    async def test_validation_failure_can_be_corrected(self):
        self.first.result = 422
        self.assertEqual((await self.start(34))[0], 422)
        self.first.result = 200
        self.assertEqual((await self.start(34))[0], 200)
        self.assertEqual(len(self.first.posts), 2)

    async def test_distinguishes_courses_users_and_ranges(self):
        for uid, ids in [(35, ["1"]), (36, ["1"]), (35, ["2"])]:
            self.assertEqual((await self.start(uid, ids))[0], 200)
        for start in ["a", "b", "a"]:
            self.assertEqual((await self.start(35, ["1"], "/api/v1/course/range/start",
                                               start_chapter_id=start))[0], 200)
        self.assertEqual(len(self.first.posts), 5)

    async def test_completed_task_can_be_started_again(self):
        code, task_id = await self.start(37)
        self.assertEqual(code, 200)
        query("INSERT INTO course_task_store VALUES (%s, '37', 'chaoxing_learning', 'completed')", (task_id,))
        self.assertEqual((await self.start(37))[0], 200)
        self.assertEqual(len(self.first.posts), 2)


if __name__ == "__main__":
    unittest.main(verbosity=2)

"""Run with the real app image and a disposable, isolated PostgreSQL database."""
import os
import unittest
from decimal import Decimal
from fastapi import FastAPI
from fastapi.testclient import TestClient
from psycopg2.extras import Json
from app.api.v1.points import router
from app.db.session import get_db_session
from app.dependencies import get_current_user

app = FastAPI()
app.include_router(router, prefix="/api/v1/points")
client = TestClient(app)
url = "/api/v1/points/weekly?start=2024-12-30"
mon = "2024-12-29T16:00:00Z"
sun = "2025-01-05T15:59:59.999999Z"
after = "2025-01-05T16:00:00Z"


def setUpModule():
    if os.environ.get("MAIN_DB_NAME") != "weekly_30_fixture" or os.environ.get("MAIN_DB_HOST") != "127.0.0.1":
        raise RuntimeError("Requires the disposable local PostgreSQL fixture")
    with get_db_session() as db, db.cursor() as cur:
        cur.execute("SELECT current_database() AS name")
        if cur.fetchone()["name"] != "weekly_30_fixture":
            raise RuntimeError("Wrong DB")
        cur.execute("""
            CREATE TABLE points_ledger(user_id text, kind text, ref text, amount numeric(12,2), created_at timestamptz);
            CREATE TABLE IF NOT EXISTS course_task_store(task_id text, user_id text, task_kind text, status text,
                started_at timestamptz, updated_at timestamptz, payload jsonb);
            CREATE TABLE IF NOT EXISTS user_notifications(user_id text, kind text, source text, task_id text,
                course_id text, course_name text, completed_at timestamptz);
            INSERT INTO points_ledger SELECT 'u', 'consume_point','a', -0.10, '2024-12-29T16:00:00Z'
                FROM generate_series(1, 501);
            INSERT INTO points_ledger VALUES
                ('u','refund','b',10,'2024-12-30'),('u','recharge','c',100,'2024-12-30'),
                ('u','adjust','d',-0.20,'2025-01-05T15:59:59.999999Z'),
                ('u','consume_point','e',-50,'2024-12-29T15:59:59.999999Z'),
                ('u','consume','f',-10,'2025-01-05T16:00:00Z'),
                ('other','consume','g',-99,'2025-01-01');
        """)

        def task(t, name, cid=None, kind="chaoxing_learning", status="completed", user="u",
                 start=mon, end=sun, **kwargs):
            doc = {"progress": {"current_course": name}, "course_id": cid, **kwargs}
            cur.execute("INSERT INTO course_task_store(task_id,user_id,task_kind,status,started_at,updated_at,payload) VALUES(%s,%s,%s,%s,%s,%s,%s)",
                        (t, user, kind, status, start, end, Json(doc)))
        task("a", "高数", "1")
        task("b", "高数", "1", status="failed")
        task("c", "高数")
        task("d", "高数", "1", "icve_learning")
        task("e", "物理")
        task("f", "物理")
        task("h", "L", "7", start=after, end=after)
        task("i", "范围", "9", start_chapter_id="z")
        task("j", "跨周", "10", end=after)
        task("k", "签到", "11", "chaoxing_signin")
        task("l", "外部", "12", user="other")
        task("m", "", None)
        task("n", "班课", "15")
        task("o", "班课", "16")
        task("p", "", kind="course", course_name="心理学", progress={"course_id":"33", "percentage":100})
        task("q", "", kind="icve_learning", course_verifications=[
            {"course_id":"41","ok":True}, {"course_id":"42","ok":False}],
            progress={"total_courses":2, "completed_courses":2})
        task("r", "历史范围", "22", chapter_limits={"22":"99"})
        task("s", "课程组", progress={"total":3, "completed":3, "current_course":"最后一门"})
        task("t", "", "77", end=after)
        cur.execute("INSERT INTO user_notifications(user_id,kind,source,task_id,course_id,course_name,completed_at) VALUES ('u','course_task_completed','CHAOXING','t','77','原完成时间',%s)", (sun,))


class WeeklyTests(unittest.TestCase):
    def setUp(self):
        app.dependency_overrides[get_current_user] = lambda: {"user_id": "u"}

    def tearDown(self):
        app.dependency_overrides.clear()

    def data(self, path=url):
        res = client.get(path)
        self.assertEqual(res.status_code, 200)
        self.assertIn("no-store", res.headers["cache-control"])
        return res.json()

    def test_auth_and_calendar(self):
        app.dependency_overrides.clear()
        self.assertIn(client.get(url).status_code, (401, 403))
        self.setUp()
        for stamp in ("2024-12-31", "2999-01-04", "bad"):
            self.assertEqual(client.get(url.replace("2024-12-30", stamp)).status_code, 422)
        self.assertEqual(client.post(url).status_code, 405)

    def test_wallet_across_year_and_500_row_limit(self):
        report = self.data()
        self.assertEqual(report["end"], "2025-01-05")
        days = report["days"]
        self.assertEqual(len(days), 7)
        self.assertEqual(days[0]["count"], 501)
        self.assertEqual(days[-1]["count"], 1)
        self.assertEqual(sum(Decimal(d["amount"]) for d in days), Decimal("50.30"))
        self.assertEqual(self.data(url.replace("2024-12-30","2025-01-06"))["days"][0]["amount"], "10.00")

    def test_identity(self):
        rows = self.data()["courses"]
        self.assertEqual(sum(r["name"] == "高数" for r in rows), 2)
        self.assertEqual(sum(r["name"] == "物理" for r in rows), 1)
        self.assertEqual(sum(r["name"] == "班课" for r in rows), 2)
        self.assertTrue(all(r["completed"] for r in rows if r["name"] == "高数"))
        self.assertEqual(self.data()["unidentified"], 2)

    def test_partial_batch_and_cross_week(self):
        rows = {r["name"]: r for r in self.data()["courses"]}
        for name in ("范围", "历史范围", "跨周", "课程 42"):
            self.assertFalse(rows[name]["completed"])
        for name in ("课程 41", "心理学", "原完成时间"):
            self.assertTrue(rows[name]["completed"])
        for name in ("签到", "外部", "L", "最后一门"):
            self.assertNotIn(name, rows)
        self.assertEqual(rows["跨周"]["progress"], "开始学习")

    def test_isolation_and_empty(self):
        report = self.data(url + "&user_id=other")
        self.assertNotIn("外部", str(report))
        for row in report["courses"]:
            self.assertEqual(set(row), {"platform","name","date","progress","completed"})
        app.dependency_overrides[get_current_user] = lambda: {"user_id":"new"}
        report = self.data()
        self.assertEqual(report["courses"], [])
        self.assertEqual(sum(d["count"] for d in report["days"]), 0)

    def test_wallet_unchanged(self):
        with get_db_session() as db, db.cursor() as cur:
            cur.execute("SELECT count(*) AS n FROM points_ledger")
            self.assertEqual(cur.fetchone()["n"], 507)


if __name__ == "__main__":
    unittest.main(verbosity=2)

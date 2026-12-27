"""Read-only weekly summaries for the authenticated main-site user."""
from collections import defaultdict
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal, InvalidOperation

from fastapi import APIRouter, Depends, HTTPException, Response

from app.db.session import get_db_session
from app.dependencies import get_current_user
from app.services.notifications import COURSE_TASK_KINDS, NOTIFICATION_KIND

router = APIRouter()
BEIJING = timezone(timedelta(hours=8))

# Only select report fields. Never return raw payloads, logs, ledger notes or account data.
DEBITS = """
SELECT (created_at AT TIME ZONE 'Asia/Shanghai')::date AS day,
       count(*) AS n, -sum(amount) AS amount
FROM points_ledger
WHERE user_id=%(uid)s AND amount < 0 AND created_at >= %(lo)s AND created_at < %(hi)s
GROUP BY 1
"""
ACTIVITY = """
WITH charges AS (
    SELECT ref, max(created_at) AS billed
    FROM points_ledger
    WHERE user_id=%(uid)s AND kind='consume_point' AND amount < 0
      AND created_at >= %(lo)s AND created_at < %(hi)s
    GROUP BY ref
)
SELECT t.task_kind, t.status, t.started_at, t.updated_at, c.billed,
       t.payload->>'course_id' AS course_id,
       coalesce(t.payload->'course_ids', t.payload->'course_list') AS selectors,
       t.payload->'course_verifications' AS checks,
       t.payload->>'course_name' AS course_name,
       t.payload#>>'{progress,current_course}' AS current_course,
       t.payload#>>'{progress,course_id}' AS progress_id,
       t.payload#>>'{progress,total}' AS total,
       t.payload#>>'{progress,total_courses}' AS total_courses,
       t.payload#>>'{progress,completed_courses}' AS done_courses,
       t.payload#>>'{progress,completed}' AS done,
       t.payload#>>'{progress,failed}' AS failed,
       t.payload#>>'{progress,total_chapters}' AS chapters,
       t.payload#>>'{progress,completed_chapters}' AS done_chapters,
       t.payload#>>'{progress,total_cells}' AS cells,
       t.payload#>>'{progress,completed_cells}' AS done_cells,
       t.payload#>>'{progress,percentage}' AS percentage,
       (coalesce(t.payload->>'start_chapter_id', '') <> '' OR
        coalesce(t.payload->>'end_chapter_id', '') <> '' OR
        coalesce(t.payload#>>'{progress,start_chapter_id}', '') <> '' OR
        coalesce(t.payload#>>'{progress,end_chapter_id}', '') <> '' OR
        coalesce(t.payload->>'chapter_limits', '{}') NOT IN ('{}','[]','')) AS partial,
       n.course_name AS reported_name, n.course_id AS reported_id, n.completed_at
FROM course_task_store t
LEFT JOIN charges c ON c.ref=t.task_id
LEFT JOIN user_notifications n ON n.user_id=t.user_id AND n.task_id=t.task_id
    AND n.source=CASE t.task_kind WHEN 'chaoxing_learning' THEN 'CHAOXING'
        WHEN 'icve_learning' THEN 'ICVE' ELSE 'ZHIHUISHU' END AND n.kind=%(notification)s
WHERE t.user_id=%(uid)s AND t.task_kind=ANY(%(kinds)s)
    AND (t.updated_at >= %(lo)s AND t.updated_at < %(hi)s OR
         t.started_at >= %(lo)s AND t.started_at < %(hi)s OR
         n.completed_at >= %(lo)s AND n.completed_at < %(hi)s OR c.billed IS NOT NULL)
"""


def _text(value):
    return str(value).strip()[:200] if isinstance(value, (str, int)) else ""


def _number(value):
    text = _text(value)
    return int(text) if text.isascii() and text.isdigit() and len(text) <= 9 else 0


def _progress(row, source):
    if source == "ZHIHUISHU":
        try:
            value = Decimal(str(row["percentage"]))
            if value.is_finite() and 0 <= value <= 100:
                return f"{value:.1f}%"
        except InvalidOperation:
            pass
    elif source == "CHAOXING":
        if _number(row["chapters"]):
            return f"章节 {_number(row['done_chapters'])}/{_number(row['chapters'])}"
    elif _number(row["cells"]):
        return f"课件 {_number(row['done_cells'])}/{_number(row['cells'])}"
    return ""


def _entries(row, lo, hi):
    source = COURSE_TASK_KINDS[row["task_kind"]]
    status = row["status"]
    finished = row["completed_at"] or row["updated_at"]
    ended = status == "completed" and finished and lo <= finished < hi
    latest = row["updated_at"]
    observed = latest and lo <= latest < hi
    # Only show progress known in the requested week. A later completion cannot
    # retroactively turn last week's start or debit into a completed course.
    if ended:
        at = finished
    elif observed:
        at = latest
    else:
        at = row["billed"] or row["started_at"]
    if not at or not lo <= at < hi:
        return
    checks = [c for c in (row["checks"] if isinstance(row["checks"], list) else []) if isinstance(c, dict) and _text(c.get("course_id"))]
    ids = [_text(i) for i in row["selectors"] or [] if _text(i)] if isinstance(row["selectors"], list) else []
    if not ids:
        ids = [_text(c["course_id"]) for c in checks]
    if not ids:
        ids = [_text(row["course_id"] or row["progress_id"] or row["reported_id"])]
    total = _number(row["total"] if source == "CHAOXING" else row["total_courses"])
    done = _number(row["done"] if source == "CHAOXING" else row["done_courses"])
    batch = total > 1 or len(ids) > 1
    if batch and (not ended or len(ids) < total or not all(ids) or done < total):
        yield None
        return
    name = _text(row["course_name"] or row["current_course"] or row["reported_name"])
    if not name and not ids[0]:
        yield None
        return
    for ident in ids:
        failed = any(_text(c["course_id"]) == ident and c.get("ok") is False for c in checks)
        complete = bool(ended and not row["partial"] and not failed and not _number(row["failed"])
                        and (not total or done >= total))
        if not (observed or ended):
            label = "有学习扣款" if row["billed"] else "开始学习"
        elif complete:
            label = "已完成"
        elif ended:
            label = "已完成所选范围" if row["partial"] else "进度待核实"
        else:
            label = {"failed": "任务失败", "cancelled": "已取消", "paused": "已暂停",
                     "pending": "排队中", "queued": "排队中", "running": "学习中"}.get(status, "进度待核实")
        detail = _progress(row, source) if (observed or ended) and not batch else ""
        yield (source, ident, "" if batch else name, complete, at, " · ".join(filter(None, (label, detail))))


def summarize(rows, lo, hi):
    entries = []
    missing = 0
    names = defaultdict(set)
    for row in rows:
        for entry in _entries(row, lo, hi):
            if entry is None:
                missing += 1
                continue
            entries.append(entry)
            source, ident, name = entry[:3]
            if name and ident:
                names[source, name].add(ident)
    chosen = {}
    titles = {}
    for source, ident, name, complete, at, progress in entries:
        matches = names[source, name]
        if not ident and len(matches) > 1:
            missing += 1
            continue
        ident = ident or next(iter(matches), "")
        key = (source, "id", ident) if ident else (source, "name", name)
        if name:
            titles[key] = name
        if key not in chosen or (complete, at) > chosen[key][:2]:
            chosen[key] = (complete, at, progress)
    courses = []
    for key, (complete, at, progress) in sorted(chosen.items(), key=lambda i: i[1][:2], reverse=True):
        courses.append(dict(platform=key[0], name=titles.get(key) or "课程 " + key[2],
                            completed=complete, progress=progress, date=at.astimezone(BEIJING).date()))
    return courses, missing


@router.get("/weekly")
def weekly_report(start: date, response: Response, current_user: dict = Depends(get_current_user)):
    uid = str(current_user.get("user_id") or "")
    if not uid:
        raise HTTPException(401, "Login required")
    now = datetime.now(BEIJING)
    if start.weekday() != 0 or start < date(2000, 1, 3) or start > now.date():
        raise HTTPException(422, "Expected a non-future Monday")
    lo = datetime.combine(start, datetime.min.time(), BEIJING)
    hi = min(lo + timedelta(days=7), now)
    params = dict(uid=uid, lo=lo, hi=hi, kinds=list(COURSE_TASK_KINDS), notification=NOTIFICATION_KIND)
    with get_db_session() as conn, conn.cursor() as cur:
        cur.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
        cur.execute("SET LOCAL statement_timeout = '4s'")
        cur.execute(DEBITS, params)
        daily = {r["day"]: r for r in cur.fetchall()}
        cur.execute(ACTIVITY, params)
        courses, missing = summarize(cur.fetchall(), lo, hi)
    days = []
    for i in range(7):
        day = start + timedelta(days=i)
        row = daily.get(day)
        days.append(dict(date=day, count=row["n"] if row else 0, amount=str(row["amount"]) if row else "0"))
    response.headers["Cache-Control"] = "private, no-store"
    return dict(start=start, end=start + timedelta(days=6), days=days, courses=courses, unidentified=missing)

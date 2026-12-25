-- Run once inside the same transaction as the notification DDL, before enabling the new API.
-- Only seed an empty table. A later release must not mark new notifications read.
DO $history$
DECLARE
    n bigint;
    cutoff timestamptz := statement_timestamp();
BEGIN
    IF EXISTS (SELECT 1 FROM user_notifications) THEN
        RAISE EXCEPTION 'Notification history already initialized';
    END IF;
    WITH completed AS (
        SELECT user_id, btrim(task_id) AS task_id,
               CASE task_kind
                   WHEN 'chaoxing_learning' THEN 'CHAOXING'
                   WHEN 'icve_learning' THEN 'ICVE'
                   ELSE 'ZHIHUISHU'
               END AS source,
               left(btrim(coalesce(payload->>'course_id', '')),128) AS course_id,
               left(coalesce(
                   nullif(btrim(payload->>'course_name'),''),
                   nullif(btrim(payload#>>'{progress,current_course}'),''),
                   nullif(btrim(payload#>>'{progress,course_name}'),''),
                   nullif(btrim(payload->>'current_course'),''),
                   ''
               ),200) AS course_name,
               coalesce(updated_at, started_at, created_at) AS completed_at
        FROM course_task_store
        WHERE task_kind IN ('chaoxing_learning','icve_learning','course','ai-course')
          AND lower(btrim(status)) = 'completed'
          AND nullif(btrim(task_id),'') IS NOT NULL AND nullif(btrim(user_id),'') IS NOT NULL
    )
    INSERT INTO user_notifications
        (user_id,kind,source,task_id,course_id,course_name,title,body,completed_at,read_at,created_at)
    SELECT user_id,'course_task_completed',source,task_id,course_id,course_name,'刷课任务已完成',
           CASE WHEN course_name='' THEN '您的课程已全部学习完成，点击查看学习详情。'
                ELSE '您的《'||course_name||'》已全部学习完成，点击查看学习详情。' END,
           completed_at,cutoff,coalesce(completed_at,cutoff)
    FROM completed
    ORDER BY completed_at,task_id
    ON CONFLICT (user_id,kind,source,task_id) DO NOTHING;
    GET DIAGNOSTICS n = ROW_COUNT;
    IF EXISTS (SELECT 1 FROM user_notifications WHERE read_at IS NULL) THEN
        RAISE EXCEPTION 'Unexpected unread history';
    END IF;
    RAISE NOTICE 'Historical read rows = %, snapshot = %', n, cutoff;
END
$history$;

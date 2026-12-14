package asia.iceleo.study.ui

import asia.iceleo.study.data.DashboardTask

val DashboardTask.progressFraction: Float?
    get() {
        val value = progress?.substringBefore(" · ")?.removePrefix("课程 ") ?: return null
        if (value.endsWith('%')) {
            val percent = value.dropLast(1).toFloatOrNull()?.takeIf { it in 0f..100f } ?: return null
            return percent / 100f
        }
        if ('/' !in value) return null
        val completed = value.substringBefore('/').toIntOrNull() ?: return null
        val total = value.substringAfter('/').toIntOrNull() ?: return null
        if (total <= 0 || completed !in 0..total) return null
        return completed.toFloat() / total
    }

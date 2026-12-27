package asia.iceleo.study.data

import java.math.BigDecimal
import org.json.JSONObject

data class CourseEstimate(
    val cost: BigDecimal,
    val units: Int,
    val assumedUnfinished: Boolean,
)

internal data class ChapterRate(val maxJobs: Int?, val price: BigDecimal)

class CoursePricing internal constructor(
    val platform: LearningPlatform,
    private val rates: List<ChapterRate>,
) {
    /** Apply inclusive chapter boundaries before filtering completed items, just as the worker does. */
    fun estimate(
        lessons: CourseContent.Lessons,
        range: CourseTaskRange,
        icveType: String? = null,
    ): CourseEstimate? {
        if (lessons.entries.isEmpty() || !lessons.allowsRange(range)) return null
        val entries = lessons.entries
        val start = range.startChapterId?.let { id -> entries.indexOfFirst { it.taskChapterId == id } } ?: 0
        val end = range.endChapterId?.let { id -> entries.indexOfLast { it.taskChapterId == id } } ?: entries.lastIndex
        if (start < 0 || end < start) return null

        var cost = BigDecimal.ZERO
        var units = 0
        var assumedUnfinished = false
        val seen = mutableSetOf<String>()
        for (entry in entries.subList(start, end + 1)) {
            if (entry.finished == true || entry.progress == 100) continue
            val jobs = when (platform) {
                LearningPlatform.CHAOXING -> entry.jobCount ?: return null
                LearningPlatform.ZHIHUISHU -> {
                    // A chapter heading without video details is not a billable video.
                    if (entry.section == null) return null
                    1
                }
                LearningPlatform.ICVE -> {
                    val type = entry.format?.lowercase()
                    if (type in setOf("作业", "exam", "homework")) continue
                    if (icveType != "RESOURCE" && type in setOf("测验", "考试", "讨论")) continue
                    if (icveType == "SPOC" && type in setOf("压缩包", "other", "其它")) continue
                    1
                }
            }
            if (jobs == 0) continue
            val id = if (platform == LearningPlatform.ZHIHUISHU) entry.videoId else entry.taskChapterId
            if (id != null && !seen.add(id)) continue
            if (entry.finished == null && entry.progress == null) assumedUnfinished = true
            cost += rates.first { it.maxJobs == null || jobs <= it.maxJobs }.price
            units++
        }
        return CourseEstimate(cost, units, assumedUnfinished)
    }
}

suspend fun StudyApi.coursePricing(token: String, platform: LearningPlatform): CoursePricing {
    val config = nativeRequest("/points/config", token = token) as? JSONObject ?: invalidPricing()
    return readCoursePricing(config, platform)
}

internal fun readCoursePricing(config: JSONObject, platform: LearningPlatform): CoursePricing {
    if (platform == LearningPlatform.ICVE) {
        val price = readAmount(config.opt("icve_chapter_price"))
        if (price.signum() < 0) invalidPricing()
        return CoursePricing(platform, listOf(ChapterRate(null, price)))
    }

    // Ignore recharge packages in "tiers". Only the final chapter tier may be open-ended.
    val tiers = config.optJSONArray("price_tiers") ?: config.optJSONArray("chapter_prices") ?: invalidPricing()
    if (tiers.length() == 0) invalidPricing()
    var previous = 0
    val rates = List(tiers.length()) { index ->
        val tier = tiers.optJSONObject(index) ?: invalidPricing()
        if (!tier.has("max_jobs")) invalidPricing()
        if (tier.has("min_jobs") && tier.text("min_jobs")?.toIntOrNull() != previous + 1) invalidPricing()
        val limit = if (tier.isNull("max_jobs")) null else tier.text("max_jobs")?.toIntOrNull() ?: invalidPricing()
        if ((limit == null) != (index == tiers.length() - 1)) invalidPricing()
        if (limit != null) {
            if (limit <= previous) invalidPricing()
            previous = limit
        }
        val price = readAmount(tier.opt("price"))
        if (price.signum() <= 0) invalidPricing()
        ChapterRate(limit, price)
    }
    return CoursePricing(platform, rates)
}

private fun invalidPricing(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)

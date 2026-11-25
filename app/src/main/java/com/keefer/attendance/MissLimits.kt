package com.keefer.attendance

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.keefer.attendance.data.AttendanceDao
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.Component
import com.keefer.attendance.data.EventKind
import com.keefer.attendance.data.MissLimit
import com.keefer.attendance.data.Occurrence

private val TYPE_ORDER = listOf(Component.LECTURE, Component.LABORATORY, Component.TUTORIAL, Component.OTHER)

private fun typeName(c: Component) = when (c) {
    Component.LECTURE -> "Lecture"
    Component.LABORATORY -> "Lab"
    Component.TUTORIAL -> "Tutorial"
    Component.OTHER -> "Other"
}

/** The class types a limit covers. */
fun MissLimit.types(): Set<Component> =
    components.split(",").mapNotNull { runCatching { Component.valueOf(it) }.getOrNull() }.toSet()

/** "Lecture + Tutorial" */
fun MissLimit.label(): String = TYPE_ORDER.filter { it in types() }.joinToString(" + ") { typeName(it) }

fun encodeTypes(s: Set<Component>): String = TYPE_ORDER.filter { it in s }.joinToString(",") { it.name }

/** How much of one limit is used. Only regular classes count (not midterms, quizzes or extra labs); caught-up misses still count. */
class LimitUse(val limit: MissLimit, val used: Int) {
    val left get() = limit.maxMisses - used
    val warning: String? get() = when {
        left < 0 -> "over the limit"
        left == 0 -> "limit reached"
        left == 1 -> "1 miss left"
        else -> null
    }
}

/** `occ` = one course's occurrences, `limits` = that course's limits. */
fun limitUsage(limits: List<MissLimit>, occ: List<Occurrence>): List<LimitUse> = limits.map { l ->
    val t = l.types()
    LimitUse(l, occ.count {
        it.status == AttendanceStatus.MISSED && it.kind == EventKind.CLASS && it.component in t && it.title != "TEST CLASS"
    })
}

/** One line per limit on a Stats card; amber at 1 miss left, red at the limit. */
@Composable
fun LimitLines(uses: List<LimitUse>) {
    if (uses.isEmpty()) return
    Column {
        uses.forEach { u ->
            val color = when {
                u.left <= 0 -> Color(0xFFFF453A)
                u.left == 1 -> Color(0xFFFF9F0A)
                else -> MaterialTheme.colorScheme.onSurface
            }
            Text(
                "Miss limit · ${u.limit.label()}: ${u.used} of ${u.limit.maxMisses} used" + (u.warning?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = color
            )
        }
    }
}

/** Lines for the morning summary: only limits that are at 1 left, reached, or over. */
suspend fun limitWarnings(dao: AttendanceDao): List<String> {
    val limits = dao.missLimitsNow()
    if (limits.isEmpty()) return emptyList()
    val missed = dao.missedClassesNow()
    return dao.coursesNow().flatMap { c ->
        limitUsage(limits.filter { it.courseId == c.id }, missed.filter { it.courseId == c.id })
            .mapNotNull { u -> u.warning?.let { "${c.code} ${u.limit.label()}: ${u.used}/${u.limit.maxMisses} misses, $it" } }
    }
}

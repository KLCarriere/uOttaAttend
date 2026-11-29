package com.keefer.attendance.data

import androidx.room.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

// ---------- Enums ----------

enum class Component { LECTURE, LABORATORY, TUTORIAL, OTHER }

/** Kind of one-off event (meetingId == null on the occurrence). */
enum class EventKind { CLASS, MIDTERM, QUIZ, EXTRA_LAB, OTHER }

enum class AttendanceStatus {
    UPCOMING,     // hasn't happened yet
    UNCONFIRMED,  // class ended, you haven't answered yet
    ATTENDED,     // answered Yes -> block fades
    MISSED,       // answered No  -> red outline, shows in missed list
    REVIEW,       // attended, but need to review it -> amber outline, shows in the catch-up list, scores 50%
    CANCELLED     // cancelled / day off -> no notification, not counted
}

// ---------- Tables ----------

/** One semester, e.g. "Fall 2026". Everything below hangs off a term. */
@Entity(tableName = "terms")
data class Term(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,              // "Fall 2026"
    val startDate: LocalDate,      // 2026-09-09
    val endDate: LocalDate         // 2026-12-09
)

/** e.g. ELG 3136 - Electronics II */
@Entity(
    tableName = "courses",
    foreignKeys = [ForeignKey(Term::class, ["id"], ["termId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("termId")]
)
data class Course(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val termId: Long,
    val code: String,              // "ELG 3136"
    val title: String,             // "Electronics II"
    val colorArgb: Int             // block color on the calendar
)

/**
 * A weekly recurring rule, one per row of the PDF's "Days & Times"
 * (so ELG 3136 lecture Mo + Th = two meetings).
 * Occurrences are generated from these.
 */
@Entity(
    tableName = "meetings",
    foreignKeys = [ForeignKey(Course::class, ["id"], ["courseId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("courseId")]
)
data class Meeting(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val courseId: Long,
    val component: Component,
    val section: String,           // "A00", "A01", ...
    val dayOfWeek: DayOfWeek,
    val startTime: LocalTime,      // 14:30
    val endTime: LocalTime,        // 15:50
    val room: String,              // "FSS 1030"
    val instructor: String,
    val startDate: LocalDate,      // PDF "Start/End Date" column
    val endDate: LocalDate
)

/**
 * ONE actual class on ONE actual date. This is what the calendar shows
 * and what the notification is about. meetingId == null -> one-off event.
 * Title/time/room are copied in so editing one occurrence never breaks the rest.
 */
@Entity(
    tableName = "occurrences",
    foreignKeys = [
        ForeignKey(Course::class, ["id"], ["courseId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(Meeting::class, ["id"], ["meetingId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("courseId"), Index("meetingId"), Index("date"), Index("status")]
)
data class Occurrence(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val courseId: Long,
    val meetingId: Long? = null,
    val kind: EventKind = EventKind.CLASS,
    val component: Component,
    val title: String,             // "ELG 3136 - A00 Lecture" or "MIDTERM"
    val date: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val room: String = "",
    val status: AttendanceStatus = AttendanceStatus.UPCOMING,
    val caughtUp: Boolean = false, // MISSED + caughtUp = done catching up
    val note: String = "",          // "watch recording", etc.
    @ColumnInfo(defaultValue = "0") val priority: Int = 0,   // 0 none, 1 low, 2 medium, 3 high
    @ColumnInfo(defaultValue = "0") val ignored: Boolean = false   // hidden from the main Confirm list
)

/** Reading week / holidays. Occurrences inside the range become CANCELLED. */
@Entity(
    tableName = "off_periods",
    foreignKeys = [ForeignKey(Term::class, ["id"], ["termId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("termId")]
)
data class OffPeriod(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val termId: Long,
    val label: String,             // "Reading week"
    val startDate: LocalDate,
    val endDate: LocalDate,
    /** Which classes THIS range cancelled: "id:PREVIOUS_STATUS:caughtUp,..." ("-" = none, "" = older entry). */
    @ColumnInfo(defaultValue = "''") val cancelled: String = ""
)

/**
 * A miss limit for one course. `components` is a comma list ("LECTURE,TUTORIAL") of the class types that share
 * this limit, so types can have their own limit or be combined under one.
 */
@Entity(
    tableName = "miss_limits",
    foreignKeys = [ForeignKey(Course::class, ["id"], ["courseId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("courseId")]
)
data class MissLimit(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val courseId: Long,
    val components: String,
    val maxMisses: Int
)

// ---------- Type converters (Room can't store java.time directly) ----------

class Converters {
    @TypeConverter fun fromDate(v: LocalDate?): String? = v?.toString()
    @TypeConverter fun toDate(v: String?): LocalDate? = v?.let(LocalDate::parse)
    @TypeConverter fun fromTime(v: LocalTime?): String? = v?.toString()
    @TypeConverter fun toTime(v: String?): LocalTime? = v?.let(LocalTime::parse)
    @TypeConverter fun fromDow(v: DayOfWeek?): Int? = v?.value
    @TypeConverter fun toDow(v: Int?): DayOfWeek? = v?.let(DayOfWeek::of)
}
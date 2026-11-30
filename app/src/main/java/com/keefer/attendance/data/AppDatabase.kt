package com.keefer.attendance.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import com.keefer.attendance.HistoryDao

@Dao
interface AttendanceDao {

    // ---- inserts ----
    @Insert suspend fun insertTerm(t: Term): Long
    @Insert suspend fun insertCourse(c: Course): Long
    @Insert suspend fun insertMeeting(m: Meeting): Long
    @Insert suspend fun insertOccurrences(list: List<Occurrence>)
    @Insert suspend fun insertOffPeriod(o: OffPeriod): Long

    // ---- terms / courses ----
    @Query("SELECT * FROM terms ORDER BY startDate DESC")
    fun terms(): Flow<List<Term>>

    @Query("SELECT * FROM courses WHERE termId = :termId ORDER BY code")
    fun courses(termId: Long): Flow<List<Course>>

    @Query("SELECT * FROM courses")
    fun allCourses(): Flow<List<Course>>

    // ---- calendar (Day / Week / Month all use this with different ranges) ----
    @Query("""SELECT * FROM occurrences
              WHERE date BETWEEN :from AND :to
              ORDER BY date, startTime""")
    fun occurrencesBetween(from: LocalDate, to: LocalDate): Flow<List<Occurrence>>

    // ---- attendance actions ----
    @Query("UPDATE occurrences SET status = :status, caughtUp = 0, ignored = 0 WHERE id = :id")
    suspend fun setStatus(id: Long, status: AttendanceStatus)

    @Query("UPDATE occurrences SET caughtUp = :done WHERE id = :id")
    suspend fun setCaughtUp(id: Long, done: Boolean)

    @Query("UPDATE occurrences SET note = :note WHERE id = :id")
    suspend fun setNote(id: Long, note: String)

    @Query("SELECT * FROM occurrences WHERE id = :id")
    suspend fun occurrence(id: Long): Occurrence?

    @Query("UPDATE occurrences SET status = :status WHERE status = 'UNCONFIRMED' AND ignored = 0 AND courseId = :courseId")
    suspend fun markAllUnconfirmed(courseId: Long, status: AttendanceStatus)
    @Query("UPDATE occurrences SET priority = :p WHERE id = :id")
    suspend fun setPriority(id: Long, p: Int)

    @Query("SELECT * FROM occurrences WHERE status = 'UPCOMING' AND (date < :d OR (date = :d AND endTime <= :t))")
    suspend fun dueUpcoming(d: LocalDate, t: java.time.LocalTime): List<Occurrence>

    @Query("SELECT * FROM occurrences WHERE status = 'UPCOMING' ORDER BY date, endTime LIMIT 1")
    suspend fun nextUpcoming(): Occurrence?

    // ---- miss limits ----
    @Insert suspend fun insertMissLimit(l: MissLimit): Long

    @Query("SELECT * FROM miss_limits")
    fun missLimits(): Flow<List<MissLimit>>

    @Query("SELECT * FROM miss_limits")
    suspend fun missLimitsNow(): List<MissLimit>

    @Query("DELETE FROM miss_limits WHERE courseId = :courseId")
    suspend fun deleteLimitsFor(courseId: Long)

    @Query("SELECT * FROM courses")
    suspend fun coursesNow(): List<Course>

    @Query("SELECT * FROM occurrences WHERE status = 'MISSED' AND kind = 'CLASS' AND title != 'TEST CLASS'")
    suspend fun missedClassesNow(): List<Occurrence>

    @Query("SELECT * FROM courses LIMIT 1")
    suspend fun firstCourse(): Course?

    @Query("DELETE FROM occurrences WHERE title = 'TEST CLASS'")
    suspend fun deleteTestRows()

    @Query("SELECT COUNT(*) FROM occurrences WHERE status = 'UNCONFIRMED' AND ignored = 0")
    suspend fun unconfirmedCount(): Int

    @Query("SELECT COUNT(*) FROM occurrences WHERE status IN ('MISSED', 'REVIEW') AND caughtUp = 0")
    suspend fun missedCount(): Int

    @Query("SELECT * FROM off_periods ORDER BY startDate")
    fun offPeriods(): Flow<List<OffPeriod>>

    @Query("DELETE FROM off_periods WHERE id = :id")
    suspend fun deleteOffPeriod(id: Long)

    @Query("SELECT * FROM occurrences WHERE date BETWEEN :from AND :to AND courseId IN (SELECT id FROM courses WHERE termId = :termId)")
    suspend fun occurrencesInRange(termId: Long, from: LocalDate, to: LocalDate): List<Occurrence>

    @Query("UPDATE occurrences SET status = 'CANCELLED' WHERE id IN (:ids)")
    suspend fun cancelIds(ids: List<Long>)

    // ---- used when applying edits made on the website ----
    @Query("SELECT * FROM terms ORDER BY startDate DESC")
    suspend fun termsNow(): List<Term>

    @Query("UPDATE terms SET name = :name, startDate = :start, endDate = :end WHERE id = :id")
    suspend fun updateTerm(id: Long, name: String, start: LocalDate, end: LocalDate)

    @Query("SELECT * FROM meetings WHERE id = :id")
    suspend fun meeting(id: Long): Meeting?

    @Query("DELETE FROM meetings WHERE id = :id")
    suspend fun deleteMeeting(id: Long)

    @Query("SELECT * FROM off_periods")
    suspend fun offPeriodsNow(): List<OffPeriod>

    @Query("DELETE FROM terms WHERE id = :id")
    suspend fun deleteTerm(id: Long)

    @Query("""UPDATE occurrences SET status = 'UPCOMING'
          WHERE status = 'CANCELLED' AND date BETWEEN :from AND :to
          AND courseId IN (SELECT id FROM courses WHERE termId = :termId)""")
    suspend fun restoreRange(termId: Long, from: LocalDate, to: LocalDate)

    @Query("DELETE FROM courses WHERE id = :id")
    suspend fun deleteCourse(id: Long)

    @Query("UPDATE courses SET colorArgb = :color WHERE id = :id")
    suspend fun setCourseColor(id: Long, color: Int)

    @Query("UPDATE courses SET code = :code, title = :title WHERE id = :id")
    suspend fun updateCourse(id: Long, code: String, title: String)

    @Query("UPDATE occurrences SET title = :newCode || substr(title, length(:oldCode) + 1) WHERE courseId = :courseId AND substr(title, 1, length(:oldCode)) = :oldCode")
    suspend fun renameCourseInTitles(courseId: Long, oldCode: String, newCode: String)

    @Query("DELETE FROM occurrences WHERE id = :id")
    suspend fun deleteOccurrence(id: Long)

    @Update
    suspend fun update(o: Occurrence)

    @Query("UPDATE occurrences SET startTime = :s, endTime = :e, room = :room, title = :title WHERE meetingId = :meetingId AND date >= :from")
    suspend fun updateFuture(meetingId: Long, from: LocalDate, s: java.time.LocalTime, e: java.time.LocalTime, room: String, title: String)

    @Query("UPDATE meetings SET startTime = :s, endTime = :e, room = :room WHERE id = :id")
    suspend fun updateMeeting(id: Long, s: java.time.LocalTime, e: java.time.LocalTime, room: String)

    @Query("SELECT * FROM occurrences WHERE courseId IN (SELECT id FROM courses WHERE termId = :termId)")
    fun occurrencesForTerm(termId: Long): Flow<List<Occurrence>>

    // ---- lists ----
    @Query("SELECT * FROM occurrences WHERE status = 'UNCONFIRMED' AND ignored = 0 ORDER BY date, startTime")
    fun unconfirmed(): Flow<List<Occurrence>>

    @Query("SELECT MIN(startTime) FROM occurrences WHERE status != 'CANCELLED'")
    fun earliestStart(): Flow<String?>

    @Query("SELECT MAX(endTime) FROM occurrences WHERE status != 'CANCELLED'")
    fun latestEnd(): Flow<String?>

    @Query("""SELECT * FROM occurrences WHERE kind IN ('MIDTERM', 'QUIZ') AND status != 'CANCELLED' AND date >= :from
              ORDER BY date, startTime LIMIT 3""")
    fun nextExams(from: LocalDate): Flow<List<Occurrence>>

    @Query("SELECT * FROM occurrences WHERE status = 'UNCONFIRMED' AND ignored = 1 ORDER BY date, startTime")
    fun ignoredUnconfirmed(): Flow<List<Occurrence>>

    @Query("UPDATE occurrences SET ignored = :value WHERE id = :id")
    suspend fun setIgnored(id: Long, value: Boolean)

    @Query("""SELECT * FROM occurrences
              WHERE status IN ('MISSED', 'REVIEW') AND caughtUp = 0
              ORDER BY courseId, date, startTime""")
    fun missedToCatchUp(): Flow<List<Occurrence>>
}

@Database(
    entities = [Term::class, Course::class, Meeting::class, Occurrence::class, OffPeriod::class, MissLimit::class],
    version = 5,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AttendanceDao
    abstract fun historyDao(): HistoryDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext, AppDatabase::class.java, "attendance.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build().also { instance = it; com.keefer.attendance.AutoSync.watch(it, context) }
            }
    }
}

val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE occurrences ADD COLUMN priority INTEGER NOT NULL DEFAULT 0")
    }
}
val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE off_periods ADD COLUMN cancelled TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE occurrences ADD COLUMN ignored INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `miss_limits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `courseId` INTEGER NOT NULL, `components` TEXT NOT NULL, `maxMisses` INTEGER NOT NULL, FOREIGN KEY(`courseId`) REFERENCES `courses`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_miss_limits_courseId` ON `miss_limits` (`courseId`)")
    }
}
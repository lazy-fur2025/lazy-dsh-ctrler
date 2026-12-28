package io.github.lazy.dsh.core.timetable

import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Store only locally imported timetable data and schedule reminders. */
@Singleton
class TimetableSync @Inject constructor(
    private val store: TimetableStore,
    private val reminders: TimetableReminders,
) {
    /** The cache after [save]. */
    sealed interface Save {
        data class Ok(
            val term: String,
            val classes: Int,
            val courses: Int,
            val monday: LocalDate,
            val todayWeek: Int,
        ) : Save

        /** A timetable without `pkrq` dates: week 1 cannot be placed. */
        data object NoDates : Save
    }

    /** Replaces the cache, re-arms class reminders, and reports what the new list holds. */
    fun save(courses: List<Course>, term: String): Save {
        val monday = firstMondayOf(courses) ?: return Save.NoDates
        store.save(courses, term, monday.toString(), Instant.now().toString())
        reminders.resync()
        return Save.Ok(
            term = term,
            classes = courses.size,
            courses = courses.map { it.course }.distinct().size,
            monday = monday,
            todayWeek = store.term().weekOf(LocalDate.now()),
        )
    }
}

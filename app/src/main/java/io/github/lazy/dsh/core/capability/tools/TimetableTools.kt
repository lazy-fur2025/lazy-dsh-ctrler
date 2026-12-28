package io.github.lazy.dsh.core.capability.tools

import android.content.Context
import android.os.Environment
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.lazy.dsh.core.capability.CallContext
import io.github.lazy.dsh.core.capability.InvalidArgsException
import io.github.lazy.dsh.core.capability.PermissionMissingException
import io.github.lazy.dsh.core.capability.Tool
import io.github.lazy.dsh.core.capability.ToolResult
import io.github.lazy.dsh.core.capability.ToolSet
import io.github.lazy.dsh.core.capability.bool
import io.github.lazy.dsh.core.capability.int
import io.github.lazy.dsh.core.capability.reqStr
import io.github.lazy.dsh.core.capability.str
import io.github.lazy.dsh.core.model.Risk
import io.github.lazy.dsh.core.model.ToolGroup
import io.github.lazy.dsh.core.timetable.Course
import io.github.lazy.dsh.core.timetable.Ics
import io.github.lazy.dsh.core.timetable.Schedule
import io.github.lazy.dsh.core.timetable.Season
import io.github.lazy.dsh.core.timetable.TimetableParser
import io.github.lazy.dsh.core.timetable.TimetableReminders
import io.github.lazy.dsh.core.timetable.TimetableStore
import io.github.lazy.dsh.core.timetable.TimetableSync
import io.github.lazy.dsh.core.timetable.TimetableText
import io.github.lazy.dsh.core.timetable.termIdFor
import io.github.lazy.dsh.core.timetable.weekdayCn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Offline timetable import, reminders, queries and calendar export. */
@Singleton
class TimetableTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: TimetableStore,
    private val reminders: TimetableReminders,
    private val sync: TimetableSync,
) : ToolSet {

    private fun cached(): List<Course> = store.courses()

    private fun noCache() = ToolResult.error(
        "no_cache",
        "No local timetable yet. Use timetable_import with a JSON file chosen by the user.",
    )

    override val tools = listOf(
        object : Tool(
            "timetable_exams", ToolGroup.Timetable, Risk.read, false,
            "Read saved exam times, rooms and seats for the selected term from this phone.",
            {
                string("term", "Six-digit term code, e.g. 202601. Default current term")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val term = args.str("term")?.trim()?.takeIf { it.isNotEmpty() } ?: termIdFor(LocalDate.now())
                if (!term.matches(Regex("[0-9]{6}"))) throw InvalidArgsException("term must look like 202601")
                val snapshot = withContext(Dispatchers.IO) { store.exams() }
                if (snapshot.fetchedAt.isBlank() || snapshot.term != term) return ToolResult.error("no_exam_cache", "No saved exam list for term $term.")
                val text = if (snapshot.items.isEmpty()) "No exams published for this term."
                    else io.github.lazy.dsh.core.timetable.examsText(snapshot.items)
                return ToolResult.text("Exams: ${snapshot.term}; last synced ${snapshot.fetchedAt}.\n$text")
            }
        },

        object : Tool(
            "timetable_remind", ToolGroup.Timetable, Risk.write, false,
            "Turn class reminders on/off and set how early they are. Local alarms + system notifications: no model, no engine, nothing " +
                "spent per class. Default 15 min before the start; lead 0 rings when the class starts.",
            {
                bool("enabled", "On/off; omit to keep the current state")
                int("lead", "Minutes before the class starts: 0 = at the start, default 15")
                bool("test", "Post one now to test")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val st = store.state()
                val lead = (args.int("lead") ?: st.leadMinutes).coerceIn(0, 120)
                val enabled = args.bool("enabled") ?: (if (args.int("lead") != null) true else st.remind)
                if (enabled && cached().isEmpty()) return noCache()
                if (enabled && !TimetableReminders.notificationsAllowed(context)) {
                    throw PermissionMissingException("Notifications")
                }
                if (args.bool("test") == true) {
                    val posted = reminders.postNow()
                    return if (posted) ToolResult.text("已发一条示例提醒，看看通知栏有没有。没有就是通知被关了或渠道被静音了。")
                    else ToolResult.text("缓存里没有还没开始的课，发不出示例提醒。")
                }
                store.setReminder(enabled, lead)
                val next = reminders.resync()
                if (!enabled) return ToolResult.text("Class reminders are off; nothing will be posted.")
                if (next == null) return ToolResult.text(
                    "Reminders are on (${if (lead > 0) "$lead min before" else "at the start"}), but the cached timetable has no class ahead.",
                )
                val at = Instant.ofEpochMilli(next.alertAt).atZone(ZoneId.systemDefault())
                val start = Instant.ofEpochMilli(next.startsAt).atZone(ZoneId.systemDefault())
                val whenText = "${at.toLocalDate()} ${at.toLocalTime().toString().take(5)}"
                val startText = start.toLocalTime().toString().take(5)
                val room = next.course.room.takeIf { it.isNotEmpty() }?.let { "，$it" }.orEmpty()
                val exact = if (TimetableReminders.exactAllowed(context)) "" else
                    "（系统未允许「闹钟和提醒」，可能会晚几分钟：手机设置 → 应用 → DSH → 闹钟和提醒）"
                return ToolResult.text(
                    "提醒已开启：${if (lead > 0) "课前 $lead 分钟" else "上课时"}通知。下一次 $whenText → ${next.course.course}" +
                        "（$startText 开始$room）。$exact",
                )
            }
        },

        object : Tool(
            "timetable_import", ToolGroup.Timetable, Risk.write, false,
            "Import a timetable from a JSON file saved elsewhere (a PC export): the list endpoint's {total, rows:[…]} or this app's " +
                "courses.json.",
            {
                string("path", "File path, relative to /sdcard or absolute", required = true)
                string("term", "202601 = autumn of 2026-2027. Default: the term today falls in")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val wanted = args.reqStr("path")
                val term = args.str("term")?.trim()?.takeIf { it.isNotEmpty() } ?: termIdFor(LocalDate.now())
                if (!hasAllFilesAccess(context)) throw PermissionMissingException("All files access")
                val text = withContext(Dispatchers.IO) {
                    val f = if (wanted.startsWith("/")) File(wanted) else File(Environment.getExternalStorageDirectory(), wanted)
                    if (!f.isFile) throw InvalidArgsException("no file at ${f.path}")
                    f.readText()
                }
                val courses = runCatching { TimetableParser.parse(text) }
                    .getOrElse { runCatching { store.decodeCourses(text) }.getOrElse {
                        return ToolResult.error("not_timetable", "That file is neither the list endpoint's JSON nor courses.json.")
                    } }
                if (courses.isEmpty()) return ToolResult.error("empty", "That file holds no classes.")
                return stored(courses, term, "Imported")
            }
        },

        object : Tool(
            "timetable_today", ToolGroup.Timetable, Risk.read, false,
            "Today's classes with clock times. Pass date for another day.",
            {
                string("date", "YYYY-MM-DD; default today")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val courses = cached()
                if (courses.isEmpty()) return noCache()
                val date = args.str("date")?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: throw InvalidArgsException("date must be YYYY-MM-DD") }
                    ?: LocalDate.now()
                return ToolResult.text(TimetableText.day(courses, date, store.season(), store.term()))
            }
        },

        object : Tool(
            "timetable_week", ToolGroup.Timetable, Risk.read, false,
            "One week of the cached timetable, Monday to Sunday with clock times. Default: this week.",
            {
                int("week", "Week number, 1-based; default the current week")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val courses = cached()
                if (courses.isEmpty()) return noCache()
                val term = store.term()
                val week = args.int("week")?.takeIf { it > 0 } ?: term.weekOf(LocalDate.now())
                if (week <= 0) return ToolResult.error(
                    "no_week",
                    "Today is outside the cached term (it starts ${term.firstMonday}); pass week=1..20.",
                )
                return ToolResult.text(TimetableText.week(courses, week, store.season(), term))
            }
        },

        object : Tool(
            "timetable_next", ToolGroup.Timetable, Risk.read, false,
            "The upcoming classes from now, with the wait until the first.",
            {
                int("count", "How many classes to list, default 3")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val courses = cached()
                if (courses.isEmpty()) return noCache()
                val season = store.season()
                val now = LocalDateTime.now()
                val upcoming = courses.mapNotNull { c ->
                    runCatching {
                        LocalDateTime.of(LocalDate.parse(c.date), LocalTime.parse(Schedule.start(season, c.startPeriod)!!))
                    }.getOrNull()?.let { it to c }
                }.filter { it.first.isAfter(now) }.sortedBy { it.first }
                    .take((args.int("count") ?: 3).coerceIn(1, 20))

                if (upcoming.isEmpty()) return ToolResult.text("No classes left in the cached timetable after now.")
                val head = durationText(Duration.between(now, upcoming.first().first))
                return ToolResult.text(
                    buildString {
                        append("Next in $head. ${upcoming.size} upcoming:")
                        upcoming.forEach { (at, c) ->
                            append("\n  ").append(at.toLocalDate().toString().substring(5)).append(" ").append(weekdayCn(at.toLocalDate()))
                            val span = Schedule.span(season, c)
                            if (span != null) append(" ").append(span)
                            append("  第").append(c.slot).append("节  ").append(c.course)
                            if (c.teacher.isNotEmpty()) append(" / ").append(c.teacher)
                            if (c.room.isNotEmpty()) append(" / ").append(c.room)
                            if (c.note.isNotEmpty()) append(" · ").append(c.note)
                        }
                    },
                )
            }
        },

        object : Tool(
            "timetable_season", ToolGroup.Timetable, Risk.write, false,
            "Set the 作息 in force: winter 下午 14:00, summer 下午 14:30 (other blocks are the same). The school switches on its own " +
                "schedule; set it when the user says the times changed.",
            {
                string("season", "winter or summer", required = true, enum = listOf("winter", "summer"))
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val season = Season.of(args.str("season")) ?: throw InvalidArgsException("season must be winter or summer")
                store.setSeason(season)
                reminders.resync()
                val blocks = Schedule.table(season).entries.sortedBy { it.key }.chunked(2)
                    .joinToString("，") { pair -> "第${pair.first().key}-${pair.last().key}节 ${pair.first().value.first}-${pair.last().value.second}" }
                return ToolResult.text("作息已改为 ${season.id}（$blocks）。要用在日历里就再跑一次 timetable_export。")
            }
        },

        object : Tool(
            "timetable_export", ToolGroup.Timetable, Risk.write, false,
            "Write the cached timetable as an .ics file for the phone calendar (needs All files access).",
            {
                string("path", "Relative to /sdcard or absolute. Default Download/课表.ics")
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val courses = cached()
                if (courses.isEmpty()) return noCache()
                val season = store.season()
                val name = "课表 ${store.state().term}".trim()
                val (ics, skipped) = Ics.build(courses, season, name)
                val events = courses.size - skipped

                val wanted = args.str("path")?.trim()?.takeIf { it.isNotEmpty() } ?: "Download/课表.ics"
                val target = withContext(Dispatchers.IO) {
                    if (!hasAllFilesAccess(context)) throw PermissionMissingException("All files access")
                    val f = (if (wanted.startsWith("/")) File(wanted) else File(Environment.getExternalStorageDirectory(), wanted))
                    f.parentFile?.mkdirs()
                    f.writeText(ics)
                    f
                }
                return ToolResult.text(
                    "Wrote $events events (${season.id} 作息${if (skipped > 0) ", $skipped without a clock time skipped" else ""}) to ${target.path}. " +
                        "Importing it in the phone calendar gives a reminder per class; re-import after changing the timetable.",
                )
            }
        },
    )

    /** Update the local cache after a successful import. */
    private fun stored(courses: List<Course>, term: String, verb: String): ToolResult {
        val saved = when (val result = sync.save(courses, term)) {
            is TimetableSync.Save.NoDates -> return ToolResult.error(
                "no_dates",
                "The timetable has no usable dates (pkrq), so week 1 cannot be placed.",
            )
            is TimetableSync.Save.Ok -> result
        }
        val dates = courses.map { it.date }.filter { it.isNotEmpty() }.sorted()
        return ToolResult.text(
            "$verb term $term: ${saved.classes} classes, ${saved.courses} courses, ${dates.firstOrNull()} → ${dates.lastOrNull()}. " +
                "Week 1 started ${saved.monday}" + (if (saved.todayWeek > 0) "; today ${LocalDate.now()} is week ${saved.todayWeek}" else "") +
                ". 作息: ${store.season().id}. Ask timetable_today or timetable_week for the details.",
        )
    }

    private fun durationText(d: Duration): String {
        val mins = d.toMinutes().coerceAtLeast(0)
        return when {
            mins < 60 -> "$mins min"
            mins < 60 * 24 -> "${mins / 60} h ${mins % 60} min"
            else -> "${mins / (60 * 24)} d ${(mins % (60 * 24)) / 60} h"
        }
    }
}

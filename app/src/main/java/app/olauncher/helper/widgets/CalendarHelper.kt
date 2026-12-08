package app.olauncher.helper.widgets

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import app.olauncher.data.Constants
import app.olauncher.helper.openCalendar
import java.util.Calendar
import java.util.TimeZone

data class CalendarEvent(
    val eventId: Long,
    val title: String,
    val begin: Long, // local wall-clock millis; all-day events are shifted from UTC midnight
    val end: Long,
    val allDay: Boolean,
    val instanceBegin: Long, // raw values for opening the event in the calendar app
    val instanceEnd: Long,
)

object CalendarHelper {

    fun hasCalendarPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Upcoming and ongoing events from now until the end of tomorrow, soonest first. */
    fun getUpcomingEvents(context: Context, maxEvents: Int = 3): List<CalendarEvent> {
        if (!hasCalendarPermission(context)) return emptyList()

        val now = System.currentTimeMillis()
        val endOfTomorrow = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 2)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        // Start a day back so all-day events, which are stored in UTC, are not missed
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 24 * 60 * 60 * 1000L)
            ContentUris.appendId(it, endOfTomorrow + 24 * 60 * 60 * 1000L)
        }.build()

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
        )
        val selection = "${CalendarContract.Instances.VISIBLE} = 1 AND " +
                "${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED}"

        val events = mutableListOf<CalendarEvent>()
        try {
            context.contentResolver.query(uri, projection, selection, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { cursor ->
                while (cursor.moveToNext()) {
                    val allDay = cursor.getInt(4) == 1
                    val rawBegin = cursor.getLong(2)
                    val rawEnd = cursor.getLong(3)
                    val begin = if (allDay) utcMidnightToLocal(rawBegin) else rawBegin
                    val end = if (allDay) utcMidnightToLocal(rawEnd) else rawEnd
                    if (end <= now || begin >= endOfTomorrow) continue
                    events += CalendarEvent(
                        eventId = cursor.getLong(0),
                        title = cursor.getString(1)?.trim().orEmpty(),
                        begin = begin,
                        end = end,
                        allDay = allDay,
                        instanceBegin = rawBegin,
                        instanceEnd = rawEnd,
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        // All-day events first within a day, then by start time
        return events
            .sortedWith(compareBy<CalendarEvent>({ dayIndex(it.begin.coerceAtLeast(now)) }, { !it.allDay }, { it.begin }))
            .take(maxEvents)
    }

    /** 0 for today, 1 for tomorrow, and so on. */
    fun dayIndex(millis: Long): Int {
        val today = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return Math.floorDiv(millis - today, 24 * 60 * 60 * 1000L).toInt()
    }

    private fun utcMidnightToLocal(utcMillis: Long): Long {
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMillis }
        return Calendar.getInstance().apply {
            clear()
            set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH))
        }.timeInMillis
    }

    fun openGoogleCalendar(context: Context) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(Constants.GOOGLE_CALENDAR_PACKAGE)
        if (launchIntent != null) {
            try {
                context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        openCalendar(context)
    }

    fun openEvent(context: Context, event: CalendarEvent) {
        val intent = Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.eventId))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.instanceBegin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.instanceEnd)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Prefer Google Calendar, then any calendar app, then just open the calendar
        try {
            context.startActivity(Intent(intent).setPackage(Constants.GOOGLE_CALENDAR_PACKAGE))
        } catch (e: Exception) {
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                openGoogleCalendar(context)
            }
        }
    }
}

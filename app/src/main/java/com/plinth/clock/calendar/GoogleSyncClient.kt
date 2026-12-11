package com.plinth.clock.calendar

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.plinth.clock.prefs.PlinthPrefs
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Direct non-GMS sync client against Google Calendar API v3, Google People API v1 (contact birthdays),
 * and Google Tasks API v1 using OAuth2 Bearer tokens from GoogleAuthManager.
 */
class GoogleSyncClient(context: Context) {

    private val appContext = context.applicationContext
    private val authManager = GoogleAuthManager(appContext)
    private val repository = CalendarRepository(appContext)
    private val syncExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun syncNowAsync(onComplete: ((CalendarSyncResult) -> Unit)? = null) {
        syncExecutor.execute {
            val result = syncNowBlocking()
            mainHandler.post { onComplete?.invoke(result) }
        }
    }

    fun syncNowBlocking(): CalendarSyncResult {
        if (!authManager.isSignedIn()) {
            return CalendarSyncResult(
                success = false,
                itemCount = 0,
                calendarCount = 0,
                errorMessage = "Google account not connected"
            )
        }

        val tokenRes = authManager.getValidAccessTokenSync()
        if (tokenRes.isFailure) {
            val msg = tokenRes.exceptionOrNull()?.message ?: "Authentication error"
            return CalendarSyncResult(
                success = false,
                itemCount = 0,
                calendarCount = 0,
                errorMessage = msg
            )
        }

        return try {
            val tz = TimeZone.getDefault()
            val nowCal = Calendar.getInstance(tz)
            val prevMonthCal = (nowCal.clone() as Calendar).apply {
                add(Calendar.MONTH, -1)
                set(Calendar.DAY_OF_MONTH, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val futureCal = (nowCal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, 95)
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
            }
            val rangeStartKey = CalendarDateHelper.toDateKey(prevMonthCal)
            val rangeEndKey = CalendarDateHelper.toDateKey(futureCal)
            val timeMinUtc = CalendarDateHelper.formatRfc3339Utc(prevMonthCal.timeInMillis)
            val timeMaxUtc = CalendarDateHelper.formatRfc3339Utc(futureCal.timeInMillis)

            val calendars = fetchCalendarList()
            val hiddenIds = PlinthPrefs.getHiddenCalendarIds(appContext)
            val mergedItems = ArrayList<CalendarAgendaItem>()
            val existingBirthdayKeys = HashSet<String>()
            val warnings = ArrayList<String>()

            for (calSource in calendars) {
                if (hiddenIds.contains(calSource.id)) continue
                try {
                    val calEvents = fetchCalendarEvents(calSource, timeMinUtc, timeMaxUtc, tz)
                    for (ev in calEvents) {
                        mergedItems.add(ev)
                        if (ev.type == CalendarAgendaItemType.BIRTHDAY && ev.dedupKey.isNotEmpty()) {
                            existingBirthdayKeys.add(ev.dedupKey)
                        }
                    }
                } catch (e: Exception) {
                    warnings.add("${calSource.summary}: ${e.message}")
                }
            }

            if (PlinthPrefs.isSyncBirthdaysEnabled(appContext)) {
                try {
                    val contactBirthdays = fetchContactBirthdays(
                        rangeStartKey = rangeStartKey,
                        rangeEndKey = rangeEndKey,
                        existingBirthdayKeys = existingBirthdayKeys,
                        timeZone = tz
                    )
                    mergedItems.addAll(contactBirthdays)
                } catch (e: Exception) {
                    warnings.add("Contacts birthdays: ${e.message}")
                }
            }

            if (PlinthPrefs.isSyncTasksEnabled(appContext)) {
                try {
                    val tasks = fetchGoogleTasks(tz)
                    mergedItems.addAll(tasks)
                } catch (e: Exception) {
                    warnings.add("Tasks: ${e.message}")
                }
            }

            val sortedItems = mergedItems.sortedWith(
                compareBy<CalendarAgendaItem> { if (it.isUndatedTask) Int.MAX_VALUE else it.startDateKey }
                    .thenBy { if (it.allDay) 0 else 1 }
                    .thenBy { it.startMillis }
                    .thenBy { it.title.lowercase(Locale.US) }
            )

            val warningText = if (warnings.isEmpty()) null else warnings.joinToString("; ")
            val snapshot = CalendarCacheSnapshot(
                calendars = calendars,
                items = sortedItems,
                lastSyncMillis = System.currentTimeMillis(),
                lastSyncStatus = warningText ?: "OK"
            )
            repository.saveSnapshot(snapshot)
            appContext.sendBroadcast(Intent(ACTION_CALENDAR_UPDATED).setPackage(appContext.packageName))

            CalendarSyncResult(
                success = true,
                itemCount = sortedItems.size,
                calendarCount = calendars.size,
                warningMessage = warningText
            )
        } catch (e: Exception) {
            CalendarSyncResult(
                success = false,
                itemCount = 0,
                calendarCount = 0,
                errorMessage = e.message ?: "Sync failed"
            )
        }
    }

    private fun fetchCalendarList(): List<CalendarSourceInfo> {
        val list = ArrayList<CalendarSourceInfo>()
        var pageToken: String? = null
        do {
            val url = StringBuilder("$CALENDAR_API_BASE/users/me/calendarList?minAccessRole=reader&maxResults=250")
            if (!pageToken.isNullOrBlank()) {
                url.append("&pageToken=").append(enc(pageToken))
            }
            val json = getJsonAuthorized(url.toString())
            val items = json.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    val summary = obj.optString("summaryOverride", "")
                        .ifBlank { obj.optString("summary", id) }
                    val bgColor = obj.optString("backgroundColor", "#80CBC4")
                    val primary = obj.optBoolean("primary", false)
                    list.add(
                        CalendarSourceInfo(
                            id = id,
                            summary = summary,
                            colorHex = bgColor,
                            isPrimary = primary
                        )
                    )
                }
            }
            pageToken = json.optString("nextPageToken", "").ifBlank { null }
        } while (pageToken != null)
        return list
    }

    private fun fetchCalendarEvents(
        calSource: CalendarSourceInfo,
        timeMinUtc: String,
        timeMaxUtc: String,
        timeZone: TimeZone
    ): List<CalendarAgendaItem> {
        val results = ArrayList<CalendarAgendaItem>()
        var pageToken: String? = null
        val encodedId = enc(calSource.id)
        val isVirtualBirthdaysCal = calSource.id.contains("#contacts@group.v.calendar.google.com")

        do {
            val url = StringBuilder("$CALENDAR_API_BASE/calendars/$encodedId/events")
                .append("?singleEvents=true&orderBy=startTime&maxResults=250")
                .append("&timeMin=").append(enc(timeMinUtc))
                .append("&timeMax=").append(enc(timeMaxUtc))
            if (!pageToken.isNullOrBlank()) {
                url.append("&pageToken=").append(enc(pageToken))
            }

            val json = getJsonAuthorized(url.toString())
            val items = json.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    if (obj.optString("status", "") == "cancelled") continue

                    val eventId = obj.optString("id", "")
                    val title = obj.optString("summary", "").ifBlank { "(No title)" }
                    val eventType = obj.optString("eventType", "default")
                    val isBirthday = isVirtualBirthdaysCal || eventType == "birthday"
                    val location = obj.optString("location", "")
                    val description = obj.optString("description", "")

                    val startObj = obj.optJSONObject("start") ?: continue
                    val endObj = obj.optJSONObject("end") ?: startObj

                    val startDateStr = startObj.optString("date", "").ifBlank { null }
                    val startDateTimeStr = startObj.optString("dateTime", "").ifBlank { null }

                    val allDay: Boolean
                    val startMillis: Long
                    val endMillis: Long
                    val startDateKey: Int
                    val endDateKeyInclusive: Int

                    if (startDateStr != null) {
                        allDay = true
                        startDateKey = CalendarDateHelper.parseYyyyMmDdToDateKey(startDateStr) ?: continue
                        val endDateStr = endObj.optString("date", "").ifBlank { null }
                        val parsedEnd = CalendarDateHelper.parseYyyyMmDdToDateKey(endDateStr)
                        // Google Calendar all-day end.date is exclusive; subtract 1 day for inclusive key.
                        endDateKeyInclusive = if (parsedEnd != null && parsedEnd > startDateKey) {
                            CalendarDateHelper.addDaysToDateKey(parsedEnd, -1, timeZone)
                        } else {
                            startDateKey
                        }
                        startMillis = CalendarDateHelper.dateKeyToStartMillis(startDateKey, timeZone)
                        endMillis = CalendarDateHelper.dateKeyToStartMillis(
                            CalendarDateHelper.addDaysToDateKey(endDateKeyInclusive, 1, timeZone),
                            timeZone
                        ) - 1L
                    } else if (startDateTimeStr != null) {
                        allDay = false
                        startMillis = CalendarDateHelper.parseRfc3339ToMillis(startDateTimeStr) ?: continue
                        val endDateTimeStr = endObj.optString("dateTime", "").ifBlank { null }
                        endMillis = CalendarDateHelper.parseRfc3339ToMillis(endDateTimeStr) ?: startMillis

                        val sCal = Calendar.getInstance(timeZone).apply { timeInMillis = startMillis }
                        startDateKey = CalendarDateHelper.toDateKey(sCal)

                        val eCal = Calendar.getInstance(timeZone).apply {
                            timeInMillis = maxOf(startMillis, endMillis - 1L)
                        }
                        endDateKeyInclusive = CalendarDateHelper.toDateKey(eCal)
                    } else {
                        continue
                    }

                    val dedupKey = if (isBirthday) {
                        val month = (startDateKey / 100) % 100
                        val day = startDateKey % 100
                        CalendarDateHelper.normalizeBirthdayKey(title, month, day)
                    } else {
                        ""
                    }

                    results.add(
                        CalendarAgendaItem(
                            id = "gcal:${calSource.id}:$eventId:$startDateKey",
                            type = if (isBirthday) CalendarAgendaItemType.BIRTHDAY else CalendarAgendaItemType.EVENT,
                            title = title,
                            sourceLabel = if (isBirthday) "Birthday" else calSource.summary,
                            startMillis = startMillis,
                            endMillis = endMillis,
                            allDay = allDay,
                            startDateKey = startDateKey,
                            endDateKeyInclusive = endDateKeyInclusive,
                            colorHex = if (isBirthday) "#FFD54F" else calSource.colorHex,
                            location = location,
                            notes = description,
                            dedupKey = dedupKey
                        )
                    )
                }
            }
            pageToken = json.optString("nextPageToken", "").ifBlank { null }
        } while (pageToken != null)

        return results
    }

    private fun fetchContactBirthdays(
        rangeStartKey: Int,
        rangeEndKey: Int,
        existingBirthdayKeys: Set<String>,
        timeZone: TimeZone
    ): List<CalendarAgendaItem> {
        val results = ArrayList<CalendarAgendaItem>()
        val seenLocal = HashSet<String>(existingBirthdayKeys)
        var pageToken: String? = null

        do {
            val url = StringBuilder("$PEOPLE_API_BASE/people/me/connections?personFields=names,birthdays&pageSize=1000")
            if (!pageToken.isNullOrBlank()) {
                url.append("&pageToken=").append(enc(pageToken))
            }
            val json = getJsonAuthorized(url.toString())
            val connections = json.optJSONArray("connections")
            if (connections != null) {
                for (i in 0 until connections.length()) {
                    val person = connections.optJSONObject(i) ?: continue
                    val resourceName = person.optString("resourceName", "contact_$i")
                    val names = person.optJSONArray("names")
                    val displayName = names?.optJSONObject(0)?.optString("displayName", "")?.trim().orEmpty()
                    if (displayName.isEmpty()) continue

                    val birthdays = person.optJSONArray("birthdays") ?: continue
                    for (b in 0 until birthdays.length()) {
                        val bObj = birthdays.optJSONObject(b) ?: continue
                        val dateObj = bObj.optJSONObject("date") ?: continue
                        val month = dateObj.optInt("month", 0)
                        val day = dateObj.optInt("day", 0)
                        val birthYear = dateObj.optInt("year", 0)
                        if (month !in 1..12 || day !in 1..31) continue

                        val dedupKey = CalendarDateHelper.normalizeBirthdayKey(displayName, month, day)
                        if (!seenLocal.add(dedupKey)) {
                            // Already present from Google Calendar's virtual contacts calendar.
                            continue
                        }

                        val occurrences = CalendarDateHelper.projectBirthdayDateKeys(
                            monthOneBased = month,
                            dayOfMonth = day,
                            rangeStartDateKey = rangeStartKey,
                            rangeEndDateKey = rangeEndKey
                        )
                        for ((dateKey, occYear) in occurrences) {
                            val title = if (birthYear in 1900..occYear) {
                                val age = occYear - birthYear
                                if (age > 0) "$displayName's Birthday ($age)" else "$displayName's Birthday"
                            } else {
                                "$displayName's Birthday"
                            }
                            val startMillis = CalendarDateHelper.dateKeyToStartMillis(dateKey, timeZone)
                            val endMillis = CalendarDateHelper.dateKeyToStartMillis(
                                CalendarDateHelper.addDaysToDateKey(dateKey, 1, timeZone),
                                timeZone
                            ) - 1L
                            results.add(
                                CalendarAgendaItem(
                                    id = "bday:$resourceName:$dateKey",
                                    type = CalendarAgendaItemType.BIRTHDAY,
                                    title = title,
                                    sourceLabel = "Contacts Birthday",
                                    startMillis = startMillis,
                                    endMillis = endMillis,
                                    allDay = true,
                                    startDateKey = dateKey,
                                    endDateKeyInclusive = dateKey,
                                    colorHex = "#FFD54F",
                                    dedupKey = dedupKey
                                )
                            )
                        }
                        break
                    }
                }
            }
            pageToken = json.optString("nextPageToken", "").ifBlank { null }
        } while (pageToken != null)

        return results
    }

    private fun fetchGoogleTasks(timeZone: TimeZone): List<CalendarAgendaItem> {
        val results = ArrayList<CalendarAgendaItem>()
        var listPageToken: String? = null
        val taskLists = ArrayList<Pair<String, String>>()

        do {
            val url = StringBuilder("$TASKS_API_BASE/users/@me/lists?maxResults=100")
            if (!listPageToken.isNullOrBlank()) {
                url.append("&pageToken=").append(enc(listPageToken))
            }
            val json = getJsonAuthorized(url.toString())
            val items = json.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "")
                    val title = obj.optString("title", "Tasks")
                    if (id.isNotBlank()) taskLists.add(id to title)
                }
            }
            listPageToken = json.optString("nextPageToken", "").ifBlank { null }
        } while (listPageToken != null)

        for ((listId, listTitle) in taskLists) {
            var taskPageToken: String? = null
            do {
                val url = StringBuilder("$TASKS_API_BASE/lists/${enc(listId)}/tasks")
                    .append("?showCompleted=false&showHidden=false&showDeleted=false&maxResults=100")
                if (!taskPageToken.isNullOrBlank()) {
                    url.append("&pageToken=").append(enc(taskPageToken))
                }
                val json = getJsonAuthorized(url.toString())
                val items = json.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val obj = items.optJSONObject(i) ?: continue
                        if (obj.optString("status", "") == "completed") continue
                        val taskId = obj.optString("id", "")
                        val title = obj.optString("title", "").trim()
                        if (title.isEmpty()) continue
                        val notes = obj.optString("notes", "")
                        val dueRaw = obj.optString("due", "").ifBlank { null }
                        // Google Tasks stores due dates as YYYY-MM-DDT00:00:00.000Z calendar date.
                        val dateKey = CalendarDateHelper.parseYyyyMmDdToDateKey(dueRaw) ?: 0
                        val startMillis = if (dateKey > 0) {
                            CalendarDateHelper.dateKeyToStartMillis(dateKey, timeZone)
                        } else {
                            Long.MAX_VALUE
                        }
                        val endMillis = if (dateKey > 0) {
                            CalendarDateHelper.dateKeyToStartMillis(
                                CalendarDateHelper.addDaysToDateKey(dateKey, 1, timeZone),
                                timeZone
                            ) - 1L
                        } else {
                            Long.MAX_VALUE
                        }

                        results.add(
                            CalendarAgendaItem(
                                id = "task:$listId:$taskId",
                                type = CalendarAgendaItemType.TASK,
                                title = title,
                                sourceLabel = listTitle,
                                startMillis = startMillis,
                                endMillis = endMillis,
                                allDay = true,
                                startDateKey = dateKey,
                                endDateKeyInclusive = dateKey,
                                colorHex = "#90A4AE",
                                notes = notes
                            )
                        )
                    }
                }
                taskPageToken = json.optString("nextPageToken", "").ifBlank { null }
            } while (taskPageToken != null)
        }
        return results
    }

    private fun getJsonAuthorized(urlStr: String, retriedAuth: Boolean = false): JSONObject {
        val token = authManager.getValidAccessTokenSync(forceRefresh = retriedAuth).getOrThrow()
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code == 401 && !retriedAuth) {
                conn.disconnect()
                return getJsonAuthorized(urlStr, retriedAuth = true)
            }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val errDetail = try {
                    JSONObject(body).optJSONObject("error")?.optString("message", "HTTP $code")
                        ?: "HTTP $code"
                } catch (_: Exception) {
                    "HTTP $code"
                }
                throw IllegalStateException(errDetail)
            }
            JSONObject(body)
        } finally {
            conn?.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val ACTION_CALENDAR_UPDATED = "com.plinth.clock.action.CALENDAR_UPDATED"

        private const val CALENDAR_API_BASE = "https://www.googleapis.com/calendar/v3"
        private const val PEOPLE_API_BASE = "https://people.googleapis.com/v1"
        private const val TASKS_API_BASE = "https://tasks.googleapis.com/tasks/v1"
    }
}

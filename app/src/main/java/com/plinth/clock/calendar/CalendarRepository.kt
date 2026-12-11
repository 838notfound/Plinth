package com.plinth.clock.calendar

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class CalendarCacheSnapshot(
    val calendars: List<CalendarSourceInfo>,
    val items: List<CalendarAgendaItem>,
    val lastSyncMillis: Long,
    val lastSyncStatus: String
)

class CalendarRepository(context: Context) {

    private val cacheFile = File(context.applicationContext.filesDir, CACHE_FILE_NAME)

    @Synchronized
    fun loadSnapshot(): CalendarCacheSnapshot {
        if (!cacheFile.exists()) {
            return CalendarCacheSnapshot(
                calendars = emptyList(),
                items = emptyList(),
                lastSyncMillis = 0L,
                lastSyncStatus = ""
            )
        }
        return try {
            val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
            val calsArr = root.optJSONArray(FIELD_CALENDARS) ?: JSONArray()
            val calendars = ArrayList<CalendarSourceInfo>(calsArr.length())
            for (i in 0 until calsArr.length()) {
                val obj = calsArr.optJSONObject(i) ?: continue
                calendars.add(
                    CalendarSourceInfo(
                        id = obj.getString("id"),
                        summary = obj.optString("summary", ""),
                        colorHex = obj.optString("colorHex", "#80CBC4"),
                        isPrimary = obj.optBoolean("isPrimary", false)
                    )
                )
            }

            val itemsArr = root.optJSONArray(FIELD_ITEMS) ?: JSONArray()
            val items = ArrayList<CalendarAgendaItem>(itemsArr.length())
            for (i in 0 until itemsArr.length()) {
                val obj = itemsArr.optJSONObject(i) ?: continue
                val type = try {
                    CalendarAgendaItemType.valueOf(obj.getString("type"))
                } catch (_: Exception) {
                    CalendarAgendaItemType.EVENT
                }
                items.add(
                    CalendarAgendaItem(
                        id = obj.getString("id"),
                        type = type,
                        title = obj.optString("title", ""),
                        sourceLabel = obj.optString("sourceLabel", ""),
                        startMillis = obj.optLong("startMillis", 0L),
                        endMillis = obj.optLong("endMillis", 0L),
                        allDay = obj.optBoolean("allDay", false),
                        startDateKey = obj.optInt("startDateKey", 0),
                        endDateKeyInclusive = obj.optInt("endDateKeyInclusive", 0),
                        colorHex = obj.optString("colorHex", "#80CBC4"),
                        location = obj.optString("location", ""),
                        notes = obj.optString("notes", ""),
                        dedupKey = obj.optString("dedupKey", "")
                    )
                )
            }

            CalendarCacheSnapshot(
                calendars = calendars,
                items = items,
                lastSyncMillis = root.optLong(FIELD_LAST_SYNC_MS, 0L),
                lastSyncStatus = root.optString(FIELD_LAST_SYNC_STATUS, "")
            )
        } catch (_: Exception) {
            CalendarCacheSnapshot(
                calendars = emptyList(),
                items = emptyList(),
                lastSyncMillis = 0L,
                lastSyncStatus = ""
            )
        }
    }

    @Synchronized
    fun saveSnapshot(snapshot: CalendarCacheSnapshot) {
        val calsArr = JSONArray()
        for (cal in snapshot.calendars) {
            calsArr.put(
                JSONObject().apply {
                    put("id", cal.id)
                    put("summary", cal.summary)
                    put("colorHex", cal.colorHex)
                    put("isPrimary", cal.isPrimary)
                }
            )
        }

        val itemsArr = JSONArray()
        for (item in snapshot.items) {
            itemsArr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("type", item.type.name)
                    put("title", item.title)
                    put("sourceLabel", item.sourceLabel)
                    put("startMillis", item.startMillis)
                    put("endMillis", item.endMillis)
                    put("allDay", item.allDay)
                    put("startDateKey", item.startDateKey)
                    put("endDateKeyInclusive", item.endDateKeyInclusive)
                    put("colorHex", item.colorHex)
                    put("location", item.location)
                    put("notes", item.notes)
                    put("dedupKey", item.dedupKey)
                }
            )
        }

        val root = JSONObject().apply {
            put(FIELD_LAST_SYNC_MS, snapshot.lastSyncMillis)
            put(FIELD_LAST_SYNC_STATUS, snapshot.lastSyncStatus)
            put(FIELD_CALENDARS, calsArr)
            put(FIELD_ITEMS, itemsArr)
        }

        val temp = File(cacheFile.parentFile, "$CACHE_FILE_NAME.tmp")
        temp.writeText(root.toString(), Charsets.UTF_8)
        if (!temp.renameTo(cacheFile)) {
            cacheFile.writeText(root.toString(), Charsets.UTF_8)
            temp.delete()
        }
    }

    @Synchronized
    fun clearCache() {
        if (cacheFile.exists()) {
            cacheFile.delete()
        }
    }

    companion object {
        private const val CACHE_FILE_NAME = "plinth_calendar_cache.json"
        private const val FIELD_CALENDARS = "calendars"
        private const val FIELD_ITEMS = "items"
        private const val FIELD_LAST_SYNC_MS = "lastSyncMillis"
        private const val FIELD_LAST_SYNC_STATUS = "lastSyncStatus"
    }
}

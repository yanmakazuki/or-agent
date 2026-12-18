package dev.oragent.app.bridge

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import uniffi.or_core.CoreException
import uniffi.or_core.HostToolExecutor
import uniffi.or_core.SecretStore

object RuntimePermissionGate {
    @Volatile
    private var requester: ((Array<String>, (Map<String, Boolean>) -> Unit) -> Unit)? = null

    fun attach(handler: (Array<String>, (Map<String, Boolean>) -> Unit) -> Unit) {
        requester = handler
    }

    fun detach() {
        requester = null
    }

    fun ensurePermissions(context: Context, permissions: Array<String>): Boolean {
        val missing = permissions.filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return true

        val activeRequester = requester ?: return false
        val latch = CountDownLatch(1)
        val grantedRef = AtomicReference(false)
        Handler(Looper.getMainLooper()).post {
            activeRequester(missing.toTypedArray()) { results ->
                val allGranted = missing.all { p ->
                    results[p] == true ||
                        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
                }
                grantedRef.set(allGranted)
                latch.countDown()
            }
        }
        latch.await(60, TimeUnit.SECONDS)
        return grantedRef.get()
    }
}

class KeystoreSecretStore(context: Context) : SecretStore {
    private val appContext = context.applicationContext

    private val prefs by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            "or_agent_secrets",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun getSecret(key: String): String? = prefs.getString(key, null)

    override fun setSecret(key: String, value: String?) {
        prefs.edit().apply {
            if (value.isNullOrBlank()) remove(key)
            else putString(key, value.trim())
        }.apply()
    }

    fun getOpenrouterApiKey(): String? = getSecret(KEY_API_TOKEN)

    fun hasApiKey(): Boolean = !getOpenrouterApiKey().isNullOrBlank()

    fun saveOpenrouterApiKey(apiKey: String?) = setSecret(KEY_API_TOKEN, apiKey)

    companion object {
        private const val KEY_API_TOKEN = "openrouter_api_key"
    }
}

class AndroidHostToolExecutor(context: Context) : HostToolExecutor {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun executeHostTool(capability: String, argumentsJson: String): String {
        return when (capability) {
            "clipboard.read" -> runOnMainSync {
                val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                manager.primaryClip?.getItemAt(0)?.coerceToText(appContext)?.toString().orEmpty()
            }
            "clipboard.write" -> {
                val textToCopy = runCatching {
                    JSONObject(argumentsJson).optString("text", argumentsJson)
                }.getOrDefault(argumentsJson)
                runOnMainSync {
                    val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    manager.setPrimaryClip(ClipData.newPlainText("OpenRouter", textToCopy))
                    "Copied ${textToCopy.length} characters to clipboard."
                }
            }
            "calendar.list_calendars" -> listCalendars()
            "calendar.list_events" -> listCalendarEvents(argumentsJson)
            "calendar.create_event" -> createCalendarEvent(argumentsJson)
            "calendar.delete_event" -> deleteCalendarEvent(argumentsJson)
            else -> throw CoreException.HostBridge("Unsupported Android capability: $capability")
        }
    }

    private fun requireCalendarPermissions(write: Boolean) {
        val perms = if (write) {
            arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        } else {
            arrayOf(Manifest.permission.READ_CALENDAR)
        }
        if (!RuntimePermissionGate.ensurePermissions(appContext, perms)) {
            throw CoreException.HostBridge(
                "Android Calendar permission was not granted. Please allow Calendar access when prompted."
            )
        }
    }

    private fun listCalendars(): String {
        requireCalendarPermissions(write = false)
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        val arr = JSONArray()
        appContext.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            "${CalendarContract.Calendars.VISIBLE} = 1",
            null,
            "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars._ID} ASC",
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val access = cursor.getInt(6)
                arr.put(
                    JSONObject()
                        .put("calendar_id", cursor.getLong(0))
                        .put("display_name", cursor.getString(1).orEmpty())
                        .put("account_name", cursor.getString(2).orEmpty())
                        .put("account_type", cursor.getString(3).orEmpty())
                        .put("is_primary", cursor.getInt(4) != 0)
                        .put("writable", access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR)
                )
            }
        }
        return JSONObject().put("calendars", arr).toString()
    }

    private fun listCalendarEvents(argumentsJson: String): String {
        requireCalendarPermissions(write = false)
        val args = runCatching { JSONObject(argumentsJson) }.getOrElse { JSONObject() }
        val startIso = args.optString("start_iso").trim()
        val endIso = args.optString("end_iso").trim()
        if (startIso.isEmpty() || endIso.isEmpty()) {
            throw CoreException.HostBridge("Both 'start_iso' and 'end_iso' are required")
        }

        val startMs = parseFlexibleIsoMillis(startIso, endOfDayIfDateOnly = false)
        val endMs = parseFlexibleIsoMillis(endIso, endOfDayIfDateOnly = true)
        val queryFilter = args.optString("query").trim().lowercase()
        val targetCalendarId = if (args.has("calendar_id") && !args.isNull("calendar_id")) {
            args.optLong("calendar_id", -1L).takeIf { it >= 0L }
        } else null
        val maxResults = args.optInt("max_results", 30).coerceIn(1, 100)

        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, startMs)
        ContentUris.appendId(uriBuilder, endMs)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
        )

        val zone = ZoneId.systemDefault()
        val events = JSONArray()
        appContext.contentResolver.query(
            uriBuilder.build(),
            projection,
            "${CalendarContract.Instances.VISIBLE} = 1",
            null,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { cursor ->
            while (cursor.moveToNext() && events.length() < maxResults) {
                val calId = cursor.getLong(7)
                if (targetCalendarId != null && calId != targetCalendarId) continue

                val title = cursor.getString(1).orEmpty()
                val description = cursor.getString(2).orEmpty()
                val location = cursor.getString(3).orEmpty()
                if (queryFilter.isNotEmpty()) {
                    val combined = "$title\n$description\n$location".lowercase()
                    if (!combined.contains(queryFilter)) continue
                }

                val beginMs = cursor.getLong(4)
                val finishMs = cursor.getLong(5)
                events.put(
                    JSONObject()
                        .put("event_id", cursor.getLong(0))
                        .put("title", title)
                        .put("description", description.take(500))
                        .put("location", location)
                        .put("start_iso", formatIsoMillis(beginMs, zone))
                        .put("end_iso", formatIsoMillis(finishMs, zone))
                        .put("all_day", cursor.getInt(6) != 0)
                        .put("calendar_id", calId)
                        .put("calendar_name", cursor.getString(8).orEmpty())
                )
            }
        }
        return JSONObject()
            .put("timezone", zone.id)
            .put("count", events.length())
            .put("events", events)
            .toString()
    }

    private fun createCalendarEvent(argumentsJson: String): String {
        requireCalendarPermissions(write = true)
        val args = runCatching { JSONObject(argumentsJson) }.getOrElse {
            throw CoreException.HostBridge("Invalid JSON arguments")
        }
        val title = args.optString("title").trim()
        val startIso = args.optString("start_iso").trim()
        val endIso = args.optString("end_iso").trim()
        if (title.isEmpty() || startIso.isEmpty() || endIso.isEmpty()) {
            throw CoreException.HostBridge("'title', 'start_iso', and 'end_iso' are required")
        }

        val calId = if (args.has("calendar_id") && !args.isNull("calendar_id")) {
            args.optLong("calendar_id")
        } else {
            findDefaultWritableCalendarId()
                ?: throw CoreException.HostBridge("No writable calendar account found on this device")
        }

        val startMs = parseFlexibleIsoMillis(startIso, endOfDayIfDateOnly = false)
        val endMs = parseFlexibleIsoMillis(endIso, endOfDayIfDateOnly = false).coerceAtLeast(startMs + 60_000L)
        val allDay = args.optBoolean("all_day", false)
        val zone = ZoneId.systemDefault()

        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else zone.id)
            val desc = args.optString("description").trim()
            if (desc.isNotEmpty()) put(CalendarContract.Events.DESCRIPTION, desc)
            val loc = args.optString("location").trim()
            if (loc.isNotEmpty()) put(CalendarContract.Events.EVENT_LOCATION, loc)
        }

        val insertedUri = appContext.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: throw CoreException.HostBridge("Failed to insert calendar event")
        val eventId = ContentUris.parseId(insertedUri)

        return JSONObject()
            .put("status", "created")
            .put("event_id", eventId)
            .put("calendar_id", calId)
            .put("title", title)
            .put("start_iso", formatIsoMillis(startMs, zone))
            .put("end_iso", formatIsoMillis(endMs, zone))
            .toString()
    }

    private fun deleteCalendarEvent(argumentsJson: String): String {
        requireCalendarPermissions(write = true)
        val args = runCatching { JSONObject(argumentsJson) }.getOrElse {
            throw CoreException.HostBridge("Invalid JSON arguments")
        }
        if (!args.has("event_id")) {
            throw CoreException.HostBridge("'event_id' is required")
        }
        val eventId = args.optLong("event_id", -1L)
        if (eventId < 0L) {
            throw CoreException.HostBridge("Invalid 'event_id'")
        }
        val targetUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val rows = appContext.contentResolver.delete(targetUri, null, null)
        return JSONObject()
            .put("status", if (rows > 0) "deleted" else "not_found")
            .put("event_id", eventId)
            .put("deleted_rows", rows)
            .toString()
    }

    private fun findDefaultWritableCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        var fallbackId: Long? = null
        appContext.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            "${CalendarContract.Calendars.VISIBLE} = 1",
            null,
            "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars._ID} ASC",
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val acctType = cursor.getString(1).orEmpty()
                val isPrimary = cursor.getInt(2) != 0
                val access = cursor.getInt(3)
                if (access < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue
                if (acctType == "com.google" && isPrimary) return id
                if (acctType == "com.google" && fallbackId == null) fallbackId = id
                if (fallbackId == null) fallbackId = id
            }
        }
        return fallbackId
    }

    private fun parseFlexibleIsoMillis(raw: String, endOfDayIfDateOnly: Boolean): Long {
        val zone = ZoneId.systemDefault()
        runCatching { return OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
        runCatching { return ZonedDateTime.parse(raw).toInstant().toEpochMilli() }
        runCatching { return Instant.parse(raw).toEpochMilli() }
        runCatching { return LocalDateTime.parse(raw).atZone(zone).toInstant().toEpochMilli() }
        runCatching {
            val date = LocalDate.parse(raw)
            val zdt = if (endOfDayIfDateOnly) {
                date.plusDays(1).atStartOfDay(zone).minusSeconds(1)
            } else {
                date.atStartOfDay(zone)
            }
            return zdt.toInstant().toEpochMilli()
        }
        throw CoreException.HostBridge("Invalid ISO-8601 date/time '$raw'")
    }

    private fun formatIsoMillis(epochMs: Long, zone: ZoneId): String {
        return Instant.ofEpochMilli(epochMs)
            .atZone(zone)
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
    }

    private fun <T> runOnMainSync(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return block()
        }
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<Result<T>>()
        mainHandler.post {
            resultRef.set(runCatching(block))
            latch.countDown()
        }
        if (!latch.await(5, TimeUnit.SECONDS)) {
            throw CoreException.HostBridge("Timed out waiting for Android main thread")
        }
        return resultRef.get().getOrElse { err ->
            throw CoreException.HostBridge(err.message ?: "Host execution error")
        }
    }
}

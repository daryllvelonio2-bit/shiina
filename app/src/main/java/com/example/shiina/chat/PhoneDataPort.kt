package com.example.shiina.chat

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.bluetooth.BluetoothAdapter
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.example.shiina.a11y.A11yHelpers
import com.example.shiina.a11y.ShiinaNotificationListener
import com.example.shiina.device.DeviceProfiles
import com.example.shiina.files.SandboxWorkspaceDirs
import com.example.shiina.core.cap.phonedata.PhoneDataPort
import com.example.shiina.core.cap.phonedata.VerificationCode
import com.example.shiina.settings.DeviceAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Android [PhoneDataPort] (P123–P127).
 *
 * Every read checks its runtime permission first and answers
 * `{"ok":false,"error":"permission_missing",...}` when absent — never
 * fabricated data. Writes verify by reading back where the platform
 * allows it and report `before`/`after`/`changed`/`verified`.
 *
 * Health Connect has no SDK dependency (no new Gradle deps allowed this
 * wave), so health reads/writes answer `unsupported` honestly instead of
 * pretending. System toggles use only legal no-system-permission paths:
 * Settings.Panel intents, WifiManager (API29+ setWifiEnabled is
 * deprecated and returns false for apps — reported as-is), BluetoothAdapter
 * enable/disable (API33+ requires BLUETOOTH_CONNECT; older returns false
 * for non-system apps — reported honestly). App management is intent-based
 * (details/uninstall) behind core confirmation; force-stop/clear/disable
 * open app details for the user to confirm — never claimed executed.
 *
 * `sms_code` polls for up to `seconds` (core contract, default 60s) instead
 * of returning whatever is already in the inbox; `sendSms` uses
 * `SmsManager.createForSubscriptionId` when a `sim` subscription id is
 * given (API31+); `app_storage` reports APK size + own-package dir sizes
 * (other apps' private data is unreadable) instead of a stub.
 */
class AndroidPhoneDataPort(private val context: Context) : PhoneDataPort {

    private companion object {
        /** IMP-028: contacts scanned per page while searching for [limit] query matches. */
        const val QUERY_PAGE_SIZE = 200
    }

    private val appContext = context.applicationContext

    /**
     * Late-bound confirmation callback wired by the run host. Called whenever
     * a settings/uninstall page would have to fall back to the user's main
     * screen because the virtual display is unavailable. Null = refuse.
     */
    @Volatile
    var askMainScreen: (suspend (what: String) -> Boolean)? = null

    // ------------------------------------------------------------------ read

    /**
     * Open a settings/uninstall page on Shiina's virtual screen when it is
     * up, instead of popping it onto the user's main screen. When no helper
     * could make the display, never blindly launch onto the main screen:
     * ask via [askMainScreen] first and refuse cleanly if declined/headless.
     * Returns true when the page opened somewhere. Runs on the IO dispatcher
     * (every caller here already does).
     */
    private suspend fun openOnAgentScreen(action: String, uri: String?): Boolean {
        val host = com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(appContext)
        if (host.ensureDisplay() != null) {
            return when (host.openView(action, uri, null)) {
                com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.START_OK,
                com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.START_OK_COLD_IGNORED -> true
                else -> false
            }
        }
        val what = uri?.let { "Opening $action ($it)" } ?: "Opening $action"
        if (!com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.confirm(what, askMainScreen)) {
            return false
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        uri?.let { intent.data = Uri.parse(it) }
        return runCatching { appContext.startActivity(intent); true }.getOrDefault(false)
    }

    override suspend fun read(kind: String, args: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        when (kind) {
            "sms" -> readSms(args, verificationMode = false)
            "sms_code" -> readSmsCode(args)
            "sms_thread" -> readSmsThread(args)
            "call_log" -> readCallLog(args)
            "contacts" -> readContacts(args)
            "contact" -> readContact(args)
            "calendar" -> readCalendar(args)
            "health" -> unsupportedJson("health", "Health Connect is not available in this build (no SDK dependency).")
            "media" -> readMedia(args)
            "clipboard" -> {
                val text = A11yHelpers.clipboardText(appContext)
                if (text == null) ok {
                    put("text", "")
                    put("hint", "Clipboard is empty or cannot be read while Shiina is in the background.")
                } else ok { put("text", text) }
            }
            "device_status" -> readDeviceStatus(args)
            "location" -> readLocation(args)
            "app_usage" -> readAppUsage(args)
            "app_storage" -> readAppStorage(args)
            "apps" -> readApps(args)
            "system_setting" -> readSystemSetting(args)
            "notifications" -> readNotifications(args)
            "system_audio" -> unsupportedJson("system_audio", "System audio recording is not available.")
            else -> failJson("unsupported_kind", "Unknown read kind: $kind")
        }
    }

    override suspend fun write(kind: String, args: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        when (kind) {
            "sms_insert" -> writeSmsInsert(args)
            "sms_mark_read" -> writeSmsMarkRead(args)
            "sms_delete" -> writeSmsDelete(args)
            "call_log_delete" -> writeCallLogDelete(args)
            "contact_save" -> writeContactSave(args)
            "contact_delete" -> writeContactDelete(args)
            "calendar_save" -> writeCalendarSave(args)
            "calendar_delete" -> writeCalendarDelete(args)
            "health_write" -> unsupportedJson("health_write", "Health Connect is not available in this build (no SDK dependency).")
            "clipboard" -> {
                val value = args.strField("value") ?: args.strField("text") ?: ""
                val before = A11yHelpers.clipboardText(appContext)
                val done = AndroidSelfPort.putClipboard(appContext, value)
                if (!done) failJson("clipboard_failed", "Could not write the clipboard.")
                else writeResult(before = before, after = value, verified = true) { put("text", value) }
            }
            "system_setting" -> writeSystemSetting(args)
            "toggle" -> writeToggle(args)
            "app" -> writeApp(args)
            "screen" -> writeScreen(args)
            else -> failJson("unsupported_kind", "Unknown write kind: $kind")
        }
    }

    override suspend fun sendSms(to: String, text: String, sim: String?): JsonObject = withContext(Dispatchers.IO) {
        if (!hasPermission(Manifest.permission.SEND_SMS)) {
            return@withContext failJson("permission_missing", "SEND_SMS is not granted.")
        }
        runCatching {
            val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val subId = sim?.toIntOrNull()
                if (subId != null) {
                    // createForSubscriptionId is the per-SIM manager; the old code
                    // ignored subId and always used the default SIM.
                    @Suppress("MissingPermission")
                    appContext.getSystemService(SmsManager::class.java)
                        ?.createForSubscriptionId(subId)
                        ?: SmsManager.getDefault()
                } else {
                    appContext.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
                }
            } else {
                @Suppress("DEPRECATION") SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(text)
            if (parts.size <= 1) {
                smsManager.sendTextMessage(to, null, text, null, null)
            } else {
                smsManager.sendMultipartTextMessage(to, null, parts, null, null)
            }
            ok {
                put("to", to)
                put("parts", parts.size)
                put("sent", true)
                sim?.let { put("sim", it) }
            }
        }.getOrElse { e ->
            failJson("sms_send_failed", e.message ?: "SMS send failed.")
        }
    }

    // -------------------------------------------------------------- sms reads

    private suspend fun readSmsCode(args: JsonObject): JsonObject {
        // Core contract: seconds = how long to wait for the code (default 60,
        // 1-600). Poll the inbox until a code appears or the wait elapses;
        // cancellation (task stop) aborts the poll honestly. The found code
        // is only accepted from messages newer than the wait start when the
        // caller gave no explicit from/id/query anchor, so a stale code from
        // before the wait cannot mask a fresh one arriving late.
        val waitMs = ((args.intField("seconds") ?: 60).coerceIn(1, 600)) * 1000L
        val deadline = System.currentTimeMillis() + waitMs
        val startedAt = System.currentTimeMillis()
        val anchored = args.strField("from") != null || args.strField("id") != null || args.strField("query") != null
        var last: JsonObject? = null
        while (true) {
            val result = readSms(args, verificationMode = true)
            last = result
            val found = (result["found"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() == true
            if (found) {
                val dateMs = (result["items"] as? JsonArray)
                    ?.firstOrNull()?.let { (it as? JsonObject)?.get("dateMs") as? JsonPrimitive }
                    ?.longOrNull
                if (anchored || dateMs == null || dateMs >= startedAt - 5_000L) return result
                // Stale code only: keep waiting for a fresher one.
            }
            if (System.currentTimeMillis() >= deadline) break
            delay(2_000L)
        }
        return last ?: failJson("phone_data_failed", "SMS code wait failed.")
    }

    private fun readSms(args: JsonObject, verificationMode: Boolean): JsonObject {
        if (!hasPermission(Manifest.permission.READ_SMS)) return permissionMissing("READ_SMS")
        val query = args.strField("query")
        val id = args.strField("id")
        val limit = (args.intField("limit") ?: 50).coerceIn(1, 500)
        val boxType = args.strField("type")?.lowercase()
        // IMP-144: `from` filters by sender ADDRESS. The core tool schema
        // documents from/to as the date range, so a value that parses as a
        // date/time stays the range start (parseRangeStart); any other
        // value is a sender filter (e.g. sms_code from="Google"), matched
        // case-insensitively against ADDRESS in the cursor loop below.
        // `sender` is accepted as an explicit alias.
        val fromRaw = args.strField("from")
        val senderFilter = args.strField("sender")
            ?: fromRaw?.takeIf { parseDateTime(it) == null }
        val sinceMs = parseRangeStart(args)
        val untilMs = parseRangeEnd(args)

        if (id != null) {
            val row = querySmsRow(id) ?: return failJson("not_found", "No message with id $id.")
            return ok {
                putJsonArray("items") { addJsonObject { smsRowJson(row) } }
                put("count", 1)
            }
        }

        val uri = when (boxType) {
            "sent" -> Telephony.Sms.Sent.CONTENT_URI
            "draft" -> Telephony.Sms.Draft.CONTENT_URI
            "inbox", "all", null -> if (boxType == "all") Telephony.Sms.CONTENT_URI else Telephony.Sms.Inbox.CONTENT_URI
            else -> Telephony.Sms.CONTENT_URI
        }
        val projection = arrayOf(
            Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
            Telephony.Sms.DATE, Telephony.Sms.READ, Telephony.Sms.TYPE, Telephony.Sms.THREAD_ID,
        )
        val selection = buildString {
            val parts = mutableListOf<String>()
            if (sinceMs != null) parts += "${Telephony.Sms.DATE} >= $sinceMs"
            if (untilMs != null) parts += "${Telephony.Sms.DATE} <= $untilMs"
            append(parts.joinToString(" AND "))
        }.ifBlank { null }
        val messages = mutableListOf<Map<String, Any?>>()
        runCatching {
            appContext.contentResolver.query(uri, projection, selection, null, "${Telephony.Sms.DATE} DESC")?.use { c ->
                while (c.moveToNext() && messages.size < limit) {
                    val address = c.getString(1).orEmpty()
                    val body = c.getString(2).orEmpty()
                    if (senderFilter != null && !address.contains(senderFilter, true)) continue
                    if (query != null && !(address.contains(query, true) || body.contains(query, true))) continue
                    messages += smsRowFromCursor(c)
                }
            }
        }.onFailure { e -> return failJson("phone_data_failed", e.message ?: "SMS read failed.") }

        if (verificationMode) {
            // Freshest message matching (or with a code); include code extraction.
            val codes = messages.mapNotNull { row ->
                val body = row["body"] as? String ?: return@mapNotNull null
                val code = VerificationCode.find(body) ?: return@mapNotNull null
                Triple(code, row["address"] as? String, row["date"] as? Long)
            }
            val best = codes.firstOrNull()
            return ok {
                put("found", best != null)
                best?.let { (code, from, date) ->
                    put("code", code)
                    from?.let { put("from", it) }
                    date?.let { put("date", isoDate(it)) }
                }
                putJsonArray("items") { messages.forEach { addJsonObject { smsRowJson(it) } } }
                put("count", messages.size)
                if (best == null) put("hint", "No verification code found in recent messages.")
            }
        }

        return ok {
            putJsonArray("items") { messages.forEach { addJsonObject { smsRowJson(it) } } }
            put("count", messages.size)
        }
    }

    private fun readSmsThread(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.READ_SMS)) return permissionMissing("READ_SMS")
        val threadId = args.strField("id") ?: args.strField("threadId")
            ?: return failJson("missing_id", "thread id is required (id or threadId).")
        val limit = (args.intField("limit") ?: 50).coerceIn(1, 500)
        val messages = mutableListOf<Map<String, Any?>>()
        val uri = Telephony.Sms.CONTENT_URI
        val projection = arrayOf(
            Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
            Telephony.Sms.DATE, Telephony.Sms.READ, Telephony.Sms.TYPE, Telephony.Sms.THREAD_ID,
        )
        runCatching {
            appContext.contentResolver.query(
                uri, projection,
                "${Telephony.Sms.THREAD_ID} = ?",
                arrayOf(threadId),
                "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext() && messages.size < limit) messages += smsRowFromCursor(c)
            }
        }.onFailure { e -> return failJson("phone_data_failed", e.message ?: "SMS thread read failed.") }
        return ok {
            put("threadId", threadId)
            putJsonArray("items") { messages.forEach { addJsonObject { smsRowJson(it) } } }
            put("count", messages.size)
        }
    }

    private fun querySmsRow(id: String): Map<String, Any?>? {
        val projection = arrayOf(
            Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
            Telephony.Sms.DATE, Telephony.Sms.READ, Telephony.Sms.TYPE, Telephony.Sms.THREAD_ID,
        )
        appContext.contentResolver.query(
            Telephony.Sms.CONTENT_URI, projection,
            "${Telephony.Sms._ID} = ?", arrayOf(id), null,
        )?.use { c ->
            return if (c.moveToFirst()) smsRowFromCursor(c) else null
        }
        return null
    }

    private fun smsRowFromCursor(c: Cursor): Map<String, Any?> = mapOf(
        "id" to c.getLong(0).toString(),
        "address" to c.getString(1),
        "body" to c.getString(2).orEmpty(),
        "date" to c.getLong(3),
        "read" to (c.getInt(4) == 1),
        "type" to c.getInt(5),
        "threadId" to c.getLong(6).toString(),
    )

    private fun kotlinx.serialization.json.JsonObjectBuilder.smsRowJson(row: Map<String, Any?>) {
        row["id"]?.toString()?.let { put("id", it) }
        (row["address"] as? String)?.let { put("address", it) }
        (row["body"] as? String)?.let { put("body", it) }
        (row["date"] as? Long)?.let { put("date", isoDate(it)); put("dateMs", it) }
        (row["read"] as? Boolean)?.let { put("read", it) }
        (row["type"] as? Int)?.let { put("type", it) }
        row["threadId"]?.toString()?.let { put("threadId", it) }
    }

    // ----------------------------------------------------------- call log

    private fun readCallLog(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.READ_CALL_LOG)) return permissionMissing("READ_CALL_LOG")
        val query = args.strField("query")
        val limit = (args.intField("limit") ?: 50).coerceIn(1, 500)
        val sinceMs = parseRangeStart(args)
        val untilMs = parseRangeEnd(args)
        val items = mutableListOf<JsonObject>()
        val projection = arrayOf(
            CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME,
            CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.TYPE,
            CallLog.Calls.NEW,
        )
        runCatching {
            appContext.contentResolver.query(
                CallLog.Calls.CONTENT_URI, projection, null, null,
                "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext() && items.size < limit) {
                    val date = c.getLong(3)
                    if (sinceMs != null && date < sinceMs) continue
                    if (untilMs != null && date > untilMs) continue
                    val number = c.getString(1).orEmpty()
                    val name = c.getString(2)
                    if (query != null && !(number.contains(query, true) || (name?.contains(query, true) == true))) continue
                    items += buildJsonObject {
                        put("id", c.getLong(0).toString())
                        put("number", number)
                        name?.let { put("name", it) }
                        put("date", isoDate(date)); put("dateMs", date)
                        put("durationSec", c.getLong(4))
                        put("type", callTypeName(c.getInt(5)))
                        put("new", c.getInt(6) == 1)
                    }
                }
            }
        }.onFailure { e -> return failJson("phone_data_failed", e.message ?: "Call log read failed.") }
        return ok {
            putJsonArray("items") { items.forEach { add(it) } }
            put("count", items.size)
        }
    }

    private fun callTypeName(type: Int): String = when (type) {
        CallLog.Calls.INCOMING_TYPE -> "incoming"
        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
        CallLog.Calls.MISSED_TYPE -> "missed"
        CallLog.Calls.REJECTED_TYPE -> "rejected"
        else -> "type_$type"
    }

    // ------------------------------------------------------------ contacts

    private fun readContacts(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return permissionMissing("READ_CONTACTS")
        val query = args.strField("query")
        val limit = (args.intField("limit") ?: 50).coerceIn(1, 500)
        val items = mutableListOf<JsonObject>()
        val projection = arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.DISPLAY_NAME,
            ContactsContract.Contacts.HAS_PHONE_NUMBER,
        )
        runCatching {
            // IMP-028: page contacts at the provider before the phones
            // query — without a query the result is the first [limit]
            // contacts by name, so LIMIT is exact. With a query the name
            // match must scan (IMP-144 name OR phone), but it pages in
            // chunks and stops as soon as [limit] matches are collected;
            // phones are queried per candidate chunk, never for the whole
            // address book up front.
            if (query == null) {
                val contacts = mutableListOf<Pair<String, String>>()
                appContext.contentResolver.query(
                    ContactsContract.Contacts.CONTENT_URI, projection, null, null,
                    "${ContactsContract.Contacts.DISPLAY_NAME} ASC LIMIT $limit",
                )?.use { c ->
                    while (c.moveToNext()) {
                        contacts += c.getLong(0).toString() to c.getString(1).orEmpty()
                    }
                }
                val phonesByContact = contactPhonesBatch(contacts.map { it.first }.toSet())
                for ((id, name) in contacts) {
                    val phones = phonesByContact[id].orEmpty()
                    items += buildJsonObject {
                        put("id", id)
                        put("name", name)
                        putJsonArray("phones") { phones.forEach { (number, type) -> addJsonObject { put("number", number); put("type", type) } } }
                    }
                }
            } else {
                var offset = 0
                while (items.size < limit) {
                    val chunk = mutableListOf<Pair<String, String>>()
                    appContext.contentResolver.query(
                        ContactsContract.Contacts.CONTENT_URI, projection, null, null,
                        "${ContactsContract.Contacts.DISPLAY_NAME} ASC LIMIT $QUERY_PAGE_SIZE OFFSET $offset",
                    )?.use { c ->
                        while (c.moveToNext()) {
                            chunk += c.getLong(0).toString() to c.getString(1).orEmpty()
                        }
                    }
                    if (chunk.isEmpty()) break
                    offset += chunk.size
                    val phonesByContact = contactPhonesBatch(chunk.map { it.first }.toSet())
                    for ((id, name) in chunk) {
                        if (items.size >= limit) break
                        val phones = phonesByContact[id].orEmpty()
                        // IMP-144: name OR phone match (was AND — a
                        // number-only or name-only query returned zero).
                        if (!name.contains(query, true) &&
                            phones.none { it.first.contains(query, true) }) continue
                        items += buildJsonObject {
                            put("id", id)
                            put("name", name)
                            putJsonArray("phones") { phones.forEach { (number, type) -> addJsonObject { put("number", number); put("type", type) } } }
                        }
                    }
                }
            }
        }.onFailure { e -> return failJson("phone_data_failed", e.message ?: "Contacts read failed.") }
        return ok {
            putJsonArray("items") { items.forEach { add(it) } }
            put("count", items.size)
        }
    }

    private fun readContact(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return permissionMissing("READ_CONTACTS")
        val id = args.strField("id") ?: return failJson("missing_id", "contact id is required.")
        val detail = contactDetail(id) ?: return failJson("not_found", "No contact with id $id.")
        return ok { put("contact", detail) }
    }

    private fun contactPhones(contactId: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.TYPE)
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection,
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                arrayOf(contactId), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val number = c.getString(0).orEmpty()
                    if (number.isNotBlank()) out += number to phoneTypeName(c.getInt(1))
                }
            }
        }
        return out
    }

    /** IMP-028: all phones for [contactIds] in ONE query (chunked IN clause). */
    private fun contactPhonesBatch(contactIds: Set<String>): Map<String, List<Pair<String, String>>> {
        if (contactIds.isEmpty()) return emptyMap()
        val out = mutableMapOf<String, MutableList<Pair<String, String>>>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
        )
        runCatching {
            contactIds.chunked(500).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                appContext.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection,
                    "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} IN ($placeholders)",
                    chunk.toTypedArray(), null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val cid = c.getString(0).orEmpty()
                        val number = c.getString(1).orEmpty()
                        if (cid.isNotBlank() && number.isNotBlank()) {
                            out.getOrPut(cid) { mutableListOf() } += number to phoneTypeName(c.getInt(2))
                        }
                    }
                }
            }
        }
        return out
    }

    private fun phoneTypeName(type: Int): String = when (type) {
        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "mobile"
        ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "home"
        ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "work"
        else -> "other"
    }

    private fun contactDetail(id: String): JsonObject? {
        val projection = arrayOf(
            ContactsContract.Contacts.DISPLAY_NAME,
            ContactsContract.Contacts.LOOKUP_KEY,
        )
        var name: String? = null
        appContext.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI, projection,
            "${ContactsContract.Contacts._ID} = ?", arrayOf(id), null,
        )?.use { c -> if (c.moveToFirst()) name = c.getString(0) }
        if (name == null) {
            // Fall back: maybe the id is a raw contact's lookup; try display name via phones.
            val phones = contactPhones(id)
            if (phones.isEmpty()) return null
        }
        val phones = contactPhones(id)
        val emails = mutableListOf<String>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Email.DATA),
                "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                arrayOf(id), null,
            )?.use { c -> while (c.moveToNext()) c.getString(0)?.let { emails += it } }
        }
        return buildJsonObject {
            put("id", id)
            name?.let { put("name", it) }
            putJsonArray("phones") { phones.forEach { (number, type) -> addJsonObject { put("number", number); put("type", type) } } }
            putJsonArray("emails") { emails.forEach { add(JsonPrimitive(it)) } }
        }
    }

    // ------------------------------------------------------------ calendar

    private fun readCalendar(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.READ_CALENDAR)) return permissionMissing("READ_CALENDAR")
        val query = args.strField("query")
        val limit = (args.intField("limit") ?: 50).coerceIn(1, 500)
        val fromMs = parseRangeStart(args) ?: System.currentTimeMillis() - 86_400_000L * 30
        val toMs = parseRangeEnd(args) ?: (System.currentTimeMillis() + 86_400_000L * 365)
        val items = mutableListOf<JsonObject>()
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.EVENT_LOCATION,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.CALENDAR_ID,
        )
        val selection = "${CalendarContract.Events.DTEND} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
        val selArgs = arrayOf(fromMs.toString(), toMs.toString())
        runCatching {
            appContext.contentResolver.query(
                CalendarContract.Events.CONTENT_URI, projection, selection, selArgs,
                "${CalendarContract.Events.DTSTART} ASC",
            )?.use { c ->
                while (c.moveToNext() && items.size < limit) {
                    val title = c.getString(1).orEmpty()
                    if (query != null && !title.contains(query, true)) continue
                    items += buildJsonObject {
                        put("id", c.getLong(0).toString())
                        put("title", title)
                        put("start", isoDate(c.getLong(2))); put("startMs", c.getLong(2))
                        put("end", isoDate(c.getLong(3))); put("endMs", c.getLong(3))
                        put("allDay", c.getInt(4) == 1)
                        c.getString(5)?.let { put("location", it) }
                        c.getString(6)?.let { put("description", it) }
                        put("calendarId", c.getLong(7).toString())
                    }
                }
            }
        }.onFailure { e -> return failJson("phone_data_failed", e.message ?: "Calendar read failed.") }
        return ok {
            putJsonArray("items") { items.forEach { add(it) } }
            put("count", items.size)
        }
    }

    // ---------------------------------------------------------------- media

    private fun readMedia(args: JsonObject): JsonObject {
        val mediaType = (args.strField("type") ?: "image").lowercase()
        val query = args.strField("query")
        val limit = (args.intField("limit") ?: 50).coerceIn(1, 500)
        val readPerm = when (mediaType) {
            "video" -> Manifest.permission.READ_MEDIA_VIDEO
            "audio" -> Manifest.permission.READ_MEDIA_AUDIO
            "file" -> null
            else -> Manifest.permission.READ_MEDIA_IMAGES
        }
        // Pre-33 devices use READ_EXTERNAL_STORAGE; fall back to checking it.
        // IMP-113: on API 34+ "Select photos and videos" also counts for
        // image/video reads (selected items only), so a partial grant is readable.
        if (readPerm != null && !hasPermission(readPerm)) {
            val partialOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                (mediaType == "image" || mediaType == "video") &&
                hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            if (partialOk) {
                // fall through: MediaStore returns only the selected items
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return permissionMissing(readPerm)
            else if (!hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                return permissionMissing(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        return when (mediaType) {
            "image" -> readMediaQuery(args, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, query, limit)
            "video" -> readMediaQuery(args, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, query, limit)
            "audio" -> readMediaQuery(args, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, query, limit)
            "file" -> readFiles(args, query, limit)
            else -> failJson("unsupported_kind", "Unknown media type: $mediaType")
        }
    }

    private fun readMediaQuery(args: JsonObject, baseUri: Uri, query: String?, limit: Int): JsonObject {
        val items = mutableListOf<JsonObject>()
        runCatching {
            appContext.contentResolver.query(baseUri, mediaProjection(), null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val addedIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                while (c.moveToNext() && items.size < limit) {
                    val name = c.getString(nameIdx).orEmpty()
                    if (query != null && !name.contains(query, true)) continue
                    val id = c.getLong(idIdx)
                    val uri = Uri.withAppendedPath(baseUri, id.toString())
                    items += buildJsonObject {
                        put("id", id.toString())
                        put("uri", uri.toString())
                        put("name", name)
                        put("size", c.getLong(sizeIdx))
                        put("dateAdded", isoDate(c.getLong(addedIdx) * 1000))
                    }
                }
            }
        }.onFailure { e -> return failJson("phone_data_failed", e.message ?: "Media read failed.") }
        return ok {
            putJsonArray("items") { items.forEach { add(it) } }
            put("count", items.size)
        }
    }

    private fun mediaProjection(): Array<String> = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_ADDED,
    )

    private fun readFiles(args: JsonObject, query: String?, limit: Int): JsonObject {
        // Files: scan common storage roots (no permission beyond what the app already has).
        val roots = listOfNotNull(
            appContext.getExternalFilesDir(null),
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS),
        )
        val items = mutableListOf<JsonObject>()
        for (root in roots) {
            if (!root.exists()) continue
            root.walkTopDown().maxDepth(3).forEach { file ->
                if (items.size >= limit) return@forEach
                if (!file.isFile) return@forEach
                if (query != null && !file.name.contains(query, true)) return@forEach
                items += buildJsonObject {
                    put("id", file.absolutePath)
                    put("uri", Uri.fromFile(file).toString())
                    put("name", file.name)
                    put("size", file.length())
                    put("dateAdded", isoDate(file.lastModified()))
                    put("path", file.absolutePath)
                }
            }
        }
        return ok {
            putJsonArray("items") { items.forEach { add(it) } }
            put("count", items.size)
        }
    }

    // --------------------------------------------------------- device status

    private fun readDeviceStatus(args: JsonObject): JsonObject {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val mem = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mem)
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val bt = BluetoothAdapter.getDefaultAdapter()
        val telephony = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
        val dm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        return ok {
            putJsonObject("device") {
                // M33 — one identity read: the model name is the derived spelling used everywhere.
                val identity = DeviceProfiles.identity
                put("model", identity.modelName)
                put("manufacturer", identity.manufacturer)
                put("sdk", identity.sdk)
                put("totalMemBytes", mem.totalMem)
                put("availMemBytes", mem.availMem)
                put("lowMem", mem.lowMemory)
            }
            putJsonObject("connectivity") {
                put("wifiEnabled", runCatching { wifi?.isWifiEnabled }.getOrNull() ?: false)
                put("bluetoothEnabled", runCatching { bt?.isEnabled }.getOrNull() ?: false)
                put("airplaneMode", Settings.Global.getInt(appContext.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
            }
            putJsonObject("telephony") {
                put("simCount", runCatching { telephony?.phoneCount }.getOrNull() ?: 0)
                put("hasReadPhoneState", hasPermission(Manifest.permission.READ_PHONE_STATE))
            }
            putJsonObject("policy") {
                put("dndActive", runCatching {
                    val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                    nm?.currentInterruptionFilter ?: -1
                }.getOrNull() ?: -1)
                put("deviceOwner", runCatching { dm?.isDeviceOwnerApp(appContext.packageName) }.getOrNull() ?: false)
            }
            putJsonObject("subscriptions") {
                val subs = mutableListOf<JsonObject>()
                if (hasPermission(Manifest.permission.READ_PHONE_STATE)) {
                    runCatching {
                        val sm = SubscriptionManager.from(appContext)
                        @Suppress("MissingPermission")
                        sm.activeSubscriptionInfoList?.forEach { info ->
                            subs += buildJsonObject {
                                put("id", info.subscriptionId.toString())
                                put("carrier", info.carrierName?.toString().orEmpty())
                                put("number", runCatching { telephony?.line1Number }.getOrNull().orEmpty())
                            }
                        }
                    }
                }
                putJsonArray("items") { subs.forEach { add(it) } }
            }
            // sim field some callers look for: subscription ids list.
            putJsonArray("simIds") {
                if (hasPermission(Manifest.permission.READ_PHONE_STATE)) {
                    runCatching {
                        val sm = SubscriptionManager.from(appContext)
                        @Suppress("MissingPermission")
                        sm.activeSubscriptionInfoList?.forEach { add(JsonPrimitive(it.subscriptionId.toString())) }
                    }
                }
            }
        }
    }

    private fun readLocation(args: JsonObject): JsonObject {
        val fine = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!fine && !coarse) return permissionMissing(if (fine) Manifest.permission.ACCESS_FINE_LOCATION else Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            ?: return failJson("location_unavailable", "No location service.")
        // IMP-144: best-of sweep across providers (indoor GPS often
        // stale; fallback fixes are labelled by their provider; null
        // only when no provider has any fix).
        val providerOrder = listOf(
            android.location.LocationManager.GPS_PROVIDER,
            android.location.LocationManager.NETWORK_PROVIDER,
            android.location.LocationManager.PASSIVE_PROVIDER,
            android.location.LocationManager.FUSED_PROVIDER,
        )
        val candidates = providerOrder.mapNotNull { p ->
            runCatching { @Suppress("MissingPermission") lm.getLastKnownLocation(p) }
                .getOrNull()?.let { p to it }
        }
        if (candidates.isEmpty()) return failJson("location_unavailable", "No last-known location.")
        val (provider, loc) = candidates.maxByOrNull { (_, l) ->
            // Freshest wins; accuracy breaks ties (lower is better).
            l.time * 1_000_000L - l.accuracy.toLong()
        } ?: return failJson("location_unavailable", "No last-known location.")
        return ok {
            put("lat", loc.latitude)
            put("lng", loc.longitude)
            put("accuracyM", loc.accuracy.toDouble())
            put("altitude", loc.altitude)
            put("time", isoDate(loc.time))
            put("provider", provider)
        }
    }

    private fun readAppUsage(args: JsonObject): JsonObject {
        // Usage stats need the special PACKAGE_USAGE_STATS grant (Settings > Usage access).
        val granted = runCatching {
            val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager
            val mode = appOps?.checkOpNoThrow(
                android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), appContext.packageName,
            )
            mode == android.app.AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
        if (!granted) return permissionMissing("android.permission.PACKAGE_USAGE_STATS")
        val pkg = args.strField("key") ?: args.strField("package")
        val sinceMs = parseRangeStart(args) ?: (System.currentTimeMillis() - 86_400_000L * 7)
        val untilMs = parseRangeEnd(args) ?: System.currentTimeMillis()
        val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? android.app.usage.UsageStatsManager
            ?: return failJson("usage_unavailable", "Usage stats service unavailable.")
        val stats = runCatching {
            usm.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_BEST, sinceMs, untilMs)
        }.getOrNull().orEmpty()
        val items = mutableListOf<JsonObject>()
        for (s in stats) {
            if (pkg != null && s.packageName != pkg) continue
            items += buildJsonObject {
                put("package", s.packageName)
                put("totalTimeMs", s.totalTimeInForeground)
                put("lastUsed", isoDate(s.lastTimeUsed))
            }
        }
        return ok {
            putJsonArray("items") { items.forEach { add(it) } }
            put("count", items.size)
        }
    }

    private fun readAppStorage(args: JsonObject): JsonObject {
        val pkg = args.strField("key") ?: args.strField("package") ?: appContext.packageName
        // Real reads available without system access: APK size, target/min SDK
        // and the app's own data/cache dir sizes (own package only; other
        // apps' private dirs are not readable). StorageStatsManager /
        // cacheQuotaBytes are special-access (PACKAGE_USAGE_STATS + own-package
        // check) and reported honestly below instead of faked.
        val pm = appContext.packageManager
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            ?: return failJson("not_found", "No app with package $pkg.")
        val apkBytes = runCatching { File(info.sourceDir).length() }.getOrDefault(0L)
        val own = pkg == appContext.packageName
        val dataBytes = if (own) dirSizeBytes(appContext.dataDir) else null
        val cacheBytes = if (own) appContext.cacheDir?.let { dirSizeBytes(it) } else null
        val quotaGranted = runCatching {
            val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager
            appOps?.checkOpNoThrow(
                android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), appContext.packageName,
            ) == android.app.AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
        return ok {
            put("package", pkg)
            put("label", info.loadLabel(pm).toString())
            put("apkBytes", apkBytes)
            put("targetSdk", info.targetSdkVersion)
            put("minSdk", info.minSdkVersion)
            dataBytes?.let { put("dataBytes", it) }
            cacheBytes?.let { put("cacheBytes", it) }
            if (!own) put("hint", "Private data/cache sizes are only readable for Shiina itself; open app details for another app's storage.")
            if (!quotaGranted) put("quotaHint", "Cache-quota breakdown needs Usage access (PACKAGE_USAGE_STATS); not granted for Shiina.")
        }
    }

    private fun dirSizeBytes(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f -> if (f.isFile) total += f.length() }
        return total
    }

    private fun readApps(args: JsonObject): JsonObject {
        val query = args.strField("query") ?: args.strField("key")
        val limit = (args.intField("limit") ?: 200).coerceIn(1, 500)
        val pm = appContext.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val items = mutableListOf<JsonObject>()
        for (app in apps.sortedBy { it.loadLabel(pm).toString().lowercase() }) {
            if (items.size >= limit) break
            val label = app.loadLabel(pm).toString()
            if (query != null && !(app.packageName.contains(query, true) || label.contains(query, true))) continue
            items += buildJsonObject {
                put("package", app.packageName)
                put("label", label)
                put("system", (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0)
                put("enabled", app.enabled)
            }
        }
        return ok {
            putJsonArray("items") { items.forEach { add(it) } }
            put("count", items.size)
        }
    }

    private fun readSystemSetting(args: JsonObject): JsonObject {
        val key = args.strField("key") ?: return failJson("missing_key", "Setting key is required.")
        val ns = (args.strField("type") ?: "system").lowercase()
        val resolver = appContext.contentResolver
        val value: String? = runCatching {
            when (ns) {
                "secure" -> Settings.Secure.getString(resolver, key)
                "global" -> Settings.Global.getString(resolver, key)
                else -> Settings.System.getString(resolver, key)
            }
        }.getOrNull()
        return ok {
            put("key", key)
            put("namespace", ns)
            if (value == null) put("value", null as String?) else put("value", value)
            put("found", value != null)
        }
    }

    private fun readNotifications(args: JsonObject): JsonObject {
        // DeviceAccess is the authoritative granted check (enabled_notification_listeners
        // + NotificationManagerCompat); the running-listener instance can lag a
        // bind, so use DeviceAccess for the permission verdict and the listener
        // snapshot only for the rows themselves.
        if (!DeviceAccess.notificationAccessEnabled(appContext)) {
            return failJson("permission_missing", "Notification listener access is not granted for Shiina.")
        }
        if (!ShiinaNotificationListener.isEnabled()) {
            return failJson("permission_missing", "Notification listener is granted but not connected yet; wait a moment and retry.")
        }
        val query = args.strField("query")
        val limit = (args.intField("limit") ?: 50).coerceIn(1, 500)
        val records = ShiinaNotificationListener.snapshot()
        val items = mutableListOf<JsonObject>()
        for (r in records) {
            if (items.size >= limit) break
            if (query != null && !((r.title?.contains(query, true) == true) || (r.text?.contains(query, true) == true) || r.packageName.contains(query, true))) continue
            items += buildJsonObject {
                put("id", r.key)
                put("package", r.packageName)
                r.title?.let { put("title", it) }
                r.text?.let { put("text", it) }
                put("time", isoDate(r.postTimeMs)); put("timeMs", r.postTimeMs)
            }
        }
        return ok {
            putJsonArray("items") { items.forEach { add(it) } }
            put("count", items.size)
        }
    }

    // ---------------------------------------------------------------- writes

    private fun writeSmsInsert(args: JsonObject): JsonObject {
        // Direct Telephony insert needs default-SMS-app role on modern Android; without it the provider rejects. Report honestly.
        if (!isDefaultSmsApp()) {
            return failJson("permission_missing", "Inserting SMS needs Shiina to be the default SMS app.")
        }
        val fields = args.objField("fields") ?: return failJson("missing_fields", "fields {address, body, box, date} is required.")
        val address = fields.strField("address") ?: return failJson("missing_address", "address is required.")
        val body = fields.strField("body") ?: return failJson("missing_body", "body is required.")
        val box = (fields.strField("box") ?: "inbox").lowercase()
        val date = fields.longField("date") ?: System.currentTimeMillis()
        val uri = when (box) {
            "sent" -> Telephony.Sms.Sent.CONTENT_URI
            "draft" -> Telephony.Sms.Draft.CONTENT_URI
            else -> Telephony.Sms.Inbox.CONTENT_URI
        }
        val before = ok { }
        val inserted = runCatching {
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, address)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, date)
                put(Telephony.Sms.READ, 1)
            }
            appContext.contentResolver.insert(uri, values)
        }.getOrNull()
        if (inserted == null) return failJson("sms_insert_failed", "The SMS provider did not accept the insert.")
        val row = querySmsRow(inserted.lastPathSegment ?: "") 
        val after = if (row != null) buildJsonObject { smsRowJson(row.toMutableMap()) } else null
        return writeResult(before = before, after = after, verified = row != null) {
            put("uri", inserted.toString())
            row?.let { put("item", buildJsonObject { smsRowJson(it.toMutableMap()) }) }
        }
    }

    private fun isDefaultSmsApp(): Boolean {
        val pkg = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = appContext.getSystemService(android.app.role.RoleManager::class.java)
                if (rm?.isRoleAvailable(android.app.role.RoleManager.ROLE_SMS) == true) {
                    rm.isRoleHeld(android.app.role.RoleManager.ROLE_SMS)
                } else false
            } else {
                @Suppress("DEPRECATION") Telephony.Sms.getDefaultSmsPackage(appContext) == appContext.packageName
            }
        }.getOrDefault(false)
        return pkg
    }

    private fun writeSmsMarkRead(args: JsonObject): JsonObject {
        if (!isDefaultSmsApp()) return failJson("permission_missing", "Marking SMS read needs Shiina to be the default SMS app.")
        val id = args.strField("id") ?: return failJson("missing_id", "message id is required.")
        val before = querySmsRow(id)
        val updated = runCatching {
            val values = ContentValues().apply { put(Telephony.Sms.READ, 1) }
            appContext.contentResolver.update(
                Telephony.Sms.CONTENT_URI, values, "${Telephony.Sms._ID} = ?", arrayOf(id),
            )
        }.getOrDefault(0)
        val after = querySmsRow(id)
        return writeResult(
            before = before?.let { buildJsonObject { smsRowJson(it.toMutableMap()) } },
            after = after?.let { buildJsonObject { smsRowJson(it.toMutableMap()) } },
            verified = updated > 0 && (after?.get("read") as? Boolean) == true,
        ) { put("updated", updated) }
    }

    private fun writeSmsDelete(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.READ_SMS)) return permissionMissing("READ_SMS")
        if (!isDefaultSmsApp()) return failJson("permission_missing", "Deleting SMS needs Shiina to be the default SMS app.")
        val id = args.strField("id") ?: return failJson("missing_id", "message id is required.")
        val before = querySmsRow(id)
        val deleted = runCatching {
            appContext.contentResolver.delete(
                Telephony.Sms.CONTENT_URI, "${Telephony.Sms._ID} = ?", arrayOf(id),
            )
        }.getOrDefault(0)
        val after = querySmsRow(id)
        return writeResult(
            before = before?.let { buildJsonObject { smsRowJson(it.toMutableMap()) } },
            after = after?.let { buildJsonObject { smsRowJson(it.toMutableMap()) } },
            verified = deleted > 0 && after == null,
        ) { put("deleted", deleted) }
    }

    private fun writeCallLogDelete(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.WRITE_CALL_LOG)) return permissionMissing("WRITE_CALL_LOG")
        val id = args.strField("id") ?: return failJson("missing_id", "call log id is required.")
        val deleted = runCatching {
            appContext.contentResolver.delete(CallLog.Calls.CONTENT_URI, "${CallLog.Calls._ID} = ?", arrayOf(id))
        }.getOrDefault(0)
        return writeResult(before = null, after = null, verified = deleted > 0) { put("deleted", deleted) }
    }

    private fun writeContactSave(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.WRITE_CONTACTS)) return permissionMissing("WRITE_CONTACTS")
        val fields = args.objField("fields") ?: return failJson("missing_fields", "fields {name, phones[], emails[], org, note} is required.")
        val name = fields.strField("name") ?: return failJson("missing_name", "name is required.")
        val phones = fields.strArrayField("phones")
        val emails = fields.strArrayField("emails")
        val org = fields.strField("org")
        val note = fields.strField("note")
        val id = args.strField("id")
        val existing = id?.let { contactDetail(it) }
        val savedId = runCatching {
            if (id != null) {
                updateContact(id, name, phones, emails, org, note)
                id
            } else {
                insertContact(name, phones, emails, org, note)
            }
        }.getOrNull() ?: return failJson("contact_save_failed", "The contacts provider did not save the contact.")
        val after = contactDetail(savedId)
        return writeResult(
            before = existing,
            after = after,
            verified = after != null && ((after["name"] as? JsonPrimitive)?.contentOrNull == name),
        ) {
            put("id", savedId)
            after?.let { put("contact", it) }
        }
    }

    private fun insertContact(name: String, phones: List<String>, emails: List<String>, org: String?, note: String?): String? {
        val ops = ArrayList<android.content.ContentProviderOperation>()
        ops += android.content.ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
            .build()
        ops += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
            .build()
        phones.forEach { number ->
            ops += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                .build()
        }
        emails.forEach { email ->
            ops += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Email.DATA, email)
                .build()
        }
        org?.let {
            ops += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, it)
                .build()
        }
        note?.let {
            ops += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Note.NOTE, it)
                .build()
        }
        val results = appContext.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        val uri = results.firstOrNull()?.uri ?: return null
        // Raw contact id -> contact id via lookup.
        val rawId = uri.lastPathSegment ?: return null
        var contactId: String? = null
        appContext.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts.CONTACT_ID),
            "${ContactsContract.RawContacts._ID} = ?", arrayOf(rawId), null,
        )?.use { c -> if (c.moveToFirst()) contactId = c.getLong(0).toString() }
        return contactId ?: rawId
    }

    private fun updateContact(id: String, name: String, phones: List<String>, emails: List<String>, org: String?, note: String?) {
        // Update display name only (full rewrite via batch is complex; do name + replace phones/emails best-effort).
        val ops = ArrayList<android.content.ContentProviderOperation>()
        ops += android.content.ContentProviderOperation.newUpdate(
            ContactsContract.Data.CONTENT_URI.buildUpon()
                .appendQueryParameter("directory", "default")
                .build()
        )
            .withSelection("${ContactsContract.CommonDataKinds.StructuredName.CONTACT_ID} = ?", arrayOf(id))
            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
            .build()
        // IMP-144: delete existing phone/email rows for this contact.
        // (The old delete URI appended the content-uri string as a query
        // parameter, which never matched anything.)
        // IMP-144: the subquery FROM clause must name the SQLite table
        // ("raw_contacts"), not the content URI: a content:// URI there is
        // invalid SQL and applyBatch threw (no SQLiteException-safe path).
        ops += android.content.ContentProviderOperation.newDelete(
            ContactsContract.Data.CONTENT_URI,
        )
            .withSelection(
                "${ContactsContract.Data.RAW_CONTACT_ID} IN (SELECT ${ContactsContract.RawContacts.TABLE_NAME}._ID FROM ${ContactsContract.RawContacts.TABLE_NAME} WHERE ${ContactsContract.RawContacts.TABLE_NAME}.${ContactsContract.RawContacts.CONTACT_ID} = ?) AND ${ContactsContract.Data.MIMETYPE} IN (?,?)",
                arrayOf(id, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE),
            )
            .build()
        // Raw contact id for inserts:
        var rawId: String? = null
        appContext.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID} = ?", arrayOf(id), null,
        )?.use { c -> if (c.moveToFirst()) rawId = c.getLong(0).toString() }
        val rid = rawId ?: return
        phones.forEach { number ->
            ops += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValue(ContactsContract.Data.RAW_CONTACT_ID, rid.toLong())
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                .build()
        }
        emails.forEach { email ->
            ops += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValue(ContactsContract.Data.RAW_CONTACT_ID, rid.toLong())
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Email.DATA, email)
                .build()
        }
        appContext.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
    }

    private fun writeContactDelete(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.WRITE_CONTACTS)) return permissionMissing("WRITE_CONTACTS")
        val id = args.strField("id") ?: return failJson("missing_id", "contact id is required.")
        val before = contactDetail(id)
        val deleted = runCatching {
            appContext.contentResolver.delete(
                ContactsContract.Contacts.CONTENT_URI.buildUpon()
                    .appendPath(id)
                    .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "false")
                    .build(),
                null, null,
            )
        }.getOrDefault(0)
        val after = contactDetail(id)
        return writeResult(before = before, after = after, verified = deleted > 0 && after == null) {
            put("deleted", deleted)
        }
    }

    private fun writeCalendarSave(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.WRITE_CALENDAR)) return permissionMissing("WRITE_CALENDAR")
        val fields = args.objField("fields") ?: return failJson("missing_fields", "fields {title, start, end, all_day, location, description, reminder_minutes} is required.")
        val title = fields.strField("title") ?: return failJson("missing_title", "title is required.")
        val startMs = parseDateTime(fields.strField("start")) ?: return failJson("invalid_start", "start must be ISO date/time or epoch ms.")
        val endMs = fields.strField("end")?.let { parseDateTime(it) } ?: (startMs + 3_600_000L)
        val allDay = fields.boolField("all_day") ?: fields.boolField("allDay") ?: false
        val location = fields.strField("location")
        val description = fields.strField("description")
        val reminderMinutes = fields.intField("reminder_minutes") ?: fields.intField("reminderMinutes")
        val id = args.strField("id")
        val before = id?.let { calendarEventById(it) }
        val calId = pickWritableCalendarId() ?: return failJson("no_calendar", "No writable calendar was found.")
        val values = ContentValues().apply {
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            description?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        }
        val savedId: String = if (id != null) {
            val updated = runCatching {
                appContext.contentResolver.update(
                    CalendarContract.Events.CONTENT_URI, values,
                    "${CalendarContract.Events._ID} = ?", arrayOf(id),
                )
            }.getOrDefault(0)
            if (updated == 0) return failJson("calendar_save_failed", "Calendar update wrote 0 rows.")
            id
        } else {
            val uri = runCatching { appContext.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) }.getOrNull()
                ?: return failJson("calendar_save_failed", "Calendar insert failed.")
            uri.lastPathSegment ?: return failJson("calendar_save_failed", "Calendar insert returned no id.")
        }
        reminderMinutes?.let { minutes ->
            runCatching {
                val remValues = ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, savedId.toLong())
                    put(CalendarContract.Reminders.MINUTES, minutes)
                    put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                }
                appContext.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, remValues)
            }
        }
        val after = calendarEventById(savedId)
        return writeResult(before = before, after = after, verified = after != null) {
            put("id", savedId)
            after?.let { put("event", it) }
        }
    }

    private fun calendarEventById(id: String): JsonObject? {
        val projection = arrayOf(
            CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND, CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.EVENT_LOCATION, CalendarContract.Events.DESCRIPTION,
        )
        appContext.contentResolver.query(
            CalendarContract.Events.CONTENT_URI, projection,
            "${CalendarContract.Events._ID} = ?", arrayOf(id), null,
        )?.use { c ->
            if (!c.moveToFirst()) return null
            return buildJsonObject {
                put("id", id)
                put("title", c.getString(0).orEmpty())
                put("start", isoDate(c.getLong(1))); put("startMs", c.getLong(1))
                put("end", isoDate(c.getLong(2))); put("endMs", c.getLong(2))
                put("allDay", c.getInt(3) == 1)
                c.getString(4)?.let { put("location", it) }
                c.getString(5)?.let { put("description", it) }
            }
        }
        return null
    }

    private fun pickWritableCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        appContext.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI, projection,
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), null,
        )?.use { c -> if (c.moveToFirst()) return c.getLong(0) }
        return null
    }

    private fun writeCalendarDelete(args: JsonObject): JsonObject {
        if (!hasPermission(Manifest.permission.WRITE_CALENDAR)) return permissionMissing("WRITE_CALENDAR")
        val id = args.strField("id") ?: return failJson("missing_id", "event id is required.")
        val before = calendarEventById(id)
        val deleted = runCatching {
            appContext.contentResolver.delete(CalendarContract.Events.CONTENT_URI, "${CalendarContract.Events._ID} = ?", arrayOf(id))
        }.getOrDefault(0)
        val after = calendarEventById(id)
        return writeResult(before = before, after = after, verified = deleted > 0 && after == null) {
            put("deleted", deleted)
        }
    }

    private fun writeSystemSetting(args: JsonObject): JsonObject {
        val key = args.strField("key") ?: args.strField("target") ?: return failJson("missing_key", "Setting key is required.")
        val ns = (args.strField("type") ?: "system").lowercase()
        val value = args.strField("value") ?: return failJson("missing_value", "value is required.")
        val resolver = appContext.contentResolver
        val before = runCatching {
            when (ns) {
                "secure" -> Settings.Secure.getString(resolver, key)
                "global" -> Settings.Global.getString(resolver, key)
                else -> Settings.System.getString(resolver, key)
            }
        }.getOrNull()
        val okWrite = runCatching {
            when (ns) {
                "secure" -> Settings.Secure.putString(resolver, key, value)
                "global" -> Settings.Global.putString(resolver, key, value)
                else -> Settings.System.putString(resolver, key, value)
            }
        }.getOrDefault(false)
        if (!okWrite) {
            return failJson("permission_missing", "This setting cannot be written by apps (needs WRITE_SECURE_SETTINGS/WRITE_SETTINGS system access). Read it with phone_data_read kind=system_setting, or change it in system Settings.")
        }
        val after = runCatching {
            when (ns) {
                "secure" -> Settings.Secure.getString(resolver, key)
                "global" -> Settings.Global.getString(resolver, key)
                else -> Settings.System.getString(resolver, key)
            }
        }.getOrNull()
        return writeResult(before = before, after = after, verified = after == value) {
            put("key", key); put("namespace", ns)
        }
    }

    private suspend fun writeToggle(args: JsonObject): JsonObject {
        val target = (args.strField("target") ?: args.strField("key") ?: "").lowercase()
        val op = (args.strField("op") ?: args.strField("value") ?: "").lowercase()
        if (target.isBlank()) return failJson("missing_target", "Toggle name is required (wifi, bluetooth, mobile_data, airplane, location, nfc, dnd, auto_rotate).")
        val wantOn = op == "on" || op == "true" || op == "1"
        val wantOff = op == "off" || op == "false" || op == "0"
        if (!wantOn && !wantOff) {
            // op might be the value itself for screen/toggle; treat unknown as unsupported.
            return failJson("unsupported_op", "op must be on or off for toggle.")
        }
        return when (target) {
            "wifi" -> toggleWifi(wantOn)
            "bluetooth" -> toggleBluetooth(wantOn)
            "mobile_data" -> failJson("unsupported", "Mobile data cannot be toggled by apps without system permission. Open Settings > Network to change it.")
            "airplane" -> failJson("unsupported", "Airplane mode cannot be toggled by apps without system permission. Open Settings > Network to change it.")
            "location" -> {
                if (openOnAgentScreen(Settings.ACTION_LOCATION_SOURCE_SETTINGS, null)) {
                    ok { put("target", target); put("opened", true); put("hint", "Location services page opened; toggle it there.") }
                } else {
                    failJson("open_failed", "Could not open location settings.")
                }
            }
            "nfc" -> {
                if (openOnAgentScreen(Settings.ACTION_NFC_SETTINGS, null)) {
                    ok { put("target", target); put("opened", true); put("hint", "NFC settings opened; toggle it there.") }
                } else {
                    failJson("open_failed", "Could not open NFC settings.")
                }
            }
            "dnd" -> toggleDnd(wantOn)
            "auto_rotate" -> {
                val resolver = appContext.contentResolver
                val before = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0)
                if (!Settings.System.canWrite(appContext)) {
                    return failJson("permission_missing", "Auto-rotate write needs the Modify system settings (WRITE_SETTINGS) grant; grant it in Settings > Special app access > Modify system settings.")
                }
                val okWrite = runCatching {
                    Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, if (wantOn) 1 else 0)
                }.getOrDefault(false)
                if (!okWrite) return failJson("permission_missing", "Auto-rotate write needs WRITE_SETTINGS.")
                val after = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0)
                writeResult(before = before.toString(), after = after.toString(), verified = after == if (wantOn) 1 else 0) {
                    put("target", target)
                }
            }
            else -> failJson("unsupported_kind", "Unknown toggle: $target")
        }
    }

    private suspend fun toggleWifi(wantOn: Boolean): JsonObject {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return failJson("unsupported", "Wi-Fi service unavailable.")
        val before = runCatching { wifi.isWifiEnabled }.getOrDefault(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // setWifiEnabled is deprecated and returns false for apps since API 29.
            @Suppress("DEPRECATION")
            val result = runCatching { wifi.setWifiEnabled(wantOn) }.getOrDefault(false)
            if (!result) {
                // Open the Wi-Fi panel (legal without system permission) and say so honestly.
                openOnAgentScreen(Settings.Panel.ACTION_WIFI, null)
                return failJson("unsupported", "Apps cannot toggle Wi-Fi directly since Android 10. The Wi-Fi panel was opened; toggle Wi-Fi there.")
            }
        } else {
            @Suppress("DEPRECATION")
            val result = wifi.setWifiEnabled(wantOn)
            if (!result) return failJson("wifi_toggle_failed", "Wi-Fi toggle was rejected.")
        }
        val after = runCatching { wifi.isWifiEnabled }.getOrDefault(before)
        return writeResult(before = before.toString(), after = after.toString(), verified = after == wantOn) {
            put("target", "wifi")
        }
    }

    private suspend fun toggleBluetooth(wantOn: Boolean): JsonObject {
        val bt = BluetoothAdapter.getDefaultAdapter() ?: return failJson("unsupported", "Bluetooth is not supported on this device.")
        val before = runCatching { bt.isEnabled }.getOrDefault(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
        ) {
            return failJson("permission_missing", "BLUETOOTH_CONNECT is needed to toggle Bluetooth.")
        }
        @Suppress("DEPRECATION")
        val result = runCatching { if (wantOn) bt.enable() else bt.disable() }.getOrDefault(false)
        if (!result) {
            openOnAgentScreen(Settings.ACTION_BLUETOOTH_SETTINGS, null)
            return failJson("unsupported", "Apps cannot toggle Bluetooth directly. Bluetooth settings were opened; toggle it there.")
        }
        val after = runCatching { bt.isEnabled }.getOrDefault(before)
        return writeResult(before = before.toString(), after = after.toString(), verified = after == wantOn) {
            put("target", "bluetooth")
        }
    }

    private fun toggleDnd(wantOn: Boolean): JsonObject {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            ?: return failJson("unsupported", "Notification service unavailable.")
        val access = runCatching { nm.isNotificationPolicyAccessGranted }.getOrDefault(false)
        if (!access) {
            return failJson("permission_missing", "Do-not-disturb access is not granted for Shiina. Grant it in Settings > DND access.")
        }
        val before = nm.currentInterruptionFilter != android.app.NotificationManager.INTERRUPTION_FILTER_ALL
        val targetFilter = if (wantOn) android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
        else android.app.NotificationManager.INTERRUPTION_FILTER_ALL
        return runCatching {
            nm.setInterruptionFilter(targetFilter)
            val after = nm.currentInterruptionFilter != android.app.NotificationManager.INTERRUPTION_FILTER_ALL
            writeResult(before = before.toString(), after = after.toString(), verified = after == wantOn) {
                put("target", "dnd")
            }
        }.getOrElse { failJson("dnd_failed", it.message ?: "DND toggle failed.") }
    }

    private suspend fun writeApp(args: JsonObject): JsonObject {
        val op = (args.strField("op") ?: "").lowercase()
        val target = args.strField("target") ?: args.strField("key") ?: args.strField("package") ?: ""
        if (target.isBlank()) return failJson("missing_target", "Package name (target) is required.")
        return when (op) {
            "uninstall" -> {
                if (openOnAgentScreen(Intent.ACTION_DELETE, "package:$target")) {
                    ok {
                        put("target", target); put("op", op); put("opened", true)
                        put("hint", "System uninstall confirmation opened; the app is removed only if you confirm there.")
                    }
                } else {
                    failJson("open_failed", "Could not open uninstall.")
                }
            }
            "clear_data" -> {
                if (openOnAgentScreen(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$target")) {
                    ok {
                        put("target", target); put("op", op); put("opened", true)
                        put("hint", "App details opened; clear storage there. Direct clear needs system access.")
                    }
                } else {
                    failJson("open_failed", "Could not open app details.")
                }
            }
            "force_stop", "disable", "enable" -> {
                // Direct force-stop/disable needs system/shell (PackageManager
                // is signature-level for other apps). Open the app-details page
                // where the user confirms it — never claim executed.
                if (openOnAgentScreen(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$target")) {
                    ok {
                        put("target", target); put("op", op); put("opened", true)
                        put("hint", "App details opened; $op there. Direct $op needs system access, so Shiina did not execute it.")
                    }
                } else {
                    failJson("open_failed", "Could not open app details.")
                }
            }
            "grant", "revoke" -> {
                val perm = args.strField("value") ?: args.strField("permission") ?: ""
                if (perm.isBlank()) return failJson("missing_permission", "permission name is required in value.")
                // Runtime grants for another app are not legal via public API; open details.
                if (openOnAgentScreen(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$target")) {
                    ok {
                        put("target", target); put("op", op); put("permission", perm); put("opened", true)
                        put("hint", "App details opened; change the permission there. Apps cannot grant for others.")
                    }
                } else {
                    failJson("open_failed", "Could not open app details.")
                }
            }
            else -> failJson("unsupported_op", "Unknown app op: $op")
        }
    }

    private fun writeScreen(args: JsonObject): JsonObject {
        val op = (args.strField("op") ?: args.strField("value") ?: "").lowercase()
        val resolver = appContext.contentResolver
        return when (op) {
            "lock" -> {
                val dm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                val locked = runCatching {
                    // lockNow needs device-owner/profile-owner; apps get SecurityException otherwise.
                    dm?.lockNow()
                    true
                }.getOrDefault(false)
                if (!locked) failJson("unsupported", "Locking the screen needs device-owner access.")
                else ok { put("locked", true) }
            }
            "brightness" -> {
                val value = args.strField("value")?.toIntOrNull()
                    ?: args.intField("value")
                    ?: return failJson("missing_value", "brightness 0-255 is required in value.")
                val before = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1)
                val canWrite = Settings.System.canWrite(appContext)
                if (!canWrite) {
                    return failJson("permission_missing", "Modify system settings (WRITE_SETTINGS) is not granted.")
                }
                val okWrite = runCatching {
                    Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value.coerceIn(0, 255))
                }.getOrDefault(false)
                if (!okWrite) return failJson("brightness_failed", "Brightness write was rejected.")
                val after = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1)
                writeResult(before = before.toString(), after = after.toString(), verified = after == value.coerceIn(0, 255)) {
                    put("brightness", after)
                }
            }
            "on", "off" -> failJson("unsupported", "Turning the screen on/off needs system permission.")
            else -> failJson("unsupported_op", "Unknown screen op: $op (expected lock or brightness).")
        }
    }

    // ------------------------------------------------------------- permission

    /**
     * P127: report the real runtime-permission state for [permissions].
     * Apps cannot self-grant at runtime without an Activity request (and
     * signature/system permissions can never be granted this way), so this
     * never claims a grant it did not make: each entry is the authoritative
     * `checkSelfPermission` result, `ok` is true only when every listed
     * permission is already granted, and the message points core at the
     * fallback — operating the app UI (accessibility) for anything missing.
     * There is no helper/shell in Shiina, so the Shiina `PhoneDataAutoGrant`
     * one-go grant through the helper is honestly not available here.
     */
    fun grantPermissions(permissions: List<String>): JsonObject {
        val results = buildJsonObject {
            permissions.forEach { perm ->
                put(perm, JsonPrimitive(hasPermission(perm)))
            }
        }
        val allGranted = permissions.all { hasPermission(it) }
        return buildJsonObject {
            put("ok", allGranted)
            put("granted", results)
            if (!allGranted) {
                put("error", "permission_missing")
                put("message", "Not all permissions are granted; operate the app UI for the missing ones.")
            }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- helpers

    private fun ok(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject { put("ok", true); block() }

    private fun failJson(error: String, message: String): JsonObject = buildJsonObject {
        put("ok", false); put("error", error); put("message", message)
    }

    private fun permissionMissing(what: String): JsonObject =
        failJson("permission_missing", "Permission not granted: $what.")

    private fun unsupportedJson(kind: String, message: String): JsonObject = buildJsonObject {
        put("ok", false); put("error", "unsupported"); put("kind", kind); put("message", message)
    }

    private fun writeResult(
        before: Any?,
        after: Any?,
        verified: Boolean,
        extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {},
    ): JsonObject = buildJsonObject {
        put("ok", true)
        put("changed", before?.toString() != after?.toString())
        put("verified", verified)
        before?.let {
            when (it) {
                is JsonObject -> put("before", it)
                is String -> put("before", it)
                else -> put("before", it.toString())
            }
        }
        after?.let {
            when (it) {
                is JsonObject -> put("after", it)
                is String -> put("after", it)
                else -> put("after", it.toString())
            }
        }
        extra()
    }

    private fun JsonObject.strField(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.intField(name: String): Int? =
        (this[name] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.longField(name: String): Long? =
        (this[name] as? JsonPrimitive)?.longOrNull
            ?: (this[name] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

    private fun JsonObject.boolField(name: String): Boolean? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    private fun JsonObject.objField(name: String): JsonObject? = this[name] as? JsonObject

    private fun JsonObject.strArrayField(name: String): List<String> {
        val arr = this[name] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }

    private fun parseRangeStart(args: JsonObject): Long? {
        val from = args.strField("from") ?: return null
        return parseDateTime(from)
    }

    private fun parseRangeEnd(args: JsonObject): Long? {
        val to = args.strField("to") ?: return null
        val parsed = parseDateTime(to) ?: return null
        // Date-only end includes the whole day.
        return if (to.length == 10) parsed + 86_400_000L - 1 else parsed
    }

    private fun parseDateTime(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim()
        t.toLongOrNull()?.let { return it }
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mmXXX", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm",
            "yyyy-MM-dd",
        )
        for (pattern in formats) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = if (pattern.endsWith("'Z'")) TimeZone.getTimeZone("UTC") else TimeZone.getDefault()
                    isLenient = false
                }
                val date: Date = fmt.parse(t) ?: continue
                return date.time
            } catch (_: Exception) { /* try next */ }
        }
        // ISO instant fallback (java.time is available on API 26+; minSdk 29).
        return runCatching {
            java.time.Instant.parse(t).toEpochMilli()
        }.getOrElse {
            runCatching { java.time.LocalDateTime.parse(t).atZone(java.util.TimeZone.getDefault().toZoneId()).toInstant().toEpochMilli() }
                .getOrElse { runCatching { java.time.LocalDate.parse(t).atStartOfDay(java.util.TimeZone.getDefault().toZoneId()).toInstant().toEpochMilli() }.getOrNull() }
        }
    }

    private fun isoDate(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US)
        fmt.timeZone = TimeZone.getDefault()
        return fmt.format(Date(ms))
    }
}

/**
 * Media importer for `copy_media_to_workspace`: copies a MediaStore item
 * (by id or content uri) into the task workspace inbox through the core
 * WorkspaceFileGate, returning the sandbox path (`/workspace/inbox/…`)
 * the caller reads back — never a host path.
 * Wired only when a sandbox port exists; see ChatLoopRunner.
 */
class AndroidMediaImporter(private val context: Context) :
    com.example.shiina.core.cap.phonedata.MediaImporter {

    private val appContext = context.applicationContext

    override suspend fun import(id: String, workspace: String): com.example.shiina.core.workspace.DeviceFileImport =
        withContext(Dispatchers.IO) {
            // Air the real permission first: on this phone the readable grant is
            // READ_EXTERNAL_STORAGE (API 29), not the READ_MEDIA_* pair, and a
            // silent denial used to surface as a generic "copy_failed".
            if (!mediaReadable()) throw SecurityException("permission_missing")
            val uri = parseMediaUri(id) ?: throw IllegalArgumentException("Unknown media id: $id")
            val resolver = appContext.contentResolver
            val root = SandboxWorkspaceDirs.dirFor(appContext, workspace)
            val gate = com.example.shiina.files.AndroidFdSys.gate
            val displayName = workspaceSafeName(queryDisplayName(uri) ?: "media_${System.currentTimeMillis()}")
            val (actual, g) = gate.createNumbered(root, "inbox", displayName)
            try {
                val input = try {
                    resolver.openInputStream(uri)
                } catch (e: java.io.FileNotFoundException) {
                    // MediaStore answers a denied read with "file not found".
                    if (!mediaReadable()) throw SecurityException("permission_missing")
                    throw IllegalStateException("Could not open $id: ${e.message ?: "not found"}")
                } ?: throw IllegalStateException("Could not open media: $id")
                input.use { input ->
                    g.output().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                com.example.shiina.core.workspace.DeviceFileImport(
                    "${com.example.shiina.core.workspace.SandboxPaths.WORKSPACE}/inbox/$actual",
                    g.currentSize(),
                )
            } catch (e: Throwable) {
                runCatching { g.delete() }
                throw e
            } finally {
                g.close()
            }
        }

    /** True when this build may read the user's media on this Android version. */
    private fun mediaReadable(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        // IMP-113: API 34+ selected-photos-only grant also counts as readable
        // (MediaStore/openInputStream then see only the selected items).
        granted(Manifest.permission.READ_MEDIA_IMAGES) ||
            granted(Manifest.permission.READ_MEDIA_VIDEO) ||
            granted(Manifest.permission.READ_MEDIA_AUDIO) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
    } else {
        granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Accepts what the read tools hand back: a content uri, a `file://` uri, a
     * bare MediaStore id, or a plain path from the file listing (which scoped
     * storage forbids opening directly, so it is resolved through MediaStore).
     */
    private fun parseMediaUri(id: String): Uri? {
        val trimmed = id.trim()
        if (trimmed.startsWith("content://")) return Uri.parse(trimmed)
        if (trimmed.startsWith("file://")) {
            return fromPath(Uri.decode(trimmed.removePrefix("file://"))) ?: Uri.parse(trimmed)
        }
        if (trimmed.startsWith("/")) return fromPath(trimmed)
        // Bare numeric id: try images, then video, then audio.
        val numeric = trimmed.toLongOrNull() ?: return null
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            .forEach { base ->
                val uri = Uri.withAppendedPath(base, numeric.toString())
                val open = runCatching {
                    appContext.contentResolver.openFileDescriptor(uri, "r")?.close()
                    true
                }
                open.onFailure { e ->
                    // A denied read is a permission answer, not "this id is gone".
                    if (e is SecurityException) throw SecurityException("permission_missing")
                }
                if (open.getOrDefault(false)) return uri
            }
        return null
    }

    /** The MediaStore row for an absolute path (DATA is still readable with storage access on API 29). */
    private fun fromPath(path: String): Uri? {
        val uri = runCatching {
            appContext.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DATA} = ?",
                arrayOf(path),
                null,
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
        }.getOrNull() ?: return null
        return Uri.withAppendedPath(MediaStore.Files.getContentUri("external"), uri.toString())
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return Uri.decode(uri.lastPathSegment ?: "")
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)
            }
        }
        return null
    }
}

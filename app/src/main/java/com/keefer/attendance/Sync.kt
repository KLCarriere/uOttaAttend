package com.keefer.attendance

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.room.InvalidationTracker
import androidx.room.RoomDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime

/** Phase 1: the phone is the source of truth; "Sync" uploads a full snapshot that the website reads. */
object Sync {
    /** Uploads the snapshot. Returns a short success message, or throws with a readable reason. */
    suspend fun push(ctx: Context): String = try { pushOnce(ctx) } catch (e: Exception) {
        Prefs.setSyncError(ctx, e.message ?: "failed"); throw e
    }

    private suspend fun pushOnce(ctx: Context): String = withContext(Dispatchers.IO) {
        val token = Prefs.syncToken(ctx).trim()
        require(token.isNotEmpty()) { "enter your sync token first" }
        val base = Prefs.syncUrl(ctx).trim().trimEnd('/')
        require(base.startsWith("https://")) { "the address must start with https://" }

        // First take in anything you changed on the website, so the upload below includes it.
        val applied = WebEdits.pull(ctx)

        val body = Backup.snapshotJson(ctx).toByteArray(Charsets.UTF_8)
        val conn = URL("$base/api/snapshot").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "PUT"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("X-Applied-Upto", Prefs.appliedSeq(ctx).toString())   // lets the server clear those edits
            conn.outputStream.use { it.write(body) }
            when (val code = conn.responseCode) {
                200 -> {
                    val counts = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONObject("counts")
                    Prefs.setLastSync(ctx, LocalDateTime.now().toString())
                    Prefs.setSyncError(ctx, "")
                    "Synced ${counts?.optInt("occurrences") ?: 0} classes" + if (applied > 0) ", applied $applied web edit${if (applied == 1) "" else "s"}" else ""
                }
                401 -> error("wrong token (401)")
                413 -> error("too much data for the server (413)")
                else -> error("the server answered $code")
            }
        } finally {
            conn.disconnect()
        }
    }
}


/** Automatic uploads: a few seconds after any change, when the app opens, and after notification answers. */
object AutoSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val lock = Mutex()

    fun enabled(ctx: Context) = Prefs.autoSync(ctx) && Prefs.syncToken(ctx).isNotBlank()

    /** Waits a moment so a burst of edits becomes one upload. */
    fun request(ctx: Context, waitMs: Long = 4000) {
        val app = ctx.applicationContext
        if (!enabled(app)) return
        job?.cancel()
        job = scope.launch { delay(waitMs); pushNow(app) }
    }

    /** Uploads right away (receivers use this, since the process may be stopped soon). Never throws. */
    suspend fun pushNow(ctx: Context) {
        val app = ctx.applicationContext
        if (!enabled(app)) return
        lock.withLock { runCatching { Sync.push(app) } }
    }

    /** Called once when the database is created: a change to any table schedules an upload. */
    fun watch(db: RoomDatabase, ctx: Context) {
        val app = ctx.applicationContext
        db.invalidationTracker.addObserver(
            object : InvalidationTracker.Observer("terms", "courses", "meetings", "occurrences", "off_periods", "miss_limits") {
                override fun onInvalidated(tables: Set<String>) { request(app) }
            }
        )
    }
}

/** Settings section: server address, token, and the Sync button. */
@Composable
fun SyncSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(Prefs.syncUrl(ctx)) }
    var token by remember { mutableStateOf(Prefs.syncToken(ctx)) }
    var last by remember { mutableStateOf(Prefs.lastSync(ctx)) }
    var auto by remember { mutableStateOf(Prefs.autoSync(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Web sync", style = MaterialTheme.typography.titleMedium)
        Text(
            "Sends a read-only copy of your calendar to your website. The token is stored only on this phone and is never part of backups.",
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            url, { url = it; Prefs.setSyncUrl(ctx, it) }, singleLine = true,
            label = { Text("Server address") }, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            token, { token = it; Prefs.setSyncToken(ctx, it); BackgroundCheck.schedule(ctx) }, singleLine = true,
            label = { Text("Sync token") }, visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Switch(checked = auto, onCheckedChange = { auto = it; Prefs.setAutoSync(ctx, it); BackgroundCheck.schedule(ctx) })
            Text("Sync automatically")
        }
        Text(
            "Uploads a few seconds after you change anything, and whenever the app opens.",
            style = MaterialTheme.typography.bodySmall
        )
        Button(enabled = !busy, onClick = {
            busy = true; msg = null
            scope.launch {
                msg = runCatching { Sync.push(ctx) }.fold({ it }, { "Sync failed: ${it.message}" })
                last = Prefs.lastSync(ctx)
                busy = false
            }
        }) { Text(if (busy) "Syncing…" else "Sync to web now") }
        msg?.let { Text(it) }
        Prefs.syncError(ctx).takeIf { it.isNotEmpty() && msg == null }?.let {
            Text("Last upload failed: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (last.isNotEmpty()) Text("Last synced: ${last.replace('T', ' ').take(16)}", style = MaterialTheme.typography.bodySmall)
    }
}
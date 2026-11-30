package com.keefer.attendance

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.keefer.attendance.ui.theme.AttendanceTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler

class MainActivity : ComponentActivity() {
    private val askNotifications = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }
    /** A screen asked for by a notification tap ("confirm" / "missed"); the UI picks it up and clears it. */
    private val requested = mutableStateOf<String?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requested.value = intent.getStringExtra("screen")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) requested.value = intent.getStringExtra("screen")   // opened from a notification?
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            Scheduler.run(applicationContext)
        }
        BackgroundCheck.schedule(applicationContext)   // keeps the 15-minute web-edits check running
        AutoSync.request(applicationContext, 1500)   // opening the app uploads the latest
        Notifier.createChannel(this)
        if (android.os.Build.VERSION.SDK_INT >= 33) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            val themeMode by Prefs.themeFlow(applicationContext).collectAsState()
            val dark = when (themeMode) { 1 -> false; 2 -> isSystemInDarkTheme(); else -> true }
            DisposableEffect(dark) {
                val bar = if (dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
                onDispose { }
            }
            AttendanceTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize()) {
                    var screen by rememberSaveable { mutableStateOf("week") }
                    var editId by rememberSaveable { mutableStateOf<Long?>(null) }
                    val focus = rememberSaveable { mutableStateOf(java.time.LocalDate.now()) }
                    val mode = rememberSaveable { mutableStateOf(1) }     // 0 = day, 1 = week, 2 = month
                    LaunchedEffect(requested.value) { requested.value?.let { screen = it; requested.value = null } }
                    BackHandler(enabled = screen != "week") {
                        screen = when (screen) {
                            "import", "daysoff", "courses" -> "settings"   // these live inside Settings
                            else -> "week"
                        }
                    }
                    when (screen) {
                        "import" -> ImportScreen(onBack = { screen = "settings" })
                        "settings" -> SettingsScreen(
                            onBack = { screen = "week" },
                            onImport = { screen = "import" },
                            onDaysOff = { screen = "daysoff" },
                            onCourses = { screen = "courses" }
                        )
                        "daysoff" -> DaysOffScreen(onBack = { screen = "settings" })
                        "confirm" -> UnconfirmedScreen(onBack = { screen = "week" })
                        "missed" -> MissedScreen(onBack = { screen = "week" })
                        "add" -> AddEventScreen(onBack = { screen = "week" })
                        "edit" -> editId?.let { EditOccurrenceScreen(it, onBack = { screen = "week" }) }
                        "stats" -> StatsScreen(onBack = { screen = "week" })
                        "courses" -> CoursesScreen(onBack = { screen = "settings" })
                        else -> CalendarScreen(
                            focus = focus,
                            mode = mode,
                            onSettings = { screen = "settings" },
                            onConfirm = { screen = "confirm" },
                            onMissed = { screen = "missed" },
                            onAdd = { screen = "add" },
                            onEdit = { editId = it; screen = "edit" },
                            onStats = { screen = "stats" }
                        )
                    }
                }
            }
        }
    }
}
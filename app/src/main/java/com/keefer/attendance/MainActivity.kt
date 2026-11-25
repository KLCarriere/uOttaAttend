package com.keefer.attendance

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.keefer.attendance.ui.theme.AttendanceTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler

class MainActivity : ComponentActivity() {
    private val askNotifications = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val am = getSystemService(android.app.AlarmManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            startActivity(android.content.Intent(
                android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                android.net.Uri.parse("package:$packageName")))
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            Scheduler.run(applicationContext)
        }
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

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    Text(
        text = "Hello $name!",
        modifier = modifier
    )
}

@Preview(showBackground = true)
@Composable
fun GreetingPreview() {
    AttendanceTheme {
        Greeting("Android")
    }
}
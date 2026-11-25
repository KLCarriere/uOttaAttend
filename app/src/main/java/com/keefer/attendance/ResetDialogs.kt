package com.keefer.attendance

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay

/**
 * Three prompts before wiping the app:
 * 1) a warning, 2) type RESET, 3) a final button that only unlocks after a 5 second countdown.
 * step 0 = nothing showing.
 */
@Composable
fun ResetDialogs(step: Int, onStep: (Int) -> Unit, onConfirm: () -> Unit) {
    when (step) {
        1 -> AlertDialog(
            onDismissRequest = { onStep(0) },
            title = { Text("Reset the whole app?") },
            text = {
                Text("This permanently deletes all your courses, classes, attendance records, notes, days off and settings. It can't be undone.")
            },
            confirmButton = { TextButton(onClick = { onStep(2) }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { onStep(0) }) { Text("Cancel") } }
        )
        2 -> {
            var typed by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { onStep(0) },
                title = { Text("Are you sure?") },
                text = {
                    Column {
                        Text("To continue, type RESET below.")
                        OutlinedTextField(typed, { typed = it }, singleLine = true)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onStep(3) }, enabled = typed.trim() == "RESET") { Text("Continue") }
                },
                dismissButton = { TextButton(onClick = { onStep(0) }) { Text("Cancel") } }
            )
        }
        3 -> {
            var left by remember { mutableStateOf(5) }
            LaunchedEffect(Unit) { while (left > 0) { delay(1000); left-- } }
            AlertDialog(
                onDismissRequest = { onStep(0) },
                title = { Text("Last chance") },
                text = { Text("Everything is erased the moment you tap the button. There is no undo.") },
                confirmButton = {
                    TextButton(onClick = onConfirm, enabled = left == 0) {
                        Text(if (left > 0) "Delete everything ($left)" else "Delete everything")
                    }
                },
                dismissButton = { TextButton(onClick = { onStep(0) }) { Text("Cancel") } }
            )
        }
    }
}

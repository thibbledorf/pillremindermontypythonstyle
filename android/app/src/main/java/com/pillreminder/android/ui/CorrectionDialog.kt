package com.pillreminder.android.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.pillreminder.android.reminder.HomeModel
import com.pillreminder.android.ui.theme.Dimens

/**
 * Confirmation for a correction (plan §4.8.7). There is no Undo, so the dialog names the
 * day and time, Cancel takes the initial focus (the keyboard / D-pad default), and the
 * confirm button is never focused first. Both buttons are at least 56 dp tall.
 * The dialog holds [key]; the engine re-validates on confirm (§4.8.5).
 */
@Composable
fun CorrectionDialog(key: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(HomeModel.correctionQuestion(key)) },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = Dimens.minTouch).focusRequester(cancelFocus),
            ) { Text("Cancel") }
            LaunchedEffect(Unit) {
                try {
                    cancelFocus.requestFocus()
                } catch (e: IllegalStateException) {
                    // Not attached yet (touch mode); nothing is focused, so nothing is default.
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = Dimens.minTouch)) {
                Text("Yes, I took them")
            }
        },
    )
}

package com.pillreminder.android.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pillreminder.android.reminder.HomeModel
import com.pillreminder.android.reminder.HomeUiState
import com.pillreminder.android.reminder.ReminderEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Home screen state as a [StateFlow] (AND-17). Every file read and every engine call runs
 * on [Dispatchers.IO]; the screen only collects [ui]. Refreshes on every engine change
 * ([ReminderEngine.version]) and when asked (resume, timer, midnight, clock or zone change).
 */
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow<HomeUiState?>(null)
    val ui: StateFlow<HomeUiState?> = _ui

    /** One-shot message for a Toast; the screen clears it with [messageShown]. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val refreshLock = Mutex()

    init {
        viewModelScope.launch { ReminderEngine.version.collect { refresh() } }
    }

    fun refresh() {
        viewModelScope.launch {
            refreshLock.withLock {
                _ui.value = withContext(Dispatchers.IO) { ReminderEngine.homeModel(getApplication()) }
            }
        }
    }

    fun messageShown() {
        _message.value = null
    }

    private fun io(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { block() }
    }

    /** "I took them" on the active card. */
    fun acknowledge() = io { ReminderEngine.acknowledge(getApplication(), "app") }

    fun snooze() = io { ReminderEngine.snooze(getApplication()) }

    /** Due or Reminding-now row. */
    fun ackDue(key: String) = io { ReminderEngine.ackDue(getApplication(), key) }

    /** Upcoming row inside the early-ack window (D9). */
    fun ackEarly(key: String) = io { ReminderEngine.acknowledgeEarly(getApplication(), key) }

    fun undoEarly(key: String) = io { ReminderEngine.undoEarlyAck(getApplication(), key) }

    /** Confirmed correction (plan §4.8.7). The engine re-validates (§4.8.5). */
    fun correct(key: String) = io {
        val result = ReminderEngine.markCorrected(getApplication(), key)
        HomeModel.correctionMessage(result)?.let { _message.value = it }
    }

    fun triggerNow() = io {
        if (!ReminderEngine.triggerNow(getApplication())) _message.value = "A reminder is already active"
    }

    /** Runs a reconcile off the main thread (app opened). */
    fun reconcile(reason: String) = io { ReminderEngine.reconcile(getApplication(), reason) }
}

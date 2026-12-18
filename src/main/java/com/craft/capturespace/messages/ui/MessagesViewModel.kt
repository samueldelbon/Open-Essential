package com.craft.capturespace.messages.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.Settings
import androidx.lifecycle.ViewModel
import com.craft.capturespace.App
import com.craft.capturespace.messages.data.MessageActionCache
import com.craft.capturespace.messages.data.MessageEntity
import com.craft.capturespace.messages.data.MessageStatus
import com.craft.capturespace.messages.service.BriefNotificationListener
import com.craft.capturespace.messages.service.MessageSnooze
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

/** Tabs of the integrated Messages inbox. */
enum class MessageTab(val label: String, val status: MessageStatus) {
    PENDING("Pendientes", MessageStatus.PENDING),
    SNOOZED("Pospuestos", MessageStatus.SNOOZED),
    DONE("Hechos", MessageStatus.DONE),
}

/** Quick snooze choices offered in the UI. */
enum class SnoozeChoice(val label: String) {
    ONE_HOUR("1 hora"),
    TONIGHT("Esta noche"),
    TOMORROW_MORNING("Mañana 9:00");

    fun resolve(now: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance()
        return when (this) {
            ONE_HOUR -> now + 3_600_000L
            TONIGHT -> {
                cal.timeInMillis = now
                cal.set(Calendar.HOUR_OF_DAY, 21)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                if (cal.timeInMillis <= now) {
                    cal.timeInMillis = now
                    cal.set(Calendar.HOUR_OF_DAY, 23)
                    cal.set(Calendar.MINUTE, 59)
                    cal.set(Calendar.SECOND, 0)
                    cal.set(Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis <= now) {
                    cal.timeInMillis = now
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                    cal.set(Calendar.HOUR_OF_DAY, 9)
                    cal.set(Calendar.MINUTE, 0)
                    cal.set(Calendar.SECOND, 0)
                    cal.set(Calendar.MILLISECOND, 0)
                }
                cal.timeInMillis
            }
            TOMORROW_MORNING -> {
                cal.timeInMillis = now
                cal.add(Calendar.DAY_OF_YEAR, 1)
                cal.set(Calendar.HOUR_OF_DAY, 9)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                cal.timeInMillis
            }
        }
    }
}

/**
 * State for the Messages screen: the selected tab and the filtered list from space.db.
 * Any database change (new notification, swipe action, worker wake-up) reloads automatically.
 */
class MessagesViewModel : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _tab = MutableStateFlow(MessageTab.PENDING)
    val tab: StateFlow<MessageTab> = _tab.asStateFlow()

    val messages: StateFlow<List<MessageEntity>> = combine(_tab, App.instance.repo.changes) { selected, _ ->
        selected
    }.map { selected ->
        withContext(Dispatchers.IO) {
            App.instance.repo.messageDao().byStatus(selected.status)
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun selectTab(selected: MessageTab) {
        _tab.value = selected
    }

    fun done(id: Long) {
        scope.launch {
            App.instance.repo.messageDao().updateStatus(id, MessageStatus.DONE, null)
            MessageSnooze.cancel(App.instance, id)
            MessageActionCache.remove(id)
        }
    }

    /** Deletes a message permanently from space.db. */
    fun deleteMessage(message: MessageEntity) {
        scope.launch {
            App.instance.repo.messageDao().deleteById(message.id)
            MessageActionCache.remove(message.id)
            if (message.status == MessageStatus.SNOOZED) {
                MessageSnooze.cancel(App.instance, message.id)
            }
        }
    }

    /** Deletes every message in the DONE tab from space.db. */
    fun clearDoneMessages() {
        scope.launch {
            App.instance.repo.messageDao().deleteAllDone()
        }
    }

    fun snooze(id: Long, choice: SnoozeChoice) {
        snooze(id, choice.resolve())
    }

    fun snooze(id: Long, until: Long) {
        scope.launch {
            val dao = App.instance.repo.messageDao()
            dao.updateStatus(id, MessageStatus.SNOOZED, until)
            MessageSnooze.schedule(App.instance, id, until)
        }
    }

    /** Saves the message as a real task in space.db and marks the message as done. */
    fun createTaskFromMessage(message: MessageEntity) {
        scope.launch {
            val sender = message.sender.ifBlank { "Mensaje" }
            App.instance.repo.addItem(
                kind = "task",
                title = "$sender: ${message.text}".trim(),
                start = null,
                end = null,
                allDay = false,
                location = "",
            )
            val dao = App.instance.repo.messageDao()
            dao.updateStatus(message.id, MessageStatus.DONE, null)
            MessageSnooze.cancel(App.instance, message.id)
            MessageActionCache.remove(message.id)
        }
    }

    /** Opens the native calendar insert screen prefilled with the message. */
    fun createEventFromMessage(context: Context, message: MessageEntity) {
        val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, "Mensaje de ${message.sender}")
            putExtra(CalendarContract.Events.DESCRIPTION, message.text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun reply(id: Long, text: String, onResult: (Boolean) -> Unit = {}) {
        val body = text.trim()
        if (body.isEmpty()) {
            onResult(false)
            return
        }
        scope.launch {
            val ok = BriefNotificationListener.sendDirectReply(App.instance, id, body)
            if (ok) {
                App.instance.repo.messageDao().updateStatus(id, MessageStatus.DONE, null)
                MessageSnooze.cancel(App.instance, id)
                MessageActionCache.remove(id)
            }
            withContext(Dispatchers.Main) { onResult(ok) }
        }
    }

    /** Opens the source app (or its store/app-info page if no launcher activity exists). */
    fun openChat(packageName: String): Boolean {
        val ctx: Context = App.instance
        val launch = ctx.packageManager.getLaunchIntentForPackage(packageName)
        val intent = launch ?: Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName"),
        )
        return try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Releases the state collection when the screen leaves composition. */
    fun dispose() {
        scope.cancel()
    }

    override fun onCleared() {
        scope.cancel()
    }
}

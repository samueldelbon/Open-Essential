@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package com.craft.capturespace.messages.ui

import android.content.Context
import android.content.ContextWrapper
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import com.craft.capturespace.messages.data.MessageEntity
import com.craft.capturespace.messages.data.MessageStatus
import com.craft.capturespace.ui.EmptyState
import com.craft.capturespace.ui.LocalTones
import com.craft.capturespace.ui.Nav
import com.craft.capturespace.ui.Palette
import com.craft.capturespace.ui.TopBar
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val DoneGreen = Palette.Green

/** Integrated Messages inbox. No floating windows or overlay permission are involved. */
@Composable
fun MessagesScreen(nav: Nav) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    // Kept in the activity's ViewModelStore: tab selection and an in-flight quick reply survive
    // a rotation because the coroutine lives in the ViewModel, not in this composition.
    val vm = messagesViewModel()
    val tab by vm.tab.collectAsState()
    val messages by vm.messages.collectAsState()
    var replyTo by remember { mutableStateOf<MessageEntity?>(null) }
    var snoozeFor by remember { mutableStateOf<MessageEntity?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(t.bg).statusBarsPadding()) {
        TopBar("Mensajes", nav)
        MessagePermissionBanner(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        MessageTabs(tab, vm::selectTab)
        if (tab == MessageTab.DONE && messages.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                CardAction("Vaciar", accent = Palette.Red) { confirmClear = true }
            }
        }
        if (messages.isEmpty()) {
            EmptyState(
                title = when (tab) {
                    MessageTab.PENDING -> "SIN MENSAJES"
                    MessageTab.SNOOZED -> "NADA POSPUESTO"
                    MessageTab.DONE -> "NADA HECHO"
                },
                message = when (tab) {
                    MessageTab.PENDING -> "Los mensajes nuevos de WhatsApp, Mensajes y Telegram aparecerán aquí."
                    MessageTab.SNOOZED -> "Usa Posponer en un mensaje para aplazarlo y verlo aquí más tarde."
                    MessageTab.DONE -> "Los mensajes que marques como hechos o respondas se guardarán aquí."
                },
                modifier = Modifier.padding(top = 24.dp),
            )
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(messages, key = { it.id }) { message ->
                    SwipeableMessageCard(
                        message = message,
                        tab = tab,
                        onDone = { vm.done(message.id) },
                        onSnooze = { snoozeFor = message },
                        onReply = { replyTo = message },
                        onOpenChat = { vm.openChat(message.packageName) },
                        onCreateTask = {
                            vm.createTaskFromMessage(message)
                            Toast.makeText(ctx, "Tarea creada.", Toast.LENGTH_SHORT).show()
                        },
                        onCreateEvent = { vm.createEventFromMessage(ctx, message) },
                        onDelete = { vm.deleteMessage(message) },
                    )
                }
                item { Spacer(Modifier.height(28.dp)) }
            }
        }
    }

    replyTo?.let { message ->
        QuickReplyDialog(
            message = message,
            onDismiss = { replyTo = null },
            onSend = { text ->
                vm.reply(message.id, text) { ok ->
                    if (ok) {
                        Toast.makeText(ctx, "Respuesta enviada.", Toast.LENGTH_SHORT).show()
                        replyTo = null
                    } else {
                        Toast.makeText(ctx, "No se pudo responder. Abre la app para contestar.", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onOpenChat = {
                vm.openChat(message.packageName)
                replyTo = null
            },
        )
    }

    snoozeFor?.let { message ->
        SnoozeDialog(
            message = message,
            onDismiss = { snoozeFor = null },
            onPick = { choice ->
                vm.snooze(message.id, choice)
                snoozeFor = null
            },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = t.card,
            shape = RoundedCornerShape(18.dp),
            title = {
                Text(
                    "VACIAR HECHOS",
                    color = Palette.Red,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    letterSpacing = 1.4.sp,
                )
            },
            text = {
                Text(
                    "Se eliminarán definitivamente los mensajes de la pestaña Hechos.",
                    color = t.text2,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    vm.clearDoneMessages()
                }) { Text("Vaciar", color = Palette.Red, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancelar", color = t.text2) }
            },
        )
    }
}

/**
 * The activity-scoped [MessagesViewModel], equivalent to the lifecycle-compose `viewModel()`
 * helper (not on this project's dependency list): the same instance is returned after rotation
 * because it lives in the activity's ViewModelStore.
 */
@Composable
private fun messagesViewModel(): MessagesViewModel {
    val ctx = LocalContext.current
    val owner = remember(ctx) { ctx.findComponentActivity() }
    return remember(owner) {
        if (owner != null) ViewModelProvider(owner).get(MessagesViewModel::class.java)
        else MessagesViewModel()
    }
}

private fun Context.findComponentActivity(): ComponentActivity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        current = current.baseContext
    }
    return null
}

@Composable
private fun MessageTabs(current: MessageTab, onSelect: (MessageTab) -> Unit) {
    val t = LocalTones.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MessageTab.values().forEach { item ->
            val selected = item == current
            val shape = RoundedCornerShape(50)
            Box(
                Modifier.weight(1f).clip(shape)
                    .background(if (selected) t.text else t.card)
                    .border(1.dp, if (selected) t.text else t.border, shape)
                    .clickable { onSelect(item) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    item.label.uppercase(Locale.getDefault()),
                    color = if (selected) t.bg else t.text2,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontSize = 10.sp,
                    letterSpacing = 1.1.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun SwipeableMessageCard(
    message: MessageEntity,
    tab: MessageTab,
    onDone: () -> Unit,
    onSnooze: () -> Unit,
    onReply: () -> Unit,
    onOpenChat: () -> Unit,
    onCreateTask: () -> Unit,
    onCreateEvent: () -> Unit,
    onDelete: () -> Unit,
) {
    val t = LocalTones.current
    val shape = RoundedCornerShape(18.dp)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { target ->
            when (target) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    if (tab == MessageTab.DONE) false else {
                        onDone()
                        true
                    }
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    onDelete()
                    true
                }
                SwipeToDismissBoxValue.Settled -> false
            }
        },
    )
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            when (state.dismissDirection) {
                SwipeToDismissBoxValue.StartToEnd -> Row(
                    Modifier.fillMaxSize().clip(shape).background(DoneGreen).padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "HECHO",
                        color = Color.White,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        fontSize = 11.sp,
                        letterSpacing = 1.4.sp,
                    )
                }
                SwipeToDismissBoxValue.EndToStart -> Row(
                    Modifier.fillMaxSize().clip(shape).background(Palette.Red).padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "ELIMINAR",
                        color = Color.White,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        fontSize = 11.sp,
                        letterSpacing = 1.4.sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
                SwipeToDismissBoxValue.Settled -> {}
            }
        },
    ) {
        MessageCard(
            message = message,
            tab = tab,
            onDone = onDone,
            onSnooze = onSnooze,
            onReply = onReply,
            onOpenChat = onOpenChat,
            onCreateTask = onCreateTask,
            onCreateEvent = onCreateEvent,
            onDelete = onDelete,
        )
    }
}

@Composable
private fun MessageCard(
    message: MessageEntity,
    tab: MessageTab,
    onDone: () -> Unit,
    onSnooze: () -> Unit,
    onReply: () -> Unit,
    onOpenChat: () -> Unit,
    onCreateTask: () -> Unit,
    onCreateEvent: () -> Unit,
    onDelete: () -> Unit,
) {
    val t = LocalTones.current
    val shape = RoundedCornerShape(18.dp)
    var quickMenu by remember(message.id) { mutableStateOf(false) }
    val appAccent = appAccentColor(message.packageName)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(t.card)
            .border(1.dp, t.border, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(appAccent))
            Spacer(Modifier.width(8.dp))
            Text(
                appLabel(message.packageName).uppercase(Locale.getDefault()),
                color = appAccent,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 1.3.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                relativeTime(message.timestamp),
                color = t.text3,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 0.6.sp,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            message.sender.ifBlank { appLabel(message.packageName) },
            color = t.text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            message.text,
            color = t.text2,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            maxLines = 6,
            overflow = TextOverflow.Ellipsis,
        )
        if (message.status == MessageStatus.SNOOZED && message.snoozeUntil != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                "VUELVE " + absoluteTime(message.snoozeUntil),
                color = t.amber,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 1.1.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (tab) {
                MessageTab.PENDING, MessageTab.SNOOZED -> {
                    CardAction("Responder", accent = t.text) { onReply() }
                    CardAction("Posponer", accent = t.amber) { onSnooze() }
                    CardAction("Abrir", accent = t.text2) { onOpenChat() }
                    Box {
                        CardAction("+", accent = t.text2) { quickMenu = true }
                        DropdownMenu(
                            expanded = quickMenu,
                            onDismissRequest = { quickMenu = false },
                            containerColor = t.card,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Crear tarea", color = t.text, fontSize = 13.sp) },
                                onClick = {
                                    quickMenu = false
                                    onCreateTask()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Crear evento", color = t.text, fontSize = 13.sp) },
                                onClick = {
                                    quickMenu = false
                                    onCreateEvent()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Eliminar", color = Palette.Red, fontWeight = FontWeight.Medium, fontSize = 13.sp) },
                                onClick = {
                                    quickMenu = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
                MessageTab.DONE -> {
                    CardAction("Abrir", accent = t.text2) { onOpenChat() }
                    Box {
                        CardAction("+", accent = t.text2) { quickMenu = true }
                        DropdownMenu(
                            expanded = quickMenu,
                            onDismissRequest = { quickMenu = false },
                            containerColor = t.card,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Eliminar", color = Palette.Red, fontWeight = FontWeight.Medium, fontSize = 13.sp) },
                                onClick = {
                                    quickMenu = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CardAction(
    label: String,
    accent: Color,
    onClick: () -> Unit,
) {
    val t = LocalTones.current
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.heightIn(min = 30.dp).clip(shape).border(1.dp, t.border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label.uppercase(Locale.getDefault()),
            color = accent,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            letterSpacing = 0.8.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun QuickReplyDialog(
    message: MessageEntity,
    onDismiss: () -> Unit,
    onSend: (String) -> Unit,
    onOpenChat: () -> Unit,
) {
    val t = LocalTones.current
    var text by remember(message.id) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.card,
        shape = RoundedCornerShape(18.dp),
        title = {
            Column {
                Text(
                    "RESPUESTA RÁPIDA",
                    color = t.amber,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    letterSpacing = 1.4.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    message.sender.ifBlank { appLabel(message.packageName) },
                    color = t.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
        text = {
            Column {
                Text(
                    message.text,
                    color = t.text3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Escribe una respuesta", color = t.text3) },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (text.isNotBlank()) onSend(text) },
                enabled = text.isNotBlank(),
            ) { Text("Enviar", color = if (text.isNotBlank()) t.text else t.text3) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onOpenChat) { Text("Abrir chat", color = t.text2) }
                TextButton(onClick = onDismiss) { Text("Cancelar", color = t.text2) }
            }
        },
    )
}

@Composable
private fun SnoozeDialog(
    message: MessageEntity,
    onDismiss: () -> Unit,
    onPick: (SnoozeChoice) -> Unit,
) {
    val t = LocalTones.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.card,
        shape = RoundedCornerShape(18.dp),
        title = {
            Column {
                Text(
                    "POSPONER MENSAJE",
                    color = t.amber,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    letterSpacing = 1.4.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    message.sender.ifBlank { appLabel(message.packageName) },
                    color = t.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SnoozeChoice.values().forEach { choice ->
                    val shape = RoundedCornerShape(12.dp)
                    Row(
                        Modifier.fillMaxWidth().clip(shape)
                            .background(t.card2)
                            .border(1.dp, t.border, shape)
                            .clickable { onPick(choice) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(t.amber))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            choice.label,
                            color = t.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            absoluteTime(choice.resolve()),
                            color = t.text3,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            letterSpacing = 0.6.sp,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar", color = t.text2) }
        },
    )
}

@Composable
private fun appAccentColor(packageName: String): Color {
    val t = LocalTones.current
    return when (packageName) {
        "com.whatsapp", "com.whatsapp.w4b" -> Color(0xFF25D366)
        "org.telegram.messenger",
        "org.thunderdog.challegram",
        "com.c3r5b8.telegram_monet",
        "fork.risin42.nagramx",
        "com.fahadali.xgram",
        "com.radolyn.ayugram",
        "com.exteragram.messenger",
        "xyz.nextalone.nagram",
        "nu.gpu.nagram" -> Color(0xFF2AABEE)
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging" -> if (t.dark) Palette.Amber else Palette.AmberLight
        else -> Palette.Red
    }
}

private fun appLabel(pkg: String): String = when (pkg) {
    "com.whatsapp" -> "WhatsApp"
    "com.whatsapp.w4b" -> "WhatsApp Business"
    "com.google.android.apps.messaging" -> "Google Messages"
    "com.samsung.android.messaging" -> "Samsung Messages"
    "org.telegram.messenger" -> "Telegram"
    "org.thunderdog.challegram" -> "Telegram X"
    "com.radolyn.ayugram" -> "AyuGram"
    "com.exteragram.messenger" -> "ExteraGram"
    "xyz.nextalone.nagram" -> "Nagram"
    "nu.gpu.nagram" -> "Nagram"
    "com.c3r5b8.telegram_monet" -> "Telegram Monet"
    "fork.risin42.nagramx" -> "NagramX"
    "com.fahadali.xgram" -> "XGram"
    else -> pkg
}

private fun relativeTime(ts: Long): String =
    DateUtils.getRelativeTimeSpanString(ts, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

private fun absoluteTime(ts: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ts))

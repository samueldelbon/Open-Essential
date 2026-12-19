@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.craft.capturespace.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.craft.capturespace.App
import com.craft.capturespace.capture.CaptureActivity
import com.craft.capturespace.capture.Importer
import com.craft.capturespace.capture.LinkPreview
import com.craft.capturespace.data.CalendarEventItem
import com.craft.capturespace.data.CalendarReader
import com.craft.capturespace.data.Card
import com.craft.capturespace.data.CollectionInfo
import com.craft.capturespace.data.Notices
import com.craft.capturespace.data.PlanItem
import com.craft.capturespace.data.Reminders
import com.craft.capturespace.data.Repo
import com.craft.capturespace.data.Status
import com.craft.capturespace.data.TYPE_IMAGE
import com.craft.capturespace.data.TYPE_NOTE
import com.craft.capturespace.data.TYPE_VOICE
import com.craft.capturespace.messages.data.MessageStatus
import com.craft.capturespace.shortcuts.Haptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(nav: Nav) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val pendingMessages by repoTableState(Repo.Table.MESSAGES) { it.messageDao().byStatus(MessageStatus.PENDING).size }
    var dayOpen by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(t.bg).statusBarsPadding()) {
        // One fixed top bar: the wordmark, the "MI DÍA" pill and the two round shortcuts
        // (messages and capture) that used to float over the page.
        val captureButton: @Composable () -> Unit = {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(t.chip).combinedClickable(
                    onClick = { Haptics.tap(ctx); ctx.startActivity(Intent(ctx, CaptureActivity::class.java).setAction(CaptureActivity.ACTION).putExtra("mode", "menu")) },
                    onLongClick = { Haptics.tap(ctx); ctx.startActivity(Intent(ctx, CaptureActivity::class.java).setAction(CaptureActivity.ACTION).putExtra("mode", "voice")) },
                    onClickLabel = "Nueva captura", onLongClickLabel = "Grabar voz"
                ),
                contentAlignment = Alignment.Center
            ) { Icon(Ico.Plus, t.text, 20.dp) }
        }
        // Collections and Tasks open from the section headers, as full pages with a way back.
        if (nav.homeTab >= 2) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(Ico.Back, { nav.homeTab = 0 }, description = "Atrás")
                Text(if (nav.homeTab == 2) "Colecciones" else "Tareas", color = t.text, fontSize = 18.sp, maxLines = 1)
            }
        }
        BackHandlerCompat(nav.homeTab != 0) { nav.homeTab = 0 }
        if (nav.homeTab == 0) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 960.dp).fillMaxWidth()) {
                    BentoHeader(
                        onOpenDay = { dayOpen = true },
                        trailing = {
                            MessagesShortcut(
                                count = pendingMessages ?: 0,
                                onClick = { nav.push(Screen.Messages) },
                            )
                            Spacer(Modifier.width(8.dp))
                            captureButton()
                        },
                    )
                }
            }
        }
        Box(Modifier.weight(1f)) {
            when (nav.homeTab) {
                0 -> Centered(960) {
                    BentoHome(nav, dayOpen, onCloseDay = { dayOpen = false })
                }
                1 -> LibraryTab(nav)
                2 -> CollectionsTab(nav)
                else -> Centered { TasksTab() }
            }
        }
        BottomNav(
            tab = nav.homeTab,
            onTab = { if (nav.homeTab != it) Haptics.tap(ctx); nav.homeTab = it },
            onSettings = { Haptics.tap(ctx); nav.push(Screen.Settings) },
            onSearch = { Haptics.tap(ctx); nav.push(Screen.Search()) },
        )
    }
}

@Composable
private fun BackHandlerCompat(enabled: Boolean, onBack: () -> Unit) =
    androidx.activity.compose.BackHandler(enabled, onBack)

/**
 * Like [repoState], but only reloads when the tables the caller reads change. An edit to a task no
 * longer reloads the capture grid, and a new message no longer reloads the agenda.
 */
@Composable
private fun <T> repoTableState(table: Repo.Table, vararg keys: Any?, load: (Repo) -> T): State<T?> {
    val repo = App.instance.repo
    val ver by repo.changesFor(table).collectAsState()
    return produceState<T?>(initialValue = null, ver, *keys) {
        value = withContext(Dispatchers.IO) { load(repo) }
    }
}

/**
 * Last successful result for a table, tagged with the table's change counter. Re-entering a tab
 * reuses it, so existing rows never flash blank while the query reruns: when the counter still
 * matches nothing is queried at all, and when it moved the old rows stay on screen until the
 * fresh ones arrive (stale-while-revalidate).
 */
private class TableCache<T> {
    var version: Int = -1
    var value: T? = null
}

@Composable
private fun <T> cachedTableState(table: Repo.Table, cache: TableCache<T>, load: (Repo) -> T): State<T?> {
    val repo = App.instance.repo
    val ver by repo.changesFor(table).collectAsState()
    val state = remember { mutableStateOf(cache.value) }
    LaunchedEffect(ver) {
        if (cache.version == ver) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) { load(repo) }
        state.value = loaded
        cache.value = loaded
        cache.version = ver
    }
    return state
}

/**
 * Round shortcut to the Messages inbox, with an amber badge while there are pending messages.
 * It floats next to the capture button in the Bento header.
 */
@Composable
private fun MessagesShortcut(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    Box(modifier.size(40.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape).background(t.chip).clickable(
                onClickLabel = "Abrir mensajes",
                onClick = { Haptics.tap(ctx); onClick() },
            ),
            contentAlignment = Alignment.Center,
        ) { Icon(Ico.Message, t.text, 20.dp) }
        if (count >= 1) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                    .clip(CircleShape).background(t.amber).padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (count > 99) "99+" else count.toString(),
                    color = t.bg, fontFamily = FontFamily.Monospace, fontSize = 9.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1,
                )
            }
        }
    }
}

/**
 * The bottom bar of the current Essential Space layout: a round button on the left (settings, where
 * the original has the account picture), a pill switching between "Inicio" and "Biblioteca" (the
 * selected side shows its name, the other only its icon), and a round search button on the right.
 */
@Composable
private fun BottomNav(tab: Int, onTab: (Int) -> Unit, onSettings: () -> Unit, onSearch: () -> Unit) {
    val t = LocalTones.current
    // On tablets the bar keeps a phone-like width, centred, instead of stretching across.
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Row(
        Modifier.widthIn(max = 560.dp).fillMaxWidth().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The profile circle: the avatar picked in Settings, or a plain outline.
        AvatarCircle(52.dp, Modifier.clip(CircleShape).clickable(onClickLabel = "Perfil y ajustes", onClick = onSettings)
            .semantics { contentDescription = "Perfil y ajustes" + (Avatars.find(Avatars.current.value)?.let { ", imagen: ${it.description}" } ?: "") })
        Spacer(Modifier.width(8.dp))
        Row(
            Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(50)).background(t.chip).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("Inicio", "Biblioteca").forEachIndexed { i, label ->
                val on = tab == i || (i == 0 && tab >= 2)
                Box(
                    Modifier.weight(if (on) 2f else 1f).fillMaxHeight().clip(RoundedCornerShape(50))
                        .background(if (on) t.card else Color.Transparent).clickable { onTab(i) },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (i == 0) Ico.Sparkle else Ico.Image, if (on) t.text else t.text3, 16.dp)
                        if (on) {
                            Spacer(Modifier.width(8.dp))
                            Text(label, color = t.text, fontSize = 14.sp, maxLines = 1, softWrap = false)
                            Spacer(Modifier.width(7.dp))
                            // Red is the active-tab indicator, one of its three semantic uses.
                            Box(Modifier.size(4.dp).clip(CircleShape).background(Palette.Red))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(52.dp).clip(CircleShape).background(t.chip).clickable(onClick = onSearch), contentAlignment = Alignment.Center) {
            Icon(Ico.Search, t.text, 22.dp)
        }
    } }
}

/** The dark "Add a note" bar at the bottom, with photo and voice. */
@Composable
fun CaptureBar(onNote: () -> Unit, onPhoto: () -> Unit, onVoice: () -> Unit) {
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(50)).background(Palette.InputBar).padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Añadir una nota", color = Palette.InputText.copy(alpha = 0.7f), fontSize = 15.sp, modifier = Modifier.weight(1f).clickable(onClick = onNote).padding(vertical = 10.dp))
        IconButton(Ico.Camera, onPhoto, tint = Palette.InputText, description = "Capturar")
        Box(Modifier.size(42.dp).clip(CircleShape).background(Palette.Red).clickable { Haptics.tap(ctx); onVoice() }, contentAlignment = Alignment.Center) {
            Icon(Ico.Mic, Color.White, 20.dp)
        }
    }
}

// ---------- Bento home ----------

private val homeCardsCache = TableCache<List<Card>>()
private val homeConfirmedCache = TableCache<List<PlanItem>>()
private val homeSuggestedCache = TableCache<List<PlanItem>>()

/**
 * The "Inicio" page: a technical header, the day's agenda, four quick capture actions, the
 * capture the AI is working on, and recent captures. Nothing but Compose foundation/material3.
 *
 * Note: this app does not use WorkManager. Background analysis runs in [com.craft.capturespace.ai.Pipeline]
 * on the Application's coroutine scope, and writes [Status.PROCESSING]/[Status.UPDATING] to the
 * capture row. The progress card below listens to those states, so it needs no extra dependency.
 */
@Composable
private fun BentoHome(nav: Nav, dayOpen: Boolean, onCloseDay: () -> Unit) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = App.instance.repo
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        Notices.messages.collectLatest { msg ->
            notice = msg
            delay(2600)
            notice = null
        }
    }
    // Read-only device calendar events for the AGENDA card. Permission is requested only from the
    // compact "Conectar calendario" chip, and events reload every time the screen resumes.
    var calendarGranted by remember { mutableStateOf(CalendarReader.hasPermission(ctx)) }
    var calendarEvents by remember { mutableStateOf<List<CalendarEventItem>>(emptyList()) }
    var calendarRefresh by remember { mutableStateOf(0) }
    val calendarPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        calendarGranted = granted
        if (granted) calendarRefresh++
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                calendarGranted = CalendarReader.hasPermission(ctx)
                calendarRefresh++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(calendarGranted, calendarRefresh) {
        calendarEvents = if (calendarGranted) CalendarReader.readTodayEvents(ctx) else emptyList()
    }
    val cards by cachedTableState(Repo.Table.CARDS, homeCardsCache) { it.cards() }
    val confirmed by cachedTableState(Repo.Table.ITEMS, homeConfirmedCache) { it.items() }
    val suggested by cachedTableState(Repo.Table.ITEMS, homeSuggestedCache) { it.suggestedItems() }
    val all = cards
    val confirmedItems = confirmed
    val suggestedItems = suggested
    if (all == null || confirmedItems == null || suggestedItems == null) {
        // First load only: the caches above keep this from happening when coming back to the tab.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = t.amber, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
        }
        return
    }
    val plan = remember(confirmedItems, suggestedItems) { confirmedItems + suggestedItems }

    val todayStart = startOfToday()
    val todayEnd = todayStart + 86_400_000L
    // Active tasks stay visible even when the AI couldn't pin them to a date: today's first,
    // then the ones without a time, then anything planned ahead.
    val pendingTasks = remember(plan, todayStart, todayEnd) {
        plan
            .filter { it.kind == "task" && !it.done }
            .sortedWith(
                compareBy<PlanItem> {
                    when {
                        it.start == null -> 1
                        it.start < todayEnd -> 0
                        else -> 2
                    }
                }.thenBy { it.start ?: Long.MAX_VALUE }
            )
    }
    val doneToday = remember(plan, todayEnd) {
        plan.count { it.kind == "task" && it.done && it.start != null && it.start < todayEnd }
    }
    val eventsToday = remember(plan, todayStart, todayEnd) {
        plan
            .filter { it.kind == "event" && !it.done && (it.end ?: it.start ?: todayStart) >= todayStart && (it.start ?: todayStart) < todayEnd }
            .sortedBy { it.start ?: Long.MAX_VALUE }
    }
    // The analysis pipeline walks captures through PENDING -> PROCESSING -> UPDATING -> DONE.
    val processing = remember(all) {
        all.firstOrNull {
            it.status == Status.PENDING || it.status == Status.PROCESSING ||
                it.status == Status.UPDATING || it.status == Status.RETRYING
        }
    }
    val recent = remember(all) { all.take(4) }
    val recentCollections by repoTableState(Repo.Table.COLLECTIONS, recent.map { it.id }) { r ->
        val names = r.collections().associate { it.id to it.name }
        recent.associate { c -> c.id to r.cardCollectionIds(c.id).mapNotNull { names[it] } }
    }

    val capture: (String) -> Unit = { mode ->
        Haptics.tap(ctx)
        ctx.startActivity(
            Intent(ctx, CaptureActivity::class.java)
                .setAction(CaptureActivity.ACTION)
                .putExtra("mode", mode)
        )
    }
    val saveLink: () -> Unit = {
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
        if (LinkPreview.firstUrl(text) == null) {
            Toast.makeText(ctx, "Copia un enlace para guardarlo.", Toast.LENGTH_SHORT).show()
        } else {
            Haptics.tap(ctx)
            scope.launch {
                val id = withContext(Dispatchers.IO) { Importer.note(ctx.applicationContext, text) }
                val msg = when {
                    id == null -> "No se pudo guardar el enlace."
                    App.instance.settings.linkPreviews == "ask" -> "Enlace guardado. Abre la captura para analizarlo."
                    else -> "Enlace guardado. La IA lo analizará en segundo plano."
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        notice?.let { msg ->
            item(key = "notice") {
                val shape = RoundedCornerShape(14.dp)
                Row(
                    Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.amber, shape).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(t.amber))
                    Spacer(Modifier.width(8.dp))
                    Text(msg, color = t.text, fontSize = 14.sp)
                }
            }
        }

        item(key = "agenda-title") {
            BentoSection(
                "AGENDA",
                "VER TODO",
                onAction = { nav.homeTab = 3 },
                trailing = if (!calendarGranted) {
                    {
                        CalendarConnectChip(
                            onClick = { calendarPermission.launch(Manifest.permission.READ_CALENDAR) }
                        )
                    }
                } else null,
            )
        }
        item(key = "agenda") {
            AgendaBento(
                tasks = pendingTasks,
                events = eventsToday,
                calendarEvents = calendarEvents,
                doneToday = doneToday,
                onOpenCalendarEvent = { id -> openCalendarEvent(ctx, id) },
                onOpen = { nav.homeTab = 3 },
            )
        }

        item(key = "capture-title") { BentoSection("CAPTURA RÁPIDA") }
        item(key = "capture") {
            QuickCaptureBento(
                onNote = { capture("note") },
                onAudio = { capture("voice") },
                onCamera = { capture("photo") },
                onLink = saveLink,
            )
        }

        if (processing != null) {
            item(key = "processing") {
                ProcessingBento(processing, t, onOpen = { nav.push(Screen.Detail(processing.id)) })
            }
        }

        item(key = "recent-title") {
            BentoSection("RECIENTES", "VER TODO", onAction = { nav.homeTab = 1 })
        }
        if (recent.isEmpty()) {
            item(key = "recent-empty") {
                Text(
                    "Aún no hay capturas. Usa los accesos rápidos para empezar tu espacio.",
                    color = t.text3, fontSize = 13.sp, lineHeight = 19.sp,
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 2.dp, bottom = 8.dp)
                )
            }
        } else {
            items(recent, key = { "recent-${it.id}" }) { c ->
                RecentBentoCard(c, recentCollections?.get(c.id).orEmpty()) {
                    nav.push(Screen.Detail(c.id))
                }
            }
        }
    }

    if (dayOpen) {
        DailySummarySheet(
            tasks = pendingTasks,
            events = eventsToday,
            doneToday = doneToday,
            capturesToday = all.count { it.created >= todayStart },
            onOpenTasks = { onCloseDay(); nav.homeTab = 3 },
            onClose = onCloseDay,
        )
    }
}

@Composable
private fun BentoHeader(
    onOpenDay: () -> Unit,
    trailing: @Composable RowScope.() -> Unit,
) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    // Top bar: wordmark on the left, then the "MI DÍA" chip and the round shortcuts on the right.
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "OPEN ESSENTIAL",
            color = t.text, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium,
            fontSize = 16.sp, letterSpacing = 1.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        DayPill(onClick = { Haptics.tap(ctx); onOpenDay() })
        Spacer(Modifier.width(6.dp))
        trailing()
    }
}

@Composable
private fun DayPill(onClick: () -> Unit) {
    val t = LocalTones.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier.clip(CircleShape).background(t.card).border(1.dp, t.border, CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClickLabel = "Abrir el resumen del día",
                onClick = onClick,
            )
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(t.amber))
        Spacer(Modifier.width(6.dp))
        Text("MI DÍA", color = t.text, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.sp)
    }
}

/**
 * The day at a glance, opened from the "MI DÍA" chip in the top bar:
 * counts, the active tasks (dated or not) and today's events, with a way to the full list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DailySummarySheet(
    tasks: List<PlanItem>,
    events: List<PlanItem>,
    doneToday: Int,
    capturesToday: Int,
    onOpenTasks: () -> Unit,
    onClose: () -> Unit,
) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val repo = App.instance.repo
    val shape = RoundedCornerShape(20.dp)
    fun complete(item: PlanItem) {
        if (item.suggested) repo.confirmItem(item.id)
        repo.setItemDone(item.id, true)
        Reminders.cancel(ctx, item.id)
    }
    ModalBottomSheet(onDismissRequest = onClose, containerColor = t.bg) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "MI DÍA", color = t.text, fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.weight(1f))
                Text(
                    DateFormat.getMediumDateFormat(ctx).format(Date()).uppercase(),
                    color = t.text3, fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp, letterSpacing = 1.sp, maxLines = 1
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "RESUMEN DEL DÍA", color = t.text, fontFamily = FontFamily.Monospace,
                fontSize = 22.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SummaryStat("ACTIVAS", tasks.size, t.amber)
                SummaryStat("HECHAS", doneToday, t.text2)
                SummaryStat("EVENTOS", events.size, t.text2)
                SummaryStat("CAPTURAS", capturesToday, t.text2)
            }
            Spacer(Modifier.height(18.dp))
            if (tasks.isEmpty() && events.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape).padding(16.dp)
                ) {
                    Text("Nada pendiente para hoy.", color = t.text, fontSize = 15.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("Las tareas y eventos de tus capturas aparecerán aquí.", color = t.text3, fontSize = 12.sp)
                }
            }
            if (tasks.isNotEmpty()) {
                Text(
                    "AGENDA · TAREAS ACTIVAS", color = t.text3, fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(7.dp))
                Column(
                    Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape).padding(horizontal = 14.dp, vertical = 4.dp)
                ) {
                    val shown = tasks.take(5)
                    shown.forEachIndexed { index, item ->
                        AgendaTaskRow(item) { complete(item) }
                        if (index != shown.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(t.border))
                    }
                    if (tasks.size > shown.size) {
                        Text(
                            "+${tasks.size - shown.size} TAREAS MÁS",
                            color = t.text3, fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp, letterSpacing = 1.sp,
                            modifier = Modifier.padding(vertical = 9.dp)
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            if (events.isNotEmpty()) {
                Text(
                    "EVENTOS DE HOY", color = t.text3, fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(7.dp))
                Column(
                    Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape).padding(horizontal = 14.dp, vertical = 4.dp)
                ) {
                    val shown = events.take(4)
                    shown.forEachIndexed { index, item ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Ico.Calendar, t.amber, 16.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.title, color = t.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(whenLabel(ctx, item), color = t.text3, fontSize = 11.sp, maxLines = 1)
                            }
                        }
                        if (index != shown.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(t.border))
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            Pill("VER TODAS LAS TAREAS", onOpenTasks, Modifier.fillMaxWidth(), filled = false)
        }
    }
}

@Composable
private fun RowScope.SummaryStat(label: String, value: Int, accent: Color) {
    val t = LocalTones.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.weight(1f).clip(shape).background(t.card).border(1.dp, t.border, shape).padding(horizontal = 10.dp, vertical = 12.dp)
    ) {
        Text("$value", color = accent, fontFamily = FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Text(label, color = t.text3, fontFamily = FontFamily.Monospace, fontSize = 8.sp, letterSpacing = 0.8.sp, maxLines = 1)
    }
}

@Composable
private fun BentoSection(
    title: String,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title, color = t.text3, fontFamily = FontFamily.Monospace,
            fontSize = 10.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (trailing != null) {
            trailing()
            if (action != null && onAction != null) Spacer(Modifier.width(6.dp))
        }
        if (action != null && onAction != null) {
            Text(
                action, color = t.text2, fontFamily = FontFamily.Monospace,
                fontSize = 9.sp, letterSpacing = 1.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                    Haptics.tap(ctx); onAction()
                }.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun AgendaBento(
    tasks: List<PlanItem>,
    events: List<PlanItem>,
    calendarEvents: List<CalendarEventItem>,
    doneToday: Int,
    onOpenCalendarEvent: (Long) -> Unit,
    onOpen: () -> Unit,
) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val repo = App.instance.repo
    val shape = RoundedCornerShape(20.dp)
    if (tasks.isEmpty() && events.isEmpty() && calendarEvents.isEmpty()) {
        Row(
            Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape)
                .clickable(onClickLabel = "Abrir tareas") { Haptics.tap(ctx); onOpen() }
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(t.amber))
            Spacer(Modifier.width(9.dp))
            Text(
                "Sin pendientes hoy · $doneToday/${tasks.size + doneToday}",
                color = t.text2, fontFamily = FontFamily.Monospace,
                fontSize = 10.sp, letterSpacing = 1.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
        return
    }
    Column(
        Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape).padding(16.dp)
    ) {
        if (tasks.isEmpty()) {
            Text("No hay tareas pendientes.", color = t.text, fontSize = 15.sp)
            Spacer(Modifier.height(5.dp))
            Text(
                "La IA añadirá aquí las tareas activas que encuentre en tus capturas.",
                color = t.text3, fontSize = 12.sp, lineHeight = 17.sp
            )
        } else {
            val shown = tasks.take(4)
            shown.forEachIndexed { index, item ->
                AgendaTaskRow(item) {
                    if (item.suggested) repo.confirmItem(item.id)
                    repo.setItemDone(item.id, true)
                    Reminders.cancel(ctx, item.id)
                }
                if (index != shown.lastIndex) {
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(t.border))
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
        if (calendarEvents.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(t.border))
            Spacer(Modifier.height(6.dp))
            calendarEvents.take(5).forEach { event ->
                CalendarEventRow(event) { onOpenCalendarEvent(event.id) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(t.border))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$doneToday de ${tasks.size + doneToday} completadas",
                color = t.text3, fontFamily = FontFamily.Monospace,
                fontSize = 9.sp, letterSpacing = 0.8.sp
            )
            Spacer(Modifier.weight(1f))
            Text(
                "VER TODAS", color = t.text2, fontFamily = FontFamily.Monospace,
                fontSize = 9.sp, letterSpacing = 1.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                    Haptics.tap(ctx); onOpen()
                }.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun AgendaTaskRow(item: PlanItem, onDone: () -> Unit) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(22.dp).clip(CircleShape).border(1.dp, t.text3, CircleShape)
                .clickable(onClickLabel = "Marcar como completada") { Haptics.tap(ctx); onDone() },
            contentAlignment = Alignment.Center
        ) {
            if (item.suggested) Box(Modifier.size(6.dp).clip(CircleShape).background(t.amber.copy(alpha = 0.55f)))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title, color = t.text, fontSize = 15.sp, lineHeight = 20.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.start != null) {
                    Text(whenLabel(ctx, item), color = t.text3, fontSize = 11.sp)
                }
                if (item.suggested) {
                    if (item.start != null) Spacer(Modifier.width(7.dp))
                    Text(
                        "IA", color = t.amber, fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun CalendarConnectChip(onClick: () -> Unit) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.clip(shape).border(1.dp, t.border, shape)
            .clickable(onClickLabel = "Conectar calendario") { Haptics.tap(ctx); onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(t.amber))
        Spacer(Modifier.width(5.dp))
        Text(
            "CONECTAR CALENDARIO",
            color = t.text2, fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium, fontSize = 8.sp, letterSpacing = 0.6.sp,
            maxLines = 1, softWrap = false,
        )
    }
}

@Composable
private fun CalendarEventRow(event: CalendarEventItem, onClick: () -> Unit) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val accent = event.calendarColor.takeIf { it != 0 }
        ?.let { Color(it) }
        ?.takeIf { it.alpha > 0f }
        ?: t.amber
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .clickable(onClickLabel = "Abrir evento en el calendario") { Haptics.tap(ctx); onClick() }
            .padding(horizontal = 2.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
        Spacer(Modifier.width(10.dp))
        Text(
            if (event.allDay) "TODO EL DÍA" else eventTimeLabel(event.startTimeMillis),
            color = t.text3, fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium, fontSize = 10.sp, letterSpacing = 0.6.sp,
            maxLines = 1, softWrap = false,
            modifier = Modifier.widthIn(min = 74.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            event.title, color = t.text, fontSize = 14.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun eventTimeLabel(startMillis: Long): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(Date(startMillis))

private fun openCalendarEvent(ctx: Context, eventId: Long) {
    try {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        ctx.startActivity(Intent(Intent.ACTION_VIEW, uri))
    } catch (_: Exception) {
        Toast.makeText(ctx, "No se encontró una app de calendario.", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun QuickCaptureBento(
    onNote: () -> Unit,
    onAudio: () -> Unit,
    onCamera: () -> Unit,
    onLink: () -> Unit,
) {
    val t = LocalTones.current
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        QuickCaptureButton(Ico.Note, "Nota", Modifier.weight(1f), onClick = onNote)
        QuickCaptureButton(Ico.Mic, "Audio", Modifier.weight(1f), dot = Palette.Red, onClick = onAudio)
        QuickCaptureButton(Ico.Camera, "Cámara", Modifier.weight(1f), onClick = onCamera)
        QuickCaptureButton(Ico.Link, "Enlace", Modifier.weight(1f), onClick = onLink)
    }
}

@Composable
private fun QuickCaptureButton(
    icon: Ico,
    label: String,
    modifier: Modifier = Modifier,
    dot: Color? = null,
    onClick: () -> Unit,
) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).clickable {
            Haptics.tap(ctx); onClick()
        }.padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            Icon(icon, t.text, 22.dp)
            if (dot != null) {
                Box(
                    Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-2).dp)
                        .size(6.dp).clip(CircleShape).background(dot)
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(label, color = t.text2, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun ProcessingBento(card: Card, t: Tones, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape)
            .clickable(onClick = onOpen).padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pulse(t.amber, 7.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                if (card.status == Status.RETRYING) "REINTENTANDO..." else "CAPTURA EN PROCESO • IA",
                color = t.amber, fontFamily = FontFamily.Monospace,
                fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, modifier = Modifier.weight(1f)
            )
            Text(
                "SEGUNDO PLANO", color = t.text3, fontFamily = FontFamily.Monospace,
                fontSize = 8.sp, letterSpacing = 0.8.sp
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(54.dp).clip(RoundedCornerShape(12.dp)).background(t.card2),
                contentAlignment = Alignment.Center
            ) {
                val file = card.file
                if (card.type == TYPE_IMAGE && file != null) {
                    CaptureImage(file, 240, Modifier.fillMaxSize())
                } else {
                    Icon(if (card.type == TYPE_VOICE) Ico.Mic else Ico.Note, t.text2, 20.dp)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    card.displayTitle, color = t.text, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        card.status == Status.RETRYING -> card.error?.takeIf { it.isNotBlank() }
                            ?: "Reintentando el análisis con IA en segundo plano…"
                        card.status == Status.PENDING -> "En cola para analizar con IA…"
                        card.type == TYPE_IMAGE -> "Analizando la imagen con IA…"
                        card.type == TYPE_VOICE -> "Transcribiendo y resumiendo el audio…"
                        else -> "Analizando el texto con IA…"
                    },
                    color = t.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().height(2.dp),
            color = t.amber, trackColor = t.border
        )
    }
}

@Composable
private fun RecentBentoCard(card: Card, collections: List<String>, onClick: () -> Unit) {
    val t = LocalTones.current
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape)
            .clickable(onClick = onClick).padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(t.card2),
                contentAlignment = Alignment.Center
            ) {
                val file = card.file
                if (card.type == TYPE_IMAGE && file != null) {
                    CaptureImage(file, 240, Modifier.fillMaxSize())
                } else {
                    Icon(recentIcon(card), t.text2, 18.dp)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        cardStatus(card), color = cardStatusColor(card, t),
                        fontFamily = FontFamily.Monospace, fontSize = 9.sp,
                        letterSpacing = 1.sp, fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.weight(1f))
                    Text(timeLabel(card.created), color = t.text3, fontSize = 10.sp)
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    card.displayTitle, color = t.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 20.sp
                )
                val body = card.summary.ifBlank { if (card.type == TYPE_NOTE) card.note else "" }
                if (body.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        body, color = t.text2, fontSize = 12.sp, lineHeight = 17.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        val labels = (card.tags.take(3) + collections.take(2)).distinct().take(4)
        if (labels.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                labels.forEach { RecentChip(it) }
            }
        }
    }
}

@Composable
private fun RecentChip(text: String) {
    val t = LocalTones.current
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(t.chip)
            .border(1.dp, t.border, RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(text, color = t.text2, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun recentIcon(card: Card): Ico = when (card.type) {
    TYPE_VOICE -> Ico.Mic
    TYPE_IMAGE -> Ico.Image
    else -> Ico.Note
}

private fun cardStatus(card: Card): String = when (card.status) {
    Status.DONE -> "COMPLETO"
    Status.UPDATING -> "ACTUALIZANDO"
    Status.PROCESSING -> "ANALIZANDO"
    Status.PENDING -> "EN COLA"
    Status.RETRYING -> "REINTENTANDO..."
    Status.FAILED -> "ERROR"
    Status.OFFLINE -> "SIN CONEXIÓN"
    Status.NO_KEY, Status.OFF -> "SIN ANALIZAR"
    else -> "LISTO"
}

private fun cardStatusColor(card: Card, t: Tones): Color = when (card.status) {
    Status.FAILED -> Palette.Red
    Status.PENDING, Status.PROCESSING, Status.UPDATING, Status.RETRYING -> t.amber
    else -> t.text3
}

private val libraryCardsCache = TableCache<List<Card>>()
private val libraryCollectionsCache = TableCache<List<CollectionInfo>>()
private val libraryPlanCache = TableCache<List<PlanItem>>()

@Composable
private fun LibraryTab(nav: Nav) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val settings = App.instance.settings
    var filter by rememberSaveable { mutableStateOf("all") }
    val cards by cachedTableState(Repo.Table.CARDS, libraryCardsCache) { it.cards() }
    val colsState by cachedTableState(Repo.Table.COLLECTIONS, libraryCollectionsCache) { it.collections() }
    val planState by cachedTableState(Repo.Table.ITEMS, libraryPlanCache) { it.items() + it.suggestedItems() }
    val cols = colsState.orEmpty()
    val taskCardIds = remember(planState) {
        planState.orEmpty()
            .filter { it.kind == "task" }
            .mapNotNull { it.cardId }
            .toSet()
    }
    val selected = remember { mutableStateListOf<Long>() }
    var addTo by remember { mutableStateOf<List<Long>?>(null) }
    var collapsedGroups by rememberSaveable { mutableStateOf("") }
    val collapsed = collapsedGroups.split(',').filter { it.isNotEmpty() }.toSet()
    val list = cards
    if (list == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = t.amber, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
        }
        return
    }
    val shown = remember(list, filter) {
        when (filter) {
            "image" -> list.filter { it.type == TYPE_IMAGE }
            "voice" -> list.filter { it.type == TYPE_VOICE }
            "note" -> list.filter { it.type == TYPE_NOTE && com.craft.capturespace.data.Meta.link(it.meta) == null }
            "link" -> list.filter { com.craft.capturespace.data.Meta.link(it.meta) != null }
            else -> list
        }
    }
    val suggestion = remember(list) { list.firstOrNull { it.suggestion != null } }
    val groups = remember(shown) { captureGroups(shown) }
    val toggleGroup: (String) -> Unit = { id ->
        collapsedGroups = if (id in collapsed) (collapsed - id).joinToString(",") else (collapsed + id).joinToString(",")
    }

    Column {
        if (selected.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(Ico.Close, { selected.clear() }, description = "Cancelar")
                Text("${selected.size} seleccionadas", color = t.text, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                IconButton(Ico.Folder, { addTo = selected.toList() }, description = "Añadir a colección")
                IconButton(Ico.Trash, {
                    selected.forEach { App.instance.repo.moveToTrash(it) }
                    Toast.makeText(ctx, "Movido a la papelera", Toast.LENGTH_SHORT).show()
                    selected.clear()
                }, description = "Eliminar")
            }
        } else if (settings.showFilters && list.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Todas", filter == "all") { filter = "all" }
                Chip("Imágenes", filter == "image") { filter = "image" }
                Chip("Voz", filter == "voice") { filter = "voice" }
                Chip("Notas", filter == "note") { filter = "note" }
                Chip("Enlaces", filter == "link") { filter = "link" }
            }
        }
        if (list.isEmpty()) {
            EmptyState("VACIO", "Pulsa dos veces el botón de bajar volumen para capturar la pantalla, manténlo pulsado para grabar una nota de voz o usa la barra de abajo. Tus capturas aparecerán aquí.", Modifier.padding(top = 60.dp))
            return@Column
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "headline") { LibraryMonthBar(list) }
            // The original's Library: a row of collection cards (count, name, cover), then captures.
            if (cols.isNotEmpty() && filter == "all" && selected.isEmpty()) {
                item(key = "collections") {
                    Column {
                        Row(Modifier.fillMaxWidth().clickable { nav.homeTab = 2 }.padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("COLECCIONES", color = t.text, fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            Text("›", color = t.text, fontSize = 16.sp)
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            cols.forEach { c ->
                                Row(
                                    Modifier.width(170.dp).height(72.dp).clip(RoundedCornerShape(14.dp)).background(t.card)
                                        .clickable { nav.push(Screen.Collection(c.id)) }
                                ) {
                                    Column(Modifier.weight(1f).fillMaxHeight().padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                        Text("${c.count}", color = t.text3, fontSize = 11.sp)
                                        Text(c.name, color = t.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 17.sp)
                                    }
                                    if (c.coverFile != null) CaptureImage(c.coverFile, 200, Modifier.width(58.dp).fillMaxHeight())
                                }
                            }
                        }
                    }
                }
            }
            if (suggestion != null && filter == "all") {
                item(key = "suggestion") { SuggestionBanner(suggestion, nav) }
            }
            item(key = "captures-title") {
                Text(
                    "CAPTURAS", color = t.text, fontSize = 10.sp, letterSpacing = 1.4.sp,
                    fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp)
                )
            }
            if (groups.isEmpty()) {
                item(key = "captures-empty") {
                    Text(
                        "No hay capturas con este filtro.", color = t.text3, fontSize = 13.sp,
                        modifier = Modifier.padding(start = 8.dp, top = 8.dp)
                    )
                }
            }
            groups.forEach { group ->
                val expanded = group.id !in collapsed
                item(key = "group-${group.id}") {
                    CaptureGroupHeader(group, expanded) { toggleGroup(group.id) }
                }
                if (expanded) {
                    items(group.cards.chunked(3), key = { row -> "g-${group.id}-${row.first().id}" }) { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { c ->
                                LibraryCaptureTile(
                                    c,
                                    selected = c.id in selected,
                                    hasTask = c.id in taskCardIds,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        if (selected.isNotEmpty()) { if (c.id in selected) selected.remove(c.id) else selected.add(c.id) }
                                        else nav.push(Screen.Detail(c.id))
                                    },
                                    onLongClick = { if (c.id in selected) selected.remove(c.id) else selected.add(c.id) },
                                )
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
    addTo?.let { ids ->
        AddToCollectionDialog(ids, onDone = { addTo = null; selected.clear() })
    }
}

/** "18 FOTOS · 3 AUDIOS · 4 NOTAS ESTE MES", as one compact monospaced line. */
@Composable
private fun LibraryMonthBar(cards: List<Card>) {
    val t = LocalTones.current
    val line = remember(cards) {
        val monthStart = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val month = cards.filter { it.created >= monthStart }
        val parts = listOf(
            month.count { it.type == TYPE_IMAGE } to ("FOTO" to "FOTOS"),
            month.count { it.type == TYPE_VOICE } to ("AUDIO" to "AUDIOS"),
            month.count { it.type == TYPE_NOTE && com.craft.capturespace.data.Meta.link(it.meta) == null } to ("NOTA" to "NOTAS"),
            month.count { com.craft.capturespace.data.Meta.link(it.meta) != null } to ("ENLACE" to "ENLACES"),
        ).filter { it.first > 0 }.map { (n, words) -> "$n ${if (n == 1) words.first else words.second}" }
        if (parts.isEmpty()) "SIN CAPTURAS ESTE MES" else parts.joinToString(" · ") + " ESTE MES"
    }
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).clip(RoundedCornerShape(1.dp)).background(t.amber))
        Spacer(Modifier.width(9.dp))
        Text(
            line, color = t.text2, fontFamily = FontFamily.Monospace,
            fontSize = 10.sp, letterSpacing = 1.1.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

private data class CaptureGroup(val id: String, val label: String, val cards: List<Card>)

/** Today, yesterday, the rest of this week and everything older; only groups with captures are returned. */
private fun captureGroups(cards: List<Card>): List<CaptureGroup> {
    val today = startOfToday()
    val yesterday = today - 86_400_000L
    val week = today - 6 * 86_400_000L
    val byGroup = cards.groupBy {
        when {
            it.created >= today -> "today"
            it.created >= yesterday -> "yesterday"
            it.created >= week -> "week"
            else -> "older"
        }
    }
    return listOf(
        "today" to "HOY",
        "yesterday" to "AYER",
        "week" to "ESTA SEMANA",
        "older" to "ANTERIORES",
    ).mapNotNull { (id, label) -> byGroup[id]?.takeIf { it.isNotEmpty() }?.let { CaptureGroup(id, label, it) } }
}

@Composable
private fun CaptureGroupHeader(group: CaptureGroup, expanded: Boolean, onToggle: () -> Unit) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val rotation by animateFloatAsState(if (expanded) 90f else -90f, label = "group-chevron")
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(shape).background(t.card)
            .border(1.dp, t.border, shape)
            .clickable(onClickLabel = if (expanded) "Contraer" else "Expandir") {
                Haptics.tap(ctx); onToggle()
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${group.label} (${group.cards.size})", color = t.text2, fontFamily = FontFamily.Monospace,
            fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Icon(Ico.Back, t.text3, 14.dp, Modifier.rotate(rotation))
    }
}

/**
 * A capture in the three-column library grid: square, with a 1 dp hairline. Images show a cropped
 * preview and a one-line title over a soft gradient; audio a waveform and its length; notes and
 * links their icon and a short excerpt. A small amber type marker sits at the top right.
 */
@Composable
private fun LibraryCaptureTile(
    card: Card,
    selected: Boolean,
    hasTask: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(10.dp)
    val link = com.craft.capturespace.data.Meta.link(card.meta)
    val badge = when {
        hasTask -> Ico.Check
        card.type == TYPE_VOICE || card.audio != null -> Ico.Mic
        link != null -> Ico.Link
        else -> null
    }
    Box(
        modifier.aspectRatio(1f).clip(shape).background(t.card2)
            .then(
                if (selected) Modifier.border(2.dp, t.text, shape)
                else Modifier.border(1.dp, t.border, shape)
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = { Haptics.shortcut(ctx, "long-press"); onLongClick() },
                onClickLabel = if (selected) "Deseleccionar captura" else "Abrir captura",
                onLongClickLabel = "Seleccionar captura",
            )
    ) {
        when (card.type) {
            TYPE_IMAGE -> {
                val file = card.file
                if (file != null) {
                    CaptureImage(file, 480, Modifier.matchParentSize(), crop = true)
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon(Ico.Image, t.text3, 22.dp) }
                }
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.54f)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))))
                )
                val title = imageTitle(card)
                if (title.isNotBlank()) {
                    Text(
                        title, color = Color.White, fontSize = 10.sp, lineHeight = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .padding(start = 8.dp, end = 8.dp, bottom = 7.dp)
                    )
                }
            }
            TYPE_VOICE -> {
                Column(
                    Modifier.fillMaxSize().padding(10.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Waveform(card.id, Modifier.fillMaxWidth(0.9f).height(24.dp), t.text2)
                    Spacer(Modifier.height(7.dp))
                    Text(
                        durationLabel(card.durationMs), color = t.text, fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp, letterSpacing = 0.6.sp
                    )
                }
            }
            else -> {
                Column(Modifier.fillMaxSize().padding(9.dp)) {
                    Icon(if (link != null) Ico.Link else Ico.Note, t.text2, 15.dp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        noteExcerpt(card), color = t.text, fontSize = 10.sp, lineHeight = 13.sp,
                        maxLines = if (link != null) 3 else 4, overflow = TextOverflow.Ellipsis
                    )
                    if (link != null) {
                        Spacer(Modifier.weight(1f))
                        Text(
                            link.host, color = t.text3, fontFamily = FontFamily.Monospace,
                            fontSize = 8.sp, letterSpacing = 0.4.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
        if (badge != null) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp).clip(CircleShape)
                    .background(t.bg.copy(alpha = 0.78f)).border(1.dp, t.border.copy(alpha = 0.6f), CircleShape),
                contentAlignment = Alignment.Center
            ) { Icon(badge, t.amber, 11.dp) }
        }
    }
}

private fun imageTitle(card: Card): String =
    card.title.ifBlank { card.summary.lineSequence().firstOrNull().orEmpty() }
        .lineSequence().firstOrNull().orEmpty().trim().take(48)

private fun noteExcerpt(card: Card): String {
    val link = com.craft.capturespace.data.Meta.link(card.meta)
    val doc = com.craft.capturespace.data.Meta.doc(card.meta)
    return when {
        link != null -> link.title ?: link.description ?: card.displayTitle
        doc != null -> doc.title ?: card.displayTitle
        card.title.isNotBlank() -> card.title
        card.summary.isNotBlank() -> card.summary
        else -> card.note
    }.replace('\n', ' ').trim().take(140)
}

@Composable
private fun SuggestionBanner(card: Card, nav: Nav) {
    val t = LocalTones.current
    val s = card.suggestion ?: return
    val repo = App.instance.repo
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(t.card).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Ico.Sparkle, t.amber, 16.dp)
            Spacer(Modifier.width(6.dp))
            SectionLabel("Sugerido")
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (s.kind == "add") "¿Añadir \"${card.displayTitle}\" a tu colección ${s.name}?" else "¿Crear una colección ${s.name}?",
            color = t.text, fontSize = 14.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Confirmar", {
                if (s.kind == "add") repo.addToCollection(card.id, s.collectionId)
                else {
                    val id = repo.createCollection(s.name)
                    if (id > 0) {
                        repo.addToCollection(card.id, id)
                        // Gather the similar captures that led to the suggestion.
                        card.embedding?.let { e ->
                            repo.embeddings().filter { it.first != card.id && com.craft.capturespace.ai.Similarity.cosine(e, it.second) >= com.craft.capturespace.ai.Limits.SUGGEST_CREATE_MIN }
                                .forEach { repo.addToCollection(it.first, id) }
                        }
                    }
                }
                repo.setSuggestion(card.id, null)
            })
            Pill("Revisar", { nav.push(Screen.Detail(card.id)) }, filled = false)
            Pill("Descartar", { repo.setSuggestion(card.id, null) }, filled = false)
        }
    }
}

@Composable
fun AddToCollectionDialog(cardIds: List<Long>, onDone: () -> Unit) {
    val t = LocalTones.current
    val repo = App.instance.repo
    val cols by repoTableState(Repo.Table.COLLECTIONS) { it.collections() }
    var newName by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        containerColor = t.card,
        title = { Text("Añadir a colección") },
        text = {
            Column {
                (cols ?: emptyList()).forEach { c ->
                    Text(c.name, color = t.text, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                        cardIds.forEach { repo.addToCollection(it, c.id) }
                        cardIds.forEach { repo.setSuggestion(it, null) }
                        onDone()
                    }.padding(vertical = 12.dp, horizontal = 4.dp))
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(newName, { newName = it; error = null }, placeholder = { Text("Nueva colección") }, singleLine = true, isError = error != null)
                error?.let { Text(it, color = Palette.Red, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val id = repo.createCollection(newName)
                if (id < 0) { error = "Ya existe una colección con ese nombre"; return@TextButton }
                cardIds.forEach { repo.addToCollection(it, id) }
                onDone()
            }, enabled = newName.isNotBlank()) { Text("Crear", color = t.text) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancelar", color = t.text2) } }
    )
}

// ---------- Collections ----------

@Composable
private fun CollectionsTab(nav: Nav) {
    val t = LocalTones.current
    val cols by repoTableState(Repo.Table.COLLECTIONS) { it.collections() }
    var creating by remember { mutableStateOf(false) }
    val list = cols ?: return
    LazyVerticalStaggeredGrid(
        columns = StaggeredGridCells.Fixed(gridColumns()),
        contentPadding = PaddingValues(12.dp),
        verticalItemSpacing = 10.dp,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "new") {
            Column(
                Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(16.dp))
                    .border(1.dp, t.divider, RoundedCornerShape(16.dp)).clickable { creating = true }.padding(14.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Ico.Plus, t.text2)
                Spacer(Modifier.height(6.dp))
                Text("Crear una colección", color = t.text2, fontSize = 13.sp)
            }
        }
        items(list, key = { it.id }) { c ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(t.card).clickable { nav.push(Screen.Collection(c.id)) }) {
                if (c.coverFile != null) CaptureImage(c.coverFile, 400, Modifier.fillMaxWidth().height(110.dp))
                else Box(Modifier.fillMaxWidth().height(110.dp).background(t.card2), contentAlignment = Alignment.Center) { Icon(Ico.Folder, t.text3, 30.dp) }
                Column(Modifier.padding(12.dp)) {
                    Text(c.name, color = t.text, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${c.count} capturas", color = Color(0xFF777777), fontSize = 12.sp)
                }
            }
        }
        if (list.isEmpty()) item(span = StaggeredGridItemSpan.FullLine, key = "empty") {
            EmptyState("SIN COLECCIONES", "Agrupa capturas relacionadas. También recibirás sugerencias a medida que crezca tu espacio.")
        }
    }
    if (creating) CreateCollectionDialog(onDone = { id -> creating = false; if (id != null) nav.push(Screen.Collection(id)) })
}

/** Create a collection; finds related captures by meaning (the original's smart collection). */
@Composable
fun CreateCollectionDialog(onDone: (Long?) -> Unit) {
    val t = LocalTones.current
    val repo = App.instance.repo
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var candidates by remember { mutableStateOf<List<Card>?>(null) }
    var searching by remember { mutableStateOf(false) }
    val picked = remember { mutableStateListOf<Long>() }
    LaunchedEffect(searching) {
        if (!searching) return@LaunchedEffect
        try {
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.craft.capturespace.ai.Pipeline.smartCollection(name) }
            candidates = r; picked.clear(); picked.addAll(r.map { it.id })
            if (r.isEmpty()) error = "No se encontraron capturas relacionadas. Aún puedes crear esta colección."
        } catch (e: com.craft.capturespace.ai.AiException) {
            error = e.userMessage; candidates = emptyList()
        }
        searching = false
    }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        containerColor = t.card,
        title = { Text("Crear una colección") },
        text = {
            Column {
                OutlinedTextField(name, { name = it; error = null; candidates = null }, placeholder = { Text("Título de la colección") }, singleLine = true)
                Spacer(Modifier.height(8.dp))
                if (searching) Row(verticalAlignment = Alignment.CenterVertically) { Pulse(); Spacer(Modifier.width(8.dp)); Text("Buscando capturas relacionadas…", fontSize = 13.sp, color = t.text2) }
                error?.let { Text(it, color = t.text2, fontSize = 13.sp) }
                candidates?.takeIf { it.isNotEmpty() }?.let { list ->
                    SectionLabel("Capturas relacionadas")
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        items(list, key = { it.id }) { c ->
                            Row(Modifier.fillMaxWidth().clickable { if (c.id in picked) picked.remove(c.id) else picked.add(c.id) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(c.id in picked, { if (it) picked.add(c.id) else picked.remove(c.id) })
                                Text(c.displayTitle, color = t.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                if (candidates == null) TextButton(onClick = { searching = true }, enabled = name.isNotBlank() && !searching) { Text("Buscar relacionadas", color = t.text2) }
                TextButton(onClick = {
                    val id = repo.createCollection(name)
                    if (id < 0) { error = "Ya existe una colección con ese nombre"; return@TextButton }
                    picked.forEach { repo.addToCollection(it, id) }
                    onDone(id)
                }, enabled = name.isNotBlank()) { Text("Confirmar", color = t.text) }
            }
        },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancelar", color = t.text2) } }
    )
}

// ---------- Tasks and events ----------

@Composable
private fun TasksTab() {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val items by repoTableState(Repo.Table.ITEMS) { it.items() + it.suggestedItems() }
    var editing by remember { mutableStateOf<PlanItem?>(null) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    val all = items ?: return
    val todayStart = startOfToday()
    val today = remember(todayStart) {
        Instant.ofEpochMilli(todayStart).atZone(ZoneId.systemDefault()).toLocalDate()
    }
    val now = System.currentTimeMillis()
    val events = remember(all, todayStart) {
        val at = System.currentTimeMillis()
        all
            .filter { it.kind == "event" && !it.done && (it.end ?: it.start ?: at) >= todayStart }
            .sortedWith(
                compareBy<PlanItem> { it.start ?: Long.MAX_VALUE }
                    .thenByDescending { it.created }
            )
    }
    val eventGroups = remember(events, today) {
        events.groupBy { item ->
            item.start?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
        }
    }
    val tasks = remember(all) { all.filter { it.kind == "task" && !it.done } }
    val doneOrPast = remember(all, todayStart) {
        val at = System.currentTimeMillis()
        all.filter { it.done || (it.kind == "event" && (it.end ?: it.start ?: at) < todayStart) }
    }
    val todayEnd = todayStart + 86_400_000L
    val eToday = remember(events, todayEnd) { events.count { (it.start ?: 0) < todayEnd } }
    val tToday = remember(tasks, todayEnd) { tasks.count { it.start != null && it.start < todayEnd } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            val e = plural(eToday, "evento"); val k = plural(tToday, "tarea")
            Text(
                when {
                    eToday > 0 && tToday > 0 -> "Tienes $e y $k hoy."
                    eToday > 0 -> "Tienes $e hoy."
                    tToday > 0 -> "Tienes $k hoy."
                    else -> "Nada pendiente para hoy."
                },
                fontSize = 20.sp, color = t.text, fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(4.dp))
            Text("Los eventos y tareas encontrados en tus capturas aparecerán aquí.", fontSize = 13.sp, color = t.text3)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Añadir una tarea", { editing = PlanItem(0, null, "task", "", null, null, false, "", false, now) }, filled = false)
                Pill("Añadir un evento", { editing = PlanItem(0, null, "event", "", roundUpHour(), null, false, "", false, now) }, filled = false)
            }
            Spacer(Modifier.height(10.dp))
            SectionLabel("Eventos")
        }
        if (events.isEmpty()) item { Text("No hay eventos aquí", color = t.text3, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp)) }
        eventGroups.forEach { (date, groupEvents) ->
            item(key = "eh-${date ?: "sin-fecha"}") {
                Text(
                    eventGroupLabel(date, today, EventLocale),
                    color = t.text3, fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                )
            }
            items(groupEvents, key = { "e${it.id}" }) { item ->
                ItemRow(
                    item = item,
                    onEdit = { editing = item },
                    subtitle = eventRowSubtitle(ctx, item, today),
                    suggestedEventStyle = true,
                )
            }
        }
        item { Spacer(Modifier.height(8.dp)); SectionLabel("Tareas") }
        if (tasks.isEmpty()) item { Text("No hay tareas disponibles actualmente", color = t.text3, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp)) }
        items(tasks, key = { "t${it.id}" }) { ItemRow(it, onEdit = { editing = it }) }
        if (doneOrPast.isNotEmpty()) {
            item {
                Spacer(Modifier.height(8.dp))
                Text(if (showDone) "Ocultar completadas y pasadas" else "Completadas y pasadas (${doneOrPast.size})", color = t.text2, fontSize = 13.sp,
                    modifier = Modifier.clickable { showDone = !showDone }.padding(vertical = 8.dp))
            }
            if (showDone) items(doneOrPast, key = { "d${it.id}" }) { ItemRow(it, onEdit = { editing = it }) }
        }
    }
    editing?.let { ItemEditor(it, onDone = { editing = null }) }
}

private fun plural(n: Int, w: String) = if (n == 1) "1 $w" else "$n ${w}s"

fun startOfToday(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun roundUpHour(): Long = Calendar.getInstance().apply {
    add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** "In 12 min", "Overdue 5 min", "Tomorrow 10:00"… */
fun whenLabel(ctx: android.content.Context, item: PlanItem): String {
    val s = item.start ?: return "Sin especificar"
    val now = System.currentTimeMillis()
    val diff = s - now
    val time = DateFormat.getTimeFormat(ctx).format(Date(s))
    val day = startOfToday()
    return when {
        !item.allDay && diff in 0 until 3_600_000L -> "En ${diff / 60_000 + 1} min"
        !item.allDay && diff in -3_600_000L until 0 && !item.done -> "Atrasada ${-diff / 60_000} min"
        s in day until day + 86_400_000L -> if (item.allDay) "Hoy · Todo el día" else "Hoy $time"
        s in day + 86_400_000L until day + 2 * 86_400_000L -> if (item.allDay) "Mañana · Todo el día" else "$time Mañana"
        s in day - 86_400_000L until day -> if (item.allDay) "Ayer" else "$time Ayer"
        else -> DateFormat.getMediumDateFormat(ctx).format(Date(s)) + if (item.allDay) "" else " $time"
    }
}

@Composable
private fun ItemRow(
    item: PlanItem,
    onEdit: () -> Unit,
    subtitle: String? = null,
    suggestedEventStyle: Boolean = false,
) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val repo = App.instance.repo
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val suggestedEvent = suggestedEventStyle && item.suggested
    Row(
        Modifier.fillMaxWidth().clip(shape).background(t.card)
            .then(if (suggestedEvent) Modifier.suggestedDashedBorder(t.amber) else Modifier)
            .clickable(onClick = onEdit)
            .padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.kind == "task") {
            Checkbox(item.done, { done ->
                if (item.suggested) repo.confirmItem(item.id)
                repo.setItemDone(item.id, done)
                if (done) Reminders.cancel(ctx, item.id) else Reminders.schedule(ctx, item.copy(done = false))
            })
        } else {
            Box(Modifier.padding(14.dp).size(10.dp).clip(CircleShape).background(if (item.done) t.text3 else t.amber))
        }
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(item.title, color = t.text, fontSize = 15.sp, textDecoration = if (item.done) TextDecoration.LineThrough else null, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle ?: listOf(whenLabel(ctx, item), item.location).filter { it.isNotBlank() }.joinToString(" · "),
                color = t.text3, fontSize = 12.sp
            )
            if (suggestedEvent) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "• IA SUGERIDO",
                    color = t.amber, fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp, letterSpacing = 0.8.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(t.amber.copy(alpha = 0.12f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
        if (suggestedEvent) {
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(t.amber.copy(alpha = 0.12f))
                    .border(1.dp, t.amber.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .clickable(onClickLabel = "Añadir evento sugerido") {
                        Haptics.tap(ctx)
                        repo.confirmItem(item.id)?.let { Reminders.schedule(ctx, it) }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("Añadir", color = t.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.width(2.dp))
        }
        Box {
            IconButton(Ico.More, { menu = true }, description = "Más")
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text(if (item.kind == "task") "Convertir en evento" else "Convertir en tarea") }, onClick = {
                    menu = false
                    val conv = item.copy(kind = if (item.kind == "task") "event" else "task", start = item.start ?: if (item.kind == "task") roundUpHour() else null)
                    repo.updateItem(conv); Reminders.schedule(ctx, conv)
                })
                if (item.kind == "task") DropdownMenuItem(text = { Text(if (item.done) "Marcar como no completada" else "Marcar como completada") }, onClick = {
                    menu = false
                    val done = !item.done
                    if (item.suggested) repo.confirmItem(item.id)
                    repo.setItemDone(item.id, done)
                    if (done) Reminders.cancel(ctx, item.id) else Reminders.schedule(ctx, item.copy(done = false))
                })
                DropdownMenuItem(text = { Text("Añadir al calendario") }, onClick = { menu = false; addToCalendar(ctx, item) })
                item.cardId?.let { cid ->
                    DropdownMenuItem(text = { Text("Abrir captura") }, onClick = {
                        menu = false
                        ctx.startActivity(Intent(ctx, MainActivity::class.java).putExtra("card", cid).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    })
                }
                DropdownMenuItem(text = { Text("Eliminar", color = Palette.Red) }, onClick = {
                    menu = false; Reminders.cancel(ctx, item.id); repo.deleteItem(item.id)
                })
            }
        }
    }
}

private val EventLocale = Locale.forLanguageTag("es-AR")

private fun Modifier.suggestedDashedBorder(color: Color): Modifier = drawBehind {
    val stroke = 1.dp.toPx()
    val inset = stroke / 2f
    drawRoundRect(
        color = color.copy(alpha = 0.55f),
        topLeft = Offset(inset, inset),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(14.dp.toPx() - inset),
        style = Stroke(
            width = stroke,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
        )
    )
}

private fun eventDayMonth(date: LocalDate, locale: Locale): String {
    val weekday = date.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
        .replaceFirstChar { it.uppercase(locale) }
    val month = date.month.getDisplayName(TextStyle.SHORT, locale).removeSuffix(".")
    return "$weekday ${date.dayOfMonth} $month"
}

private fun eventDateLabel(date: LocalDate, today: LocalDate, locale: Locale): String =
    eventDayMonth(date, locale) + if (date.year == today.year) "" else " ${date.year}"

private fun eventGroupLabel(date: LocalDate?, today: LocalDate, locale: Locale): String = when (date) {
    null -> "SIN FECHA"
    today -> "HOY · ${eventDayMonth(date, locale)}"
    today.plusDays(1) -> "MAÑANA · ${eventDayMonth(date, locale)}"
    else -> eventDateLabel(date, today, locale).uppercase(locale)
}

private fun eventRowSubtitle(ctx: android.content.Context, item: PlanItem, today: LocalDate): String {
    val start = item.start
    val main = when {
        start == null -> "Sin especificar"
        else -> {
            val date = Instant.ofEpochMilli(start).atZone(ZoneId.systemDefault()).toLocalDate()
            val time = if (item.allDay) "Todo el día" else eventTimeLabel(start)
            if (date == today || date == today.plusDays(1)) time
            else "$time · ${eventDateLabel(date, today, EventLocale)}"
        }
    }
    return listOf(main, item.location).filter { it.isNotBlank() }.joinToString(" · ")
}

fun addToCalendar(ctx: android.content.Context, item: PlanItem) {
    com.craft.capturespace.data.CalendarSync.addToCalendar(ctx, item)
}

/** Add or edit a task or an event: title, date and time, all day, location. */
@Composable
fun ItemEditor(item: PlanItem, onDone: () -> Unit) {
    ItemEditorBody(item, onDone)
}

/** "Today" / "Tomorrow" for those days, as the original's Date row shows; null otherwise. */
private fun dayWord(ms: Long): String? {
    val d = (ms - startOfToday()).let { if (it < 0) -1 else it / 86_400_000L }
    return when (d) { 0L -> "Hoy"; 1L -> "Mañana"; else -> null }
}

@Composable
private fun TimeDateRow(label: String, value: String, onClick: () -> Unit) {
    val t = LocalTones.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(t.chip).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = t.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, color = t.text2, fontSize = 14.sp)
        Spacer(Modifier.width(6.dp))
        Text("›", color = t.text2, fontSize = 18.sp)
    }
}

@Composable
private fun ItemEditorBody(item: PlanItem, onDone: () -> Unit) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val repo = App.instance.repo
    var title by remember { mutableStateOf(item.title) }
    var start by remember { mutableStateOf(item.start) }
    var end by remember { mutableStateOf(item.end) }
    var allDay by remember { mutableStateOf(item.allDay) }
    var location by remember { mutableStateOf(item.location) }
    var error by remember { mutableStateOf<String?>(null) }
    fun pick(initial: Long?, set: (Long?) -> Unit) {
        val c = Calendar.getInstance().apply { timeInMillis = initial ?: roundUpHour() }
        android.app.DatePickerDialog(ctx, { _, y, m, d ->
            c.set(y, m, d)
            if (allDay) { c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); set(c.timeInMillis) }
            else android.app.TimePickerDialog(ctx, { _, h, min ->
                c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, min); c.set(Calendar.SECOND, 0); set(c.timeInMillis)
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), DateFormat.is24HourFormat(ctx)).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }
    fun fmt(ms: Long?) = ms?.let {
        DateFormat.getMediumDateFormat(ctx).format(Date(it)) + if (allDay) "" else " " + DateFormat.getTimeFormat(ctx).format(Date(it))
    } ?: "Asignar una hora"
    AlertDialog(
        onDismissRequest = onDone,
        containerColor = t.card,
        title = { Text(if (item.id == 0L) (if (item.kind == "task") "Añadir una tarea" else "Añadir un evento") else "Editar") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, placeholder = { Text("Nombre") }, singleLine = true)
                // As in the original: "Event time" with Clear, then a Time row and a Date row.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (item.kind == "task") "Hora de vencimiento" else "Hora del evento", color = t.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    if (start != null) Text("Borrar", color = t.text, fontSize = 14.sp, modifier = Modifier.clickable { start = null; end = null }.padding(6.dp))
                }
                val base = Calendar.getInstance().apply { timeInMillis = start ?: roundUpHour() }
                if (!allDay) TimeDateRow("Hora", start?.let { DateFormat.getTimeFormat(ctx).format(Date(it)) } ?: "Sin establecer") {
                    android.app.TimePickerDialog(ctx, { _, h, min ->
                        base.set(Calendar.HOUR_OF_DAY, h); base.set(Calendar.MINUTE, min); base.set(Calendar.SECOND, 0); start = base.timeInMillis
                    }, base.get(Calendar.HOUR_OF_DAY), base.get(Calendar.MINUTE), DateFormat.is24HourFormat(ctx)).show()
                }
                TimeDateRow("Fecha", start?.let { dayWord(it) ?: DateFormat.getMediumDateFormat(ctx).format(Date(it)) } ?: "Sin establecer") {
                    android.app.DatePickerDialog(ctx, { _, y, m, d -> base.set(y, m, d); start = base.timeInMillis },
                        base.get(Calendar.YEAR), base.get(Calendar.MONTH), base.get(Calendar.DAY_OF_MONTH)).show()
                }
                if (item.kind == "event") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Hasta", color = t.text3, modifier = Modifier.width(56.dp))
                        Text(if (end == null) "Sin especificar" else fmt(end), color = t.text, modifier = Modifier.clickable { pick(end ?: start) { end = it } }.padding(8.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Todo el día", color = t.text, modifier = Modifier.weight(1f))
                        SpaceSwitch(allDay, { allDay = it })
                    }
                    OutlinedTextField(location, { location = it }, placeholder = { Text("Ubicación") }, singleLine = true)
                }
                error?.let { Text(it, color = Palette.Red, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (title.isBlank()) { error = "Entrada no válida"; return@TextButton }
                val s = start; val e = end
                if (s != null && e != null && e <= s) { error = "La hora de fin debe ser posterior a la hora de inicio"; return@TextButton }
                val saved = if (item.id == 0L) {
                    val id = repo.addItem(item.kind, title, s, e, allDay, location)
                    repo.item(id)
                } else {
                    item.copy(title = title.trim(), start = s, end = e, allDay = allDay, location = location.trim()).also { repo.updateItem(it) }
                }
                saved?.let { Reminders.schedule(ctx, it) }
                onDone()
            }) { Text("Guardar", color = t.text) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancelar", color = t.text2) } }
    )
}

package com.craft.capturespace.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon as AndroidIcon
import android.net.Uri
import android.os.Build
import android.provider.Settings as SysSettings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.craft.capturespace.App
import com.craft.capturespace.BuildConfig
import com.craft.capturespace.R
import com.craft.capturespace.ai.CloudAi
import com.craft.capturespace.ai.LocalAi
import com.craft.capturespace.ai.Pipeline
import com.craft.capturespace.capture.CaptureActivity
import com.craft.capturespace.data.Backup
import com.craft.capturespace.data.CalendarSync
import com.craft.capturespace.data.CloudPrefs
import com.craft.capturespace.data.Notifications
import com.craft.capturespace.data.Reminders
import com.craft.capturespace.messages.ui.hasNotificationListenerAccess
import com.craft.capturespace.messages.ui.openNotificationListenerSettings
import com.craft.capturespace.screenshots.ScreenshotObserver
import com.craft.capturespace.shortcuts.CaptureTile
import com.craft.capturespace.shortcuts.KeyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(nav: Nav) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val s = App.instance.settings
    val scope = rememberCoroutineScope()

    // Re-read system state (accessibility, assistant) whenever we come back to this screen.
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val serviceOn = remember(tick) { keyServiceEnabled(ctx) }
    val assistantOn = remember(tick) { isDefaultAssistant(ctx) }
    val notificationAccessOn = remember(tick) { hasNotificationListenerAccess(ctx) }

    var linkPreviews by remember { mutableStateOf(s.linkPreviews == "on") }
    var auto by remember { mutableStateOf(s.autoAnalyze) }
    var autoCreateVoice by remember { mutableStateOf(s.autoCreateVoice) }
    var deleteCaptureAuto by remember { mutableStateOf(s.autoDeleteCaptureOnComplete) }
    val theme by ThemeStore.theme.collectAsState()
    var filters by remember { mutableStateOf(s.showFilters) }
    var haptics by remember { mutableStateOf(s.haptics) }
    var volume by remember { mutableStateOf(s.volumeShortcut) }
    var dbl by remember { mutableStateOf(s.doublePressAction) }
    var hold by remember { mutableStateOf(s.holdAction) }
    var floating by remember { mutableStateOf(s.floatingButton) }
    var disclose by remember { mutableStateOf(false) }
    var notif by remember { mutableStateOf(s.notificationShortcut) }
    var assist by remember { mutableStateOf(s.assistAction) }
    var reminders by remember { mutableStateOf(s.reminders) }
    var lead by remember { mutableIntStateOf(s.reminderLeadMinutes) }
    var detectShots by remember(tick) { mutableStateOf(s.detectScreenshots && ScreenshotObserver.hasPermission(ctx)) }

    val cloud = App.instance.cloud
    var cloudProvider by remember { mutableStateOf(cloud.provider) }
    var geminiKey by remember { mutableStateOf(cloud.key(CloudPrefs.GEMINI)) }
    var geminiModel by remember { mutableStateOf(cloud.model(CloudPrefs.GEMINI)) }
    var groqKey by remember { mutableStateOf(cloud.key(CloudPrefs.GROQ)) }
    var groqModel by remember { mutableStateOf(cloud.model(CloudPrefs.GROQ)) }
    var openrouterKey by remember { mutableStateOf(cloud.key(CloudPrefs.OPENROUTER)) }
    var openrouterModel by remember { mutableStateOf(cloud.model(CloudPrefs.OPENROUTER)) }
    var cloudStatus by remember(tick) { mutableStateOf(cloud.lastStatus) }
    var geminiStatus by remember(tick) { mutableStateOf(cloud.geminiStatus) }
    var groqStatus by remember(tick) { mutableStateOf(cloud.groqStatus) }
    var openrouterStatus by remember(tick) { mutableStateOf(cloud.openrouterStatus) }
    var testingCloud by remember { mutableStateOf(false) }

    // Calendar sync state and permissions (READ_CALENDAR / WRITE_CALENDAR).
    var calendarSync by remember { mutableStateOf(s.calendarSync) }
    var calendarId by remember { mutableStateOf(s.calendarId) }
    var calendars by remember { mutableStateOf<List<CalendarSync.CalendarInfo>>(emptyList()) }
    val calendarPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (!CalendarSync.hasPermissions(ctx)) {
            calendarSync = false
            s.calendarSync = false
        }
        tick++
    }
    LaunchedEffect(tick) {
        if (s.detectScreenshots && ScreenshotObserver.hasPermission(ctx)) {
            ScreenshotObserver.start(ctx.applicationContext)
        }
        calendars = if (CalendarSync.hasPermissions(ctx)) {
            withContext(Dispatchers.IO) { CalendarSync.listCalendars(ctx.applicationContext) }
        } else emptyList()
        if (calendars.isNotEmpty() && calendars.none { it.id == calendarId }) {
            calendarId = calendars.first().id
            s.calendarId = calendarId
        }
    }

    // Screenshot detection permission: images on Android 13+, external storage on Android 12-.
    val screenshotPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            detectShots = true
            s.detectScreenshots = true
            ScreenshotObserver.start(ctx.applicationContext)
        } else {
            detectShots = false
            s.detectScreenshots = false
            ScreenshotObserver.stop(ctx.applicationContext)
            Toast.makeText(ctx, "Permiso de imágenes necesario para detectar capturas.", Toast.LENGTH_SHORT).show()
        }
        tick++
    }

    // Native backup/export and restore/import through Android's document picker.
    var backupBusy by remember { mutableStateOf(false) }
    val exportBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null && !backupBusy) {
            backupBusy = true
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Backup.exportBackup(ctx.applicationContext, uri) }
                backupBusy = false
                Toast.makeText(ctx, if (ok) "Respaldo exportado." else "No se pudo exportar el respaldo.", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val importBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !backupBusy) {
            backupBusy = true
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Backup.importBackup(ctx.applicationContext, uri) }
                backupBusy = false
                Toast.makeText(
                    ctx,
                    if (ok) "Respaldo importado." else "No se pudo importar el respaldo.",
                    Toast.LENGTH_SHORT,
                ).show()
                if (ok) {
                    tick++
                    (ctx as? android.app.Activity)?.recreate()
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(t.bg)) {
        TopBar("Ajustes", nav)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {

            // ---------------- Profile ----------------
            Group("Foto de perfil") {
                AvatarPicker()
            }

            // ---------------- AI ----------------
            Group("Análisis con IA") {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(t.card2).padding(12.dp)) {
                    Column {
                        Text(if (LocalAi.ready && LocalAi.proven) "IA en el dispositivo: lista" else if (LocalAi.ready) "IA en el dispositivo: instalada, aún sin comprobar" else "IA en el dispositivo: no configurada", color = t.text, fontWeight = FontWeight.Medium)
                        Text(LocalAi.statusLine, color = t.text2, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Pill("Gestionar modelos en el dispositivo", { nav.push(Screen.Models) }, Modifier.fillMaxWidth(), filled = false)
                Spacer(Modifier.height(6.dp))
                Toggle("Analizar nuevas capturas automáticamente", "Se ejecuta en este teléfono o en la nube si configuras un proveedor.", auto) { auto = it; s.autoAnalyze = it }
            }

            // ---------------- Cloud AI ----------------
            Group("IA en la Nube (APIs)") {
                Text(
                    "Usa un proveedor en la nube para el análisis. Si falla, tarda demasiado o no hay conexión, la app vuelve al motor local.",
                    color = t.text2, fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                Choice("Proveedor principal", cloudProvider, listOf(
                    CloudPrefs.AUTO to "Automático",
                    CloudPrefs.GEMINI.id to "Gemini",
                    CloudPrefs.GROQ.id to "Groq",
                    CloudPrefs.OPENROUTER.id to "OpenRouter",
                    CloudPrefs.LOCAL to "Solo Local",
                )) { cloudProvider = it; cloud.provider = it }

                Text(
                    if (cloudStatus.isBlank()) "Sin comprobar" else cloudStatus,
                    color = t.text2, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(6.dp))
                Pill(if (testingCloud) "Probando..." else "Probar conexión", {
                    if (!testingCloud) {
                        testingCloud = true
                        cloudStatus = "Probando..."
                        geminiStatus = "Probando..."
                        groqStatus = "Probando..."
                        openrouterStatus = "Probando..."
                        scope.launch {
                            // The three providers run in parallel on Dispatchers.IO (8 s each).
                            val done = CloudAi.testAllConnections()
                            geminiStatus = cloud.geminiStatus
                            groqStatus = cloud.groqStatus
                            openrouterStatus = cloud.openrouterStatus
                            cloudStatus = done
                            testingCloud = false
                        }
                    }
                }, Modifier.fillMaxWidth(), filled = false, enabled = !testingCloud)

                Spacer(Modifier.height(8.dp))
                val statusesNow = mapOf(
                    CloudPrefs.GEMINI.id to geminiStatus,
                    CloudPrefs.GROQ.id to groqStatus,
                    CloudPrefs.OPENROUTER.id to openrouterStatus,
                )
                val activeFallbackId = if (cloudProvider == CloudPrefs.AUTO) {
                    CloudPrefs.PROVIDERS.filter { cloud.hasKey(it) }.drop(1)
                        .firstOrNull { friendlyConnectionStatus(statusesNow[it.id].orEmpty()).startsWith("Conectado") }?.id
                } else null
                ConnectionStatusCard(geminiStatus, groqStatus, openrouterStatus, activeFallbackId)

                CloudKeyField(
                    provider = CloudPrefs.GEMINI,
                    apiKey = geminiKey,
                    onApiKey = { geminiKey = it; cloud.setKey(CloudPrefs.GEMINI, it) },
                    model = geminiModel,
                    onModel = { geminiModel = it; cloud.setModel(CloudPrefs.GEMINI, it) },
                )
                CloudKeyField(
                    provider = CloudPrefs.GROQ,
                    apiKey = groqKey,
                    onApiKey = { groqKey = it; cloud.setKey(CloudPrefs.GROQ, it) },
                    model = groqModel,
                    onModel = { groqModel = it; cloud.setModel(CloudPrefs.GROQ, it) },
                )
                CloudKeyField(
                    provider = CloudPrefs.OPENROUTER,
                    apiKey = openrouterKey,
                    onApiKey = { openrouterKey = it; cloud.setKey(CloudPrefs.OPENROUTER, it) },
                    model = openrouterModel,
                    onModel = { openrouterModel = it; cloud.setModel(CloudPrefs.OPENROUTER, it) },
                )

                Text("Sin claves configuradas, todas las capturas se analizan en este teléfono.", color = t.text3, fontSize = 12.sp)
            }

            // ---------------- Shortcuts ----------------
            Group("Atajos de captura") {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(t.card2).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Servicio de atajos de teclas", color = t.text, fontWeight = FontWeight.Medium)
                        Text(if (serviceOn) "Activado" else "Necesario para bajar volumen, el botón flotante y la captura de pantalla", color = t.text2, fontSize = 12.sp)
                    }
                    Pill(if (serviceOn) "Gestionar" else "Activar", {
                        if (serviceOn) open(ctx, Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS)) else disclose = true
                    }, filled = !serviceOn)
                }
                if (!serviceOn && android.os.Build.VERSION.SDK_INT >= 33) {
                    // Android 13+ blocks accessibility for apps installed from a file until the
                    // person allows it themselves in App info. This only explains Android's own steps.
                    Spacer(Modifier.height(8.dp))
                    val infoShape = RoundedCornerShape(12.dp)
                    Column(
                        Modifier.fillMaxWidth().clip(infoShape)
                            .background(t.amber.copy(alpha = if (t.dark) 0.14f else 0.12f))
                            .border(1.dp, t.amber.copy(alpha = 0.45f), infoShape)
                            .padding(12.dp)
                    ) {
                        Text(
                            "¿Ves \"Acceso denegado a la aplicación\" o \"Ajuste restringido\"?",
                            color = t.text, fontWeight = FontWeight.Medium, fontSize = 13.sp
                        )
                        Text(RESTRICTED_STEPS, color = t.text2, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 4.dp))
                        Spacer(Modifier.height(10.dp))
                        Pill("Abrir información de la app", {
                            open(ctx, Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))
                        }, Modifier.fillMaxWidth(), filled = true, maxLines = 1, softWrap = false)
                        Spacer(Modifier.height(8.dp))
                        Pill("Accesibilidad", {
                            open(ctx, Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS))
                        }, Modifier.fillMaxWidth(), filled = false, maxLines = 1, softWrap = false)
                    }
                }
                if (disclose) A11yDisclosureDialog(
                    onAccept = { disclose = false; open(ctx, Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    onDismiss = { disclose = false },
                )
                Spacer(Modifier.height(6.dp))
                Toggle("Atajo de bajar volumen", "Pulsa dos veces bajar volumen rápidamente, o mantén pulsado.", volume) { volume = it; s.volumeShortcut = it }
                if (volume) {
                    Choice("Doble pulsación", dbl, listOf("screenshot" to "Capturar la pantalla", "open" to "Abrir el menú de captura")) { dbl = it; s.doublePressAction = it }
                    Choice("Mantener pulsado", hold, listOf("voice" to "Grabar una captura de voz", "none" to "Nada (volumen normal)")) { hold = it; s.holdAction = it }
                }
                Toggle("Botón flotante", "Toca para el menú, mantén para capturar, arrastra para mover.", floating) { floating = it; s.floatingButton = it }
                Toggle("Atajo de notificación", "Una notificación discreta con botones de Pantalla, Voz y Nota.", notif) {
                    notif = it; s.notificationShortcut = it
                    if (it) Notifications.showShortcut(ctx) else Notifications.hideShortcut(ctx)
                }
                Spacer(Modifier.height(6.dp))
                ActionRow("Mosaico de ajustes rápidos", "Añade el mosaico Captura a tu panel de ajustes rápidos.", "Añadir mosaico") { requestTile(ctx) }
                ActionRow("Atajos de pantalla de inicio", "Fija un atajo de captura en tu pantalla de inicio.", "Fijar") { pinShortcut(ctx) }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(t.card2).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Botón de encendido / asistente", color = t.text, fontWeight = FontWeight.Medium)
                        Text(
                            if (assistantOn) "Activado. Mantén el botón de encendido para capturar."
                            else "Configúralo como asistente digital para capturar con el botón de encendido.",
                            color = t.text2, fontSize = 12.sp
                        )
                    }
                    Pill(if (assistantOn) "Gestionar" else "Configurar", { openAssistantSettings(ctx) }, filled = !assistantOn)
                }
                Choice("El asistente abre", assist, listOf("menu" to "El menú de captura", "screenshot" to "Capturar la pantalla", "voice" to "Grabación de voz", "note" to "Una nueva nota")) { assist = it; s.assistAction = it }
                Toggle("Vibración táctil", "Una vibración suave en botones y atajos.", haptics) { haptics = it; s.haptics = it }
            }

            // ---------------- Messages and notifications ----------------
            Group("Mensajes y notificaciones") {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(t.card2).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Acceso a notificaciones", color = t.text, fontWeight = FontWeight.Medium)
                        Text(
                            if (notificationAccessOn) "Activado. Los mensajes de WhatsApp, Mensajes y Telegram llegan a la bandeja."
                            else "Desactivado. Actívalo para reunir y responder tus mensajes desde Open Essential.",
                            color = t.text2,
                            fontSize = 12.sp,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Pill(if (notificationAccessOn) "Gestionar" else "Activar", {
                        openNotificationListenerSettings(ctx)
                    }, filled = !notificationAccessOn)
                }
            }

            // ---------------- Photos ----------------
            Group("Fotos") {
                var mediaLoc by remember(tick) { mutableStateOf(Build.VERSION.SDK_INT < 29 || ctx.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) }
                val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { mediaLoc = it }
                ActionRow("Ubicaciones de fotos",
                    if (mediaLoc) "Activado. Muestra dónde se tomó una foto."
                    else "Muestra dónde se tomó una foto. Android solicita acceso a las fotos.",
                    if (mediaLoc) "Gestionar" else "Permitir") {
                    if (mediaLoc) open(ctx, Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))
                    else ask.launch(android.Manifest.permission.ACCESS_MEDIA_LOCATION)
                }
                Spacer(Modifier.height(4.dp))
                Toggle(
                    "Detectar capturas de pantalla",
                    "Muestra una notificación al hacer una captura para guardarla en tu espacio o descartarla.",
                    detectShots,
                ) { on ->
                    if (on) {
                        if (ScreenshotObserver.hasPermission(ctx)) {
                            detectShots = true
                            s.detectScreenshots = true
                            ScreenshotObserver.start(ctx.applicationContext)
                        } else {
                            screenshotPerm.launch(ScreenshotObserver.requiredPermission())
                        }
                    } else {
                        detectShots = false
                        s.detectScreenshots = false
                        ScreenshotObserver.stop(ctx.applicationContext)
                    }
                }
            }

            // ---------------- Links ----------------
            Group("Enlaces") {
                Toggle("Obtener vistas previas de los enlaces que comparto",
                    "Solo lee la página pública. Se omiten las publicaciones privadas o con inicio de sesión.",
                    linkPreviews) { linkPreviews = it; s.linkPreviews = if (it) "on" else "off" }
            }

            // ---------------- Tasks ----------------
            Group("Tareas y eventos") {
                Toggle("Creación automática por voz", "Crea el recordatorio, tarea o evento cuando lo pides explícitamente (\"recuérdame…\", \"crea un evento…\", \"agenda…\").", autoCreateVoice) {
                    autoCreateVoice = it; s.autoCreateVoice = it
                }
                Toggle("Eliminar captura al completar", "En las tareas creadas automáticamente, borra la captura y su archivo al marcarlas como hechas.", deleteCaptureAuto) {
                    deleteCaptureAuto = it; s.autoDeleteCaptureOnComplete = it
                }
                Toggle("Recordatorios", "Avísame antes de los eventos y tareas con hora.", reminders) {
                    reminders = it; s.reminders = it
                    if (it && Build.VERSION.SDK_INT >= 31) {
                        val am = ctx.getSystemService(android.app.AlarmManager::class.java)
                        if (!am.canScheduleExactAlarms()) open(ctx, Intent(SysSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + ctx.packageName)))
                    }
                    Reminders.rescheduleAll(ctx)
                }
                if (reminders) Choice("Avisarme", lead.toString(), listOf("0" to "A la hora", "5" to "5 minutos antes", "10" to "10 minutos antes", "30" to "30 minutos antes", "60" to "1 hora antes")) {
                    lead = it.toInt(); s.reminderLeadMinutes = lead; Reminders.rescheduleAll(ctx)
                }
            }

            // ---------------- Appearance ----------------
            Group("Apariencia") {
                Text("Tema de la aplicación", color = t.text, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                ThemeChips(theme) { ThemeStore.set(it) }
            }

            // ---------------- Look ----------------
            Group("Pantalla") {
                Toggle("Mostrar filtros en la biblioteca", "Filtros de Capturas de pantalla, Voz, Notas y Enlaces encima de tus capturas.", filters) { filters = it; s.showFilters = it }
            }

            // ---------------- Calendar ----------------
            Group("Calendario") {
                Toggle(
                    "Sincronizar eventos automáticamente",
                    "Inserta los eventos en el calendario del teléfono y los elimina al borrarlos aquí.",
                    calendarSync,
                ) { on ->
                    calendarSync = on
                    s.calendarSync = on
                    if (on && !CalendarSync.hasPermissions(ctx)) {
                        calendarPerm.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                    }
                }
                if (!CalendarSync.hasPermissions(ctx)) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Permite el acceso al calendario para consultar los calendarios locales y sincronizar eventos.",
                        color = t.text2, fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Pill("Permitir acceso al calendario", {
                        calendarPerm.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                    }, Modifier.fillMaxWidth(), filled = false, maxLines = 1, softWrap = false)
                } else if (calendars.isEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("No se encontró ningún calendario local en este teléfono.", color = t.text2, fontSize = 12.sp)
                } else {
                    val options = calendars.map { it.id.toString() to it.label }
                    val selected = calendars.firstOrNull { it.id == calendarId }?.id?.toString()
                        ?: calendars.first().id.toString()
                    Spacer(Modifier.height(4.dp))
                    Choice("Calendario local", selected, options) { picked ->
                        calendarId = picked.toLongOrNull() ?: -1L
                        s.calendarId = calendarId
                    }
                }
                Text(
                    "Los eventos creados a mano, aceptados desde una sugerencia o creados por voz se añaden directamente al calendario elegido.",
                    color = t.text3, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp),
                )
            }

            // ---------------- Storage ----------------
            Group("Almacenamiento") {
                Text("Todo permanece en este teléfono.", color = t.text2, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                ActionRow("Papelera", "Las capturas eliminadas permanecen aquí durante 30 días.", "Abrir") { nav.push(Screen.Trash) }
            }

            // ---------------- Backup and migration ----------------
            Group("Respaldo y migración") {
                Text(
                    "Exporta la base de datos, tus capturas y tus preferencias y claves de API a un archivo .zip, o restáuralos desde uno.",
                    color = t.text2, fontSize = 12.sp, lineHeight = 17.sp,
                )
                Spacer(Modifier.height(10.dp))
                Pill(
                    if (backupBusy) "Exportando..." else "Exportar respaldo",
                    {
                        if (!backupBusy) {
                            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
                            exportBackup.launch("open-essential-backup-$stamp.zip")
                        }
                    },
                    Modifier.fillMaxWidth(), filled = false, enabled = !backupBusy,
                    maxLines = 1, softWrap = false,
                )
                Spacer(Modifier.height(8.dp))
                Pill(
                    "Importar respaldo",
                    {
                        if (!backupBusy) importBackup.launch(arrayOf("application/zip", "application/octet-stream"))
                    },
                    Modifier.fillMaxWidth(), filled = false, enabled = !backupBusy,
                    maxLines = 1, softWrap = false,
                )
            }

            Group("Acerca de") {
                Text("Open Essential " + BuildConfig.VERSION_NAME, color = t.text)
                Text("Aplicación independiente. No afiliada a ningún fabricante de teléfonos.", color = t.text2, fontSize = 13.sp)
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "OPEN-ESSENTIAL v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                color = t.text3,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 1.1.sp,
                modifier = Modifier.fillMaxWidth().padding(bottom = 32.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}


/** Android's own steps to allow a restricted setting for an app installed from a file. */
private const val RESTRICTED_STEPS = """Android bloquea esto para las aplicaciones instaladas desde un archivo hasta que lo permitas:
1. Intenta activar "Open Essential buttons" en Accesibilidad una vez y cierra el mensaje.
2. Toca Abrir información de la app, luego el menú ⋮ de arriba a la derecha, luego "Permitir ajustes restringidos" y confirma con tu PIN o huella.
3. Vuelve a Accesibilidad, abre "Open Essential buttons" y actívalo.
Si no ves el menú ⋮, haz primero el paso 1; solo aparece después de que Android haya bloqueado la aplicación una vez."""

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemeChips(selected: AppTheme, onPick: (AppTheme) -> Unit) {
    val t = LocalTones.current
    val options = listOf(
        AppTheme.SYSTEM to "Sistema",
        AppTheme.LIGHT to "Claro",
        AppTheme.DARK to "Oscuro",
        AppTheme.GRAPHITE to "Grafito",
        AppTheme.WARM_PAPER to "Papel",
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            val shape = RoundedCornerShape(50)
            Box(
                Modifier.clip(shape)
                    .background(if (active) t.text else t.card2)
                    .border(1.dp, if (active) t.text else t.border, shape)
                    .clickable { if (!active) onPick(value) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (active) t.bg else t.text2,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    val t = LocalTones.current
    Spacer(Modifier.height(18.dp))
    SectionLabel(title, Modifier.padding(start = 4.dp, bottom = 8.dp))
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(t.card).border(1.dp, t.border, shape).padding(16.dp),
        content = content,
    )
}

@Composable
private fun Toggle(title: String, sub: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val change: (Boolean) -> Unit = { com.craft.capturespace.shortcuts.Haptics.tap(ctx); onChange(it) }
    Row(Modifier.fillMaxWidth().clickable { change(!value) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = t.text)
            sub?.let { Text(it, color = t.text3, fontSize = 12.sp) }
        }
        Spacer(Modifier.width(10.dp))
        SpaceSwitch(value, change)
    }
}

@Composable
private fun Choice(title: String, value: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    val t = LocalTones.current
    var open by remember { mutableStateOf(false) }
    val pillShape = RoundedCornerShape(50)
    Box {
        Row(Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = t.text, modifier = Modifier.weight(1f).padding(end = 8.dp))
            Row(
                Modifier.clip(pillShape).background(t.chip).border(1.dp, t.border, pillShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    options.firstOrNull { it.first == value }?.second ?: value,
                    color = t.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 150.dp),
                )
                Text("▾", color = t.text3, fontSize = 12.sp, maxLines = 1)
            }
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { (k, label) ->
                DropdownMenuItem(text = { Text(label, fontWeight = if (k == value) FontWeight.Bold else FontWeight.Normal) }, onClick = { open = false; if (k != value) onPick(k) })
            }
        }
    }
}

@Composable
private fun ConnectionStatusCard(gemini: String, groq: String, openrouter: String, activeFallbackId: String? = null) {
    val t = LocalTones.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(t.card2).padding(12.dp),
    ) {
        ProviderStatusRow("Gemini", gemini, t.text2, t.text3, activeFallbackId == CloudPrefs.GEMINI.id)
        ProviderStatusRow("Groq", groq, t.text2, t.text3, activeFallbackId == CloudPrefs.GROQ.id)
        ProviderStatusRow("OpenRouter", openrouter, t.text2, t.text3, activeFallbackId == CloudPrefs.OPENROUTER.id)
    }
}

private fun friendlyConnectionStatus(status: String): String = status
    .replace(Regex("""HTTP\s*503\b"""), "503: Servidor ocupado, reintenta")
    .replace(Regex("""HTTP\s*429\b"""), "429: Límite de cuota alcanzado")

@Composable
private fun ProviderStatusRow(
    label: String,
    status: String,
    labelColor: Color,
    neutralColor: Color,
    highlightGreen: Boolean = false,
) {
    val value = friendlyConnectionStatus(status.ifBlank { "Sin comprobar" })
    val color = when {
        highlightGreen || value.startsWith("Conectado") -> StatusGreen
        value.startsWith("Desconectado") -> Palette.Red
        else -> neutralColor
    }
    val rowModifier = if (highlightGreen) {
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(StatusGreen.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 5.dp)
    } else {
        Modifier.fillMaxWidth().padding(vertical = 3.dp)
    }
    Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
        Text("$label: ", color = if (highlightGreen) StatusGreen else labelColor, fontSize = 12.sp, fontWeight = if (highlightGreen) FontWeight.Medium else FontWeight.Normal)
        Text(value, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        if (highlightGreen) {
            Spacer(Modifier.width(6.dp))
            Text(
                "RESPALDO ACTIVO", color = StatusGreen, fontFamily = FontFamily.Monospace,
                fontSize = 9.sp, letterSpacing = 0.8.sp, fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

private val StatusGreen = Color(0xFF2E7D32)

@Composable
private fun CloudKeyField(
    provider: CloudPrefs.Provider,
    apiKey: String,
    onApiKey: (String) -> Unit,
    model: String,
    onModel: (String) -> Unit,
) {
    val t = LocalTones.current
    var visible by remember(provider.id) { mutableStateOf(false) }
    Text(provider.label, color = t.text, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 10.dp))
    OutlinedTextField(
        value = apiKey,
        onValueChange = onApiKey,
        label = { Text("API Key") },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            TextButton(onClick = { visible = !visible }) {
                Text(if (visible) "Ocultar" else "Mostrar", color = t.text2, fontSize = 12.sp)
            }
        },
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    OutlinedTextField(
        value = model,
        onValueChange = onModel,
        label = { Text("Modelo") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}

@Composable
private fun ActionRow(title: String, sub: String, button: String, onClick: () -> Unit) {
    val t = LocalTones.current
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = t.text)
            Text(sub, color = t.text3, fontSize = 12.sp)
        }
        Spacer(Modifier.width(10.dp))
        Pill(button, onClick, filled = false)
    }
}

private fun open(ctx: Context, i: Intent) {
    try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (e: Exception) { Toast.makeText(ctx, "Este ajuste no está disponible en este teléfono.", Toast.LENGTH_SHORT).show() }
}

fun keyServiceEnabled(ctx: Context): Boolean {
    if (KeyService.instance != null) return true
    val enabled = SysSettings.Secure.getString(ctx.contentResolver, SysSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    val me = ComponentName(ctx, KeyService::class.java).flattenToString()
    return enabled.split(':').any { it.equals(me, ignoreCase = true) }
}

private fun isDefaultAssistant(ctx: Context): Boolean {
    val v = SysSettings.Secure.getString(ctx.contentResolver, "voice_interaction_service") ?: return false
    return v.startsWith(ctx.packageName + "/")
}

private fun openAssistantSettings(ctx: Context) {
    val tries = listOf(
        Intent(SysSettings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(SysSettings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Intent(SysSettings.ACTION_SETTINGS),
    )
    for (i in tries) {
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
    }
}

private fun requestTile(ctx: Context) {
    if (Build.VERSION.SDK_INT >= 33) {
        val sbm = ctx.getSystemService(StatusBarManager::class.java)
        sbm.requestAddTileService(
            ComponentName(ctx, CaptureTile::class.java), ctx.getString(R.string.tile_label),
            AndroidIcon.createWithResource(ctx, R.drawable.ic_tile), ctx.mainExecutor
        ) { code ->
            val msg = when (code) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Mosaico añadido."
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "El mosaico ya está en los ajustes rápidos."
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Mosaico no añadido."
                else -> "Abre los ajustes rápidos, toca el botón de editar (lápiz) y arrastra el mosaico Captura."
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    } else {
        Toast.makeText(ctx, "Abre los ajustes rápidos, toca el botón de editar (lápiz) y arrastra el mosaico Captura.", Toast.LENGTH_LONG).show()
    }
}

private fun pinShortcut(ctx: Context) {
    val sm = ctx.getSystemService(ShortcutManager::class.java)
    if (sm == null || !sm.isRequestPinShortcutSupported) {
        Toast.makeText(ctx, "Tu launcher no admite atajos fijados. Mantén pulsado el icono de la aplicación.", Toast.LENGTH_LONG).show(); return
    }
    val intent = Intent(CaptureActivity.ACTION).setClass(ctx, CaptureActivity::class.java).putExtra("mode", "menu")
    val info = ShortcutInfo.Builder(ctx, "pin_capture")
        .setShortLabel("Captura")
        .setLongLabel("Capturar al espacio")
        .setIcon(AndroidIcon.createWithResource(ctx, R.mipmap.ic_launcher))
        .setIntent(intent)
        .build()
    sm.requestPinShortcut(info, null)
}

private fun versionName(ctx: Context): String = try {
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
} catch (_: Exception) { "" }

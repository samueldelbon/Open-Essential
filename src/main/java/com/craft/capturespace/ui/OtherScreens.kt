package com.craft.capturespace.ui

import androidx.compose.foundation.background
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.craft.capturespace.App
import com.craft.capturespace.ai.Pipeline
import com.craft.capturespace.data.TRASH_DAYS
import com.craft.capturespace.data.TYPE_IMAGE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun TopBar(title: String, nav: Nav, actions: @Composable RowScope.() -> Unit = {}) {
    val t = LocalTones.current
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(Ico.Back, { nav.pop() }, description = "Atrás")
        Text(title, color = t.text, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

// ---------- Search: "Ask or search space..." ----------

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(nav: Nav, initialQuery: String = "") {
    val t = LocalTones.current
    var query by androidx.compose.runtime.saveable.rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var result by remember { mutableStateOf<Pipeline.SearchResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var tasks by remember { mutableStateOf<List<com.craft.capturespace.data.PlanItem>>(emptyList()) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val fr = remember { FocusRequester() }
    val kb = LocalSoftwareKeyboardController.current
    val cols = gridColumns().coerceAtMost(5) // the page is at most 960 dp wide
    val allCards by repoState { it.cards() }
    val allTags = remember(allCards) {
        allCards.orEmpty().flatMap { it.tags }.map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    }
    LaunchedEffect(Unit) { delay(150); fr.requestFocus() }
    // Manual, offline search in real time: a short pause while typing avoids querying per keystroke.
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.isEmpty()) {
            result = null
            tasks = emptyList()
            busy = false
            return@LaunchedEffect
        }
        busy = true
        delay(180)
        result = withContext(Dispatchers.IO) { Pipeline.search(q, allowAnswer = false) }
        // Tasks and events whose title has the words searched for (never for a #tag filter).
        tasks = if ('#' in q) emptyList() else withContext(Dispatchers.IO) {
            com.craft.capturespace.App.instance.repo.items().filter {
                !it.done && com.craft.capturespace.ai.TextSearch.match(q, listOf(com.craft.capturespace.ai.TextSearch.Field("Tarea", it.title, 1))) != null
            }.take(6)
        }
        busy = false
    }
    Column(Modifier.fillMaxSize().background(t.bg).statusBarsPadding()) {
        // As in the original: "← Search" at the top, results in the middle, the field at the bottom.
        Row(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Ico.Back, { nav.pop() }, description = "Atrás")
            Text("Buscar", color = t.text, fontSize = 20.sp)
        }
        val r = result
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (allTags.isNotEmpty() && (query.isBlank() || query.trimStart().startsWith("#"))) {
                item {
                    Column {
                        SectionLabel("Etiquetas")
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            allTags.forEach { tag ->
                                Chip("#$tag", selected = query.trim().equals("#$tag", ignoreCase = true)) {
                                    query = "#$tag"
                                    kb?.hide()
                                }
                            }
                        }
                    }
                }
            }
            if (busy) item { Row(verticalAlignment = Alignment.CenterVertically) { Pulse(); Spacer(Modifier.width(8.dp)); Text("Buscando en tu espacio…", color = t.text2) } }
            else if (r == null) item { Text("Busca en títulos, resúmenes, notas, enlaces y etiquetas. Escribe #etiqueta para filtrar por un tag.", color = t.text3, fontSize = 14.sp) }
            else {
                r.answer?.let { a ->
                    item {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(t.card).padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) { Icon(Ico.Sparkle, t.amber, 16.dp); Spacer(Modifier.width(6.dp)); SectionLabel("Respuesta") }
                            Spacer(Modifier.height(8.dp))
                            Text(a, color = t.text, fontSize = 15.sp, lineHeight = 22.sp)
                            Spacer(Modifier.height(10.dp))
                            AiHint()
                        }
                    }
                }
                r.note?.let { item { Text(it, color = t.text3, fontSize = 12.sp) } }
                if (tasks.isNotEmpty()) item {
                    SectionLabel("Tareas")
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(t.card).padding(vertical = 4.dp)) {
                        tasks.forEach { it ->
                            Row(Modifier.fillMaxWidth().clickable { it.cardId?.let { id -> nav.push(Screen.Detail(id)) } }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                                Box(Modifier.padding(top = 3.dp).size(16.dp).border(1.2.dp, t.text2, androidx.compose.foundation.shape.CircleShape))
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(it.title, color = t.text, fontSize = 15.sp)
                                    if (it.start != null) Text(whenLabel(ctx, it), color = t.text3, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
                if (r.cards.isEmpty() && tasks.isEmpty()) item { EmptyState("SIN RESULTADOS", "Ningún resultado coincide con tu búsqueda", Modifier.padding(top = 30.dp)) }
                if (r.cards.isNotEmpty()) item { SectionLabel(if (r.answer != null) "Fuentes" else "Capturas") }
                // Two columns of capture cards, as in the original's search results.
                val pairs = r.cards.withIndex().chunked(cols)
                itemsIndexed_(pairs) { _, pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { (i, c) ->
                            Column(Modifier.weight(1f)) {
                                if (r.answer != null) Text("[${i + 1}]", color = t.text3, fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp, bottom = 2.dp))
                                CaptureCard(c, selected = false, onClick = { nav.push(Screen.Detail(c.id)) }, onLongClick = {})
                                // Why it matched: the field and the words around the match.
                                r.hits[c.id]?.let { h ->
                                    val s = h.start.coerceIn(0, h.snippet.length); val e = h.end.coerceIn(s, h.snippet.length)
                                    Text(
                                        androidx.compose.ui.text.buildAnnotatedString {
                                            withStyle(androidx.compose.ui.text.SpanStyle(color = t.text3)) { append(h.field + " · ") }
                                            append(h.snippet.substring(0, s))
                                            withStyle(androidx.compose.ui.text.SpanStyle(color = t.text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(h.snippet.substring(s, e)) }
                                            append(h.snippet.substring(e))
                                        },
                                        color = t.text2, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 3,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp)
                                    )
                                }
                            }
                        }
                        repeat(cols - pair.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(50)).background(t.chip).padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Ico.Search, t.text, 20.dp)
            TextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.weight(1f).focusRequester(fr),
                placeholder = { Text("Pregunta o busca en tu espacio...") },
                singleLine = true,
                colors = TextFieldDefaults.colors(focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { kb?.hide() }),
            )
            if (query.isNotEmpty()) IconButton(Ico.Close, { query = "" }, description = "Borrar")
        }
    }
}

// small helpers kept local to avoid extra imports in this file
private fun <T> androidx.compose.foundation.lazy.LazyListScope.itemsIndexed_(list: List<T>, content: @Composable (Int, T) -> Unit) {
    items(list.size) { i -> content(i, list[i]) }
}

// ---------- One collection ----------

@Composable
fun CollectionScreen(nav: Nav, id: Long) {
    val t = LocalTones.current
    val repo = App.instance.repo
    val col by repoState(id) { it.collection(id) }
    val cards by repoState(id) { it.collectionCards(id) }
    var rename by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var removeCard by remember { mutableStateOf<Long?>(null) }
    val c = col
    Column(Modifier.fillMaxSize().background(t.bg)) {
        TopBar(c?.name ?: "", nav) {
            IconButton(Ico.Edit, { rename = true }, description = "Editar")
            IconButton(Ico.Trash, { remove = true }, description = "Eliminar colección")
        }
        val list = cards ?: return@Column
        if (list.isEmpty()) EmptyState("VACÍO", "Aún no hay capturas en esta colección. Abre una captura y elige Añadir a colección.", Modifier.padding(top = 60.dp))
        LazyVerticalStaggeredGrid(
            columns = StaggeredGridCells.Fixed(gridColumns()), contentPadding = PaddingValues(12.dp),
            verticalItemSpacing = 10.dp, horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(list, key = { it.id }) { card ->
                CaptureCard(card, false, onClick = { nav.push(Screen.Detail(card.id)) }, onLongClick = { removeCard = card.id })
            }
        }
    }
    if (rename && c != null) {
        var v by remember { mutableStateOf(c.name) }
        var err by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { rename = false }, containerColor = t.card,
            title = { Text("Título de la colección") },
            text = { Column { OutlinedTextField(v, { v = it; err = false }, singleLine = true); if (err) Text("Ya existe una colección con ese nombre", color = Palette.Red, fontSize = 12.sp) } },
            confirmButton = { TextButton(onClick = { if (repo.renameCollection(id, v)) rename = false else err = true }) { Text("Guardar", color = t.text) } },
            dismissButton = { TextButton(onClick = { rename = false }) { Text("Cancelar", color = t.text2) } }
        )
    }
    if (remove) AlertDialog(
        onDismissRequest = { remove = false }, containerColor = t.card,
        title = { Text("¿Seguro que quieres eliminar?") },
        text = { Text("Las capturas dentro de esta colección no se eliminarán.") },
        confirmButton = { TextButton(onClick = { remove = false; repo.deleteCollection(id); nav.pop() }) { Text("Eliminar", color = Palette.Red) } },
        dismissButton = { TextButton(onClick = { remove = false }) { Text("Cancelar", color = t.text2) } }
    )
    removeCard?.let { cid ->
        AlertDialog(
            onDismissRequest = { removeCard = null }, containerColor = t.card,
            title = { Text("¿Quitar de la colección?") },
            text = { Text("Quitar esta captura de la colección no eliminará la captura en sí.") },
            confirmButton = { TextButton(onClick = { repo.removeFromCollection(cid, id); removeCard = null }) { Text("Quitar", color = Palette.Red) } },
            dismissButton = { TextButton(onClick = { removeCard = null }) { Text("Cancelar", color = t.text2) } }
        )
    }
}

// ---------- Trash ----------

@Composable
fun TrashScreen(nav: Nav) {
    val t = LocalTones.current
    val repo = App.instance.repo
    val cards by repoState { it.trash() }
    var emptyAll by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun onIo(block: () -> Unit) {
        scope.launch { withContext(Dispatchers.IO) { block() } }
    }
    Column(Modifier.fillMaxSize().background(t.bg)) {
        TopBar("Papelera", nav) { if (!cards.isNullOrEmpty()) IconButton(Ico.Trash, { emptyAll = true }, description = "Vaciar papelera") }
        Text("Las capturas se eliminarán permanentemente después de $TRASH_DAYS días", color = t.text3, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
        val list = cards ?: return@Column
        if (list.isEmpty()) EmptyState("VACÍO", "No hay nada que ver aquí", Modifier.padding(top = 60.dp))
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { c ->
                val left = TRASH_DAYS - ((System.currentTimeMillis() - (c.deletedAt ?: 0)) / 86_400_000L).toInt()
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(t.card).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.displayTitle, color = t.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${left.coerceAtLeast(0)} DÍAS", color = t.text3, fontSize = 11.sp)
                    }
                    IconButton(Ico.Restore, { onIo { repo.restore(c.id) } }, description = "Restaurar")
                    IconButton(Ico.Trash, { onIo { repo.deleteForever(c.id) } }, tint = Palette.Red, description = "Eliminar para siempre")
                }
            }
        }
    }
    if (emptyAll) AlertDialog(
        onDismissRequest = { emptyAll = false }, containerColor = t.card,
        title = { Text("¿Seguro que quieres eliminar?") },
        text = { Text("Estas capturas se eliminarán y no se podrán restaurar.") },
        confirmButton = { TextButton(onClick = {
            emptyAll = false
            val ids = cards.orEmpty().map { it.id }
            onIo { ids.forEach { repo.deleteForever(it) } }
        }) { Text("Eliminar", color = Palette.Red) } },
        dismissButton = { TextButton(onClick = { emptyAll = false }) { Text("Cancelar", color = t.text2) } }
    )
}

// ---------- Welcome ----------

@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val t = LocalTones.current
    Column(Modifier.fillMaxSize().background(t.bg).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Spacer(Modifier.height(40.dp))
        // The dot heading is sized to the screen so no line is cut off at the right edge.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val lines = listOf("BIENVENIDO A" to t.text, "OPEN" to t.text, "ESSENTIAL" to t.text3)
            val cols = lines.maxOf { it.first.length * 6 - 1 }
            val step = minOf(maxWidth / cols, 5.3.dp)
            Column(verticalArrangement = Arrangement.spacedBy(step * 1.6f)) {
                lines.forEach { (s, c) -> DotText(s, dot = step * 0.75f, gap = step * 0.25f, color = c) }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("Un espacio universal y organizador inteligente para tus pensamientos, ideas y recuerdos.", color = t.text2, fontSize = 16.sp)
        Spacer(Modifier.height(30.dp))
        Tip("Obtén información de tus capturas", "Guarda cualquier pantalla o imagen que te resulte interesante y extrae la información clave.")
        Tip("Organiza tus pensamientos", "Transcribe y resume tus grabaciones y conversaciones clave.")
        Tip("Recuerda más sin esfuerzo", "Encuentra cualquier cosa de nuevo pidiéndola con tus propias palabras.")
        Tip("No necesitas una tecla especial", "Pulsa dos veces el botón de bajar volumen para capturar la pantalla; manténlo pulsado para grabar. O usa el mosaico, la notificación, el botón flotante o el botón de encendido.")
        Spacer(Modifier.height(24.dp))
        Text("La IA se ejecuta solo en este teléfono. No se necesita cuenta ni clave de IA, y tus capturas nunca salen del dispositivo.", color = t.text3, fontSize = 12.sp)
        Spacer(Modifier.height(24.dp))
        Pill("Empezar", onDone, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Tip(title: String, body: String) {
    val t = LocalTones.current
    Row(Modifier.padding(vertical = 10.dp)) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).clip(RoundedCornerShape(50)).background(t.text))
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, color = t.text, fontWeight = FontWeight.Medium, fontSize = 16.sp)
            Text(body, color = t.text2, fontSize = 14.sp)
        }
    }
}

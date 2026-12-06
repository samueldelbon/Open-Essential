package com.craft.capturespace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.craft.capturespace.App
import com.craft.capturespace.ai.LocalAi
import com.craft.capturespace.ai.ModelFile
import com.craft.capturespace.ai.ModelState
import com.craft.capturespace.ai.Models
import java.text.NumberFormat
import kotlinx.coroutines.launch

/** Download, check and delete the on-device AI models. Nothing downloads unless the person taps. */
@Composable
fun ModelsScreen(nav: Nav) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val s = App.instance.settings
    var wifiOnly by remember { mutableStateOf(s.modelsWifiOnly) }
    var importMsg by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    var testing by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf<String?>(null) }
    var showNotices by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { Models.refresh(ctx) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) { importMsg = "Copiando y comprobando el archivo…"; Models.import(ctx, uri) { importMsg = it; tick++ } }
    }
    val used = remember(tick, Models.state.toMap()) { Models.diskUsed(ctx) }
    val retired = remember(tick) { Models.retiredPresent(ctx) }

    Column(Modifier.fillMaxSize().background(t.bg)) {
        TopBar("IA en el dispositivo", nav)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text(
                "Los modelos en el dispositivo se ejecutan por completo en este teléfono. Tus capturas nunca salen del dispositivo.",
                color = t.text, fontSize = 15.sp, modifier = Modifier.padding(vertical = 8.dp)
            )
            Text(
                "Descarga total: ${bytes(Models.TOTAL_BYTES)} (${NumberFormat.getInstance().format(Models.TOTAL_BYTES)} bytes). " +
                    "Cada archivo se comprueba por su tamaño exacto y su huella SHA-256 antes de usarse.",
                color = t.text2, fontSize = 13.sp
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(t.card).clickable { wifiOnly = !wifiOnly; s.modelsWifiOnly = wifiOnly }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Descargar solo por Wi-Fi", color = t.text)
                    Text("Desactívalo para usar datos móviles.", color = t.text3, fontSize = 12.sp)
                }
                Switch(wifiOnly, { wifiOnly = it; s.modelsWifiOnly = it }, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Red, checkedThumbColor = Color.White))
            }
            Spacer(Modifier.height(12.dp))
            Models.ALL.forEach { ModelRow(it); Spacer(Modifier.height(10.dp)) }
            Pill("Descargar todo", { Models.ALL.forEach { Models.download(ctx, it) } }, Modifier.fillMaxWidth(),
                enabled = Models.ALL.any { Models.state[it.name] !is ModelState.Ready && Models.state[it.name] !is ModelState.Downloading })
            Spacer(Modifier.height(8.dp))
            Pill("Importar desde el almacenamiento", { picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), filled = false)
            importMsg?.let { Text(it, color = t.text2, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
            Spacer(Modifier.height(12.dp))
            Text(
                "Archivos de modelo en este teléfono ahora: ${bytes(used)} (${NumberFormat.getInstance().format(used)} bytes)." +
                    if (retired.isNotEmpty()) " Esto incluye ${retired.size} archivo(s) del conjunto de modelos anterior, por lo que puede superar 1 GB durante el cambio; solo se eliminan después de que funcione el nuevo conjunto." else "",
                color = t.text2, fontSize = 13.sp
            )
            Spacer(Modifier.height(10.dp))
            Text("Motor: ${LocalAi.statusLine}", color = t.text2, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Pill(if (testing) "Comprobando… (puede tardar un minuto)" else "Comprobar el motor", {
                testing = true; testMsg = null
                App.instance.scope.launch {
                    val r = try { LocalAi.selfTest(ctx) } catch (e: com.craft.capturespace.ai.AiException) { "No superado: ${e.userMessage}" } catch (e: Throwable) { "No superado: ${e.message ?: e.javaClass.simpleName}" }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { testMsg = r; testing = false; tick++ }
                }
            }, Modifier.fillMaxWidth(), filled = false, enabled = LocalAi.ready && !testing)
            testMsg?.let { Text(it, color = t.text2, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
            Text(
                "La comprobación hace una breve pregunta de texto y lee una imagen con palabras impresas, en este teléfono, y muestra las respuestas y los tiempos del propio modelo.",
                color = t.text3, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)
            )
            if (retired.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Pill("Eliminar archivos de modelo antiguos (${bytes(retired.sumOf { it.length() })})", {
                    val gone = Models.deleteRetired(ctx)
                    importMsg = if (gone.isEmpty()) "No se eliminó nada." else "Eliminados: " + gone.joinToString()
                    tick++
                }, Modifier.fillMaxWidth(), filled = false, danger = true, enabled = LocalAi.proven)
                Text(
                    if (LocalAi.proven) "Los nuevos modelos superaron la comprobación en este teléfono, así que el conjunto antiguo (LFM2-VL-450M y Whisper tiny) puede eliminarse."
                    else "El conjunto antiguo (LFM2-VL-450M y Whisper tiny) se mantiene hasta que los nuevos modelos superen la comprobación en este teléfono.",
                    color = t.text3, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Archivos compartidos compatibles: " + com.craft.capturespace.capture.Documents.SUPPORTED.joinToString() + ". Los documentos de Office no son compatibles. " +
                    "El propio modelo lee las imágenes (no hay un reconocedor de texto independiente). El habla se transcribe; la música y otros sonidos no se entienden.",
                color = t.text3, fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "Modelo pequeño en el dispositivo (Qwen3.5-0.8B). Los resultados pueden ser incorrectos. La velocidad depende de tu teléfono.",
                color = t.text3, fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "Licencias: Qwen3.5-0.8B del equipo Qwen, Licencia Apache 2.0 (archivos GGUF de Unsloth). Modelo Whisper small de OpenAI, licencia MIT, en formato de whisper.cpp. " +
                    "Motores: llama.cpp y whisper.cpp, licencia MIT. No es la IA de Nothing ni de Google, y no está respaldado por ninguna de ellas.",
                color = t.text3, fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))
            Pill(if (showNotices) "Ocultar textos de licencias" else "Mostrar textos de licencias", { showNotices = !showNotices }, Modifier.fillMaxWidth(), filled = false)
            if (showNotices) {
                val notices = remember { try { ctx.assets.open("NOTICES.txt").bufferedReader().readText() } catch (_: Exception) { "Falta NOTICES.txt en esta compilación." } }
                Text(notices, color = t.text3, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Si la IA escribe algo ofensivo o dañino, usa Compartir en esa captura para enviarlo al desarrollador, o bórrala. " +
                    "Nada se notifica automáticamente.",
                color = t.text3, fontSize = 12.sp
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ModelRow(m: ModelFile) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    val st = Models.state[m.name] ?: ModelState.Missing
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(t.card).padding(14.dp)) {
        Text(m.name, color = t.text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        Text("${m.purpose} · ${bytes(m.bytes)}", color = t.text2, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        when (st) {
            is ModelState.Downloading -> {
                LinearProgressIndicator(progress = { st.done.toFloat() / st.total }, modifier = Modifier.fillMaxWidth(), color = t.text, trackColor = t.divider)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${bytes(st.done)} de ${bytes(st.total)}", color = t.text2, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Pill("Cancelar", { Models.cancel(m) }, filled = false)
                }
            }
            ModelState.Verifying -> Text("Comprobando el archivo…", color = t.text2, fontSize = 12.sp)
            ModelState.Ready -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Descargado y verificado", color = t.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Pill("Eliminar", { Models.delete(ctx, m) }, filled = false, danger = true)
            }
            ModelState.Missing -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sin descargar", color = t.text3, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Pill("Descargar", { Models.download(ctx, m) })
            }
            is ModelState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(st.message, color = Palette.Red, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Pill("Reintentar", { Models.download(ctx, m) })
                Spacer(Modifier.width(6.dp))
                Pill("Eliminar", { Models.delete(ctx, m) }, filled = false, danger = true)
            }
        }
    }
}

private fun bytes(n: Long): String = if (n >= 1_000_000) "%.0f MB".format(n / 1_000_000.0) else "%.0f KB".format(n / 1_000.0)

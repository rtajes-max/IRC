package es.rogertp.onda.ui.network

import android.content.ActivityNotFoundException
import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.rogertp.onda.R
import es.rogertp.onda.core.cert.CertException
import es.rogertp.onda.core.cert.CertInfo
import es.rogertp.onda.core.cert.CertStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Lo que el editor de una red necesita para manejar los certificados guardados. */
class CertTools(
    val store: CertStore,
    /** Borra un certificado de Onda y lo quita de las redes que lo usaban. */
    val remove: (fp: String) -> Unit,
    /** Nombres de las redes guardadas que usan ese certificado. */
    val usedBy: (fp: String) -> List<String> = { emptyList() },
)

private sealed interface CertDialog {
    class Message(val title: String, val text: String) : CertDialog

    /** La clave de lo que se está importando pide contraseña. */
    class Passphrase(val files: CertFiles.Picked, val wrong: Boolean) : CertDialog

    class Export(val cert: CertInfo) : CertDialog

    class Remove(val cert: CertInfo) : CertDialog
}

/** Un certificado ya preparado para guardarse en el archivo que elija el usuario. Lleva la clave: no se guarda con el estado de la pantalla. */
private class PendingExport(val fp: String, val pem: String, val protected: Boolean)

/** Un aviso sobre un certificado (recién creado, importado, guardado en un archivo…): dura mientras siga elegido. */
private class CertNote(val fp: String, val text: String)

private const val PEM_TYPE = "application/x-pem-file"
private const val COPIED_FP = "huella"
private const val COPIED_SPKI = "spki"

/** Trabajo que bloquea (disco, cifrado), fuera del hilo de la interfaz. */
private suspend fun <T> offMain(block: () -> T): Result<T> = try {
    Result.success(withContext(Dispatchers.IO) { block() })
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

private val DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)

private fun day(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DAY)

/** Cómo se nombra un certificado en la lista: su nombre y el principio de la huella, que es lo que distingue a dos con el mismo nombre. */
@Composable
private fun certLabel(c: CertInfo): String {
    val label = "${c.name} · ${c.fp.take(8)}…"
    return if (c.locked) stringResource(R.string.cert_no_disponible, label) else label
}

/** Los datos de un certificado en una línea: su clave, cuándo se guardó y hasta cuándo vale. */
@Composable
private fun certMeta(c: CertInfo): String {
    val parts = ArrayList<String>()
    parts.add(c.keyType)
    if (c.created > 0) parts.add(stringResource(R.string.cert_guardado_el, day(c.created)))
    parts.add(stringResource(if (c.expires < System.currentTimeMillis()) R.string.cert_caduco_el else R.string.cert_vale_hasta, day(c.expires)))
    return parts.joinToString(" · ")
}

/**
 * El certificado de una red: elegir uno de los guardados (o ninguno), crear uno, importarlo de un archivo, y ver,
 * copiar, exportar o eliminar el elegido. [selected] es su huella; vacía, ninguno.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CertPicker(
    tools: CertTools,
    selected: String,
    onSelect: (String) -> Unit,
    tls: Boolean,
    /** Nombre para un certificado nuevo (el de la red que se está editando). */
    newName: () -> String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val certs by tools.store.certs.collectAsStateWithLifecycle()
    val selectNow by rememberUpdatedState(onSelect)
    val selectedNow by rememberUpdatedState(selected)
    var loaded by remember { mutableStateOf(false) }
    var running by remember { mutableIntStateOf(0) }
    val busy = running > 0
    var note by remember { mutableStateOf<CertNote?>(null) }
    var copied by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<CertDialog?>(null) }
    var pendingExport by remember { mutableStateOf<PendingExport?>(null) }

    LaunchedEffect(tools.store) {
        offMain { tools.store.load() }
        loaded = true
    }

    fun run(block: suspend () -> Unit) {
        running++
        scope.launch {
            try {
                block()
            } finally {
                running--
            }
        }
    }

    /** De una en una: crear, importar o exportar tardan (se cifra la clave) y mientras tanto no se empieza otra. */
    fun work(block: suspend () -> Unit) {
        if (running == 0) run(block)
    }

    fun failed(title: Int, e: Throwable?, fallback: Int = R.string.cert_fallo) {
        dialog = CertDialog.Message(context.getString(title), (e as? CertException)?.message ?: context.getString(fallback))
    }

    fun create() = work {
        offMain { tools.store.create(newName()) }.fold(
            onSuccess = {
                selectNow(it.fp)
                note = CertNote(it.fp, context.getString(R.string.cert_creado))
            },
            onFailure = { failed(R.string.cert_no_creado, it) },
        )
    }

    suspend fun import(files: CertFiles.Picked, passphrase: String?) {
        offMain { tools.store.import(files.texts, files.name, passphrase) }.fold(
            onSuccess = {
                dialog = null
                selectNow(it.fp)
                note = CertNote(it.fp, context.getString(R.string.cert_importado))
            },
            onFailure = { e ->
                // La clave puede venir protegida con contraseña: se pide (las veces que haga falta) y se repite.
                when ((e as? CertException)?.code) {
                    CertException.Code.PROTECTED -> dialog = CertDialog.Passphrase(files, wrong = false)
                    CertException.Code.WRONG_PASSWORD -> dialog = CertDialog.Passphrase(files, wrong = true)
                    else -> failed(R.string.cert_no_importado, e)
                }
            },
        )
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            run {
                offMain { CertFiles.read(context, uris) }.fold(
                    onSuccess = { import(it, null) },
                    onFailure = { failed(R.string.cert_no_importado, it) },
                )
            }
        }
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PEM_TYPE)) { uri ->
        val pending = pendingExport
        pendingExport = null
        if (uri != null) {
            run {
                if (pending != null && offMain { CertFiles.write(context, uri, pending.pem) }.getOrDefault(false)) {
                    note = CertNote(pending.fp, context.getString(if (pending.protected) R.string.cert_exportado else R.string.cert_exportado_sin_clave))
                } else {
                    // Que no quede un archivo vacío con nombre de certificado.
                    offMain { CertFiles.discard(context, uri) }
                    failed(R.string.cert_no_exportado, null, R.string.cert_no_guardado)
                }
            }
        }
    }

    fun pickFiles() {
        try {
            // Cada gestor de archivos llama de una manera a los .pem, .crt y .key: se dejan elegir todos.
            importer.launch(arrayOf("*/*"))
        } catch (e: ActivityNotFoundException) {
            failed(R.string.cert_no_importado, null, R.string.cert_sin_selector)
        }
    }

    fun export(cert: CertInfo, passphrase: String) = work {
        offMain { tools.store.export(cert.fp, passphrase.ifEmpty { null }) }.fold(
            onSuccess = { pem ->
                dialog = null
                pendingExport = PendingExport(cert.fp, pem, passphrase.isNotEmpty())
                try {
                    exporter.launch(CertFiles.fileName(cert.name))
                } catch (e: ActivityNotFoundException) {
                    pendingExport = null
                    failed(R.string.cert_no_exportado, null, R.string.cert_sin_selector)
                }
            },
            onFailure = { failed(R.string.cert_no_exportado, it) },
        )
    }

    fun remove(cert: CertInfo) {
        dialog = null
        tools.remove(cert.fp)
        if (selectedNow == cert.fp) selectNow("")
    }

    fun copy(what: String, text: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(context.getString(R.string.cert_huella), text)))
            copied = what
            delay(1500)
            if (copied == what) copied = null
        }
    }

    val current = certs.firstOrNull { it.fp == selected }

    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.cert_de_esta_red), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CertChoice(stringResource(R.string.cert_ninguno), selected.isEmpty(), !busy, "cert-ninguno") { onSelect("") }
        for (c in certs) {
            CertChoice(certLabel(c), c.fp == selected, !busy, "cert-${c.fp.take(8)}") { onSelect(c.fp) }
        }
        if (loaded && selected.isNotEmpty() && current == null) {
            Text(
                stringResource(R.string.cert_perdido),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            OutlinedButton(onClick = { create() }, enabled = !busy, modifier = Modifier.testTag("cert-crear")) { Text(stringResource(R.string.cert_crear)) }
            OutlinedButton(onClick = { pickFiles() }, enabled = !busy, modifier = Modifier.testTag("cert-importar")) { Text(stringResource(R.string.cert_importar)) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))

        if (current != null) {
            val problem = when {
                current.locked -> stringResource(R.string.cert_bloqueado)
                !tls -> stringResource(R.string.cert_solo_cifrada)
                else -> null
            }
            Column(
                Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp),
            ) {
                Text(current.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    problem ?: certMeta(current),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.cert_huella), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer {
                    // En dos renglones iguales: 64 letras seguidas se cortarían por donde cayera.
                    Text(
                        current.fp.chunked(32).joinToString("\n"),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.testTag("cert-huella"),
                    )
                }
                note?.takeIf { it.fp == current.fp }?.let {
                    Text(
                        it.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("cert-aviso"),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                    TextButton(onClick = { copy(COPIED_FP, current.fp) }, modifier = Modifier.testTag("cert-copiar")) {
                        Text(stringResource(if (copied == COPIED_FP) R.string.cert_copiada else R.string.cert_copiar_huella))
                    }
                    TextButton(onClick = { copy(COPIED_SPKI, current.spki) }, modifier = Modifier.testTag("cert-spki")) {
                        Text(stringResource(if (copied == COPIED_SPKI) R.string.cert_copiada else R.string.cert_copiar_spki))
                    }
                    TextButton(onClick = { dialog = CertDialog.Export(current) }, enabled = !busy && !current.locked, modifier = Modifier.testTag("cert-exportar")) {
                        Text(stringResource(R.string.cert_exportar))
                    }
                    TextButton(
                        onClick = { dialog = CertDialog.Remove(current) },
                        enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("cert-eliminar"),
                    ) { Text(stringResource(R.string.eliminar)) }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is CertDialog.Message -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(d.title) },
            text = { Text(d.text) },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.entendido)) } },
        )
        // Con clave propia: tras una contraseña equivocada, el campo vuelve a salir vacío.
        is CertDialog.Passphrase -> key(d) {
            PassphraseDialog(
                wrong = d.wrong,
                busy = busy,
                onConfirm = { pass -> work { import(d.files, pass) } },
                onDismiss = { if (!busy) dialog = null },
            )
        }
        is CertDialog.Export -> ExportDialog(
            busy = busy,
            onConfirm = { pass -> export(d.cert, pass) },
            onDismiss = { if (!busy) dialog = null },
        )
        is CertDialog.Remove -> {
            val used = remember(d) { tools.usedBy(d.cert.fp) }
            val where = when (used.size) {
                0 -> ""
                1 -> " " + stringResource(R.string.cert_eliminar_usado_una, used[0])
                else -> " " + stringResource(R.string.cert_eliminar_usado_varias, used.joinToString(", "))
            }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(stringResource(R.string.cert_eliminar_titulo)) },
                text = { Text(stringResource(R.string.cert_eliminar_texto, d.cert.name) + where) },
                confirmButton = {
                    TextButton(onClick = { remove(d.cert) }, modifier = Modifier.testTag("cert-eliminar-si")) {
                        Text(stringResource(R.string.eliminar), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancelar)) } },
            )
        }
    }
}

@Composable
private fun CertChoice(label: String, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val SECRET = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)

/** Pide la contraseña que protege la clave de un certificado que se está importando. */
@Composable
private fun PassphraseDialog(wrong: Boolean, busy: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    // Con «remember» a secas, sin guardarse con el estado de la pantalla: es una contraseña.
    val pass = remember { TextFieldState() }
    val focus = remember { FocusRequester() }
    val ready = !busy && pass.text.isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cert_clave_titulo)) },
        text = {
            Column {
                Text(
                    stringResource(if (wrong) R.string.cert_clave_mal else R.string.cert_clave_protegida),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (wrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedSecureTextField(
                    state = pass,
                    label = { Text(stringResource(R.string.contrasena)) },
                    enabled = !busy,
                    keyboardOptions = SECRET,
                    onKeyboardAction = { if (ready) onConfirm(pass.text.toString()) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("cert-clave"),
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(pass.text.toString()) }, enabled = ready, modifier = Modifier.testTag("cert-clave-si")) {
                Text(stringResource(R.string.cert_importar_boton))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancelar)) } },
    )
    // Solo se puede hacer una cosa aquí: escribirla. El teclado sale solo.
    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (_: IllegalStateException) {
            // El campo aún no está en pantalla: se queda sin el foco y basta con tocarlo.
        }
    }
}

/** Antes de guardar un certificado en un archivo: el archivo lleva la clave privada, así que se ofrece protegerlo con contraseña. */
@Composable
private fun ExportDialog(busy: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val pass = remember { TextFieldState() }
    val again = remember { TextFieldState() }
    // Lo que había escrito al pulsar sin que coincidieran: el aviso se va en cuanto se toca cualquiera de los dos.
    var rejected by remember { mutableStateOf<Pair<String, String>?>(null) }
    val typed = pass.text.toString() to again.text.toString()
    val mismatch = rejected == typed
    val confirm = { if (typed.first == typed.second) onConfirm(typed.first) else rejected = typed }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cert_exportar_titulo)) },
        text = {
            Column {
                Text(stringResource(R.string.cert_exportar_explicacion), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                OutlinedSecureTextField(
                    state = pass,
                    label = { Text(stringResource(R.string.cert_exportar_clave)) },
                    enabled = !busy,
                    keyboardOptions = SECRET.copy(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().testTag("cert-exportar-clave"),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedSecureTextField(
                    state = again,
                    label = { Text(stringResource(R.string.cert_exportar_repite)) },
                    enabled = !busy,
                    isError = mismatch,
                    supportingText = if (mismatch) ({ Text(stringResource(R.string.cert_exportar_no_coinciden)) }) else null,
                    keyboardOptions = SECRET,
                    onKeyboardAction = { if (!busy) confirm() },
                    modifier = Modifier.fillMaxWidth().testTag("cert-exportar-repite"),
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = confirm, enabled = !busy, modifier = Modifier.testTag("cert-exportar-si")) { Text(stringResource(R.string.cert_exportar_elegir)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancelar)) } },
    )
}

package es.rogertp.onda.ui.network

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.model.Catalog
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.Nicks

private val HOST = Regex("^[A-Za-z0-9]([A-Za-z0-9.:-]*[A-Za-z0-9])?$")

/**
 * Añadir o cambiar una red. Lo imprescindible arriba (servidor y cifrado); la cuenta y lo avanzado, plegado.
 * Lo del certificado y el estado de operador va aparte y plegado: solo lo usa quien la red se lo pida.
 * [initial] nulo = red nueva. [certs] nulo = sin esa parte (al estrenar la app no se ofrece: se pone después,
 * en los datos de la red).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkEditorScreen(
    initial: NetworkConfig?,
    takenIds: Collection<String>,
    onSave: (NetworkConfig) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
    certs: CertTools? = null,
) {
    var name by rememberSaveable { mutableStateOf(initial?.name ?: "") }
    var host by rememberSaveable { mutableStateOf(initial?.host ?: "") }
    var port by rememberSaveable { mutableStateOf((initial?.port ?: 6697).toString()) }
    var tls by rememberSaveable { mutableStateOf(initial?.tls ?: true) }
    var nick by rememberSaveable { mutableStateOf(initial?.nick ?: "") }
    var account by rememberSaveable { mutableStateOf(initial?.saslAccount ?: "") }
    var accountPassword by rememberSaveable { mutableStateOf(initial?.saslPassword ?: "") }
    var serverPassword by rememberSaveable { mutableStateOf(initial?.password ?: "") }
    var invalidCert by rememberSaveable { mutableStateOf(initial?.allowInvalidCert ?: false) }
    var autoconnect by rememberSaveable { mutableStateOf(initial?.autoconnect ?: true) }
    var advanced by rememberSaveable { mutableStateOf(initial?.let { it.password.isNotEmpty() || it.allowInvalidCert || !it.autoconnect } ?: false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var cert by rememberSaveable { mutableStateOf(initial?.cert ?: "") }
    var saslExternal by rememberSaveable { mutableStateOf(initial?.saslExternal ?: false) }
    var operName by rememberSaveable { mutableStateOf(initial?.operName ?: "") }
    var operPassword by rememberSaveable { mutableStateOf(initial?.operPassword ?: "") }
    var operAuto by rememberSaveable { mutableStateOf(initial?.operAuto ?: true) }
    var certOpen by rememberSaveable { mutableStateOf(initial?.let { it.cert.isNotEmpty() || it.saslExternal || it.operName.isNotEmpty() } ?: false) }
    val certShown = remember { MutableTransitionState(certOpen) }
    val certView = remember { BringIntoViewRequester() }
    var certReveal by remember { mutableStateOf(false) }
    certShown.targetState = certOpen
    // Al desplegarla a mano se sube a la vista: sale al final de la pantalla y, si no, parecería que no ha pasado nada.
    LaunchedEffect(certShown.isIdle, certShown.currentState) {
        if (certReveal && certShown.isIdle && certShown.currentState) {
            certView.bringIntoView()
            certReveal = false
        }
    }

    val hostOk = HOST.matches(host.trim())
    val portNumber = port.trim().toIntOrNull()
    val portOk = portNumber != null && portNumber in 1..65535
    val canSave = hostOk && portOk

    fun save() {
        if (!canSave) return
        val cleanHost = host.trim()
        val finalName = name.trim().ifEmpty { cleanHost }
        onSave(
            (initial ?: NetworkConfig(id = Catalog.freeId(finalName, takenIds), name = finalName, host = cleanHost)).copy(
                name = finalName,
                host = cleanHost,
                port = portNumber ?: 6697,
                tls = tls,
                nick = Nicks.clean(nick),
                saslAccount = account.trim(),
                saslPassword = accountPassword,
                password = serverPassword,
                allowInvalidCert = invalidCert,
                autoconnect = autoconnect,
                cert = cert,
                saslExternal = saslExternal && cert.isNotEmpty(),
                operName = operName.trim(),
                // Sin nombre de operador, su contraseña no sirve de nada: no se guarda.
                operPassword = if (operName.isBlank()) "" else operPassword,
                operAuto = operAuto,
            ),
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (initial == null) R.string.anadir_red else R.string.editar_red_titulo), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.volver)) } },
                actions = { TextButton(onClick = ::save, enabled = canSave) { Text(stringResource(R.string.guardar)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
        ) {
            val plain = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Next)
            OutlinedTextField(
                value = host,
                onValueChange = { host = it.trim() },
                label = { Text(stringResource(R.string.servidor)) },
                placeholder = { Text("irc.ejemplo.org") },
                singleLine = true,
                isError = host.isNotEmpty() && !hostOk,
                keyboardOptions = plain.copy(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = port,
                    onValueChange = { v -> port = v.filter { it.isDigit() }.take(5) },
                    label = { Text(stringResource(R.string.puerto)) },
                    singleLine = true,
                    isError = !portOk,
                    keyboardOptions = plain.copy(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(120.dp),
                )
                Spacer(Modifier.width(16.dp))
                Row(
                    Modifier.weight(1f).toggleable(value = tls, role = Role.Switch) { on ->
                        tls = on
                        if (tls && port == "6667") port = "6697" else if (!tls && port == "6697") port = "6667"
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.conexion_cifrada_titulo), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(if (tls) R.string.cifrada_explicacion else R.string.sin_cifrar_explicacion),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (tls) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    }
                    Switch(checked = tls, onCheckedChange = null)
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                label = { Text(stringResource(R.string.nombre_red)) },
                placeholder = { Text(host.ifEmpty { stringResource(R.string.nombre_red_ejemplo) }) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.tu_cuenta), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.tu_cuenta_explicacion), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = nick,
                onValueChange = { nick = Nicks.clean(it) },
                label = { Text(stringResource(R.string.apodo_en_red)) },
                supportingText = { Text(stringResource(R.string.apodo_en_red_explicacion)) },
                singleLine = true,
                keyboardOptions = plain,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = account,
                onValueChange = { account = it.trim() },
                label = { Text(stringResource(R.string.cuenta_usuario)) },
                singleLine = true,
                keyboardOptions = plain,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = accountPassword,
                onValueChange = { accountPassword = it },
                label = { Text(stringResource(R.string.cuenta_clave)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = plain.copy(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.avanzado), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            AnimatedVisibility(advanced) {
                Column {
                    OutlinedTextField(
                        value = serverPassword,
                        onValueChange = { serverPassword = it },
                        label = { Text(stringResource(R.string.clave_servidor)) },
                        supportingText = { Text(stringResource(R.string.clave_servidor_explicacion)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = plain.copy(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SwitchLine(stringResource(R.string.conectar_al_abrir), null, autoconnect) { autoconnect = it }
                    if (tls) SwitchLine(stringResource(R.string.aceptar_certificado), stringResource(R.string.aceptar_certificado_explicacion), invalidCert) { invalidCert = it }
                }
            }

            if (certs != null) Column(Modifier.bringIntoViewRequester(certView)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            certOpen = !certOpen
                            certReveal = certOpen
                        }
                        .padding(vertical = 12.dp)
                        .testTag("cert-seccion"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.cert_seccion), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Icon(if (certOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                AnimatedVisibility(visibleState = certShown) {
                    Column {
                        Text(stringResource(R.string.cert_explicacion), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        CertPicker(certs, cert, { cert = it }, tls, newName = { name.trim().ifEmpty { host.trim() } })
                        if (cert.isNotEmpty()) {
                            SwitchLine(stringResource(R.string.cert_sesion), stringResource(R.string.cert_sesion_explicacion), saslExternal) { saslExternal = it }
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = operName,
                            onValueChange = { v -> operName = v.filterNot { it.isWhitespace() }.take(64) },
                            label = { Text(stringResource(R.string.oper_nombre)) },
                            supportingText = { Text(stringResource(R.string.oper_nombre_explicacion)) },
                            singleLine = true,
                            keyboardOptions = plain,
                            modifier = Modifier.fillMaxWidth().testTag("oper-nombre"),
                        )
                        Spacer(Modifier.height(4.dp))
                        OutlinedTextField(
                            value = operPassword,
                            onValueChange = { operPassword = it },
                            label = { Text(stringResource(R.string.oper_clave)) },
                            supportingText = { Text(stringResource(R.string.oper_clave_explicacion)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = plain.copy(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                            modifier = Modifier.fillMaxWidth().testTag("oper-clave"),
                        )
                        if (operName.isNotEmpty()) SwitchLine(stringResource(R.string.oper_al_conectar), null, operAuto) { operAuto = it }
                        Text(
                            stringResource(R.string.cert_cifrado_nota),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Button(onClick = ::save, enabled = canSave, modifier = Modifier.fillMaxWidth().height(52.dp).testTag("guardar-red")) {
                Text(stringResource(if (initial == null) R.string.anadir_red else R.string.guardar))
            }
            if (onDelete != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.eliminar_red), color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.eliminar_red_pregunta, name.ifEmpty { host })) },
            text = { Text(stringResource(R.string.eliminar_red_explicacion)) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text(stringResource(R.string.eliminar), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancelar)) } },
        )
    }
}

@Composable
private fun SwitchLine(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

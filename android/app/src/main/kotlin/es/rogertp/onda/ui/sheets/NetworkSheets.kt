package es.rogertp.onda.ui.sheets

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NoEncryption
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.model.Catalog
import es.rogertp.onda.core.model.CatalogNetwork
import es.rogertp.onda.ui.components.SearchField
import es.rogertp.onda.ui.util.appLocale
import java.text.NumberFormat

/** Elegir una red del catálogo (o escribir un servidor a mano). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkPickerSheet(onPick: (CatalogNetwork) -> Unit, onCustom: () -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(query) { Catalog.search(query) }
    val locale = appLocale()
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxHeight(0.92f).navigationBarsPadding()) {
            Text(
                stringResource(R.string.elige_red),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(12.dp))
            SearchField(query, { query = it }, stringResource(R.string.buscar_red), Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f)) {
                item(key = "otra") {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClick = onCustom).padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Edit, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(stringResource(R.string.otra_red), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            Text(stringResource(R.string.otra_red_explicacion), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                }
                items(results, key = { it.name }) { net ->
                    CatalogRow(net, numbers, Modifier.fillMaxWidth().clickable { onPick(net) }.padding(horizontal = 24.dp, vertical = 12.dp))
                }
                if (results.isEmpty()) {
                    item(key = "nada") {
                        Text(
                            stringResource(R.string.ninguna_red, query.trim()),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Una red del catálogo: nombre, de qué va, cuánta gente hay y si la conexión va cifrada. Quien la usa decide con
 * [modifier] qué pasa al tocarla y, con [leading], qué lleva delante (la marca de «elegida» en la bienvenida).
 */
@Composable
fun CatalogRow(net: CatalogNetwork, numbers: NumberFormat, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(net.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                val tag = when {
                    net === Catalog.ROGERNET -> stringResource(R.string.recomendada)
                    net.category == "adultos" -> stringResource(R.string.categoria_adultos)
                    net.category == "descargas" -> stringResource(R.string.categoria_descargas)
                    else -> null
                }
                if (tag != null) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = if (net === Catalog.ROGERNET) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(tag, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                }
            }
            val people = if (net.users > 0) pluralStringResource(R.plurals.personas_conectadas, net.users, numbers.format(net.users)) else null
            Text(
                listOfNotNull(net.lang.ifEmpty { null }, people).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        if (net.tls) {
            Icon(Icons.Rounded.Lock, stringResource(R.string.conexion_cifrada), tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
        } else {
            Icon(Icons.Rounded.NoEncryption, stringResource(R.string.conexion_sin_cifrar), tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
        }
    }
}

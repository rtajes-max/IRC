package es.rogertp.onda.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.ui.theme.avatarColor

/** La inicial visible de un apodo (se saltan símbolos como [ ] _ ^). */
fun initialOf(name: String): String {
    val c = name.firstOrNull { it.isLetterOrDigit() } ?: name.firstOrNull() ?: '?'
    return c.uppercaseChar().toString()
}

/** Avatar de una persona: círculo de color con su inicial. */
@Composable
fun NickAvatar(nick: String, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(avatarColor(nick))
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(initialOf(nick), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = (size.value * 0.44f).sp)
    }
}

/** Avatar de un canal: cuadrado redondeado con la almohadilla, para distinguirlo de las personas. */
@Composable
fun ChannelAvatar(name: String, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.3f))
            .background(avatarColor(name))
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text("#", color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.5f).sp)
    }
}

@Composable
fun ChatAvatar(kind: BufferKind, title: String, size: Dp, modifier: Modifier = Modifier) {
    when (kind) {
        BufferKind.CHANNEL -> ChannelAvatar(title, size, modifier)
        BufferKind.QUERY -> NickAvatar(title, size, modifier)
        BufferKind.STATUS -> Box(
            modifier
                .size(size)
                .clip(RoundedCornerShape(size * 0.3f))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Dns, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(size * 0.55f))
        }
    }
}

/** El logotipo de Onda: tres ondas sobre el azul del icono. */
@Composable
fun OndaLogo(size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size).clearAndSetSemantics { }) {
        val s = this.size.minDimension
        val u = s / 896f // el icono original mide 896 unidades de lado
        drawRoundRect(
            brush = Brush.linearGradient(listOf(Color(0xFF2F7FE0), Color(0xFF15396F)), Offset.Zero, Offset(s, s)),
            size = Size(s, s),
            cornerRadius = CornerRadius(200 * u, 200 * u),
        )
        fun wave(y: Float, color: Color) {
            val p = Path().apply {
                moveTo(208 * u, y * u)
                relativeCubicTo(80 * u, -120 * u, 160 * u, -120 * u, 240 * u, 0f)
                relativeCubicTo(80 * u, 120 * u, 160 * u, 120 * u, 240 * u, 0f)
            }
            drawPath(p, color, style = Stroke(width = 64 * u, cap = StrokeCap.Round))
        }
        wave(336f, Color.White)
        wave(496f, Color(0xFFBFE0FF))
        wave(656f, Color(0xFF7FB8F5))
    }
}

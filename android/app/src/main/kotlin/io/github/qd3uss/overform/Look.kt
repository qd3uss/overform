package io.github.qd3uss.overform

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Colours: ink and signal orange. Orange means "the agent is acting" or "the main button", and nothing else. */
object Ink {
    val card = Color(0xFF101114)
    val raised = Color(0xFF1C1E23)
    val line = Color(0xFF2B2E35)
    val text = Color(0xFFF5F3EE)
    val soft = Color(0xFFB0B2B8)
    val faint = Color(0xFF82858D)
    val signal = Color(0xFFFF6B1A)
    val onSignal = Color(0xFF1B0B02)
    val good = Color(0xFF43D49B)
    val warn = Color(0xFFFFC14D)
    val bad = Color(0xFFFF6A5E)
}

private fun face(w: FontWeight) = Font(R.font.onest, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
val Onest = FontFamily(face(FontWeight.Normal), face(FontWeight.Medium), face(FontWeight.SemiBold), face(FontWeight.Bold))

object Type {
    val big = TextStyle(fontFamily = Onest, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 31.sp, letterSpacing = (-0.4).sp, color = Ink.text)
    val title = TextStyle(fontFamily = Onest, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp, color = Ink.text)
    val body = TextStyle(fontFamily = Onest, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp, color = Ink.text)
    val button = TextStyle(fontFamily = Onest, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 20.sp, color = Ink.text)
    val small = TextStyle(fontFamily = Onest, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp, color = Ink.soft)
    val digits = small.copy(fontFeatureSettings = "tnum")
}

@Composable
fun Words(s: String, style: TextStyle = Type.body, modifier: Modifier = Modifier, color: Color = Color.Unspecified, lines: Int = Int.MAX_VALUE) =
    BasicText(s, modifier, if (color == Color.Unspecified) style else style.copy(color = color), overflow = TextOverflow.Ellipsis, maxLines = lines)

/** Outline signs drawn with one pen, on a 24 grid. */
enum class Sign(val d: String) {
    SEND("M12 19.5V5M5.5 11.5 12 5l6.5 6.5"),
    MIC("M12 3.5a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0v-5a3 3 0 0 0-3-3ZM5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3"),
    TALK("M5.5 5h13A2.5 2.5 0 0 1 21 7.5v7a2.5 2.5 0 0 1-2.5 2.5H12l-4.5 3.5V17h-2A2.5 2.5 0 0 1 3 14.5v-7A2.5 2.5 0 0 1 5.5 5Z"),
    CLOCK("M12 7v5l3.2 2M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Z"),
    CHECK("M5 12.8 10 17.5 19.5 7"),
    CROSS("M6.5 6.5l11 11M17.5 6.5l-11 11"),
    COPY("M9 9h10.5v10.5H9ZM15 9V4.5H4.5V15H9"),
    SHARE("M12 15V3.5M7.5 8 12 3.5 16.5 8M5 13v6.5h14V13"),
    MORE("M9 5.5 15.5 12 9 18.5"),
    DOWN("M5.5 9 12 15.5 18.5 9"),
    PLAY("M8.8 5.8v12.4l9.6-6.2Z"),
    PAUSE("M9 6.2v11.6M15 6.2v11.6"),
    ALERT("M12 6.5v7M12 17.4v.2"),
    BACK("M15 5.5 8.5 12l6.5 6.5"),
    BIN("M4.5 6.5h15M9 6.5V4h6v2.5M6.5 6.5l.8 13h9.4l.8-13"),
}

@Composable
fun Glyph(sign: Sign, color: Color = Ink.text, size: Dp = 24.dp, drawn: Float = 1f, weight: Float = 2f, modifier: Modifier = Modifier) {
    val path = remember(sign) { PathParser().parsePathString(sign.d).toPath() }
    val len = remember(sign) { androidx.compose.ui.graphics.PathMeasure().apply { setPath(path, false) }.length }
    Canvas(modifier.size(size)) {
        scale(this.size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            val fx = if (drawn < 1f) PathEffect.dashPathEffect(floatArrayOf(len * drawn, len * 2)) else null
            if (drawn > 0f) drawPath(path, color, style = Stroke(weight, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = fx))
        }
    }
}

/** A press sinks and springs back, with a light tick under the finger. */
@Composable
fun Modifier.press(enabled: Boolean = true, label: String? = null, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val down by src.collectIsPressedAsState()
    val k by animateFloatAsState(if (down) 0.955f else 1f, spring(dampingRatio = 0.55f, stiffness = 900f), label = "press")
    val ctx = LocalContext.current
    return graphicsLayer { scaleX = k; scaleY = k }
        .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
        .clickable(src, null, enabled, role = Role.Button) { Buzz.tick(ctx); onClick() }
}

@Composable
fun RowScope.Btn(text: String, main: Boolean, weight: Float = 1f, enabled: Boolean = true, onClick: () -> Unit) {
    val bg by animateColorAsState(if (!main) Ink.raised else if (enabled) Ink.signal else Ink.line, label = "btn")
    Box(
        Modifier.weight(weight).press(enabled, onClick = onClick).clip(RoundedCornerShape(20.dp)).background(bg).heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        Alignment.Center,
    ) { Words(text, Type.button.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), color = if (main) (if (enabled) Ink.onSignal else Ink.faint) else Ink.text, lines = 2) }
}

@Composable
fun Round(sign: Sign, label: String, bg: Color = Ink.raised, fg: Color = Ink.text, size: Dp = 48.dp, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Box(modifier.press(enabled, label, onClick).size(size).clip(CircleShape).background(bg), Alignment.Center) { Glyph(sign, fg, size * 0.46f) }

@Composable
fun Chip(sign: Sign, text: String, onClick: () -> Unit) = Row(
    Modifier.press(onClick = onClick).clip(RoundedCornerShape(16.dp)).background(Ink.raised).heightIn(min = 48.dp).padding(horizontal = 14.dp),
    Arrangement.Center, Alignment.CenterVertically,
) { Glyph(sign, Ink.soft, 18.dp); Spacer(Modifier.width(8.dp)); Words(text, Type.small.copy(fontSize = 14.sp), color = Ink.text) }

val cursor = SolidColor(Ink.signal)
val soft = spring<Float>(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)

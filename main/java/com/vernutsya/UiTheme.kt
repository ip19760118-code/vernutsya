package com.vernutsya

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsControllerCompat

/** Тема считается тёмной по яркости фона — работает для обычной, тёмной и красной. */
@Composable
fun isDarkUi(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

@Composable fun uiGreen(): Color = if (isDarkUi()) Color(0xFF8BD48F) else Color(0xFF2E7D32)
@Composable fun uiRed(): Color = if (isDarkUi()) Color(0xFFFF8A80) else Color(0xFFE53935)
@Composable fun uiOrange(): Color = if (isDarkUi()) Color(0xFFFFB74D) else Color(0xFFF57C00)
@Composable fun uiStar(): Color = if (isDarkUi()) Color(0xFFFFD54F) else Color(0xFFFFB300)
@Composable fun uiMuted(): Color = if (isDarkUi()) Color(0xFF9EB2A5) else Color(0xFF5F6F63)

/** Мягкие подложки: в тёмной теме — глубокие тона, в светлой — пастель. */
@Composable fun tintSuccess(): Color = if (isDarkUi()) Color(0xFF16301C) else Color(0xFFE8F5E9)
@Composable fun tintWarn(): Color = if (isDarkUi()) Color(0xFF332A0C) else Color(0xFFFFF8E1)
@Composable fun tintDanger(): Color = if (isDarkUi()) Color(0xFF3A1616) else Color(0xFFFFEBEE)
@Composable fun tintSelect(): Color = if (isDarkUi()) Color(0xFF3A3312) else Color(0xFFFFF3C4)

/** Текст поверх мягких подложек — всегда читаемый. */
@Composable fun onTint(): Color = if (isDarkUi()) Color(0xFFE9F3EC) else Color(0xFF1B2A1F)
@Composable fun onTintMuted(): Color = if (isDarkUi()) Color(0xFFA9BEB0) else Color(0xFF5B6B5F)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Иконки статус-бара и навигации подстраиваются под тему. */
@Composable
fun SystemBarsAppearance() {
    val dark = isDarkUi()
    val view = LocalView.current
    LaunchedEffect(dark, view) {
        val act = view.context.findActivity() ?: return@LaunchedEffect
        runCatching {
            val ctrl = WindowInsetsControllerCompat(act.window, view)
            ctrl.isAppearanceLightStatusBars = !dark
            ctrl.isAppearanceLightNavigationBars = !dark
        }
    }
}

/** Крупная широкая кнопка выхода — единая для всех экранов. */
@Composable
fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = uiGreen()
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.width(64.dp).height(48.dp),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.8.dp, c),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
    ) {
        Canvas(Modifier.size(32.dp)) {
            val w = size.width; val h = size.height
            val sw = 3.4.dp.toPx()
            val shaft = Path().apply {
                moveTo(w * 0.24f, h * 0.5f); lineTo(w * 0.86f, h * 0.5f)
            }
            val head = Path().apply {
                moveTo(w * 0.56f, h * 0.18f)
                lineTo(w * 0.24f, h * 0.5f)
                lineTo(w * 0.56f, h * 0.82f)
            }
            drawPath(shaft, c, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(head, c, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
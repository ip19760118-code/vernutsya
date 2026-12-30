package com.vernutsya

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** История поисковых запросов: последние 5 на каждый экран, переживает перезапуск. */
object SearchHistory {
    private const val PREFS = "vernutsya_search"
    private const val MAX = 5
    private const val SEP = "\u0001"
    private var prefs: SharedPreferences? = null
    private val _state = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val state: StateFlow<Map<String, List<String>>> = _state.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        val m = HashMap<String, List<String>>()
        p.all.keys.forEach { k ->
            if (k.startsWith("h_")) m[k.removePrefix("h_")] = (p.getString(k, "") ?: "").split(SEP).filter { it.isNotBlank() }
        }
        _state.value = m
    }

    fun add(scope: String, q: String) {
        val p = prefs ?: return
        val t = q.trim()
        if (t.length < 2) return
        val cur = _state.value[scope] ?: emptyList()
        if (cur.firstOrNull() == t) return
        val next = (listOf(t) + cur.filter { !it.equals(t, true) }).take(MAX)
        _state.value = _state.value + (scope to next)
        p.edit().putString("h_$scope", next.joinToString(SEP)).apply()
    }

    fun clear(scope: String) {
        val p = prefs ?: return
        _state.value = _state.value - scope
        p.edit().remove("h_$scope").apply()
    }
}

/** Единое поле поиска: скругление 24.dp + крестик сброса. */
@Composable
fun SearchField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange,
        label = { Text(label) }, singleLine = true,
        modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        trailingIcon = {
            if (value.isNotEmpty()) IconButton(onClick = { onValueChange("") }) {
                Text("✕", fontSize = 18.sp, color = Color.Gray)
            }
        }
    )
}

/** Поле + счётчик найденного + история запросов. Одинаковый вид на всех экранах. */
@Composable
fun SearchPanel(
    value: String, onValueChange: (String) -> Unit, label: String, scope: String,
    found: Int, total: Int, modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    SearchHistory.init(context)
    val hist by SearchHistory.state.collectAsStateWithLifecycle()
    val items = hist[scope] ?: emptyList()

    LaunchedEffect(value) {
        if (value.trim().length >= 2) { delay(900); SearchHistory.add(scope, value) }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SearchField(value, onValueChange, label)
        AnimatedVisibility(visible = value.isNotBlank()) {
            Text(
                "Найдено: $found из $total", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                color = if (found > 0) Color(0xFF2E7D32) else Color(0xFFE53935)
            )
        }
        AnimatedVisibility(visible = value.isBlank() && items.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEach { q ->
                    AssistChip(onClick = { onValueChange(q) },
                        label = { Text(q, fontSize = 12.sp, maxLines = 1) },
                        shape = RoundedCornerShape(16.dp))
                }
                TextButton(onClick = { SearchHistory.clear(scope) },
                    contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Очистить", fontSize = 11.sp) }
            }
        }
    }
}

/** Текст с подсветкой совпадений поискового запроса. */
@Composable
fun HighlightText(
    text: String, query: String, modifier: Modifier = Modifier,
    fontSize: TextUnit = 14.sp, fontWeight: FontWeight = FontWeight.Normal,
    color: Color = Color.Unspecified, maxLines: Int = Int.MAX_VALUE
) {
    val a = remember(text, query) { buildHighlight(text, query) }
    Text(a, modifier = modifier, fontSize = fontSize, fontWeight = fontWeight,
        color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

fun buildHighlight(text: String, query: String): AnnotatedString {
    val q = query.trim()
    if (q.isEmpty()) return AnnotatedString(text)
    val lower = text.lowercase(); val ql = q.lowercase()
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            val idx = lower.indexOf(ql, i)
            if (idx < 0) { append(text.substring(i)); break }
            if (idx > i) append(text.substring(i, idx))
            withStyle(SpanStyle(background = Color(0xFFFFE082), color = Color(0xFF1B1B1B), fontWeight = FontWeight.Bold)) {
                append(text.substring(idx, idx + ql.length))
            }
            i = idx + ql.length
        }
    }
}
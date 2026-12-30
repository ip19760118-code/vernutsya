package com.vernutsya

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

sealed class Screen {
    object Main : Screen()
    object Walks : Screen()
    object Settings : Screen()
    object Guide : Screen()
    data class View(val walk: SavedWalk) : Screen()
    data class Map(val walk: SavedWalk?, val sos: GeoPoint? = null) : Screen()
    data class Sos(val lat: Double, val lon: Double) : Screen()
}

private enum class TrackSort(val label: String) {
    NEW("Новые"), OLD("Старые"), LONG("Длинные"), SHORT("Короткие"), AZ("А→Я"), ZA("Я→А")
}

private data class NavInfo(
    val heading: Float?, val meters: Float?, val along: Boolean,
    val arrived: Boolean, val off: Float?, val onRoute: Boolean
)

private fun buildNav(state: TrackerState, along: Boolean, target: Waypoint?): NavInfo {
    val loc = state.location
    if (loc == null || target == null) return NavInfo(null, null, false, false, null, true)
    if (along) {
        val g = TrackNavigator.compute(loc, state.navTrack, target)
        if (g != null) return NavInfo(g.heading, g.alongMeters, true, g.arrived, g.offMeters, g.onRoute)
    }
    val r = FloatArray(2)
    Location.distanceBetween(loc.latitude, loc.longitude, target.lat, target.lon, r)
    return NavInfo((r[1] + 360f) % 360f, r[0], false, r[0] < 20f, null, true)
}

private fun monthLabel(ts: Long): String {
    val cal = Calendar.getInstance()
    cal.timeInMillis = ts
    val m = cal.getDisplayName(Calendar.MONTH, Calendar.LONG_FORMAT, Locale.getDefault()) ?: ""
    return "$m ${cal.get(Calendar.YEAR)}".replaceFirstChar { it.uppercase() }
}

@Composable
fun Section(
    title: String, expanded: Boolean, onToggle: () -> Unit,
    badge: Boolean = false, content: @Composable ColumnScope.() -> Unit
) {
    val rot by animateFloatAsState(if (expanded) 180f else 0f, tween(200), label = "arrow")
    val muted = uiMuted()
    Card(Modifier.fillMaxWidth()) {
        Column {
            Box(Modifier.fillMaxWidth().clickable { onToggle() }.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                    if (badge && !expanded) {
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.size(10.dp).clip(CircleShape).background(uiRed()))
                    }
                    Spacer(Modifier.weight(1f))
                    Text("▾", fontSize = 18.sp, color = muted, modifier = Modifier.graphicsLayer { rotationZ = rot })
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    private var incomingUri by mutableStateOf<Uri?>(null)
    private var incomingSos by mutableStateOf<Pair<Double, Double>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TrackStore.init(this); AppSettings.init(this); OfflineMaps.init(this); GuideStore.init(this)
        UpdateManager.init(this)
        Analytics.init(this)
        Analytics.log("app_open", mapOf("app_version" to UpdateManager.currentVersion(this)))
        WindowCompat.setDecorFitsSystemWindows(window, false)
        handleIncoming(intent)
        setContent {
            val settings by AppSettings.state.collectAsStateWithLifecycle()
            val scheme = when (settings.theme) {
                AppTheme.DARK -> darkColorScheme(
                    primary = Color(0xFF81C784), background = Color(0xFF121212), surface = Color(0xFF1E1E1E),
                    onPrimary = Color.Black, onBackground = Color(0xFFEDEDED), onSurface = Color(0xFFEDEDED))
                AppTheme.RED -> darkColorScheme(
                    primary = Color(0xFFFF5252), background = Color(0xFF0A0000), surface = Color(0xFF1A0505),
                    onPrimary = Color.Black, onBackground = Color(0xFFFF9E97), onSurface = Color(0xFFFF9E97))
                AppTheme.LIGHT -> lightColorScheme(
                    primary = Color(0xFF2E7D32), background = Color(0xFFF1F8E9), surface = Color.White)
            }
            MaterialTheme(colorScheme = scheme) {
                SystemBarsAppearance()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
                        AppRoot(incomingUri, incomingSos) { incomingUri = null; incomingSos = null }
                        if (settings.theme == AppTheme.RED) Box(Modifier.fillMaxSize().background(Color(0x22FF0000)))
                        UpdateDialog()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIncoming(intent) }

    private fun handleIncoming(intent: Intent?) {
        val data = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && data?.scheme == "vernutsya") {
            val lat = data.getQueryParameter("lat")?.toDoubleOrNull()
            val lon = data.getQueryParameter("lon")?.toDoubleOrNull()
            if (lat != null && lon != null) { incomingSos = lat to lon; return }
        }
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val p = intent.getStringExtra(Intent.EXTRA_TEXT)?.let { parseSosText(it) }
            if (p != null) { incomingSos = p; return }
        }
        val uri = when (intent?.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW -> data
            else -> null
        }
        if (uri != null) incomingUri = uri
    }
}

@Composable
fun LocationFeeder() {
    val context = LocalContext.current
    val state by TrackStore.state.collectAsStateWithLifecycle()
    var stale by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            val s = TrackStore.state.value
            stale = s.tracking && (s.lastFixAt == 0L || System.currentTimeMillis() - s.lastFixAt > 25000L)
        }
    }
    val needOwn = !state.tracking || stale
    DisposableEffect(needOwn) {
        if (needOwn && hasLocPermission(context)) {
            val lm = context.getSystemService(LocationManager::class.java)
            val l = LocationListener { TrackStore.onNewLocation(it) }
            runCatching {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, l, Looper.getMainLooper())
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { TrackStore.onNewLocation(it) }
            }
            onDispose { lm.removeUpdates(l) }
        } else onDispose {}
    }
}

@Composable
fun AppRoot(incomingUri: Uri?, incomingSos: Pair<Double, Double>?, onHandled: () -> Unit) {
    val context = LocalContext.current
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    var screen by remember { mutableStateOf<Screen>(Screen.Main) }

    LaunchedEffect(Unit) { if (settings.autoCheckUpdate) UpdateManager.check(context, false) }

    LaunchedEffect(screen) {
        val n = when (screen) {
            Screen.Main -> "main"; Screen.Walks -> "walks"; Screen.Settings -> "settings"
            Screen.Guide -> "guide"; is Screen.View -> "walk_view"
            is Screen.Map -> "map"; is Screen.Sos -> "sos"
        }
        Analytics.screen(n)
    }

    LaunchedEffect(incomingUri, incomingSos) {
        if (incomingSos != null) {
            Analytics.log("sos_received")
            screen = Screen.Sos(incomingSos.first, incomingSos.second); onHandled()
        } else if (incomingUri != null) {
            val walk = withContext(Dispatchers.IO) { TrackStore.importGpx(context, incomingUri) }
            if (walk != null) { Analytics.log("gpx_import"); screen = Screen.View(walk) }
            else Toast.makeText(context, "Не удалось прочитать GPX", Toast.LENGTH_LONG).show()
            onHandled()
        }
    }

    when (val s = screen) {
        Screen.Main -> MainScreen({ screen = Screen.Walks }, { screen = Screen.Map(null) },
            { screen = Screen.Settings }, { screen = Screen.Guide })
        Screen.Walks -> WalksScreen({ screen = Screen.Main }) { screen = Screen.View(it) }
        Screen.Settings -> SettingsScreen({ screen = Screen.Main }) { la, lo ->
            if (acceptSosPoint(context, la, lo)) screen = Screen.Main else screen = Screen.Sos(la, lo)
        }
        Screen.Guide -> GuideScreen { screen = Screen.Main }
        is Screen.View -> WalkViewScreen(s.walk, { screen = Screen.Walks }, { screen = Screen.Main })
        is Screen.Map -> MapScreen(s.walk, s.sos) { screen = if (s.walk != null) Screen.View(s.walk) else Screen.Main }
        is Screen.Sos -> SosScreen(s.lat, s.lon, { screen = Screen.Main },
            { screen = Screen.Map(null, GeoPoint(s.lat, s.lon)) },
            { if (acceptSosPoint(context, s.lat, s.lon)) screen = Screen.Main })
    }
}

@Composable
private fun HowToCard(lines: List<String>) {
    var open by remember { mutableStateOf(false) }
    val bg = tintSuccess(); val fg = onTint(); val accent = uiGreen(); val muted = onTintMuted()
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = bg, contentColor = fg)) {
        Column {
            Box(Modifier.fillMaxWidth().clickable { open = !open }.padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Как пользоваться", fontWeight = FontWeight.Bold, color = accent)
                    Spacer(Modifier.weight(1f))
                    val rot by animateFloatAsState(if (open) 180f else 0f, tween(200), label = "htu")
                    Text("▾", color = muted, modifier = Modifier.graphicsLayer { rotationZ = rot })
                }
            }
            AnimatedVisibility(visible = open) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    lines.forEach { Text(it, fontSize = 13.sp, color = fg) }
                }
            }
        }
    }
}

@Composable
fun MainScreen(onOpenWalks: () -> Unit, onOpenMap: () -> Unit, onOpenSettings: () -> Unit, onOpenGuide: () -> Unit) {
    val context = LocalContext.current
    val state by TrackStore.state.collectAsStateWithLifecycle()
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    LocationFeeder()
    val green = uiGreen(); val red = uiRed(); val muted = uiMuted()

    var hasPermission by remember { mutableStateOf(hasLocPermission(context)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        hasPermission = res[Manifest.permission.ACCESS_FINE_LOCATION] == true || res[Manifest.permission.ACCESS_COARSE_LOCATION] == true
    }
    LaunchedEffect(Unit) { if (!hasPermission) permLauncher.launch(requiredPermissions()) }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    val window = (context as? Activity)?.window
    DisposableEffect(settings.keepScreenOn) {
        if (settings.keepScreenOn) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    var showStopDialog by remember { mutableStateOf(false) }
    var showGpsDialog by remember { mutableStateOf(false) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var saveWalk by remember { mutableStateOf(true) }
    var walkName by remember { mutableStateOf("") }

    val openStopDialog: () -> Unit = {
        val s = TrackStore.state.value
        saveWalk = s.track.size >= 2 || s.waypoints.any { !it.isCar }
        walkName = "трек_" + SimpleDateFormat("dd.MM.yyyy_HH.mm", Locale.US).format(Date(s.startedAt))
        showStopDialog = true
    }

    val startTrack: () -> Unit = {
        val lm = context.getSystemService(LocationManager::class.java)
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) showGpsDialog = true
        else {
            val l = state.location
            if (l == null) Toast.makeText(context, "Ждём сигнал GPS…", Toast.LENGTH_SHORT).show()
            else { Analytics.log("track_started"); TrackerService.start(context, l.latitude, l.longitude) }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("🍄 Вернутся", fontSize = 23.sp, fontWeight = FontWeight.Bold, color = green, modifier = Modifier.weight(1f))
            SosButton()
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp, 40.dp),
                border = BorderStroke(1.5.dp, green), contentPadding = PaddingValues(0.dp)) {
                GearIcon(Modifier.size(22.dp), green)
            }
        }
        if (!hasPermission) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Приложению нужен доступ к геолокации, чтобы отмечать точку возврата и писать трек.")
                    Button(onClick = { permLauncher.launch(requiredPermissions()) }) { Text("Разрешить геолокацию") }
                }
            }
            return@Column
        }
        if (settings.mode == UiMode.SIMPLE) {
            SimpleContent(state, settings, now,
                {
                    when {
                        state.tracking -> showMoveDialog = true
                        state.car != null -> TrackerService.resume(context)
                        else -> startTrack()
                    }
                }, openStopDialog)
        } else {
            AdvancedContent(state, settings, now, startTrack, openStopDialog,
                onOpenWalks, onOpenMap, onOpenGuide)
        }
    }

    if (showStopDialog) {
        val nothingToSave = state.track.size < 2 && state.waypoints.none { !it.isCar }
        AlertDialog(
            onDismissRequest = { showStopDialog = false },
            title = { Text("Завершить прогулку?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Пройдено: ${TrackerService.formatDistance(state.walkedMeters)}\nВремя: ${formatDuration(now - state.startedAt)}")
                    OutlinedTextField(value = walkName, onValueChange = { walkName = it },
                        label = { Text("Название маршрута") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = saveWalk, onCheckedChange = { saveWalk = it })
                        Text("Сохранить маршрут")
                    }
                    if (nothingToSave) Text("Трек не записан и точек нет — сохранять нечего.", fontSize = 12.sp, color = muted)
                }
            },
            confirmButton = { TextButton(onClick = {
                showStopDialog = false
                Analytics.log("track_finished", mapOf(
                    "meters" to state.walkedMeters.roundToInt(),
                    "minutes" to ((now - state.startedAt) / 60000L).toInt(),
                    "saved" to saveWalk))
                TrackerService.stop(context, saveWalk, walkName)
            }) { Text("Завершить", color = red) } },
            dismissButton = { TextButton(onClick = { showStopDialog = false }) { Text("Отмена") } }
        )
    }
    if (showGpsDialog) AlertDialog(
        onDismissRequest = { showGpsDialog = false },
        title = { Text("Геолокация выключена") },
        text = { Text("Включите GPS в настройках телефона.") },
        confirmButton = { TextButton(onClick = { showGpsDialog = false; context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text("Открыть настройки") } },
        dismissButton = { TextButton(onClick = { showGpsDialog = false }) { Text("Отмена") } }
    )
    if (showMoveDialog) AlertDialog(
        onDismissRequest = { showMoveDialog = false },
        title = { Text("Переставить точку возврата?") },
        text = { Text("Точка возврата будет перенесена в ваше текущее место.") },
        confirmButton = { TextButton(onClick = {
            showMoveDialog = false
            state.location?.let { l ->
                val car = state.car
                if (car != null) {
                    TrackStore.moveReturnPoint(l); TrackStore.setTarget(car.id)
                    if (state.tracking) TrackerService.refresh(context)
                }
            }
        }) { Text("Переставить", color = red) } },
        dismissButton = { TextButton(onClick = { showMoveDialog = false }) { Text("Отмена") } }
    )
}

@Composable
fun NavModeCard(state: TrackerState, settings: SettingsState) {
    val green = uiGreen(); val muted = uiMuted()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Как вести к цели", fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!settings.alongTrack) {
                    Button(onClick = {}, modifier = Modifier.weight(1f).height(46.dp),
                        contentPadding = PaddingValues(2.dp)) { Text("По прямой", fontSize = 13.sp, maxLines = 1) }
                } else {
                    OutlinedButton(onClick = { AppSettings.setAlongTrack(false) },
                        modifier = Modifier.weight(1f).height(46.dp),
                        contentPadding = PaddingValues(2.dp)) { Text("По прямой", fontSize = 13.sp, maxLines = 1) }
                }
                if (settings.alongTrack) {
                    Button(onClick = {}, modifier = Modifier.weight(1f).height(46.dp),
                        contentPadding = PaddingValues(2.dp)) { Text("По треку", fontSize = 13.sp, maxLines = 1) }
                } else {
                    OutlinedButton(onClick = { AppSettings.setAlongTrack(true) },
                        modifier = Modifier.weight(1f).height(46.dp),
                        contentPadding = PaddingValues(2.dp)) { Text("По треку", fontSize = 13.sp, maxLines = 1) }
                }
            }
            Text(
                if (settings.alongTrack) "Ведёт по пройденной тропе обратно — удобно в густом лесу, где напрямик не пройти."
                else "Ведёт кратчайшим путём по прямой.",
                fontSize = 12.sp, color = muted
            )
            if (state.guideTrack.size >= 2) {
                Text("Идёте по маршруту «${state.guideName}»", fontSize = 12.sp, color = green, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { TrackStore.stopFollowing() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Перестать идти по чужому маршруту", fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
fun SimpleContent(state: TrackerState, settings: SettingsState, now: Long,
                  onSetReturn: () -> Unit, onEnd: () -> Unit) {
    val green = uiGreen(); val red = uiRed(); val muted = uiMuted()
    GpsStatus(state, now)
    val car = state.car
    val nav = buildNav(state, settings.alongTrack, car)
    val near = (nav.meters ?: 999f) < 25f

    if (nav.arrived) Text("🎉 Точка возврата уже рядом!", fontSize = 20.sp, fontWeight = FontWeight.Bold,
        color = green, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())

    NavArrow(state.location, car?.lat, car?.lon, nav.arrived, settings.icon,
        moving = state.moving, nearTarget = near, overrideHeading = nav.heading)

    Text(nav.meters?.let { TrackerService.formatDistance(it) } ?: "—",
        fontSize = 54.sp, fontWeight = FontWeight.Bold, color = green)
    Text(if (nav.along) "по треку до точки возврата" else "по прямой до точки возврата",
        fontSize = 15.sp, textAlign = TextAlign.Center)
    if (!state.moving && state.tracking) Text("Стоите — трек не пишется, стрелка не дрожит",
        fontSize = 12.sp, color = muted, textAlign = TextAlign.Center)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Пройдено", fontSize = 13.sp, color = muted)
            Text(TrackerService.formatDistance(state.walkedMeters), fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }
    }
    DaylightCard(state, now)
    HowToCard(listOf(
        "1. Встаньте там, куда будете возвращаться, дождитесь GPS ±10–15 м.",
        "2. Нажмите «Начать маршрут»."
    ))
    val label = when {
        state.tracking -> "📍 Переставить точку возврата"
        state.car != null -> "▶ Продолжить прогулку"
        else -> "📍 Начать маршрут"
    }
    Button(onClick = onSetReturn, enabled = state.location != null || state.car != null,
        modifier = Modifier.fillMaxWidth().height(60.dp)) { Text(label, fontSize = 17.sp) }
    OutlinedButton(onClick = onEnd, enabled = state.tracking || state.car != null,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = red),
        modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("⏹ Окончание трека", fontSize = 16.sp) }
    Text("Экран можно заблокировать — запись продолжится, расстояние видно в уведомлении.",
        fontSize = 12.sp, color = muted, textAlign = TextAlign.Center)
    Text("↓ Смахните вниз для справки", fontSize = 11.sp, color = muted, textAlign = TextAlign.Center)
}

@Composable
fun AdvancedContent(
    state: TrackerState, settings: SettingsState, now: Long,
    onStart: () -> Unit, onEnd: () -> Unit,
    onOpenWalks: () -> Unit, onOpenMap: () -> Unit, onOpenGuide: () -> Unit
) {
    val context = LocalContext.current
    val target = state.target; val loc = state.location
    val walks by TrackStore.walks.collectAsStateWithLifecycle()
    val green = uiGreen(); val red = uiRed(); val orange = uiOrange(); val muted = uiMuted()
    var showAddDialog by remember { mutableStateOf(false) }
    var addName by remember { mutableStateOf("") }
    var addNote by remember { mutableStateOf("") }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var showImport by remember { mutableStateOf(false) }

    GpsStatus(state, now)

    when {
        state.tracking && target != null -> {
            val nav = buildNav(state, settings.alongTrack, target)
            val near = (nav.meters ?: 999f) < 25f

            if (nav.arrived) Text(
                if (target.isCar) "🎉 Точка возврата уже рядом!" else "🎉 Вы почти у цели!",
                fontSize = 21.sp, fontWeight = FontWeight.Bold, color = green,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())

            NavArrow(loc, target.lat, target.lon, nav.arrived, settings.icon,
                moving = state.moving, nearTarget = near, overrideHeading = nav.heading)

            Text(nav.meters?.let { TrackerService.formatDistance(it) } ?: "—",
                fontSize = 56.sp, fontWeight = FontWeight.Bold, color = green)
            Text((if (nav.along) "по треку до «" else "по прямой до «") + target.name + "»",
                fontSize = 16.sp, textAlign = TextAlign.Center)
            if (nav.heading != null) Text("Азимут: ${nav.heading.roundToInt()}° (${cardinal(nav.heading)})", fontSize = 14.sp)
            if (nav.along && !nav.onRoute && nav.off != null) {
                Text("Вы в ${TrackerService.formatDistance(nav.off)} от маршрута — вернитесь к тропе",
                    fontSize = 13.sp, color = orange, textAlign = TextAlign.Center)
            }
            if (!state.moving) Text("Стоите — трек не пишется", fontSize = 12.sp, color = muted)

            NavModeCard(state, settings)
            StatsWindow(state, now)
            DaylightCard(state, now)

            Button(onClick = {
                if (loc == null) Toast.makeText(context, "Ждём GPS…", Toast.LENGTH_SHORT).show()
                else { addName = ""; addNote = ""; showAddDialog = true }
            }, enabled = loc != null, modifier = Modifier.fillMaxWidth()) {
                PinIcon(Modifier.size(18.dp), MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(8.dp)); Text("Поставить точку здесь")
            }
            PhotoPointButton(loc)
            OutlinedButton(onClick = { showImport = true }, modifier = Modifier.fillMaxWidth()) {
                FolderIcon(Modifier.size(18.dp), green); Spacer(Modifier.width(8.dp))
                Text("Добавить точки из другого трека")
            }

            WaypointsCard(state, loc, selectedId) { selectedId = it }

            if (state.track.isNotEmpty() || state.waypoints.isNotEmpty()) {
                TrackMapView(state.track, state.waypoints, loc, selectedId, Modifier.fillMaxWidth().height(260.dp))
                Text("Карта: двигайте пальцем, масштаб — двумя пальцами или «+» / «−». «⤢» — вписать трек.",
                    fontSize = 11.sp, color = muted, textAlign = TextAlign.Center)
            }
            OutlinedButton(onClick = onEnd, colors = ButtonDefaults.outlinedButtonColors(contentColor = red)) { Text("Завершить прогулку") }
        }
        !state.tracking && state.car != null -> {
            DaylightCard(state, now)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Прогулка была прервана", fontWeight = FontWeight.Bold)
                    Text("Пройдено: ${TrackerService.formatDistance(state.walkedMeters)}. Точка возврата сохранена.")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { TrackerService.resume(context) }) { Text("Продолжить") }
                        OutlinedButton(onClick = { TrackStore.clearAll() }) { Text("Сбросить") }
                    }
                }
            }
        }
        else -> {
            DaylightCard(state, now)
            HowToCard(listOf(
                "1. Встаньте там, куда будете возвращаться, дождитесь GPS ±10–15 м.",
                "2. Нажмите «Начать маршрут».",
                "3. По пути ставьте точки и фото-точки.",
                "4. Можно вести по прямой или по пройденной тропе.",
                "5. Точки и маршруты друзей можно загрузить и идти по ним.",
                "6. Сохраняйте маршрут в GPX."
            ))
            Button(onClick = onStart, enabled = state.location != null,
                modifier = Modifier.fillMaxWidth().height(56.dp)) {
                PinIcon(Modifier.size(18.dp), MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(8.dp)); Text("Начать маршрут", fontSize = 17.sp)
            }
            OutlinedButton(onClick = { showImport = true }, modifier = Modifier.fillMaxWidth()) {
                FolderIcon(Modifier.size(18.dp), green); Spacer(Modifier.width(8.dp))
                Text("Взять точки и начать прогулку")
            }
        }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NavButton({ FolderIcon() }, "Треки", Modifier.weight(1f), onOpenWalks)
        NavButton({ MapIcon() }, "Карта", Modifier.weight(1f), onOpenMap)
        NavButton({ BookIcon() }, "Грибы", Modifier.weight(1f), onOpenGuide)
    }

    if (showAddDialog) AlertDialog(
        onDismissRequest = { showAddDialog = false },
        title = { Text("Новая точка") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = addName, onValueChange = { addName = it }, label = { Text("Название") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = addNote, onValueChange = { addNote = it }, label = { Text("Заметка") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = {
            loc?.let { TrackStore.addWaypoint(it, addName, addNote); Analytics.log("waypoint_added") }
            showAddDialog = false
        }) { Text("Добавить") } },
        dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("Отмена") } }
    )

    if (showImport) AlertDialog(
        onDismissRequest = { showImport = false },
        title = { Text("Точки из трека") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.tracking) Text("Прогулка ещё не начата — она запустится от вашего текущего места, а выбранная точка станет целью.",
                    fontSize = 12.sp, color = muted)
                if (walks.isEmpty()) Text("Нет сохранённых маршрутов. Сначала сохраните прогулку или откройте GPX-файл в «Треки».", color = muted)
                walks.forEach { w ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text(w.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text("точек: ${w.waypoints.size} · ${TrackerService.formatDistance(w.distanceMeters)}",
                                fontSize = 12.sp, color = muted)
                            Button(onClick = {
                                val wasTracking = TrackStore.state.value.tracking
                                if (!wasTracking) {
                                    val l = TrackStore.state.value.location
                                    if (l == null) { Toast.makeText(context, "Нужен GPS — выйдите на открытое место", Toast.LENGTH_LONG).show(); return@Button }
                                    TrackStore.beginTracking(l.latitude, l.longitude)
                                }
                                val added = TrackStore.importWaypoints(w.waypoints, "★ ")
                                added.firstOrNull()?.let { TrackStore.setTarget(it.id) }
                                if (!wasTracking) TrackerService.resume(context) else TrackerService.refresh(context)
                                Analytics.log("waypoints_imported")
                                Toast.makeText(context,
                                    if (added.isEmpty()) "Все точки уже есть в списке"
                                    else if (!wasTracking) "Прогулка начата, точек добавлено: ${added.size}"
                                    else "Добавлено точек: ${added.size}", Toast.LENGTH_LONG).show()
                                showImport = false
                            }, enabled = w.waypoints.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                                Text(if (state.tracking) "Добавить точки" else "Начать прогулку с этими точками", fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showImport = false }) { Text("Закрыть") } }
    )
}

@Composable
fun NavButton(icon: @Composable () -> Unit, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier.height(58.dp),
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            icon(); Spacer(Modifier.height(3.dp)); Text(label, fontSize = 11.sp, maxLines = 1)
        }
    }
}

@Composable
fun SosScreen(lat: Double, lon: Double, onBack: () -> Unit, onOpenMap: () -> Unit, onAccept: () -> Unit) {
    val state by TrackStore.state.collectAsStateWithLifecycle()
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    LocationFeeder()
    BackHandler(onBack = onBack)
    val red = uiRed(); val green = uiGreen(); val muted = uiMuted()
    val loc = state.location
    var dist: Float? = null
    if (loc != null) { val r = FloatArray(1); Location.distanceBetween(loc.latitude, loc.longitude, lat, lon, r); dist = r[0] }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Spacer(Modifier.width(10.dp))
            Text("SOS-сигнал", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = red, modifier = Modifier.weight(1f))
            SosButton()
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Координаты человека", fontWeight = FontWeight.Bold)
                Text(String.format(Locale.US, "%.6f, %.6f", lat, lon), fontSize = 15.sp)
                GpsStatus(state, System.currentTimeMillis())
                if (!state.tracking) Text("Трек запустится автоматически от вашего текущего места.", fontSize = 12.sp, color = muted)
            }
        }
        NavArrow(loc, lat, lon, dist != null && dist < 20f, settings.icon,
            moving = state.moving, nearTarget = (dist ?: 999f) < 25f)
        Text(dist?.let { TrackerService.formatDistance(it) } ?: "—", fontSize = 52.sp, fontWeight = FontWeight.Bold, color = red)
        Text("до точки SOS", fontSize = 15.sp)
        Button(onClick = onAccept, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            PinIcon(Modifier.size(18.dp), MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp)); Text("Открыть точку и идти", fontSize = 16.sp)
        }
        OutlinedButton(onClick = onOpenMap, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            MapIcon(Modifier.size(18.dp), green); Spacer(Modifier.width(8.dp)); Text("Показать на карте")
        }
    }
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onOpenSos: (Double, Double) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val state by TrackStore.state.collectAsStateWithLifecycle()
    val walks by TrackStore.walks.collectAsStateWithLifecycle()
    val checking by UpdateManager.checking.collectAsStateWithLifecycle()
    val updMessage by UpdateManager.message.collectAsStateWithLifecycle()
    val latest by UpdateManager.latestVersion.collectAsStateWithLifecycle()
    val installed = remember { UpdateManager.currentVersion(context) }
    val newer = latest != null && UpdateManager.compareVersions(latest!!, installed) > 0
    val green = uiGreen(); val muted = uiMuted()

    var sosText by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var busyTransfer by remember { mutableStateOf(false) }

    val prefs = remember { context.getSharedPreferences("vernutsya_settings_ui", Context.MODE_PRIVATE) }
    var openIcon by remember { mutableStateOf(prefs.getBoolean("sec_icon", false)) }
    var openNav by remember { mutableStateOf(prefs.getBoolean("sec_nav", false)) }
    var openUpd by remember { mutableStateOf(prefs.getBoolean("sec_upd", false)) }
    var openSos by remember { mutableStateOf(prefs.getBoolean("sec_sos", false)) }
    var openCompass by remember { mutableStateOf(prefs.getBoolean("sec_compass", false)) }
    var openAnalytics by remember { mutableStateOf(prefs.getBoolean("sec_analytics", false)) }
    var openAbout by remember { mutableStateOf(prefs.getBoolean("sec_about", false)) }
    var openExport by remember { mutableStateOf(prefs.getBoolean("sec_export", false)) }

    fun saveSec(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }

    val sections = listOf(
        "режим экран простой продвинутый",
        "картинка цель круг домик авто палатка гриб флаг звезда",
        "навигация gps экран трек эко ночной тема тёмная красная",
        "обновление версия rustore",
        "sos контакт телефон принять сигнал",
        "компас калибровка склонение",
        "анонимная статистика appmetrica яндекс",
        "экспорт импорт настройки треки фото перенос телефон архив zip",
        "о приложении версия автор описание"
    )
    val sq = searchQuery.trim().lowercase()
    fun vis(keys: String) = sq.isEmpty() || keys.contains(sq)
    val foundSections = sections.count { vis(it) }

    val exportSettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(AppSettings.exportToJson().toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(context, "Настройки экспортированы", Toast.LENGTH_SHORT).show()
                Analytics.log("settings_export")
            }.onFailure { Toast.makeText(context, "Ошибка экспорта: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    val importSettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val json = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val count = AppSettings.importFromJson(json)
                Toast.makeText(context, "Импортировано параметров: $count", Toast.LENGTH_LONG).show()
                Analytics.log("settings_import")
            }.onFailure { Toast.makeText(context, "Ошибка импорта: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    val exportTracksLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            busyTransfer = true
            val r = withContext(Dispatchers.IO) { TrackStore.exportAllTracks(context, uri) }
            busyTransfer = false
            Toast.makeText(context,
                if (r.tracks > 0) "Экспортировано треков: ${r.tracks}, фото: ${r.photos}" else "Нет треков для экспорта",
                Toast.LENGTH_LONG).show()
            Analytics.log("tracks_export")
        }
    }

    val importTracksLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busyTransfer = true
            val r = withContext(Dispatchers.IO) { TrackStore.importAllTracks(context, uri) }
            busyTransfer = false
            Toast.makeText(context,
                if (r.tracks > 0) "Импортировано треков: ${r.tracks}, фото: ${r.photos}" else "В архиве не найдено GPX-треков",
                Toast.LENGTH_LONG).show()
            Analytics.log("tracks_import")
        }
    }

    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Spacer(Modifier.width(10.dp))
            Text("Настройки", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = green, modifier = Modifier.weight(1f))
            SosButton()
        }

        SearchPanel(searchQuery, { searchQuery = it }, "Поиск", "settings", foundSections, sections.size)

        if (vis(sections[0])) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Режим экрана", fontWeight = FontWeight.Bold)
                    Text("Простой — стрелка и две кнопки. Продвинутый — точки, карта, справочник.", fontSize = 13.sp, color = muted)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ModeButton("Простой", settings.mode == UiMode.SIMPLE, Modifier.weight(1f)) { AppSettings.setMode(UiMode.SIMPLE) }
                        ModeButton("Продвинутый", settings.mode == UiMode.ADVANCED, Modifier.weight(1f)) { AppSettings.setMode(UiMode.ADVANCED) }
                    }
                }
            }
        }

        if (vis(sections[1])) {
            Section("Картинка цели на круге", openIcon, { openIcon = !openIcon; saveSec("sec_icon", openIcon) }) {
                IconPicker(settings.icon) { AppSettings.setIcon(it) }
            }
        }

        if (vis(sections[2])) {
            Section("Навигация, GPS и экран", openNav, { openNav = !openNav; saveSec("sec_nav", openNav) }) {
                Text("Тема приложения", fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(AppTheme.LIGHT to "Обычная", AppTheme.DARK to "Тёмная", AppTheme.RED to "Красная").forEach { (theme, label) ->
                        if (settings.theme == theme) {
                            Button(onClick = {}, modifier = Modifier.weight(1f).height(44.dp),
                                contentPadding = PaddingValues(2.dp)) { Text(label, fontSize = 12.sp, maxLines = 1) }
                        } else {
                            OutlinedButton(onClick = { AppSettings.setTheme(theme) },
                                modifier = Modifier.weight(1f).height(44.dp),
                                contentPadding = PaddingValues(2.dp)) { Text(label, fontSize = 12.sp, maxLines = 1) }
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = settings.alongTrack, onCheckedChange = { AppSettings.setAlongTrack(it) })
                    Text("Вести по пройденному треку")
                }
                Text("Полезно в густом лесу: возврат той же тропой, а не напрямик.", fontSize = 11.sp, color = muted)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = state.ecoMode, onCheckedChange = { TrackStore.setEco(it); if (state.tracking) TrackerService.setEco(context, it) })
                    Text("Экономный режим GPS")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = settings.autoEco, onCheckedChange = { AppSettings.setAutoEco(it) })
                    Text("Авто-ЭКО при низком заряде")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = settings.keepScreenOn, onCheckedChange = { AppSettings.setKeepScreenOn(it) })
                    Text("Не гасить экран")
                }
            }
        }

        if (vis(sections[3])) {
            Section("Обновление приложения", openUpd, { openUpd = !openUpd; saveSec("sec_upd", openUpd) }, badge = newer) {
                InfoRow("Текущая версия", installed)
                InfoRow("Последняя опубликованная",
                    when { checking -> "проверяем…"; latest != null -> latest!!; else -> "нет данных (нужен интернет)" })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = settings.autoCheckUpdate, onCheckedChange = { AppSettings.setAutoCheckUpdate(it) })
                    Text("Проверять автоматически при запуске")
                }
                Button(onClick = {
                    scope.launch { Analytics.log("update_check"); UpdateManager.check(context, true) }
                }, enabled = !checking, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                    DownloadIcon(Modifier.size(18.dp), MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp)); Text(if (checking) "Проверяем…" else "Проверить обновления")
                }
                updMessage?.let { Text(it, fontSize = 13.sp, color = muted) }
                if (newer) {
                    Text("Доступна версия $latest", color = green, fontWeight = FontWeight.Bold)
                    Button(onClick = { Analytics.log("update_open_store"); UpdateManager.openStore(context) },
                        modifier = Modifier.fillMaxWidth()) { Text("Обновить через RuStore") }
                } else if (latest != null) {
                    Text("У вас актуальная версия", color = green, fontSize = 13.sp)
                }
                Text("Обновления устанавливает RuStore.", fontSize = 11.sp, color = muted)
            }
        }

        if (vis(sections[4])) {
            Section("SOS-контакт", openSos, { openSos = !openSos; saveSec("sec_sos", openSos) }) {
                Text("Номер, на который уйдёт SMS с координатами. Отправку подтверждаете вы в приложении сообщений.",
                    fontSize = 13.sp, color = muted)
                OutlinedTextField(value = settings.sosPhone, onValueChange = { AppSettings.setSosPhone(it) },
                    label = { Text("Номер телефона") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Text("Принять SOS-сигнал", fontWeight = FontWeight.Bold)
                Text("Вставьте текст SMS. Точка человека станет целью; если трек не запущен — он запустится от вашего места.",
                    fontSize = 13.sp, color = muted)
                OutlinedTextField(value = sosText, onValueChange = { sosText = it },
                    label = { Text("Текст SMS") }, modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val t = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (t != null) sosText = t else Toast.makeText(context, "Буфер пуст", Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.weight(1f)) { Text("Вставить") }
                    val parsed = parseSosText(sosText)
                    Button(onClick = { parsed?.let { onOpenSos(it.first, it.second) } },
                        enabled = parsed != null, modifier = Modifier.weight(1f)) { Text("Открыть точку") }
                }
            }
        }

        if (vis(sections[5])) {
            Section("Компас", openCompass, { openCompass = !openCompass; saveSec("sec_compass", openCompass) }) {
                CalibrationBody()
            }
        }

        if (vis(sections[6])) {
            Section("Анонимная статистика", openAnalytics, { openAnalytics = !openAnalytics; saveSec("sec_analytics", openAnalytics) }) {
                AnalyticsSectionBody()
            }
        }

        if (vis(sections[7])) {
            Section("Экспорт/Импорт", openExport, { openExport = !openExport; saveSec("sec_export", openExport) }) {
                Text("Настройки", fontWeight = FontWeight.Bold)
                Text("Перенесите параметры приложения на новый телефон одним файлом.", fontSize = 12.sp, color = muted)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { exportSettingsLauncher.launch("vernutsya-settings.json") },
                        enabled = !busyTransfer, modifier = Modifier.weight(1f).height(48.dp)) { Text("Экспорт", fontSize = 14.sp) }
                    OutlinedButton(onClick = { importSettingsLauncher.launch(arrayOf("application/json", "*/*")) },
                        enabled = !busyTransfer, modifier = Modifier.weight(1f).height(48.dp)) { Text("Импорт", fontSize = 14.sp) }
                }
                Text("Сохраняются режим экрана, тема, иконка цели, номер SOS, настройки GPS и аналитики.", fontSize = 11.sp, color = muted)

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                Text("Треки и фотографии", fontWeight = FontWeight.Bold)
                Text("Все маршруты одним ZIP-архивом вместе со снимками фото-точек.", fontSize = 12.sp, color = muted)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { exportTracksLauncher.launch("vernutsya-tracks.zip") },
                        enabled = !busyTransfer && walks.isNotEmpty(),
                        modifier = Modifier.weight(1f).height(48.dp)) { Text("Экспорт", fontSize = 14.sp) }
                    OutlinedButton(onClick = { importTracksLauncher.launch(arrayOf("application/zip", "*/*")) },
                        enabled = !busyTransfer, modifier = Modifier.weight(1f).height(48.dp)) { Text("Импорт", fontSize = 14.sp) }
                }
                if (busyTransfer) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Идёт обработка архива…", fontSize = 12.sp, color = muted)
                    }
                }
                val photoCount = walks.sumOf { w -> w.waypoints.count { it.photo.isNotEmpty() } }
                Text("Сохранено треков: ${walks.size} · фото-точек: $photoCount. В архив входят GPX-файлы и папка photos/. " +
                        "При импорте снимки восстанавливаются и привязываются к точкам, одноимённые треки получают суффикс.",
                    fontSize = 11.sp, color = muted)
            }
        }

        if (vis(sections[8])) {
            Section("О приложении", openAbout, { openAbout = !openAbout; saveSec("sec_about", openAbout) }) {
                AboutSectionBody(installed, newer, latest, checking)
            }
        }
    }
}

@Composable
fun CalibrationBody() {
    val acc = rememberCompassAccuracy()
    val state by TrackStore.state.collectAsStateWithLifecycle()
    val muted = uiMuted()
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(3000); tick++ } }

    val (label, color) = when (acc) {
        SensorManager_STATUS_HIGH -> "Высокая ✓" to uiGreen()
        SensorManager_STATUS_MEDIUM -> "Средняя" to uiOrange()
        SensorManager_STATUS_LOW -> "Низкая" to uiRed()
        SensorManager_STATUS_UNRELIABLE -> "Ненадёжная" to uiRed()
        else -> "Нет данных" to muted
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Точность датчика: ", fontSize = 14.sp)
        Text(label, color = color, fontWeight = FontWeight.Bold)
    }
    Text("Калибровка: рисуйте телефоном «восьмёрку» в воздухе, пока точность не станет «Высокая». Держите подальше от металла и магнитов.",
        fontSize = 13.sp, color = muted)
    HorizontalDivider()
    Text("Автопоправка направления", fontWeight = FontWeight.Bold)
    Text("Приложение само учитывает магнитное склонение вашей местности и подстраивает остаточную погрешность датчика по курсу GPS при ходьбе. Ручная настройка не нужна.",
        fontSize = 12.sp, color = muted)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Склонение местности: ", fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(if (state.location != null) "${CompassCorrection.declination.roundToInt()}°" else "нет GPS",
            fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Автоподстройка датчика: ", fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text("${CompassCorrection.residual.roundToInt()}°", fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
    Text(if (CompassCorrection.learned > 0) "Обучение шло ${CompassCorrection.learned} раз — точность растёт по мере ходьбы."
         else "Пройдитесь 100–200 метров с телефоном верхом вперёд — поправка уточнится сама.",
        fontSize = 11.sp, color = muted)
    OutlinedButton(onClick = { CompassCorrection.resetLearning(); tick++ }, modifier = Modifier.fillMaxWidth()) {
        Text("Сбросить автоподстройку", fontSize = 13.sp)
    }
}

private const val SensorManager_STATUS_HIGH = 3
private const val SensorManager_STATUS_MEDIUM = 2
private const val SensorManager_STATUS_LOW = 1
private const val SensorManager_STATUS_UNRELIABLE = 0

@Composable
fun AnalyticsSectionBody() {
    val context = LocalContext.current
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val muted = uiMuted()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = settings.analyticsEnabled, onCheckedChange = {
            AppSettings.setAnalyticsEnabled(it); Analytics.applyToggle()
        })
        Text("Помогать улучшать приложение")
    }
    Text("Используется Яндекс AppMetrica (серверы в России). Передаются только названия действий, версия приложения, названия экранов и округлённые длина и длительность прогулки. Координаты, трек, названия точек, фотографии, заметки и номер SOS-контакта НЕ передаются. Отслеживание геолокации в аналитике выключено. Рекламы нет.",
        fontSize = 12.sp, color = muted)
    OutlinedButton(onClick = { openUrl(context, PRIVACY_URL) },
        modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text("Политика приложения", fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 1)
        }
    }
    OutlinedButton(onClick = { openUrl(context, YANDEX_POLICY_URL) },
        modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text("Политика Яндекса", fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 1)
        }
    }
}

@Composable
fun AboutSectionBody(installed: String, newer: Boolean, latest: String?, checking: Boolean) {
    val context = LocalContext.current
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val latestUrl by UpdateManager.latestUrl.collectAsStateWithLifecycle()
    val green = uiGreen(); val muted = uiMuted()
    val dangerBg = tintDanger(); val dangerFg = onTint(); val dangerAccent = uiRed()

    Text("Поделиться приложением", fontWeight = FontWeight.Bold)
    Text("Ссылка скопируется в буфер обмена и откроется выбор — куда отправить: мессенджер, почта или SMS.",
        fontSize = 13.sp, color = muted)
    Button(onClick = { shareAppLink(context) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        ShareIcon(color = MaterialTheme.colorScheme.onPrimary); Spacer(Modifier.width(8.dp))
        Text("Копировать ссылку на приложение", fontSize = 15.sp, textAlign = TextAlign.Center)
    }
    Text(APP_LINK, fontSize = 11.sp, color = muted)

    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("🍄", fontSize = 48.sp)
        Text("Вернутся", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = green)
        Text("Навигатор для грибников", fontSize = 13.sp, color = muted)
    }

    InfoRow("Установленная версия", installed)
    InfoRow("Последняя опубликованная",
        when { checking -> "проверяем…"; latest != null -> latest; else -> "—" })
    InfoRow("Создатель приложения", AUTHOR)
    InfoRow("Платформа", "Android 8.0 и выше")

    Text("Краткое описание", fontWeight = FontWeight.Bold)
    Text("«Вернутся» помогает не потеряться в лесу. Отметьте точку возврата, идите за грибами — приложение пишет трек, а объёмная 3D-стрелка всегда показывает направление обратно и расстояние по прямой. Работает без интернета, без Google-сервисов и с заблокированным экраном.",
        fontSize = 13.sp)

    Text("Возможности", fontWeight = FontWeight.Bold)
    listOf(
        "3D-стрелка к точке возврата и картинка цели на круге",
        "Автопоправка компаса по местности и датчику",
        "Возврат по пройденному треку, а не только по прямой",
        "Промежуточные точки, фото-точки, свои названия и заметки",
        "Точки из сохранённых и присланных треков, следование по чужому треку",
        "Офлайн-карты: скачивание областей и импорт .mbtiles",
        "Карта-подложка под треком, масштаб и стрелка севера",
        "Запись трека в фоне, уведомление с расстоянием",
        "Треки: поиск, сортировка, группировка по месяцам, переименование",
        "Массовый выбор треков, отправка и удаление с отменой",
        "Экспорт и импорт треков вместе с фотографиями одним ZIP",
        "SOS: SMS с координатами и приём сигнала у друга",
        "Таймер до заката, точность GPS, калибровка компаса",
        "Три темы: обычная, тёмная, красная (ночная)",
        "ЭКО-режим GPS и авто-ЭКО при низком заряде",
        "Справочник грибов с фото и полными описаниями офлайн",
        "Экспорт и импорт настроек для переноса на новый телефон"
    ).forEach { Text("• $it", fontSize = 13.sp) }

    Text("Технологии и данные", fontWeight = FontWeight.Bold)
    InfoRow("Язык и UI", "Kotlin, Jetpack Compose, Material 3")
    InfoRow("Карты", "osmdroid, OpenStreetMap")
    InfoRow("Справочник грибов", "Википедия / Wikimedia Commons")
    InfoRow("Лицензия материалов", "CC BY-SA 4.0")
    InfoRow("Лицензия приложения", "MIT")
    InfoRow("Аналитика", if (settings.analyticsEnabled) "Яндекс AppMetrica" else "выключена")
    InfoRow("Реклама", "отсутствует")

    Card(Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = dangerBg, contentColor = dangerFg)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Важное предупреждение", fontWeight = FontWeight.Bold, color = dangerAccent)
            Text("Справочник грибов носит ознакомительный характер. Не употребляйте гриб, если не уверены в его определении на 100%. Приложение не заменяет консультацию специалиста.",
                fontSize = 12.sp, color = dangerFg)
        }
    }

    Text("Ссылки", fontWeight = FontWeight.Bold)
    OutlinedButton(onClick = { Analytics.log("open_store"); UpdateManager.openStore(context) },
        modifier = Modifier.fillMaxWidth()) { Text("Страница в RuStore", fontSize = 13.sp) }
    OutlinedButton(onClick = { openUrl(context, latestUrl ?: UpdateManager.REPO_URL) },
        modifier = Modifier.fillMaxWidth()) { Text("Страница последнего релиза", fontSize = 13.sp) }
    OutlinedButton(onClick = { openUrl(context, PRIVACY_URL) },
        modifier = Modifier.fillMaxWidth()) { Text("Политика приложения", fontSize = 13.sp) }
    OutlinedButton(onClick = { openUrl(context, YANDEX_POLICY_URL) },
        modifier = Modifier.fillMaxWidth()) { Text("Политика Яндекса", fontSize = 13.sp) }

    Text("© $AUTHOR. Сделано для грибников.", fontSize = 12.sp, color = muted,
        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
}

@Composable
private fun InfoRow(label: String, value: String) {
    val muted = uiMuted()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 13.sp, color = muted, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { Toast.makeText(context, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show() }
}

private const val APP_LINK = "https://apps.rustore.ru/app/com.vernutsya"
private const val AUTHOR = "Ряшенцев Е. В."
private const val PRIVACY_URL = "https://github.com/ip19760118-code/vernutsya/blob/main/PRIVACY.md"
private const val YANDEX_POLICY_URL = "https://yandex.ru/legal/confidential/"

private const val SHARE_TEXT =
    "🍄 Вернутся — навигатор для грибников.\n" +
    "Отмечаешь точку возврата, идёшь за грибами, а стрелка всегда показывает дорогу обратно. " +
    "Работает без интернета и с заблокированным экраном.\n\nСкачать в RuStore: "

fun shareAppLink(context: Context) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Вернутся", APP_LINK))
    Toast.makeText(context, "Ссылка скопирована в буфер обмена", Toast.LENGTH_SHORT).show()
    Analytics.log("share_app")
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, SHARE_TEXT + APP_LINK)
        putExtra(Intent.EXTRA_SUBJECT, "Приложение «Вернутся» для грибников")
    }
    context.startActivity(Intent.createChooser(intent, "Поделиться ссылкой"))
}

@Composable
fun ModeButton(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (selected) Button(onClick, modifier.height(48.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Text(label, fontSize = 14.sp, maxLines = 1) }
    else OutlinedButton(onClick, modifier.height(48.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Text(label, fontSize = 14.sp, maxLines = 1) }
}

@Composable
fun IconPicker(selected: TargetIcon, onSelect: (TargetIcon) -> Unit) {
    val selBg = tintSuccess(); val selFg = onTint()
    val plainBg = MaterialTheme.colorScheme.surface; val plainFg = MaterialTheme.colorScheme.onSurface
    val g = uiGreen(); val m = uiMuted()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TargetIcon.values().toList().chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { ic ->
                    val sel = ic == selected
                    Card(Modifier.weight(1f).clickable { onSelect(ic) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (sel) selBg else plainBg,
                            contentColor = if (sel) selFg else plainFg)) {
                        Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Canvas(Modifier.size(42.dp)) {
                                drawTargetBadge(ic, Offset(size.width / 2f, size.height / 2f),
                                    size.minDimension / 2f - 2.dp.toPx(), if (sel) g else m)
                            }
                            Text(ic.label, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun WaypointsCard(state: TrackerState, loc: Location?, selectedId: Long?, onSelect: (Long) -> Unit) {
    val context = LocalContext.current
    val green = uiGreen(); val red = uiRed(); val muted = uiMuted(); val selBg = tintSelect()
    var editWp by remember { mutableStateOf<Waypoint?>(null) }
    var viewWp by remember { mutableStateOf<Waypoint?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Точки маршрута", fontWeight = FontWeight.Bold)
            Text("Нажмите строку — подсветится на карте. «Идти» — сделать целью.", fontSize = 11.sp, color = muted)
            state.waypoints.forEach { wp ->
                val isTarget = state.target?.id == wp.id
                val isSel = selectedId == wp.id
                val isSos = wp.name.startsWith("SOS")
                var d: Float? = null
                if (loc != null) { val r = FloatArray(1); Location.distanceBetween(loc.latitude, loc.longitude, wp.lat, wp.lon, r); d = r[0] }
                Row(Modifier.fillMaxWidth()
                    .background(if (isSel) selBg else Color.Transparent, RoundedCornerShape(8.dp))
                    .clickable { onSelect(wp.id) }.padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (wp.photo.isNotEmpty()) {
                        val bmp = rememberThumb(wp.photo, 120)
                        if (bmp != null) {
                            Image(bmp, null, Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)).clickable { viewWp = wp })
                            Spacer(Modifier.width(8.dp))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text((if (isSos) "🆘 " else if (wp.isCar) "🏠 " else "📍 ") + wp.name,
                            fontWeight = if (isTarget || isSel) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSos) red else if (isTarget) green else MaterialTheme.colorScheme.onSurface)
                        Text(d?.let { TrackerService.formatDistance(it) } ?: "—", fontSize = 12.sp, color = muted)
                        if (wp.note.isNotEmpty()) Text(wp.note, fontSize = 12.sp, color = muted)
                    }
                    if (isTarget) Text("цель ✓", color = green, fontSize = 13.sp)
                    else TextButton(onClick = {
                        TrackStore.setTarget(wp.id); Analytics.log("target_changed")
                        if (state.tracking) TrackerService.refresh(context)
                    }) { Text("Идти") }
                    TextButton(onClick = { editWp = wp }, contentPadding = PaddingValues(4.dp)) { EditIcon() }
                    if (!wp.isCar) TextButton(onClick = { TrackStore.deleteWaypoint(wp.id) }, contentPadding = PaddingValues(4.dp)) { Text("✕", color = red) }
                }
            }
        }
    }
    editWp?.let { w ->
        var en by remember(w.id) { mutableStateOf(w.name) }
        var enote by remember(w.id) { mutableStateOf(w.note) }
        AlertDialog(onDismissRequest = { editWp = null }, title = { Text("Изменить точку") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = en, onValueChange = { en = it }, label = { Text("Название") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = enote, onValueChange = { enote = it }, label = { Text("Заметка") }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { TrackStore.updateWaypoint(w.id, en, enote); editWp = null }) { Text("Сохранить") } },
            dismissButton = { TextButton(onClick = { editWp = null }) { Text("Отмена") } })
    }
    viewWp?.let { w -> PhotoViewerDialog(w.photo, w.name, w.note) { viewWp = null } }
}

@Composable
fun WalksScreen(onBack: () -> Unit, onOpen: (SavedWalk) -> Unit) {
    val context = LocalContext.current
    val walks by TrackStore.walks.collectAsStateWithLifecycle()
    val uiPrefs = remember { context.getSharedPreferences("vernutsya_settings_ui", Context.MODE_PRIVATE) }
    val green = uiGreen(); val red = uiRed(); val muted = uiMuted()
    val selBg = tintSuccess(); val selFg = onTint()
    val warnBg = tintWarn(); val warnFg = onTint()

    var query by remember { mutableStateOf("") }
    var sort by remember {
        mutableStateOf(runCatching { TrackSort.valueOf(uiPrefs.getString("tracks_sort", "NEW") ?: "NEW") }.getOrDefault(TrackSort.NEW))
    }
    var openFilters by remember { mutableStateOf(uiPrefs.getBoolean("tracks_filters", false)) }
    var selectMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var toDelete by remember { mutableStateOf<List<SavedWalk>?>(null) }
    var toRename by remember { mutableStateOf<SavedWalk?>(null) }
    var undo by remember { mutableStateOf<List<SavedWalk>>(emptyList()) }
    var undoTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(undoTick) { if (undo.isNotEmpty()) { delay(9000); undo = emptyList() } }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val w = TrackStore.importGpx(context, uri)
            if (w != null) { Analytics.log("gpx_import"); onOpen(w) }
            else Toast.makeText(context, "Не удалось прочитать GPX", Toast.LENGTH_LONG).show()
        }
    }

    BackHandler(enabled = selectMode) { selectMode = false; selected = emptySet() }
    BackHandler(enabled = !selectMode, onBack = onBack)

    val q = query.trim()
    val cmp: Comparator<SavedWalk> = when (sort) {
        TrackSort.NEW -> compareByDescending { it.startedAt }
        TrackSort.OLD -> compareBy { it.startedAt }
        TrackSort.LONG -> compareByDescending { it.distanceMeters }
        TrackSort.SHORT -> compareBy { it.distanceMeters }
        TrackSort.AZ -> compareBy { it.name.lowercase() }
        TrackSort.ZA -> compareByDescending { it.name.lowercase() }
    }
    val filtered = walks
        .filter { q.isEmpty() || it.name.contains(q, true) || monthLabel(it.startedAt).contains(q, true) }
        .sortedWith(cmp)
    val grouped = filtered.groupBy { monthLabel(it.startedAt) }
    val chosen = walks.filter { selected.contains(it.file.name) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Spacer(Modifier.width(10.dp))
            Text("Треки", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = green, modifier = Modifier.weight(1f))
            SosButton()
        }

        Section("Поиск / фильтры", openFilters, {
            openFilters = !openFilters
            uiPrefs.edit().putBoolean("tracks_filters", openFilters).apply()
        }) {
            SearchPanel(query, { query = it }, "Поиск", "tracks", filtered.size, walks.size)
            Text("Сортировка", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TrackSort.values().forEach { s ->
                    val on = sort == s
                    val act = { sort = s; uiPrefs.edit().putString("tracks_sort", s.name).apply() }
                    if (on) Button(onClick = act, modifier = Modifier.height(38.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp)) { Text(s.label, fontSize = 12.sp, maxLines = 1) }
                    else OutlinedButton(onClick = act, modifier = Modifier.height(38.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp)) { Text(s.label, fontSize = 12.sp, maxLines = 1) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { importLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f).height(46.dp)) {
                    ShareIcon(Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Открыть GPX", fontSize = 13.sp, maxLines = 1)
                }
                OutlinedButton(onClick = {
                    selectMode = !selectMode
                    if (!selectMode) selected = emptySet()
                }, enabled = walks.isNotEmpty(), modifier = Modifier.weight(1f).height(46.dp)) {
                    Text(if (selectMode) "Готово" else "Выбрать", fontSize = 13.sp, maxLines = 1)
                }
            }
        }

        AnimatedVisibility(visible = selectMode) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = selBg, contentColor = selFg)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Выбрано: ${chosen.size}", fontWeight = FontWeight.Bold, color = green)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { selected = filtered.map { it.file.name }.toSet() },
                            enabled = filtered.isNotEmpty(), modifier = Modifier.weight(1f).height(42.dp),
                            contentPadding = PaddingValues(2.dp)) { Text("Все", fontSize = 13.sp) }
                        OutlinedButton(onClick = { selected = emptySet() },
                            enabled = selected.isNotEmpty(), modifier = Modifier.weight(1f).height(42.dp),
                            contentPadding = PaddingValues(2.dp)) { Text("Снять", fontSize = 13.sp) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { shareWalks(context, chosen) }, enabled = chosen.isNotEmpty(),
                            modifier = Modifier.weight(1f).height(44.dp), contentPadding = PaddingValues(2.dp)) {
                            Text("Отправить", fontSize = 13.sp, maxLines = 1)
                        }
                        Button(onClick = { toDelete = chosen }, enabled = chosen.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(containerColor = red),
                            modifier = Modifier.weight(1f).height(44.dp), contentPadding = PaddingValues(2.dp)) {
                            Text("Удалить", fontSize = 13.sp, maxLines = 1)
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = undo.isNotEmpty()) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = warnBg, contentColor = warnFg)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Удалено треков: ${undo.size}", fontSize = 13.sp, color = warnFg, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        val n = TrackStore.restoreWalks(undo)
                        undo = emptyList()
                        Toast.makeText(context, "Восстановлено: $n", Toast.LENGTH_SHORT).show()
                    }) { Text("Отменить", fontWeight = FontWeight.Bold) }
                }
            }
        }

        if (walks.isEmpty()) {
            Text("Пока нет сохранённых треков.", color = muted)
            return@Column
        }
        if (grouped.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Text("Ничего не найдено. Раскройте «Поиск / фильтры» и измените запрос — можно искать по названию или месяцу, например «ноябрь».",
                    Modifier.padding(16.dp), fontSize = 13.sp, color = muted)
            }
            return@Column
        }

        grouped.forEach { (month, monthWalks) ->
            Text(month, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = green,
                modifier = Modifier.padding(top = 8.dp))
            monthWalks.forEach { walk ->
                val isSel = selected.contains(walk.file.name)
                var open by remember(walk.file.name) { mutableStateOf(false) }
                val rot by animateFloatAsState(if (open) 180f else 0f, tween(200), label = "walk")
                Card(Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSel) selBg else MaterialTheme.colorScheme.surface,
                        contentColor = if (isSel) selFg else MaterialTheme.colorScheme.onSurface)) {
                    Column {
                        Row(Modifier.fillMaxWidth()
                            .clickable {
                                if (selectMode) selected = if (isSel) selected - walk.file.name else selected + walk.file.name
                                else open = !open
                            }
                            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (selectMode) {
                                Checkbox(checked = isSel, onCheckedChange = {
                                    selected = if (it) selected + walk.file.name else selected - walk.file.name
                                })
                                Spacer(Modifier.width(6.dp))
                            }
                            HighlightText(walk.name, q, modifier = Modifier.weight(1f),
                                fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text("▾", color = muted, fontSize = 18.sp,
                                modifier = Modifier.padding(start = 8.dp).graphicsLayer { rotationZ = rot })
                        }
                        AnimatedVisibility(visible = open && !selectMode) {
                            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("${TrackerService.formatDistance(walk.distanceMeters)} • ${formatDuration(walk.durationMs)} • точек: ${walk.waypoints.size}",
                                    fontSize = 13.sp, color = muted)
                                val pc = walk.waypoints.count { it.photo.isNotEmpty() }
                                if (pc > 0) Text("фото-точек: $pc", fontSize = 12.sp, color = muted)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = { onOpen(walk) }, modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(2.dp)) { Text("Открыть", fontSize = 13.sp, maxLines = 1) }
                                    TextButton(onClick = { shareGpx(context, walk) }, modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(2.dp)) { Text("Отправить", fontSize = 13.sp, maxLines = 1) }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = { toRename = walk }, modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(2.dp)) {
                                        EditIcon(); Spacer(Modifier.width(6.dp)); Text("Переименовать", fontSize = 13.sp, maxLines = 1)
                                    }
                                    TextButton(onClick = { toDelete = listOf(walk) }, modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(2.dp)) { Text("Удалить", color = red, fontSize = 13.sp, maxLines = 1) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    toRename?.let { w ->
        var newName by remember(w.file.name) { mutableStateOf(w.name) }
        AlertDialog(
            onDismissRequest = { toRename = null },
            title = { Text("Переименовать трек") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = newName, onValueChange = { newName = it },
                        label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("Название меняется и внутри GPX-файла, и в имени файла. Одноимённые треки получают суффикс.",
                        fontSize = 11.sp, color = muted)
                }
            },
            confirmButton = { TextButton(onClick = {
                val ok = TrackStore.renameWalk(w, newName)
                if (ok) Analytics.log("track_renamed")
                Toast.makeText(context, if (ok) "Трек переименован" else "Не удалось переименовать", Toast.LENGTH_SHORT).show()
                toRename = null
            }, enabled = newName.isNotBlank()) { Text("Сохранить") } },
            dismissButton = { TextButton(onClick = { toRename = null }) { Text("Отмена") } }
        )
    }

    toDelete?.let { list ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(if (list.size == 1) "Удалить трек?" else "Удалить треки (${list.size})?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(list.take(6).joinToString("\n") { "• ${it.name}" }, fontSize = 13.sp)
                    if (list.size > 6) Text("…и ещё ${list.size - 6}", fontSize = 12.sp, color = muted)
                    Text("Удаление можно отменить в течение 9 секунд.", fontSize = 11.sp, color = muted)
                }
            },
            confirmButton = { TextButton(onClick = {
                TrackStore.deleteWalks(list)
                Analytics.log("tracks_deleted")
                undo = list; undoTick++
                selected = emptySet(); selectMode = false
                toDelete = null
            }) { Text("Удалить", color = red) } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Отмена") } }
        )
    }
}

@Composable
fun WalkViewScreen(walk: SavedWalk, onBack: () -> Unit, onGoMain: () -> Unit) {
    val context = LocalContext.current
    val state by TrackStore.state.collectAsStateWithLifecycle()
    val green = uiGreen(); val muted = uiMuted(); val selBg = tintSelect()
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var viewWp by remember { mutableStateOf<Waypoint?>(null) }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Spacer(Modifier.width(10.dp))
            Text(walk.name, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = green, modifier = Modifier.weight(1f))
            SosButton()
        }
        Text(SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(walk.startedAt)), fontSize = 13.sp, color = muted)
        TrackMapView(walk.track, walk.waypoints, null, selectedId, Modifier.fillMaxWidth().height(300.dp))
        Text("Двигайте карту пальцем, масштаб — двумя пальцами или «+» / «−». «⤢» — вписать трек.",
            fontSize = 11.sp, color = muted, textAlign = TextAlign.Center)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatCard("Длина", TrackerService.formatDistance(walk.distanceMeters), Modifier.weight(1f))
            StatCard("Время", formatDuration(walk.durationMs), Modifier.weight(1f))
            StatCard("Точек", walk.track.size.toString(), Modifier.weight(1f))
        }
        Button(onClick = {
            val wasTracking = state.tracking
            val ok = TrackStore.followWalk(walk, state.location)
            if (ok) {
                if (!wasTracking) TrackerService.resume(context) else TrackerService.refresh(context)
                AppSettings.setAlongTrack(true)
                Analytics.log("follow_walk")
                Toast.makeText(context, "Идёте по маршруту «${walk.name}»", Toast.LENGTH_LONG).show()
                onGoMain()
            } else Toast.makeText(context, "Нужен GPS и минимум 2 точки трека", Toast.LENGTH_LONG).show()
        }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            MapIcon(Modifier.size(18.dp), MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp)); Text("Пройти по этому треку")
        }
        OutlinedButton(onClick = {
            val wasTracking = state.tracking
            if (!wasTracking) {
                val l = state.location
                if (l == null) { Toast.makeText(context, "Нужен GPS — выйдите на открытое место", Toast.LENGTH_LONG).show(); return@OutlinedButton }
                TrackStore.beginTracking(l.latitude, l.longitude)
            }
            val added = TrackStore.importWaypoints(walk.waypoints, "★ ")
            added.firstOrNull()?.let { TrackStore.setTarget(it.id) }
            if (!wasTracking) TrackerService.resume(context) else TrackerService.refresh(context)
            Analytics.log("waypoints_imported")
            Toast.makeText(context,
                if (added.isEmpty()) "Все точки уже есть в списке"
                else if (!wasTracking) "Прогулка начата, точек добавлено: ${added.size}"
                else "Добавлено точек: ${added.size}", Toast.LENGTH_LONG).show()
            if (added.isNotEmpty()) onGoMain()
        }, enabled = walk.waypoints.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
            PinIcon(Modifier.size(18.dp), green); Spacer(Modifier.width(8.dp)); Text("Добавить точки в текущий трек")
        }
        if (walk.waypoints.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Точки маршрута", fontWeight = FontWeight.Bold)
                Text("Нажмите строку — подсветится на карте. Нажмите фото — откроется снимок.", fontSize = 11.sp, color = muted)
                walk.waypoints.forEach { wp ->
                    val isSel = selectedId == wp.id
                    Row(Modifier.fillMaxWidth()
                        .background(if (isSel) selBg else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { selectedId = wp.id }.padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (wp.photo.isNotEmpty()) {
                            val bmp = rememberThumb(wp.photo, 120)
                            if (bmp != null) {
                                Image(bmp, null, Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)).clickable { viewWp = wp })
                                Spacer(Modifier.width(8.dp))
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(wp.name, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                            if (wp.note.isNotEmpty()) Text(wp.note, fontSize = 12.sp, color = muted)
                        }
                        if (wp.photo.isNotEmpty()) TextButton(onClick = { viewWp = wp }) { Text("Фото") }
                    }
                }
            }
        }
        Button(onClick = { shareGpx(context, walk) }, modifier = Modifier.fillMaxWidth()) {
            ShareIcon(Modifier.size(18.dp), MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp)); Text("Отправить GPX")
        }
    }
    viewWp?.let { w -> PhotoViewerDialog(w.photo, w.name, w.note) { viewWp = null } }
}

@Composable
fun GpsStatus(state: TrackerState, now: Long) {
    val loc = state.location; val age = (now - state.lastFixAt) / 1000
    val (text, color) = when {
        loc == null -> "GPS: поиск спутников…" to uiOrange()
        age > 20 -> "GPS: нет сигнала ${age}с" to uiRed()
        loc.accuracy <= 10 -> "GPS: точность ±${loc.accuracy.roundToInt()} м ✓" to uiGreen()
        loc.accuracy <= 25 -> "GPS: точность ±${loc.accuracy.roundToInt()} м" to uiOrange()
        else -> "GPS: слабая точность ±${loc.accuracy.roundToInt()} м" to uiRed()
    }
    Text(text, color = color, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
}

@Composable
fun StatsWindow(state: TrackerState, now: Long) {
    val speed = if (now > state.startedAt) state.walkedMeters / ((now - state.startedAt) / 1000f) * 3.6f else 0f
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Трек", fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatItem("Пройдено", TrackerService.formatDistance(state.walkedMeters), Modifier.weight(1f))
                StatItem("Время", formatDuration(now - state.startedAt), Modifier.weight(1f))
                StatItem("Ср. скорость", String.format(Locale.US, "%.1f км/ч", speed), Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun StatItem(title: String, value: String, modifier: Modifier = Modifier) {
    val muted = uiMuted()
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 11.sp, color = muted, maxLines = 1)
        Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
fun StatCard(title: String, value: String, modifier: Modifier = Modifier) {
    val muted = uiMuted()
    Card(modifier) {
        Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = 12.sp, color = muted)
            Text(value, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}

fun shareGpx(context: Context, walk: SavedWalk) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", walk.file)
        Analytics.log("gpx_share")
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"; putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, walk.name); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Отправить маршрут"))
    }.onFailure { Toast.makeText(context, "Не удалось открыть меню отправки", Toast.LENGTH_SHORT).show() }
}

fun shareWalks(context: Context, list: List<SavedWalk>) {
    if (list.isEmpty()) return
    val uris = ArrayList<Uri>()
    list.forEach { w ->
        runCatching { uris.add(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", w.file)) }
    }
    if (uris.isEmpty()) { Toast.makeText(context, "Нечего отправлять", Toast.LENGTH_SHORT).show(); return }
    runCatching {
        Analytics.log("gpx_share_bulk")
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/gpx+xml"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "Треки: ${list.size}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(i, "Отправить треки (${uris.size})"))
    }.onFailure { Toast.makeText(context, "Не удалось открыть меню отправки", Toast.LENGTH_SHORT).show() }
}

fun formatDuration(ms: Long): String { val s = ms / 1000; return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60) }
fun cardinal(deg: Float): String { val d = listOf("С","СВ","В","ЮВ","Ю","ЮЗ","З","СЗ"); return d[(((deg + 22.5f) % 360f) / 45f).toInt()] }
fun hasLocPermission(c: Context) =
    ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
    ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
fun requiredPermissions(): Array<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()
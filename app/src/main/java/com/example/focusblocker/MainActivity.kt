package com.example.focusblocker

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.focusblocker.ui.theme.Coral
import com.example.focusblocker.ui.theme.DeepViolet
import com.example.focusblocker.ui.theme.FocusBlockerTheme
import com.example.focusblocker.ui.theme.LavenderDeep
import com.example.focusblocker.ui.theme.Midnight
import com.example.focusblocker.ui.theme.Mint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

data class FocusConfig(
    val focusMinutes: Int,
    val breakMinutes: Int,
    val cycles: Int,
    val allowCalls: Boolean,
    val allowMessages: Boolean,
    val playSound: Boolean,
)

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { }

    private val musicPicker = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) saveUserTracks(uris) }

    // Se refrescan en onResume, al volver de la pantalla de Ajustes.
    private var canDrawOverlays by mutableStateOf(false)
    private var shadeBlockerEnabled by mutableStateOf(false)
    private var mediaAccessGranted by mutableStateOf(false)
    private var musicSource by mutableStateOf(MusicSource.NONE)
    private var userTrackNames by mutableStateOf(emptyList<String>())
    private var libraryProgress by mutableStateOf(LibraryProgress.Empty)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val perms = mutableListOf(Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())

        // Progreso de la biblioteca mientras la pantalla está visible.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    refreshLibrary()
                    delay(if (libraryProgress.isDownloading) 1_000 else 4_000)
                }
            }
        }

        setContent {
            FocusBlockerTheme {
                FocusSetupScreen(
                    canDrawOverlays = canDrawOverlays,
                    shadeBlockerEnabled = shadeBlockerEnabled,
                    onRequestOverlay = {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                "package:$packageName".toUri(),
                            ),
                        )
                    },
                    onRequestShadeBlocker = { ShadeBlockerService.openEnableScreen(this) },
                    musicSource = musicSource,
                    userTrackNames = userTrackNames,
                    onMusicSourceChange = {
                        MusicPrefs.setSource(this, it)
                        musicSource = it
                    },
                    onPickMusic = { musicPicker.launch(arrayOf("audio/*")) },
                    mediaAccessGranted = mediaAccessGranted,
                    onRequestMediaAccess = { ExternalMusic.openAccessSettings(this) },
                    libraryProgress = libraryProgress,
                    onDownloadLibrary = {
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                ClassicalLibrary.startDownload(this@MainActivity)
                            }
                            refreshLibrary()
                        }
                    },
                    onStopLibrary = {
                        ClassicalLibrary.stopDownload(this)
                        lifecycleScope.launch { refreshLibrary() }
                    },
                    onDeleteLibrary = {
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                ClassicalLibrary.deleteAll(this@MainActivity)
                            }
                            refreshLibrary()
                        }
                    },
                    onStart = ::startFocusSession,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        canDrawOverlays = Settings.canDrawOverlays(this)
        shadeBlockerEnabled = ShadeBlockerService.isEnabled(this)
        mediaAccessGranted = ExternalMusic.hasAccess(this)
        refreshMusic()
    }

    private suspend fun refreshLibrary() {
        libraryProgress = withContext(Dispatchers.IO) { ClassicalLibrary.progress(this@MainActivity) }
    }

    private fun refreshMusic() {
        musicSource = MusicPrefs.source(this)
        userTrackNames = MusicPrefs.userTracks(this).map { it.title }
    }

    /** Guarda las canciones elegidas con permiso de lectura permanente. */
    private fun saveUserTracks(uris: List<Uri>) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        // Libera los permisos de la selección anterior (Android limita cuántos se conservan).
        MusicPrefs.userTrackUris(this)
            .filterNot { it in uris }
            .forEach { runCatching { contentResolver.releasePersistableUriPermission(it, flags) } }
        val granted = uris.filter {
            runCatching { contentResolver.takePersistableUriPermission(it, flags) }.isSuccess
        }
        MusicPrefs.setUserTrackUris(this, granted)
        refreshMusic()
    }

    private fun startFocusSession(config: FocusConfig) {
        val serviceIntent = Intent(this, FocusBlockService::class.java).apply {
            putExtra("FOCUS_MIN", config.focusMinutes)
            putExtra("BREAK_MIN", config.breakMinutes)
            putExtra("CYCLES", config.cycles)
            putExtra("ALLOW_CALLS", config.allowCalls)
            putExtra("ALLOW_MSG", config.allowMessages)
            putExtra("PLAY_SOUND", config.playSound)
        }
        startForegroundService(serviceIntent)
    }
}

@Composable
fun FocusSetupScreen(
    canDrawOverlays: Boolean,
    shadeBlockerEnabled: Boolean,
    onRequestOverlay: () -> Unit,
    onRequestShadeBlocker: () -> Unit,
    musicSource: MusicSource,
    userTrackNames: List<String>,
    onMusicSourceChange: (MusicSource) -> Unit,
    onPickMusic: () -> Unit,
    libraryProgress: LibraryProgress,
    onDownloadLibrary: () -> Unit,
    onStopLibrary: () -> Unit,
    onDeleteLibrary: () -> Unit,
    onStart: (FocusConfig) -> Unit,
    modifier: Modifier = Modifier,
    mediaAccessGranted: Boolean = false,
    onRequestMediaAccess: () -> Unit = {},
) {
    var focusMinutes by rememberSaveable { mutableIntStateOf(25) }
    var focusCustom by rememberSaveable { mutableStateOf(false) }
    var breakMinutes by rememberSaveable { mutableIntStateOf(5) }
    var breakCustom by rememberSaveable { mutableStateOf(false) }
    var cycles by rememberSaveable { mutableIntStateOf(2) }
    var allowCalls by rememberSaveable { mutableStateOf(true) }
    var allowMessages by rememberSaveable { mutableStateOf(true) }
    var playSound by rememberSaveable { mutableStateOf(true) }
    // El bloqueo estricto (accesibilidad) es opcional: solo hace falta poder cubrir la pantalla.
    val ready = canDrawOverlays

    Surface(
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Midnight, DeepViolet))),
    ) {
        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(Modifier.height(12.dp))
                Header()
                SummaryCard(focusMinutes, breakMinutes, cycles)

                SectionCard(title = "Enfoque", trailing = "minutos") {
                    DurationPicker(
                        presets = listOf(15, 25, 45, 60),
                        maxMinutes = FocusBlockService.MAX_FOCUS_MINUTES,
                        minutes = focusMinutes,
                        isCustom = focusCustom,
                        onChange = { minutes, custom ->
                            focusMinutes = minutes
                            focusCustom = custom
                        },
                    )
                }

                SectionCard(title = "Pausa", trailing = "minutos") {
                    DurationPicker(
                        presets = listOf(5, 10, 15),
                        maxMinutes = FocusBlockService.MAX_BREAK_MINUTES,
                        minutes = breakMinutes,
                        isCustom = breakCustom,
                        onChange = { minutes, custom ->
                            breakMinutes = minutes
                            breakCustom = custom
                        },
                    )
                }

                SectionCard(title = "Ciclos") {
                    CycleStepper(value = cycles, range = 1..6, onValueChange = { cycles = it })
                }

                MusicSection(
                    source = musicSource,
                    userTrackNames = userTrackNames,
                    onSourceChange = onMusicSourceChange,
                    onPickMusic = onPickMusic,
                    libraryProgress = libraryProgress,
                    onDownloadLibrary = onDownloadLibrary,
                    onStopLibrary = onStopLibrary,
                    onDeleteLibrary = onDeleteLibrary,
                    mediaAccessGranted = mediaAccessGranted,
                    onRequestMediaAccess = onRequestMediaAccess,
                )

                SectionCard(title = "Excepciones") {
                    ToggleRow(
                        title = "Llamadas",
                        subtitle = "Permite abrir el teléfono durante el bloqueo",
                        checked = allowCalls,
                        onCheckedChange = { allowCalls = it },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    ToggleRow(
                        title = "Mensajes (SMS)",
                        subtitle = "Permite abrir la app de mensajes",
                        checked = allowMessages,
                        onCheckedChange = { allowMessages = it },
                    )
                }

                SectionCard(title = "Avisos") {
                    ToggleRow(
                        title = "Sonido al cambiar de fase",
                        subtitle = if (playSound) {
                            "Suena aunque estés en vibrar (usa el volumen de alarma)"
                        } else {
                            "Solo vibración, ideal para bibliotecas"
                        },
                        checked = playSound,
                        onCheckedChange = { playSound = it },
                    )
                }

                SectionCard(title = "Permisos") {
                    PermissionRow(
                        title = "Mostrar sobre otras apps",
                        subtitle = "Cubre la pantalla mientras te enfocas",
                        granted = canDrawOverlays,
                        onGrant = onRequestOverlay,
                    )
                }

                SectionCard(title = "Bloqueo estricto", trailing = "opcional") {
                    PermissionRow(
                        title = "Que no se pueda salir",
                        subtitle = if (shadeBlockerEnabled) {
                            "Cierra el panel de notificaciones y Ajustes, y el bloqueo vuelve " +
                                "en cuanto sales de Teléfono o Mensajes"
                        } else {
                            "Sin esto se puede bajar el panel para escaparse. Se activa en " +
                                "Accesibilidad → Aplicaciones instaladas → FocusBlocker"
                        },
                        granted = shadeBlockerEnabled,
                        optional = true,
                        onGrant = onRequestShadeBlocker,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            Button(
                onClick = {
                    onStart(
                        FocusConfig(focusMinutes, breakMinutes, cycles, allowCalls, allowMessages, playSound),
                    )
                },
                enabled = ready,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp)
                    .height(60.dp),
            ) {
                Text(
                    text = if (ready) "Iniciar sesión de enfoque" else "Activa los permisos para empezar",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun Header() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "FOCUSBLOCKER",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            letterSpacing = 2.sp,
        )
        Text(
            text = "Enfoque profundo",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "Configura tu sesión y deja el teléfono a un lado.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SummaryCard(focusMinutes: Int, breakMinutes: Int, cycles: Int) {
    // No hay pausa después del último ciclo.
    val totalMinutes = (cycles * focusMinutes) + ((cycles - 1) * breakMinutes)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                brush = Brush.linearGradient(
                    listOf(LavenderDeep, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                ),
                shape = RoundedCornerShape(28.dp),
            )
            .padding(24.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Duración total",
                style = MaterialTheme.typography.labelLarge,
                color = Midnight.copy(alpha = 0.75f),
            )
            Text(
                text = formatDuration(totalMinutes),
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold,
                color = Midnight,
            )
            Text(
                text = "$cycles × ${formatDuration(focusMinutes)} de enfoque · " +
                    "${formatDuration(breakMinutes)} de pausa",
                style = MaterialTheme.typography.bodyMedium,
                color = Midnight.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    trailing: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.8f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (trailing != null) {
                    Text(
                        text = trailing,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}

/**
 * Valores rapidos + opcion "Otro", que despliega un control para elegir
 * cualquier duracion entre 1 minuto y [maxMinutes].
 */
@Composable
private fun DurationPicker(
    presets: List<Int>,
    maxMinutes: Int,
    minutes: Int,
    isCustom: Boolean,
    onChange: (minutes: Int, isCustom: Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            presets.forEach { option ->
                ChoiceChip(
                    label = option.toString(),
                    selected = !isCustom && option == minutes,
                    onClick = { onChange(option, false) },
                    modifier = Modifier.weight(1f),
                )
            }
            ChoiceChip(
                label = "Otro",
                selected = isCustom,
                onClick = { onChange(minutes, true) },
                modifier = Modifier.weight(1.3f),
            )
        }
        AnimatedVisibility(visible = isCustom) {
            CustomDurationPanel(
                minutes = minutes,
                maxMinutes = maxMinutes,
                onValueChange = { onChange(it, true) },
            )
        }
    }
}

@Composable
private fun CustomDurationPanel(minutes: Int, maxMinutes: Int, onValueChange: (Int) -> Unit) {
    val buttonColors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
        contentColor = MaterialTheme.colorScheme.primary,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceContainerHigh,
                RoundedCornerShape(18.dp),
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(
                onClick = { onValueChange(minutes - 1) },
                enabled = minutes > 1,
                colors = buttonColors,
                modifier = Modifier.size(44.dp),
            ) {
                Text("−", fontSize = 22.sp)
            }
            Text(
                text = formatDuration(minutes),
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            FilledTonalIconButton(
                onClick = { onValueChange(minutes + 1) },
                enabled = minutes < maxMinutes,
                colors = buttonColors,
                modifier = Modifier.size(44.dp),
            ) {
                Text("+", fontSize = 22.sp)
            }
        }
        Slider(
            value = minutes.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = 1f..maxMinutes.toFloat(),
        )
        Row {
            Text(
                text = "1 min",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "máx. ${formatDuration(maxMinutes)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "chipContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "chipContent",
    )
    Surface(
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = container,
        contentColor = contentColor,
        modifier = modifier.height(52.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun MusicSection(
    source: MusicSource,
    userTrackNames: List<String>,
    onSourceChange: (MusicSource) -> Unit,
    onPickMusic: () -> Unit,
    libraryProgress: LibraryProgress,
    onDownloadLibrary: () -> Unit,
    onStopLibrary: () -> Unit,
    onDeleteLibrary: () -> Unit,
    mediaAccessGranted: Boolean = false,
    onRequestMediaAccess: () -> Unit = {},
) {
    SectionCard(title = "Música para estudiar", trailing = "solo en enfoque") {
        // Dos filas de dos: cuatro opciones en una fila no caben en pantallas angostas.
        val options = listOf(
            MusicSource.NONE to "Ninguna",
            MusicSource.CLASSICAL to "Clásica",
            MusicSource.MY_MUSIC to "Mi música",
            MusicSource.OTHER_APP to "Otra app",
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.chunked(2).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { (option, label) ->
                        ChoiceChip(
                            label = label,
                            selected = source == option,
                            onClick = { onSourceChange(option) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = source == MusicSource.CLASSICAL) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val available = BuiltInTracks.titles.size + libraryProgress.downloadedPieces
                Text(
                    text = "$available piezas listas sin internet",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                BuiltInTracks.titles.take(3).forEach { (_, title) -> TrackLine(title) }
                if (available > 3) {
                    Text(
                        text = "y ${available - 3} más…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LibraryDownload(
                    progress = libraryProgress,
                    onDownload = onDownloadLibrary,
                    onStop = onStopLibrary,
                    onDelete = onDeleteLibrary,
                )
                Text(
                    text = "Piano sin letra · grabaciones libres (dominio público / CC0)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        AnimatedVisibility(visible = source == MusicSource.MY_MUSIC) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (userTrackNames.isEmpty()) {
                    Text(
                        text = "Aún no elegiste canciones de tu teléfono.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = if (userTrackNames.size == 1) "1 canción" else "${userTrackNames.size} canciones",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    userTrackNames.take(MAX_LISTED_TRACKS).forEach { TrackLine(it) }
                    if (userTrackNames.size > MAX_LISTED_TRACKS) {
                        Text(
                            text = "y ${userTrackNames.size - MAX_LISTED_TRACKS} más…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                FilledTonalButton(
                    onClick = onPickMusic,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Text(if (userTrackNames.isEmpty()) "Elegir canciones" else "Cambiar canciones")
                }
            }
        }

        AnimatedVisibility(visible = source == MusicSource.OTHER_APP) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Pon tu música en YouTube Music, Spotify u otra app antes de empezar. " +
                        "Durante el bloqueo podrás pausarla y cambiar de canción.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                PermissionRow(
                    title = "Controlar la música",
                    subtitle = if (mediaAccessGranted) {
                        "Listo: verás la canción y los botones en el bloqueo"
                    } else {
                        "Activa FocusBlocker en Acceso a notificaciones. " +
                            "No lee tus notificaciones, solo lo que suena"
                    },
                    granted = mediaAccessGranted,
                    onGrant = onRequestMediaAccess,
                )
                Text(
                    text = "YouTube Music gratis se detiene en segundo plano; con Premium o " +
                        "Spotify sigue sonando.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
    }
}

@Composable
private fun LibraryDownload(
    progress: LibraryProgress,
    onDownload: () -> Unit,
    onStop: () -> Unit,
    onDelete: () -> Unit,
) {
    if (progress.totalPieces == 0) return
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val missing = progress.totalPieces - progress.downloadedPieces

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                progress.isDownloading -> {
                    Text(
                        text = "Descargando biblioteca… ${progress.downloadedPieces} de ${progress.totalPieces}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = if (progress.isWaiting) {
                            "En pausa: Wikimedia pidió esperar o no hay red. Seguirá sola en unos minutos."
                        } else {
                            "Una pieza a la vez. Puedes cerrar la app: la descarga continúa."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (progress.downloadedPieces > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "¿Te basta con estas? Lo descargado se queda.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onStop) { Text("Detener aquí") }
                        }
                    }
                }

                progress.isComplete -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Biblioteca completa · ${progress.totalPieces} piezas",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = Mint,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { confirmDelete = true }) { Text("Borrar") }
                }

                else -> {
                    Text(
                        text = if (progress.downloadedPieces == 0) {
                            "Biblioteca clásica: +$missing piezas"
                        } else {
                            "Tienes ${progress.downloadedPieces} piezas descargadas"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (progress.downloadedPieces > 0) Mint else Color.Unspecified,
                    )
                    Text(
                        text = if (progress.downloadedPieces == 0) {
                            "Bach, Chopin, Beethoven, Debussy y más. Se descarga una sola vez " +
                                "(≈ ${formatMegabytes(progress.missingBytes)}) y luego funciona sin internet."
                        } else {
                            "Ya suenan sin internet. Faltan $missing " +
                                "(≈ ${formatMegabytes(progress.missingBytes)}): puedes dejarla así " +
                                "o completarla cuando quieras, sin empezar de cero."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (progress.failedPieces > 0) {
                        Text(
                            text = "${progress.failedPieces} descargas fallaron. Revisa tu conexión y reintenta.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Coral,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(
                            onClick = onDownload,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                                contentColor = MaterialTheme.colorScheme.primary,
                            ),
                        ) {
                            Text(
                                when {
                                    progress.failedPieces > 0 -> "Reintentar"
                                    progress.downloadedPieces > 0 -> "Completar"
                                    else -> "Descargar"
                                },
                            )
                        }
                        if (progress.downloadedPieces > 0) {
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { confirmDelete = true }) { Text("Borrar") }
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("¿Borrar la música descargada?") },
            text = {
                Text(
                    "Se liberará espacio. Las 6 piezas incluidas en la app se mantienen y " +
                        "podrás volver a descargar la biblioteca cuando quieras.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("Borrar") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") }
            },
        )
    }
}

private fun formatMegabytes(bytes: Long): String = "${(bytes / 1_000_000.0).roundToInt()} MB"

@Composable
private fun TrackLine(title: String) {
    Text(
        text = "♪  $title",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private const val MAX_LISTED_TRACKS = 4

@Composable
private fun CycleStepper(value: Int, range: IntRange, onValueChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        FilledTonalIconButton(
            onClick = { onValueChange(value - 1) },
            enabled = value > range.first,
            colors = stepperColors(),
            modifier = Modifier.size(52.dp),
        ) {
            Text("−", fontSize = 24.sp)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = "$value", fontSize = 36.sp, fontWeight = FontWeight.Bold)
            Text(
                text = if (value == 1) "ciclo" else "ciclos",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalIconButton(
            onClick = { onValueChange(value + 1) },
            enabled = value < range.last,
            colors = stepperColors(),
            modifier = Modifier.size(52.dp),
        ) {
            Text("+", fontSize = 24.sp)
        }
    }
}

@Composable
private fun stepperColors() = IconButtonDefaults.filledTonalIconButtonColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = MaterialTheme.colorScheme.primary,
)

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, onValueChange = onCheckedChange, role = Role.Switch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onGrant: () -> Unit,
    optional: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(
                    when {
                        granted -> Mint
                        optional -> MaterialTheme.colorScheme.outline
                        else -> Coral
                    },
                    CircleShape,
                ),
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        if (granted) {
            Text("Activo", style = MaterialTheme.typography.labelLarge, color = Mint)
        } else {
            FilledTonalButton(
                onClick = onGrant,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
            ) {
                Text("Activar")
            }
        }
    }
}

private fun formatDuration(totalMinutes: Int): String {
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours == 0 -> "$minutes min"
        minutes == 0 -> "$hours h"
        else -> "$hours h $minutes min"
    }
}

@Preview(name = "Permisos pendientes", showBackground = true, heightDp = 2150)
@Composable
private fun FocusSetupScreenPendingPreview() {
    FocusBlockerTheme {
        FocusSetupScreen(
            canDrawOverlays = true,
            shadeBlockerEnabled = false,
            onRequestOverlay = {},
            onRequestShadeBlocker = {},
            musicSource = MusicSource.CLASSICAL,
            userTrackNames = emptyList(),
            onMusicSourceChange = {},
            onPickMusic = {},
            libraryProgress = LibraryProgress(
                totalPieces = 46,
                downloadedPieces = 0,
                isDownloading = false,
                failedPieces = 0,
                missingBytes = 148_000_000,
            ),
            onDownloadLibrary = {},
            onStopLibrary = {},
            onDeleteLibrary = {},
            onStart = {},
        )
    }
}

@Preview(name = "Duración personalizada", showBackground = true, backgroundColor = 0xFF151A2A)
@Composable
private fun DurationPickerCustomPreview() {
    FocusBlockerTheme {
        Box(Modifier.padding(20.dp)) {
            DurationPicker(
                presets = listOf(15, 25, 45, 60),
                maxMinutes = FocusBlockService.MAX_FOCUS_MINUTES,
                minutes = 95,
                isCustom = true,
                onChange = { _, _ -> },
            )
        }
    }
}

@Preview(name = "Biblioteca parcial", showBackground = true, backgroundColor = 0xFF151A2A)
@Composable
private fun LibraryPartialPreview() {
    FocusBlockerTheme {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LibraryDownload(
                progress = LibraryProgress(
                    totalPieces = 45,
                    downloadedPieces = 12,
                    isDownloading = true,
                    failedPieces = 0,
                    missingBytes = 128_000_000,
                ),
                onDownload = {},
                onStop = {},
                onDelete = {},
            )
            LibraryDownload(
                progress = LibraryProgress(
                    totalPieces = 45,
                    downloadedPieces = 30,
                    isDownloading = false,
                    failedPieces = 0,
                    missingBytes = 58_000_000,
                ),
                onDownload = {},
                onStop = {},
                onDelete = {},
            )
        }
    }
}

@Preview(name = "Listo", showBackground = true)
@Composable
private fun FocusSetupScreenReadyPreview() {
    FocusBlockerTheme {
        FocusSetupScreen(
            canDrawOverlays = true,
            shadeBlockerEnabled = true,
            onRequestOverlay = {},
            onRequestShadeBlocker = {},
            musicSource = MusicSource.CLASSICAL,
            userTrackNames = emptyList(),
            onMusicSourceChange = {},
            onPickMusic = {},
            libraryProgress = LibraryProgress(
                totalPieces = 46,
                downloadedPieces = 0,
                isDownloading = false,
                failedPieces = 0,
                missingBytes = 148_000_000,
            ),
            onDownloadLibrary = {},
            onStopLibrary = {},
            onDeleteLibrary = {},
            onStart = {},
        )
    }
}

package com.home.umbra

import android.content.Context
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class Actions(
    val setMaster: (Boolean) -> Unit,
    val setMode: (String, Mode) -> Unit,
    val setNight: () -> Unit,
    val open: (String) -> Unit,
    val restart: (String) -> Unit,
    val fixShizuku: (LinkState) -> Unit,
    val clearError: () -> Unit,
)

private enum class Filter(val label: Int) { NONE(R.string.filter_none), ALL(R.string.filter_all), CHANGED(R.string.filter_changed) }

@Composable
fun HomeScreen(state: UiState, actions: Actions) {
    var chosen by rememberSaveable { mutableStateOf(Filter.NONE) }
    val filters = if (state.backend == Backend.INVERT_ONLY) Filter.entries - Filter.NONE else Filter.entries
    val filter = if (chosen in filters) chosen else filters.first()
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }

    val shown = remember(state.apps, state.modes, filter, query) {
        state.apps?.filter { app ->
            when {
                query.isNotBlank() -> app.label.contains(query.trim(), true) || app.pkg.contains(query.trim(), true)
                filter == Filter.NONE -> state.support(app) == DarkSupport.NONE
                filter == Filter.CHANGED -> app.pkg in state.modes
                else -> true
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        Box(contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 640.dp).fillMaxSize(),
                contentPadding = PaddingValues(16.dp, insets.calculateTopPadding() + 16.dp, 16.dp, insets.calculateBottomPadding() + 24.dp),
            ) {
                item { MasterCard(state, actions.setMaster) }
                item { Notices(state, actions) }
                item {
                    Search(query) { query = it }
                    if (query.isBlank()) {
                        Row(Modifier.padding(vertical = 8.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                            filters.forEach { f ->
                                FilterChip(filter == f, { chosen = f }, { Text(stringResource(f.label)) })
                            }
                        }
                    }
                }
                when {
                    shown == null -> item { Hint(stringResource(R.string.scanning), busy = true) }
                    shown.isEmpty() -> item {
                        Hint(
                            stringResource(
                                when {
                                    query.isNotBlank() -> R.string.empty_search
                                    filter == Filter.CHANGED -> R.string.empty_changed
                                    else -> R.string.empty_none
                                }
                            )
                        )
                    }
                    else -> items(shown, key = { it.pkg }) { app -> AppRow(app, state) { selected = app.pkg } }
                }
            }
        }
    }

    state.apps?.firstOrNull { it.pkg == selected }?.let { app ->
        ModeSheet(app, state, actions) { selected = null }
    }
}

@Composable
private fun MasterCard(state: UiState, setMaster: (Boolean) -> Unit) {
    val on = state.loaded && state.master
    val covered by animateFloatAsState(if (on) 1f else 0f, tween(500), label = "eclipse")
    Surface(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .toggleable(on, enabled = state.loaded, role = Role.Switch, onValueChange = setMaster),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(28.dp),
    ) {
        val drawing = if (state.loaded) 1f else .35f
        if (LocalConfiguration.current.screenHeightDp < 480) { // On its side the phone has no room for both
            Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Eclipse(covered, drawing, Modifier.size(128.dp, 72.dp))
                MasterText(on, state.backend)
            }
        } else {
            Column(Modifier.padding(24.dp)) {
                Eclipse(covered, drawing, Modifier.fillMaxWidth().height(148.dp))
                Spacer(Modifier.height(20.dp))
                MasterText(on, state.backend)
            }
        }
    }
}

@Composable
private fun MasterText(on: Boolean, backend: Int) = Column {
    Text(stringResource(R.string.master_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
    Text(
        stringResource(
            when {
                !on -> R.string.master_off
                backend == Backend.INVERT_ONLY -> R.string.master_on_invert
                else -> R.string.master_on
            }
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** The main switch: the moon covers the sun when dark mode is forced. */
@Composable
private fun Eclipse(covered: Float, strength: Float, modifier: Modifier) {
    val moon = if (isSystemInDarkTheme()) Color(0xFF07080A) else Color(0xFF1C1B19)
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    Canvas(modifier) {
        val r = size.height * .3f
        val sun = center
        val moonAt = Offset(sun.x + (1 - covered) * r * 2.9f, sun.y)
        drawCircle(
            Brush.radialGradient(
                0f to Corona.copy(alpha = strength * (.25f + .45f * covered)), 1f to Color.Transparent,
                center = sun, radius = size.height * .62f,
            ),
            size.height * .62f, sun,
        )
        drawCircle(Corona.copy(alpha = strength), r, sun)
        if (covered < 1f) drawCircle(track.copy(alpha = 1 - covered), r * .94f, moonAt)
        drawCircle(moon.copy(alpha = covered), r * .94f, moonAt)
    }
}

@Composable
private fun Notices(state: UiState, actions: Actions) {
    Column(Modifier.padding(vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
        when (state.link) {
            LinkState.NotInstalled -> Notice(R.string.setup_install_title, R.string.setup_install_body, R.string.setup_install_action) { actions.fixShizuku(state.link) }
            LinkState.NotRunning -> Notice(R.string.setup_start_title, R.string.setup_start_body, R.string.setup_start_action) { actions.fixShizuku(state.link) }
            LinkState.NoPermission -> Notice(R.string.setup_allow_title, R.string.setup_allow_body, R.string.setup_allow_action) { actions.fixShizuku(state.link) }
            LinkState.Connecting -> Hint(stringResource(R.string.setup_connecting), busy = true)
            is LinkState.Ready -> if (state.master && state.backend != Backend.INVERT_ONLY && !isSystemInDarkTheme()) {
                Notice(R.string.night_title, R.string.night_body, R.string.night_action, actions.setNight)
            }
        }
        state.error?.let { error ->
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(20.dp), onClick = actions.clearError) {
                Text(stringResource(R.string.error, error), Modifier.fillMaxWidth().padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Notice(title: Int, body: Int, action: Int, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(body), Modifier.padding(top = 4.dp, bottom = 12.dp), style = MaterialTheme.typography.bodyMedium)
            Button(onClick) { Text(stringResource(action)) }
        }
    }
}

@Composable
private fun Search(query: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        query, onChange, Modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.search)) },
        trailingIcon = if (query.isEmpty()) null else {
            { TextButton({ onChange("") }) { Text(stringResource(R.string.clear)) } }
        },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
    )
}

@Composable
private fun Hint(text: String, busy: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AppRow(app: AppEntry, state: UiState, onClick: () -> Unit) {
    val mode = state.mode(app.pkg)
    val auto = mode == Mode.AUTO && state.support(app) == DarkSupport.NONE && state.backend != Backend.INVERT_ONLY
    val refused = auto && app.refuses && state.backend == Backend.LEGACY && !REDRAWS
    val active = state.loaded && state.master && (mode == Mode.ALWAYS || mode == Mode.INVERT || auto && !refused)
    val status = when {
        mode == Mode.NEVER -> R.string.status_never
        mode == Mode.ALWAYS -> R.string.status_always
        mode == Mode.INVERT -> if (REDRAWS) R.string.status_layer else R.string.status_inverted
        active && app.pkg in state.layered -> R.string.status_layer
        active -> R.string.status_darkened
        refused -> R.string.status_refuses
        state.backend == Backend.INVERT_ONLY -> R.string.status_never
        state.support(app) == DarkSupport.NONE -> R.string.status_none
        state.support(app) == DarkSupport.OWN -> R.string.status_own
        else -> R.string.status_unknown
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = state.loaded, role = Role.Button, onClick = onClick)
            .heightIn(min = 68.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        AppIcon(app.pkg)
        Column(Modifier.weight(1f)) {
            Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(status),
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private val icons = LruCache<String, ImageBitmap>(200)

private fun loadIcon(context: Context, pkg: String): ImageBitmap? = icons[pkg] ?: runCatching {
    context.packageManager.getApplicationIcon(pkg).toBitmap(128, 128).asImageBitmap().also { icons.put(pkg, it) }
}.getOrNull()

@Composable
private fun AppIcon(pkg: String) {
    val context = LocalContext.current
    var icon by remember(pkg) { mutableStateOf(icons[pkg]) }
    LaunchedEffect(pkg) { icon = withContext(Dispatchers.IO) { loadIcon(context, pkg) } }
    val shape = RoundedCornerShape(12.dp)
    icon?.let { Image(it, null, Modifier.size(44.dp).clip(shape)) }
        ?: Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, shape))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSheet(app: AppEntry, state: UiState, actions: Actions, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                AppIcon(app.pkg)
                Column {
                    Text(app.label, style = MaterialTheme.typography.titleLarge)
                    Text(app.pkg, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            Column(Modifier.selectableGroup()) {
                Mode.availableOn(state.backend).forEach { mode ->
                    val (title, body) = mode.texts(state.backend)
                    ModeOption(state.mode(app.pkg) == mode, title, body) { actions.setMode(app.pkg, mode) }
                }
            }
            if (state.backend == Backend.LEGACY) Hint(stringResource(if (app.pkg in state.layered) R.string.layer_note else if (app.refuses && !REDRAWS) R.string.refuses_note else R.string.legacy_note))
            Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
                Button({ actions.restart(app.pkg); onDismiss() }, Modifier.weight(1f)) { Text(stringResource(R.string.restart)) }
                OutlinedButton({ actions.open(app.pkg); onDismiss() }, Modifier.weight(1f)) { Text(stringResource(R.string.open)) }
            }
        }
    }
}

private fun Mode.texts(backend: Int) = when (this) {
    Mode.AUTO -> if (backend == Backend.INVERT_ONLY) R.string.mode_own to R.string.mode_never_body else R.string.mode_auto to R.string.mode_auto_body
    Mode.ALWAYS -> R.string.mode_always to R.string.mode_always_body
    Mode.NEVER -> R.string.mode_never to R.string.mode_never_body
    Mode.INVERT -> if (REDRAWS) R.string.mode_layer to R.string.mode_layer_body else R.string.mode_invert to R.string.mode_invert_body
}

@Composable
private fun ModeOption(selected: Boolean, title: Int, body: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 12.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        RadioButton(selected, null)
        Column {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(body), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

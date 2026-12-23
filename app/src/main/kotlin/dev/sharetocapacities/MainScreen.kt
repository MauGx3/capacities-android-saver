package dev.sharetocapacities

import android.content.ActivityNotFoundException
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import dev.sharetocapacities.core.Capacities
import dev.sharetocapacities.core.CapacitiesError
import dev.sharetocapacities.core.Reader
import dev.sharetocapacities.core.SaveRecord
import dev.sharetocapacities.core.Status
import dev.sharetocapacities.core.Urls
import dev.sharetocapacities.core.forDisplay
import dev.sharetocapacities.core.isValidKey
import kotlinx.coroutines.launch

@Composable
fun MainScreen(app: App) {
    var theme by remember { mutableStateOf(app.settings.theme) }
    AppTheme(theme) {
        val records by app.store.records.collectAsState()
        var hasFirecrawlKey by remember { mutableStateOf(app.settings.hasFirecrawlKey) }
        Scaffold { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxWidth().padding(padding).imePadding(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { CapacitiesSettings(app) }
                item { FirecrawlSettings(app.settings, hasFirecrawlKey) { hasFirecrawlKey = it } }
                item {
                    ThemeSettings(theme) {
                        theme = it
                        app.settings.theme = it
                    }
                }
                item {
                    HorizontalDivider()
                    Text("Recent saves", style = MaterialTheme.typography.titleMedium)
                    if (records.isEmpty()) Text("Share a link to this app to save it.")
                }
                items(records.forDisplay(), key = { it.id }) { SaveRow(it, hasFirecrawlKey) }
            }
        }
    }
}

@Composable
private fun AppTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    // Keep the system bar icons readable when the app's theme differs from the system's.
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(dark) {
        val transparent = android.graphics.Color.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
        activity?.enableEdgeToEdge(style, style)
        onDispose {}
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
private fun KeyField(label: String, saved: Boolean, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(if (saved) "$label (saved, paste to replace)" else label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CapacitiesSettings(app: App) {
    val settings = app.settings
    var input by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(settings.hasCapacitiesToken) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Capacities", style = MaterialTheme.typography.titleMedium)
        KeyField("API token", saved, input) { input = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = input.isNotBlank(),
                onClick = {
                    val token = input.trim()
                    if (isValidKey(token)) {
                        settings.capacitiesToken = token
                        saved = true
                        input = ""
                        message = "Saved"
                        app.store.requeueTokenFailures().forEach { id ->
                            Notifications.cancel(app, id)
                            SaveWorker.enqueue(app, id, replace = true)
                        }
                    } else {
                        message = "That does not look like a token."
                    }
                },
            ) { Text("Save") }
            TextButton(
                enabled = saved,
                onClick = {
                    message = "Testing"
                    scope.launch {
                        val token = settings.capacitiesToken
                        message = if (token == null) {
                            "Enter the token again."
                        } else {
                            try {
                                val space = Capacities(token).space()
                                settings.spaceId = space.id
                                "Connected to ${space.title}"
                            } catch (e: CapacitiesError) {
                                e.message
                            }
                        }
                    }
                },
            ) { Text("Test") }
        }
        message?.let { Text(it) }
    }
}

@Composable
private fun FirecrawlSettings(settings: Settings, saved: Boolean, onSavedChange: (Boolean) -> Unit) {
    var input by remember { mutableStateOf("") }
    var fallback by remember { mutableStateOf(settings.firecrawlFallback) }
    var message by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Firecrawl (optional)", style = MaterialTheme.typography.titleMedium)
        Text("For pages the phone cannot read. Their addresses are sent to Firecrawl.")
        KeyField("API key", saved, input) { input = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = input.isNotBlank(),
                onClick = {
                    val key = input.trim()
                    if (isValidKey(key)) {
                        settings.firecrawlKey = key
                        onSavedChange(true)
                        input = ""
                        message = "Saved"
                    } else {
                        message = "That does not look like a key."
                    }
                },
            ) { Text("Save") }
            TextButton(
                enabled = saved,
                onClick = {
                    settings.firecrawlKey = null
                    onSavedChange(false)
                    message = "Removed"
                },
            ) { Text("Remove") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Use Firecrawl when the phone cannot read a page", Modifier.weight(1f))
            Switch(
                checked = saved && fallback,
                enabled = saved,
                onCheckedChange = {
                    fallback = it
                    settings.firecrawlFallback = it
                },
            )
        }
        message?.let { Text(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeSettings(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Theme", style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ThemeMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = mode == selected,
                    onClick = { onSelect(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                ) { Text(mode.name.lowercase().replaceFirstChar(Char::uppercase)) }
            }
        }
    }
}

@Composable
private fun isWaiting(id: String): Boolean {
    val context = LocalContext.current
    val work = remember(id) { SaveWorker.state(context, id) }.collectAsState(emptyList())
    return work.value.any { it.state == WorkInfo.State.ENQUEUED }
}

@Composable
private fun SaveRow(record: SaveRecord, hasFirecrawlKey: Boolean) {
    val context = LocalContext.current
    val open = Notifications.openIntent(record).takeIf { record.status == Status.SAVED }
    val status = when (record.status) {
        Status.PENDING -> if (record.appending) "Waiting for Firecrawl text" else "Waiting to save"
        Status.FAILED -> "Failed: ${record.error}"
        Status.DUPLICATE -> "Already saved"
        Status.SAVED -> when (record.reader) {
            Reader.PHONE -> "Saved, read on phone"
            Reader.FIRECRAWL -> "Saved, read by Firecrawl"
            Reader.NONE -> "Saved, link only"
            null -> "Saved"
        } + record.error?.let { ". $it" }.orEmpty()
    }
    // "Try now" cuts a wait short. Restarting a save that is running could interrupt a write.
    val waiting = record.status == Status.PENDING && isWaiting(record.id)
    val action = when {
        record.status == Status.DUPLICATE -> SaveAction.SAVE_AGAIN
        record.status == Status.FAILED || waiting -> SaveAction.RETRY
        record.linkOnly && hasFirecrawlKey && Urls.isPublic(record.url) -> SaveAction.FIRECRAWL
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().clickable(enabled = open != null) {
            try {
                context.startActivity(open!!)
            } catch (e: ActivityNotFoundException) {
                // No browser and no Capacities app.
            }
        },
    ) {
        Text(record.title ?: record.url, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(status, style = MaterialTheme.typography.bodySmall)
        if (action != null) {
            // A waiting save is only restarted, which skips the rest of its backoff.
            val label = if (record.status == Status.PENDING) "Try now" else action.label
            TextButton(onClick = {
                if (record.status == Status.PENDING) {
                    SaveWorker.enqueue(context, record.id, replace = true)
                } else {
                    action.run(context, record.id)
                }
            }) { Text(label) }
        }
    }
}

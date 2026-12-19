package com.praveen.ridernotes.appearance

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import com.praveen.ridernotes.common.LocalButtonClickEffect
import com.praveen.ridernotes.common.ClickEffectOutlinedButton as OutlinedButton
import com.praveen.ridernotes.common.ClickEffectTextButton as TextButton
import com.praveen.ridernotes.common.ClickEffectDropdownMenuItem as DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LocalArtworkRevision = compositionLocalOf { mutableLongStateOf(0L) }
private val LocalThemeArtworkActive = staticCompositionLocalOf { false }
internal val LocalStartupArtworkReady = staticCompositionLocalOf<State<Boolean>> { mutableStateOf(true) }

@Composable
fun MobileAppearance(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context.applicationContext) { ReadingPreferences(context) }
    val tapOutput = remember(context.applicationContext) { TapFeedbackOutput(context.applicationContext) }
    DisposableEffect(tapOutput) {
        tapOutput.preload()
        onDispose { tapOutput.close() }
    }
    val settings = preferences.settings
    val theme = MobileThemeCatalog.find(settings.themeId)
    val revision = remember { mutableLongStateOf(0L) }
    val artworkReady = remember(theme.id, revision.longValue) { mutableStateOf(!theme.hasArtwork) }
    val darkBackground = if (theme.id == "amoled") Color.Black else Color(0xFF0D1522)
    val colors = if (theme.light) lightColorScheme(
        primary = Color(0xFF28536B), onPrimary = Color.White,
        secondary = Color(0xFF486979), background = Color(theme.base),
        onBackground = Color(0xFF182A36), surface = Color.White,
        onSurface = Color(0xFF182A36), surfaceVariant = Color(0xFFEAF0F3),
        onSurfaceVariant = Color(0xFF334F5F), outline = Color(0xFF647F90),
        // Modal surfaces are always opaque, independent of the artwork slider.
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7F9FC),
        surfaceContainer = Color(0xFFF0F4F7), surfaceContainerHigh = Color(0xFFEAF0F3),
        surfaceContainerHighest = Color(0xFFE1E9EF),
        scrim = Color.Black
    ) else darkColorScheme(
        primary = Color(0xFFB8DBFF), onPrimary = Color(0xFF112B45),
        primaryContainer = Color(0xFF243E58), onPrimaryContainer = Color(0xFFE8F4FF),
        secondary = Color(0xFFB0E4D9), onSecondary = Color(0xFF103A34),
        background = darkBackground, onBackground = Color(0xFFF2F6FC),
        surface = if (theme.id == "amoled") Color(0xFF101010) else Color(0xFF192435),
        onSurface = Color(0xFFF2F6FC), surfaceVariant = Color(0xFF27354A),
        onSurfaceVariant = Color(0xFFDAE4F0), outline = Color(0xFF91A9C0),
        outlineVariant = Color(0xFF667C92), error = Color(0xFFFFB4AB),
        errorContainer = Color(0xFF5C2227), onErrorContainer = Color(0xFFFFDAD6),
        // Dialogs, dropdown menus and sheets use these solid Material surfaces.
        surfaceContainerLowest = Color(0xFF101722), surfaceContainerLow = Color(0xFF192435),
        surfaceContainer = Color(0xFF202C3D), surfaceContainerHigh = Color(0xFF27354A),
        surfaceContainerHighest = Color(0xFF304158),
        scrim = Color.Black
    )
    CompositionLocalProvider(
        LocalReadingPreferences provides preferences,
        LocalTapFeedbackOutput provides tapOutput,
        LocalButtonClickEffect provides { shape -> rememberButtonStarEffect(shape) },
        LocalArtworkRevision provides revision,
        LocalStartupArtworkReady provides artworkReady,
        LocalThemeArtworkActive provides theme.hasArtwork
    ) {
        MaterialTheme(colorScheme = colors) {
            Box(Modifier.fillMaxSize().background(colors.background).clipToBounds()) {
                // Wallpaper is decorative only: no pointer handlers, focus or foreground drawing.
                if (theme.hasArtwork) ThemeArtwork(theme, settings.artworkStrength,
                    Modifier.matchParentSize().zIndex(-1f), revision.longValue,
                    onLoaded = { artworkReady.value = true })
                // Keep all UI in a separate, higher layer. Material Dialog/Popup windows
                // remain above the activity and use the fully opaque scheme surfaces.
                Box(Modifier.fillMaxSize().zIndex(1f)) {
                    CompositionLocalProvider(LocalContentColor provides colors.onBackground) {
                        content()
                    }
                }
            }
        }
    }
}

@Composable
fun readingCardColor(): Color =
    MaterialTheme.colorScheme.surface.copy(alpha = if (LocalThemeArtworkActive.current) .84f else 1f)

@Composable
fun readingBorder(): BorderStroke =
    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .8f))

@Composable
fun adaptiveStatusColor(light: Color, dark: Color): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < .4f) dark else light

/** Compact visual padding, but Material buttons retain their accessible touch target. */
@Composable
fun ReadingAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    description: String? = null,
    contentColor: Color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary
) {
    TactileTextButton(onClick = onClick, enabled = enabled,
        modifier = if (description == null) modifier else modifier.semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = contentColor,
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
        )) {
        Text(label, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun ReadingOptionsDialog(notes: Boolean, onDismiss: () -> Unit) {
    val controller = LocalReadingPreferences.current
    val prefs = controller.settings
    val mode = if (notes) prefs.notesMode else prefs.topicsMode
    val zoom = if (notes) prefs.notesZoom else prefs.topicsZoom
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (notes) "Notes display" else "Topics display") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("View mode", fontWeight = FontWeight.SemiBold)
                ReadingMode.entries.forEach { option ->
                    RadioChoice(option.label, option == mode) {
                        controller.update { if (notes) it.copy(notesMode = option) else it.copy(topicsMode = option) }
                    }
                }
                HorizontalDivider()
                Text(if (notes) "Notes text size" else "Topics text size", fontWeight = FontWeight.SemiBold)
                ReadingZoom.entries.forEach { option ->
                    RadioChoice(option.label, option == zoom) {
                        controller.update { if (notes) it.copy(notesZoom = option) else it.copy(topicsZoom = option) }
                    }
                }
                if (notes) {
                    HorizontalDivider()
                    ToggleChoice("Group by media source and title", prefs.notesGrouped) { value ->
                        controller.update { it.copy(notesGrouped = value) }
                    }
                    Text("Sort order", fontWeight = FontWeight.SemiBold)
                    NoteOrder.entries.forEach { option ->
                        RadioChoice(option.label, option == prefs.noteOrder) { controller.update { it.copy(noteOrder = option) } }
                    }
                    HorizontalDivider()
                    Text("List previews (full details are always available)", fontWeight = FontWeight.SemiBold)
                    ToggleChoice("Note / transcript preview", prefs.showPreview) { value -> controller.update { it.copy(showPreview = value) } }
                    ToggleChoice("Source label", prefs.showSource) { value -> controller.update { it.copy(showSource = value) } }
                    ToggleChoice("Recorded date", prefs.showTimestamp) { value -> controller.update { it.copy(showTimestamp = value) } }
                }
            }
        },
        confirmButton = { TactileTextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun RadioChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TactileRadioButton(selected = selected, onClick = onClick)
        TactileTextButton(onClick = onClick, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)) {
            Text(label, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
internal fun ToggleChoice(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TactileCheckbox(checked, onCheckedChange = onChange)
        Text(label, modifier = Modifier.weight(1f))
    }
}

@Composable
fun AppearanceDialog(onDismiss: () -> Unit) {
    val controller = LocalReadingPreferences.current
    val settings = controller.settings
    val selectedTheme = MobileThemeCatalog.find(settings.themeId)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision = LocalArtworkRevision.current
    var category by remember { mutableStateOf(selectedTheme.category) }
    var chooseCategory by remember { mutableStateOf(false) }
    var showArtworkCredits by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !importing) scope.launch {
            importing = true
            message = null
            val result = withContext(Dispatchers.IO) {
                runCatching { PersonalArtwork.import(context.applicationContext, uri) }
            }
            importing = false
            result.onSuccess {
                revision.longValue++
                controller.update { it.copy(themeId = "custom") }
                category = MobileThemeCatalog.find("custom").category
                message = "Artwork saved privately on this device."
            }.onFailure { message = it.message ?: "Artwork could not be opened." }
        }
    }
    val packPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null && !importing) scope.launch {
            importing = true
            message = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = requireNotNull(context.contentResolver.openInputStream(uri)) { "Could not open the artwork ZIP." }
                    stream.use { StoryArtPack.install(storyArtRoot(context),it) }
                }
            }
            importing = false
            result.onSuccess { count ->
                revision.longValue++
                message = "$count AI illustrations activated on this device. Your notes are unchanged."
            }.onFailure { message = it.message ?: "Artwork pack could not be installed." }
        }
    }
    val installedArt = remember(revision.longValue) { StoryArtPack.installedCount(storyArtRoot(context)) }
    if (showArtworkCredits) {
        val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { showArtworkCredits = false },
            title = { Text("Artwork and portrait credits") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 430.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text("Historical photos, paintings and sculptures are likeness references only. The default portraits are painterly adaptations; the optional AI artwork pack contains generated illustrations, not authenticated historical likenesses. Source credits and rights are retained for the reference material. Divine and temple art is illustrative.")
                    }
                    item {
                        Text("The additional Android wallpapers are AI-generated illustrations. Historical, devotional, and scientific scenes are artistic interpretations.")
                    }
                    items(PortraitCatalog.sources, key = { it.themeId }) { credit ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(MobileThemeCatalog.find(credit.themeId).name, fontWeight = FontWeight.Bold)
                            Text(credit.kind, style = MaterialTheme.typography.labelSmall)
                            Text(credit.creator, style = MaterialTheme.typography.bodySmall)
                            Text(credit.license, style = MaterialTheme.typography.bodySmall)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                ReadingAction("Original source", onClick = { runCatching { uriHandler.openUri(credit.sourceUrl) } })
                                ReadingAction("License / rights", onClick = { runCatching { uriHandler.openUri(credit.licenseUrl) } })
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showArtworkCredits = false }) { Text("Close") } }
        )
    } else AlertDialog(
        onDismissRequest = { if (!importing) onDismiss() },
        title = { Text("Appearance") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max=550.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box {
                    OutlinedButton(onClick = { chooseCategory = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(category + " ▾")
                    }
                    DropdownMenu(expanded = chooseCategory, onDismissRequest = { chooseCategory = false }) {
                        MobileThemeCatalog.categories.forEach { name ->
                            DropdownMenuItem(text = { Text(name) }, onClick = { category = name; chooseCategory = false })
                        }
                    }
                }
                Text("Selected: ${selectedTheme.name}", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 238.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(MobileThemeCatalog.themes.filter { it.category == category }, key = { it.id }) { theme ->
                        val clickEffect = LocalButtonClickEffect.current(CardDefaults.shape)
                        Card(onClick = {
                            clickEffect.emit()
                            if (theme.motif == ArtMotif.CUSTOM && !PersonalArtwork.file(context).isFile) {
                                picker.launch(arrayOf("image/*"))
                            } else controller.update { it.copy(themeId = theme.id) }
                        }, border = BorderStroke(
                            if (theme.id == settings.themeId) 2.dp else 1.dp,
                            if (theme.id == settings.themeId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        ), modifier = Modifier.fillMaxWidth().then(clickEffect.modifier)) {
                            Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                ThemeArtwork(theme, 1f, Modifier.size(width = 72.dp, height = 88.dp), revision.longValue, preview = true)
                                Column(Modifier.weight(1f)) {
                                    Text(theme.name, fontWeight = FontWeight.SemiBold)
                                    if (theme.detail.isNotBlank()) Text(theme.detail, style = MaterialTheme.typography.bodySmall)
                                    ThemeStories.chapter(theme.id)?.let { story ->
                                        Text(story.heading,style=MaterialTheme.typography.labelSmall)
                                    }
                                    if (theme.id in CharacterScenes.ids || theme.id in StoryArtPack.allowedIds) {
                                        val native=remember(theme.id) {
                                            CharacterScenes.asset(theme.id)?.let { path ->
                                                runCatching {context.assets.open(path).close()}.isSuccess
                                            }==true
                                        }
                                        val imported=remember(theme.id,revision.longValue) {
                                            StoryArtPack.asset(storyArtRoot(context),theme.id)!=null
                                        }
                                        val available=remember(theme.id) {
                                            StoryArtPack.bundledAsset(theme.id)?.let { path ->
                                                runCatching {context.assets.open(path).close()}.isSuccess
                                            }==true
                                        }
                                        Text(when {
                                            native -> "Built-in AI character scene"
                                            imported -> "Generated AI illustration"
                                            available -> "Illustrated study"
                                            else -> "Original symbolic artwork"
                                        },style=MaterialTheme.typography.labelSmall,
                                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (theme.id == "bhaskara" || theme.id == "madhava") {
                                        Text("Imagined scholar illustration · not a verified likeness",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (theme.id == settings.themeId) Text("Selected", color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                Text("Artwork visibility", fontWeight = FontWeight.SemiBold)
                Slider(value = settings.artworkStrength, enabled = selectedTheme.hasArtwork,
                    onValueChange = { value -> controller.update { it.copy(artworkStrength = value) } })
                Text("Background is always dimmed for contrast. Notes and controls use protective surfaces.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = !importing, onClick = { picker.launch(arrayOf("image/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (importing) "Importing…" else "Use my painting / image")
                }
                OutlinedButton(enabled = !importing, onClick = {
                    packPicker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if(installedArt>0) "Replace AI artwork pack ($installedArt images)" else "Import AI artwork pack (ZIP)")
                }
                ReadingAction("Artwork credits", onClick = { showArtworkCredits = true }, enabled = !importing)
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(enabled = !importing, onClick = onDismiss) { Text("Done") } }
    )
}

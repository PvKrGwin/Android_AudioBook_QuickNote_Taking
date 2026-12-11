package com.praveen.ridernotes.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import com.praveen.ridernotes.desktop.DesktopCheckbox as Checkbox
import com.praveen.ridernotes.desktop.DesktopOutlinedButton as OutlinedButton
import com.praveen.ridernotes.desktop.DesktopRadioButton as RadioButton
import com.praveen.ridernotes.desktop.DesktopTextButton as TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.praveen.ridernotes.appearance.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.math.max
import kotlin.math.min

internal enum class PcReadingMode(val label: String, val padding: Int, val gap: Int) {
    COMPACT("Compact list", 5, 3), COMFORT("Comfort list", 9, 5), DETAILED("Detailed cards", 12, 8)
}
internal enum class PcZoom(val label: String, val factor: Float) {
    SMALL("Small", .88f), MEDIUM("Medium", 1f), LARGE("Large", 1.18f), EXTRA_LARGE("Extra large", 1.38f)
}
internal enum class PcNoteOrder(val label: String) {
    NEWEST("Newest first"), OLDEST("Oldest first"), TITLE("Title A–Z")
}

internal data class PcReadingSettings(
    val themeId: String = "soft-dark", val artworkStrength: Float = .60f,
    val notesMode: PcReadingMode = PcReadingMode.COMFORT, val topicsMode: PcReadingMode = PcReadingMode.COMFORT,
    val notesZoom: PcZoom = PcZoom.MEDIUM, val topicsZoom: PcZoom = PcZoom.MEDIUM,
    val grouped: Boolean = false, val noteOrder: PcNoteOrder = PcNoteOrder.NEWEST,
    val preview: Boolean = true, val source: Boolean = true, val timestamp: Boolean = true,
    val notesSidebar: Float = 250f, val topicsSidebar: Float = 250f, val topicsFolders: Boolean = true,
    val motionFeedback: Boolean = true
) {
    fun sanitized() = copy(themeId = ThemeCatalog.find(themeId).id,
        artworkStrength = artworkStrength.takeIf { it.isFinite() }?.coerceIn(0f,1f) ?: .60f,
        notesSidebar = notesSidebar.takeIf { it.isFinite() }?.coerceIn(165f,520f) ?: 250f,
        topicsSidebar = topicsSidebar.takeIf { it.isFinite() }?.coerceIn(165f,520f) ?: 250f)
}
internal class PcReadingPreferences {
    private val prefs = Preferences.userRoot().node("com/praveen/ridernotes/desktop/appearance-m17")
    private inline fun <reified T: Enum<T>> value(key:String, fallback:T):T =
        runCatching { enumValueOf<T>(prefs.get(key,fallback.name)) }.getOrDefault(fallback)
    var settings by mutableStateOf(PcReadingSettings(
        themeId=prefs.get("theme","soft-dark"), artworkStrength=prefs.getFloat("artwork",.60f),
        notesMode=value("notesMode",PcReadingMode.COMFORT), topicsMode=value("topicsMode",PcReadingMode.COMFORT),
        notesZoom=value("notesZoom",PcZoom.MEDIUM), topicsZoom=value("topicsZoom",PcZoom.MEDIUM),
        grouped=prefs.getBoolean("grouped",false), noteOrder=value("order",PcNoteOrder.NEWEST),
        preview=prefs.getBoolean("preview",true), source=prefs.getBoolean("source",true), timestamp=prefs.getBoolean("timestamp",true),
        notesSidebar=prefs.getFloat("notesSidebar",250f), topicsSidebar=prefs.getFloat("topicsSidebar",250f),
        topicsFolders=prefs.getBoolean("topicsFolders",true),
        motionFeedback=prefs.getBoolean("motionFeedback",true)
    ).sanitized())
        private set
    fun update(transform:(PcReadingSettings)->PcReadingSettings) {
        val n=transform(settings).sanitized()
        settings=n
        prefs.put("theme",n.themeId); prefs.putFloat("artwork",n.artworkStrength)
        prefs.put("notesMode",n.notesMode.name);prefs.put("topicsMode",n.topicsMode.name)
        prefs.put("notesZoom",n.notesZoom.name);prefs.put("topicsZoom",n.topicsZoom.name)
        prefs.putBoolean("grouped",n.grouped);prefs.put("order",n.noteOrder.name)
        prefs.putBoolean("preview",n.preview);prefs.putBoolean("source",n.source);prefs.putBoolean("timestamp",n.timestamp)
        prefs.putFloat("notesSidebar",n.notesSidebar);prefs.putFloat("topicsSidebar",n.topicsSidebar)
        prefs.putBoolean("topicsFolders",n.topicsFolders)
        prefs.putBoolean("motionFeedback",n.motionFeedback)
    }
    fun expansion(key:String, fallback:Set<String> = emptySet()):Set<String> =
        prefs.get("expand:$key",null)?.split("\u001F")?.filter { it.isNotEmpty() }?.toSet() ?: fallback
    fun saveExpansion(key:String, ids:Set<String>) {
        val encoded=ids.joinToString("\u001F")
        if(encoded.length <= Preferences.MAX_VALUE_LENGTH) prefs.put("expand:$key",encoded)
    }
}
internal val LocalPcReading = staticCompositionLocalOf<PcReadingPreferences> { error("PC appearance required") }
private val LocalPcArtworkActive = staticCompositionLocalOf { false }
private val LocalPcArtworkRevision = compositionLocalOf { mutableLongStateOf(0L) }
private fun personalFile() = File(System.getProperty("user.home"),"RiderNotesPC/appearance/personal.png")

private fun chooseArtwork(): File? {
    val chooser=JFileChooser().apply {
        dialogTitle="Choose personal theme artwork"
        fileFilter=FileNameExtensionFilter("Image files","png","jpg","jpeg","bmp","gif")
    }
    return if(chooser.showOpenDialog(null)==JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}
private fun importArtwork(source:File) {
    require(source.isFile && source.length() in 1..(40L*1024L*1024L)) { "Choose an image smaller than 40 MB." }
    val image = ImageIO.createImageInputStream(source).use { stream ->
        requireNotNull(stream)
        val readers=ImageIO.getImageReaders(stream)
        require(readers.hasNext()) { "Unsupported image." }
        val reader=readers.next()
        try {
            reader.input=stream
            val w=reader.getWidth(0); val h=reader.getHeight(0)
            require(w>0 && h>0 && w.toLong()*h <= 80_000_000L) { "Image dimensions are too large." }
            val step=max(1,(max(w,h)+1799)/1800)
            val param=reader.defaultReadParam
            param.setSourceSubsampling(step,step,0,0)
            reader.read(0,param)
        } finally {reader.dispose()}
    }
    val target=personalFile()
    target.parentFile.mkdirs()
    val tmp=File.createTempFile("personal-",".png",target.parentFile)
    try {
        require(ImageIO.write(image,"png",tmp))
        try { Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE) }
        catch (_:java.nio.file.AtomicMoveNotSupportedException) { Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING) }
    } finally {tmp.delete()}
}
private fun storyArtRoot() = File(System.getProperty("user.home"),"RiderNotesPC/appearance/story-art")
private fun portraitAvailable(id:String): Boolean = StoryArtPack.bundledAsset(id)?.let {
    object {}.javaClass.getResource("/"+it) != null
} ?: false
private fun chooseStoryPack():File? {
    val chooser=JFileChooser().apply {
        dialogTitle="Import M17 AI artwork pack"
        fileFilter=FileNameExtensionFilter("RiderNotes artwork ZIP","zip")
    }
    return if(chooser.showOpenDialog(null)==JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

@Composable
internal fun DesktopAppearance(content:@Composable ()->Unit) {
    val prefs=remember { PcReadingPreferences() }
    val settings=prefs.settings
    val theme=ThemeCatalog.find(settings.themeId)
    val revision=remember { mutableLongStateOf(0L) }
    val colors=if(theme.light) lightColorScheme(
        primary=Color(0xFF28536B),onPrimary=Color.White,background=Color(0xFFF6F8FA),onBackground=Color(0xFF182A36),
        surface=Color.White,onSurface=Color(0xFF182A36),surfaceVariant=Color(0xFFEAF0F3),onSurfaceVariant=Color(0xFF334F5F),
        outline=Color(0xFF647F90),surfaceContainer=Color(0xFFF0F4F7),surfaceContainerHigh=Color(0xFFEAF0F3),
        surfaceContainerHighest=Color(0xFFE1E9EF),scrim=Color.Black
    ) else darkColorScheme(
        primary=Color(0xFFB8DBFF),onPrimary=Color(0xFF112B45),primaryContainer=Color(0xFF243E58),onPrimaryContainer=Color(0xFFE8F4FF),
        secondary=Color(0xFFB0E4D9),onSecondary=Color(0xFF103A34),
        background=if(theme.id=="amoled")Color.Black else Color(0xFF0D1522),onBackground=Color(0xFFF2F6FC),
        surface=if(theme.id=="amoled")Color(0xFF101010)else Color(0xFF192435),onSurface=Color(0xFFF2F6FC),
        surfaceVariant=Color(0xFF27354A),onSurfaceVariant=Color(0xFFDAE4F0),outline=Color(0xFF91A9C0),
        outlineVariant=Color(0xFF667C92),error=Color(0xFFFFB4AB),errorContainer=Color(0xFF5C2227),onErrorContainer=Color(0xFFFFDAD6),
        surfaceContainer=Color(0xFF202C3D),surfaceContainerHigh=Color(0xFF27354A),surfaceContainerHighest=Color(0xFF304158),scrim=Color.Black
    )
    CompositionLocalProvider(LocalPcReading provides prefs,LocalPcArtworkActive provides theme.hasArtwork,
        LocalPcArtworkRevision provides revision, LocalDesktopMotionFeedback provides settings.motionFeedback) {
        MaterialTheme(colorScheme=colors) {
            Box(Modifier.fillMaxSize().background(colors.background).clipToBounds()) {
                if(theme.hasArtwork) PcArtwork(theme,settings.artworkStrength,Modifier.matchParentSize().zIndex(-1f),revision.longValue)
                Box(Modifier.fillMaxSize().zIndex(1f)) {
                    CompositionLocalProvider(LocalContentColor provides colors.onBackground) {content()}
                }
            }
        }
    }
}

@Composable
private fun PcArtwork(theme:ArtTheme,strength:Float,modifier:Modifier,revision:Long,preview:Boolean=false) {
    if (theme.category == ThemeCatalog.SPACE || theme.motif == ArtMotif.INDIAN_ARCHITECTURE) {
        DesktopEnvironmentArtwork(theme, strength, modifier, preview)
        return
    }
    val measurer=rememberTextMeasurer()
    val loaded=key(theme.id,revision) {
        produceState<Pair<ImageBitmap?,Boolean>?>(null,theme.id,revision) {
            value=withContext(Dispatchers.IO) {
                val full=CharacterScenes.asset(theme.id)?.let { path ->
                    runCatching { CharacterScenes::class.java.getResourceAsStream("/"+path)?.use { ImageIO.read(it) }?.toComposeImageBitmap() }.getOrNull()
                }
                if(full!=null) full to true else runCatching {
                    val image:BufferedImage?=if(theme.motif==ArtMotif.CUSTOM) personalFile().takeIf { it.isFile }?.let { ImageIO.read(it) }
                    else {
                        val imported=StoryArtPack.asset(storyArtRoot(),theme.id)
                        if(imported!=null) ImageIO.read(imported)
                        else StoryArtPack.bundledAsset(theme.id)?.let { path ->
                            object {}.javaClass.getResourceAsStream("/"+path)?.use { ImageIO.read(it) }
                        }
                    }
                    image?.toComposeImageBitmap() to false
                }.getOrNull()
            }
        }.value
    }
    val bitmap=loaded?.first
    val fullScene=loaded?.second==true
    BoxWithConstraints(modifier.background(Color(theme.base))) {
        if(theme.hasArtwork) {
            val wide=maxWidth.value>maxHeight.value*1.12f
            val scene=theme.id in StoryArtPack.divineIds && bitmap!=null
            if(fullScene && bitmap!=null) {
                Image(bitmap,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop,alignment=Alignment.BottomEnd)
            } else if(theme.motif==ArtMotif.CUSTOM && bitmap!=null) {
                Image(bitmap,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
            } else {
                Canvas(Modifier.fillMaxSize()) {
                    paintTheme(if(scene)theme.copy(motif=ArtMotif.MANDALA)else theme)
                    drawStoryChapter(theme,measurer)
                    if(theme.id=="bhaskara"||theme.id=="madhava") drawAncientScholar(theme)
                }
                if(bitmap!=null) {
                    if(scene) {
                        Image(bitmap,null,Modifier.align(Alignment.BottomCenter).fillMaxWidth(.98f)
                            .fillMaxHeight(if(wide).79f else .70f),
                            contentScale=ContentScale.Fit,alignment=Alignment.BottomCenter,
                            alpha=if(preview)1f else ThemeStories.DIVINE_OPACITY)
                    } else {
                        val tesla=theme.id=="tesla"
                        Image(bitmap,null,Modifier.align(Alignment.BottomEnd)
                            .fillMaxWidth(if(tesla && !wide).64f else ThemeStories.portraitWidth(wide))
                            .fillMaxHeight(if(tesla && !wide).49f else ThemeStories.portraitHeight(wide)),
                            contentScale=ContentScale.Fit,alignment=Alignment.BottomEnd,
                            alpha=if(preview).94f else ThemeStories.PORTRAIT_OPACITY)
                    }
                }
            }
            if (!preview) PcArtworkScrim(strength, fullScene)
        }
    }
}

@Composable
internal fun PcArtworkScrim(strength: Float, fullScene: Boolean) {
    val alpha = if (fullScene) CharacterScenes.scrimAlpha(strength) else ThemeCatalog.scrimAlpha(strength)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = alpha)))
    if (fullScene) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        0f to Color.Black.copy(alpha = .46f),
        .38f to Color.Black.copy(alpha = .18f),
        .68f to Color.Transparent, 1f to Color.Transparent
    )))
}

@Composable internal fun pcCardColor():Color =
    MaterialTheme.colorScheme.surface.copy(alpha=if(LocalPcArtworkActive.current).84f else 1f)
@Composable internal fun pcStatusColor(light:Color,dark:Color):Color =
    if(MaterialTheme.colorScheme.surface.luminance()<.4f)dark else light
@Composable internal fun pcReadingBorder(mode:PcReadingMode):BorderStroke? =
    if(mode==PcReadingMode.COMPACT)null else BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=.65f))
@Composable internal fun PcAction(label:String,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true) {
    TextButton(onClick=onClick,modifier=modifier,enabled=enabled,contentPadding=PaddingValues(horizontal=7.dp,vertical=2.dp)) {
        Text(label,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}

@Composable internal fun PcReadingDialog(notes:Boolean,onDismiss:()->Unit) {
    val prefs=LocalPcReading.current
    val n=prefs.settings
    AlertDialog(onDismissRequest=onDismiss,title={Text(if(notes)"Notes display"else "Topics display")},
        text={
            DesktopScrollColumn(
                label = if (notes) "Notes display options scrollbar" else "Topics display options scrollbar",
                modifier = Modifier.fillMaxWidth().heightIn(max = 450.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text("View mode",fontWeight=FontWeight.Bold)
                PcReadingMode.entries.forEach { option ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        RadioButton(option==(if(notes)n.notesMode else n.topicsMode),onClick={
                            prefs.update { if(notes)it.copy(notesMode=option) else it.copy(topicsMode=option) }
                        });Text(option.label)
                    }
                }
                Text(if (notes) "Notes text size" else "Topics text size", fontWeight = FontWeight.Bold)
                PcZoom.entries.forEach { option ->
                    val selected = option == (if (notes) n.notesZoom else n.topicsZoom)
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = selected, role = Role.RadioButton,
                            onClick = {
                                prefs.update { if (notes) it.copy(notesZoom = option) else it.copy(topicsZoom = option) }
                            }
                        ).heightIn(min = 48.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(option.label)
                    }
                }
                if(notes) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(n.grouped,{v->prefs.update { it.copy(grouped=v) }});Text("Group notes by source/title")
                    }
                    PcNoteOrder.entries.forEach { option ->
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            RadioButton(n.noteOrder==option,{prefs.update { it.copy(noteOrder=option) }});Text(option.label)
                        }
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {Checkbox(n.preview,{v->prefs.update { it.copy(preview=v) }});Text("Show preview")}
                    Row(verticalAlignment=Alignment.CenterVertically) {Checkbox(n.source,{v->prefs.update { it.copy(source=v) }});Text("Show source")}
                    Row(verticalAlignment=Alignment.CenterVertically) {Checkbox(n.timestamp,{v->prefs.update { it.copy(timestamp=v) }});Text("Show date")}
                } else Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(n.topicsFolders,{v->prefs.update { it.copy(topicsFolders=v) }});Text("Show folder sidebar")
                }
            }
        },confirmButton={TextButton(onClick=onDismiss){Text("Done")}})
}

@Composable internal fun PcAppearanceDialog(onDismiss:()->Unit) {
    val prefs=LocalPcReading.current
    val n=prefs.settings
    val revision=LocalPcArtworkRevision.current
    val scope=rememberCoroutineScope()
    var category by remember { mutableStateOf(ThemeCatalog.find(n.themeId).category) }
    var credits by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val installedArt=remember(revision.longValue){StoryArtPack.installedCount(storyArtRoot())}
    AlertDialog(onDismissRequest={if(!importing)onDismiss()},title={Text(if(credits)"Artwork credits"else "Appearance")},
        text={
            if (credits) {
                DesktopLazyColumn("Artwork credits scrollbar", Modifier.fillMaxWidth().heightIn(max = 450.dp)) {
                    item { Text("Reference photos are not displayed directly. Default portraits are painterly studies. Imported AI illustrations are artistic interpretations, not verified historical likenesses.",fontSize=12.sp) }
                    items(PortraitCatalog.sources,key={it.themeId}) { source ->
                        Text(ThemeCatalog.find(source.themeId).name,fontWeight=FontWeight.Bold)
                        Text(source.kind+" · "+source.creator+" · "+source.license,fontSize=12.sp)
                        Row {
                            PcAction("Original",{runCatching { Desktop.getDesktop().browse(URI(source.sourceUrl)) }})
                            PcAction("Rights",{runCatching { Desktop.getDesktop().browse(URI(source.licenseUrl)) }})
                        }
                        HorizontalDivider()
                    }
                }
            } else {
                PcThemeGallery(category, n.themeId, revision.longValue,
                    onCategory = { category = it }, onSelect = { id -> prefs.update { it.copy(themeId = id) } }) {
                    Text("Artwork visibility",fontWeight=FontWeight.Bold)
                    Slider(n.artworkStrength,{v->prefs.update { it.copy(artworkStrength=v) }},
                        enabled=ThemeCatalog.find(n.themeId).hasArtwork)
                    OutlinedButton(enabled=!importing,onClick={
                        chooseArtwork()?.let { file ->
                            importing=true
                            scope.launch {
                                val result=withContext(Dispatchers.IO){runCatching {importArtwork(file)}}
                                importing=false
                                result.onSuccess {revision.longValue++;prefs.update {it.copy(themeId="custom")};message="Artwork saved locally."}
                                    .onFailure {message=it.message?:"Could not import artwork"}
                            }
                        }
                    }){Text(if(importing)"Importing…"else "Use my painting / image")}
                    OutlinedButton(enabled=!importing,onClick={
                        chooseStoryPack()?.let { file ->
                            importing=true
                            message=null
                            scope.launch {
                                val result=withContext(Dispatchers.IO){runCatching {
                                    file.inputStream().use { StoryArtPack.install(storyArtRoot(),it) }
                                }}
                                importing=false
                                result.onSuccess { count ->
                                    revision.longValue++
                                    message="$count AI illustrations activated on this device. Notes unchanged."
                                }.onFailure {message=it.message?:"Could not import artwork pack"}
                            }
                        }
                    }){Text(if(installedArt>0)"Replace AI artwork pack ($installedArt images)"else "Import AI artwork pack (ZIP)")}
                    message?.let {Text(it,fontSize=12.sp)}
                    PcAction("Artwork credits",{credits=true})
                }
            }
        },confirmButton={TextButton(enabled=!importing,onClick={if(credits)credits=false else onDismiss()}){Text(if(credits)"Back"else "Done")}})
}

@Composable
private fun PcThemeGallery(
    category: String, selectedId: String, revision: Long,
    onCategory: (String) -> Unit, onSelect: (String) -> Unit, controls: @Composable () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
        val bodyHeight = maxHeight
        val menuHeight = minOf(300.dp, bodyHeight)
        val selected = "Selected: " + ThemeCatalog.find(selectedId).name
        val themes = ThemeCatalog.themes.filter { it.category == category }
        val cards: LazyListScope.() -> Unit = {
            items(themes, key = { it.id }) { theme->
                Card(onClick={onSelect(theme.id)},modifier=Modifier.fillMaxWidth(),
                    border=BorderStroke(if(theme.id == selectedId)2.dp else 1.dp,MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(6.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                        PcArtwork(theme,1f,Modifier.size(92.dp,80.dp),revision,true)
                        Column(Modifier.weight(1f)) {
                            Text(theme.name,fontWeight=FontWeight.Bold)
                            Text(theme.detail,fontSize=12.sp)
                            ThemeStories.chapter(theme.id)?.let { Text(it.heading,fontSize=11.sp) }
                            if(theme.id in CharacterScenes.ids || theme.id in StoryArtPack.allowedIds) {
                                val native=remember(theme.id){CharacterScenes.asset(theme.id)?.let { CharacterScenes::class.java.getResource("/"+it)!=null }==true}
                                val imported=remember(theme.id,revision){StoryArtPack.asset(storyArtRoot(),theme.id)!=null}
                                Text(when {
                                    native -> "Built-in AI character scene"
                                    imported -> "Generated AI illustration"
                                    portraitAvailable(theme.id) -> "Illustrated study"
                                    else -> "Original symbolic artwork"
                                },fontSize=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }

        key(category) {
            val selectedIndex = remember { themes.indexOfFirst { it.id == selectedId }.coerceAtLeast(0) }
            if (bodyHeight < 440.dp) {
                // Keep a single scroll target on short windows so every import and visibility control is reachable.
                DesktopLazyColumn("Theme gallery scrollbar", Modifier.fillMaxWidth(),
                    // The category picker and selected-theme label precede the cards in this layout.
                    state = rememberLazyListState(if (selectedIndex == 0) 0 else selectedIndex + 2),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    item(key = "category") { PcThemeCategory(category, menuHeight, onCategory) }
                    item(key = "selection") { Text(selected, fontSize = 12.sp) }
                    cards()
                    item(key = "artwork-options") {
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) { controls() }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    PcThemeCategory(category, menuHeight, onCategory)
                    Text(selected, fontSize = 12.sp)
                    DesktopLazyColumn("Theme gallery scrollbar",
                        Modifier.fillMaxWidth().heightIn(max = minOf(300.dp, bodyHeight * .46f)),
                        state = rememberLazyListState(selectedIndex),
                        verticalArrangement = Arrangement.spacedBy(5.dp), content = cards)
                    DesktopScrollColumn("Artwork options scrollbar", Modifier.fillMaxWidth().weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(7.dp)) { controls() }
                }
            }
        }
    }
}

@Composable
private fun PcThemeCategory(category: String, menuHeight: Dp, onCategory: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val menuWidth = maxWidth
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$category ▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // Material menus measure their intrinsic width. Give the scrollbar a finite height in that pass.
            DesktopScrollColumn("Theme categories scrollbar", Modifier.width(menuWidth)
                .height(minOf(menuHeight, 48.dp * ThemeCatalog.categories.size))) {
                ThemeCatalog.categories.forEach { option ->
                    DropdownMenuItem(text = { Text(option) }, onClick = {
                        open = false
                        onCategory(option)
                    })
                }
            }
        }
    }
}

/** Adjust contrast only when drawing; never rewrite the saved rich-text spans. */
internal fun pcReadableRichText(text: AnnotatedString, background: Color, fallback: Color): AnnotatedString {
    val builder = AnnotatedString.Builder(text.text)
    val bg = background.copy(alpha = 1f).luminance()
    fun ratio(c: Color): Float {
        val lum = c.copy(alpha = 1f).luminance()
        return (maxOf(lum,bg)+.05f)/(minOf(lum,bg)+.05f)
    }
    text.spanStyles.forEach { range ->
        val original=range.item.color
        var color=original
        if(original != Color.Unspecified) {
            color=original.copy(alpha=1f)
            for(step in 1..10) {
                if(ratio(color)>=4.5f) break
                color=lerp(original.copy(alpha=1f),fallback,step/10f)
            }
        }
        builder.addStyle(range.item.copy(color=color),range.start,range.end)
    }
    text.paragraphStyles.forEach { builder.addStyle(it.item,it.start,it.end) }
    return builder.toAnnotatedString()
}

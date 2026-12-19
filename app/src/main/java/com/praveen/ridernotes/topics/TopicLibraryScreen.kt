package com.praveen.ridernotes.topics

import com.praveen.ridernotes.recording.PhoneStorageFeedback
import com.praveen.ridernotes.appearance.*
import com.praveen.ridernotes.appearance.TactileButton as Button
import com.praveen.ridernotes.appearance.TactileCheckbox as Checkbox
import com.praveen.ridernotes.appearance.TactileOutlinedButton as OutlinedButton
import com.praveen.ridernotes.appearance.TactileTextButton as TextButton

import com.praveen.ridernotes.common.TopicLink
import com.praveen.ridernotes.common.topic.TopicAttachmentFiles
import com.praveen.ridernotes.common.topic.TopicFolderTree
import com.praveen.ridernotes.recording.PhoneBattery

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.praveen.ridernotes.recording.PlaybackHighlightedTranscript
import com.praveen.ridernotes.recording.SavedVoiceNote
import com.praveen.ridernotes.cloud.PhoneMediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TopicLibraryScreen(
    savedNotes: List<SavedVoiceNote>,
    onPlayRecording: (SavedVoiceNote) -> Unit,
    onStartRecording: (String, Int?) -> Unit,
    onStopRecording: () -> Unit,
    isRecording: Boolean,
    recordingStartedAtElapsedMs: Long?,
    playingFileName: String?,
    playbackPositionMs: Long,
    playbackDurationMs: Long,
    playbackPaused: Boolean,
    onSeekRecording: (Long) -> Unit,
    onStopPlayback: () -> Unit,
    onRefreshNotes: () -> Unit,
    onGoToOriginalNote: (SavedVoiceNote) -> Unit,
    onOpenSource: (SavedVoiceNote) -> Unit,
    onSearchSource: (SavedVoiceNote) -> Unit,
    requestedPointId: String?,
    onPointRequestHandled: (String) -> Unit,
    readOnly: Boolean = false
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val readingPreferences = LocalReadingPreferences.current
    val readingSettings = readingPreferences.settings
    val sound = LocalTapFeedbackOutput.current
    val mode = readingSettings.topicsMode
    val folderFont = if (mode == ReadingMode.COMPACT) 14.sp else 16.sp
    val itemFont = 14.sp
    val bodyFont = 14.sp
    var showTopicsDisplay by remember { mutableStateOf(false) }
    if (showTopicsDisplay) ReadingOptionsDialog(notes = false) { showTopicsDisplay = false }
    val mediaScope = rememberCoroutineScope()
    val folderSelection = rememberTopicSelection()
    val cloudReadOnly by rememberUpdatedState(readOnly)
    var mediaMessage by remember { mutableStateOf<String?>(null) }
    var pinVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(mediaMessage) {
        while (mediaMessage?.startsWith("No allowed internet") == true) {
            if (PhoneMediaStorage.connected(context)) mediaMessage = null
            else delay(2_000)
        }
    }
    var library by remember { mutableStateOf(TopicLibraryRepository.load(context)) }
    var currentGroupId by remember { mutableStateOf<String?>(null) }
    fun currentFolderId(): String? =
        currentGroupId?.takeIf { id -> library.groups.any { it.id == id } }
    fun currentChild(groupId: String): TopicGroup? {
        val parentId = currentFolderId()
        return library.groups.firstOrNull { it.id == groupId && it.parentId == parentId }
    }
    var dialog by remember { mutableStateOf<String?>(null) }
    var inputTitle by remember { mutableStateOf("") }
    var inputBody by remember { mutableStateOf("") }
    var inputNotes by remember { mutableStateOf("") }
    var attachmentDraft by rememberSaveable { mutableStateOf<TopicAttachmentDraft?>(null) }
    var movingPoint by remember { mutableStateOf(false) }
    var actionPlacement by remember { mutableStateOf<TopicPlacement?>(null) }
    var linkItemId by remember { mutableStateOf<String?>(null) }
    var linkPickerGroupId by remember { mutableStateOf<String?>(null) }
    var deleteGroupTarget by remember { mutableStateOf<TopicGroup?>(null) }
    var groupActionTarget by remember { mutableStateOf<TopicGroup?>(null) }
    var groupTransferTarget by remember { mutableStateOf<TopicFolderAction?>(null) }
    var renameGroupTarget by remember { mutableStateOf<TopicGroup?>(null) }
    var renameGroupName by remember { mutableStateOf("") }
    var expandedPlacements by remember { mutableStateOf(readingPreferences.expandedTopicIds()) }
    var collapsedDetailedPlacements by remember { mutableStateOf(readingPreferences.collapsedDetailedTopics()) }
    var pendingPoint by remember { mutableStateOf<TopicPlacement?>(null) }
    var revealedPointId by remember { mutableStateOf<String?>(null) }
    var highlightedPointId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(expandedPlacements, collapsedDetailedPlacements) {
        readingPreferences.saveExpandedTopics(expandedPlacements)
        readingPreferences.saveCollapsedDetailedTopics(collapsedDetailedPlacements)
    }
    fun toggleExpanded(id: String, expanded: Boolean) {
        if (revealedPointId == id) revealedPointId = null
        expandedPlacements = if (expanded) expandedPlacements - id else expandedPlacements + id
        collapsedDetailedPlacements = if (expanded) collapsedDetailedPlacements + id else collapsedDetailedPlacements - id
    }
    var colorPlacement by remember { mutableStateOf<TopicPlacement?>(null) }
    var legendExpanded by remember { mutableStateOf(false) }
    var legendColor by remember { mutableStateOf<String?>(null) }
    var restoreStatus by remember { mutableStateOf<String?>(null) }
    var addMenuExpanded by remember { mutableStateOf(false) }
    var recordingElapsedSeconds by remember { mutableStateOf(0L) }
    var filterColor by remember { mutableStateOf<String?>(null) }
    var filterStarred by remember { mutableStateOf(false) }
    var showFilterColorDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var toolsExpanded by remember { mutableStateOf(false) }

    var selectedPlacementIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingPointDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(readOnly) {
        if (readOnly) {
            dialog = null
            attachmentDraft = null
            addMenuExpanded = false
            groupActionTarget = null
            actionPlacement = null
            pendingPointDeleteIds = emptySet()
            deleteGroupTarget = null
            renameGroupTarget = null
            groupTransferTarget = null
        } else {
            library = withContext(Dispatchers.IO) { TopicLibraryRepository.load(context) }
        }
    }
    var editingItemId by remember { mutableStateOf<String?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editUrl by remember { mutableStateOf("") }
    var editBody by remember { mutableStateOf(TextFieldValue("")) }
    var editBold by remember { mutableStateOf(false) }
    var editItalic by remember { mutableStateOf(false) }
    var editUnderline by remember { mutableStateOf(false) }
    var editStrike by remember { mutableStateOf(false) }
    var editBullets by remember { mutableStateOf(false) }
    var editFont by remember { mutableStateOf<FontFamily?>(null) }
    var editTextColor by remember { mutableStateOf(Color.Unspecified) }

    LaunchedEffect(isRecording, recordingStartedAtElapsedMs) {
        if (!isRecording || recordingStartedAtElapsedMs == null) {
            recordingElapsedSeconds = 0L
        } else {
            while (true) {
                recordingElapsedSeconds = (
                    SystemClock.elapsedRealtime() - recordingStartedAtElapsedMs
                ).coerceAtLeast(0L) / 1_000L
                delay(250L)
            }
        }
    }

    LaunchedEffect(currentGroupId) {
        selectedPlacementIds = emptySet()
        revealedPointId = null
    }

    fun refresh() { library = TopicLibraryRepository.load(context) }
    fun resetInput() {
        inputTitle = ""
        inputBody = ""
        inputNotes = ""
        editBody = TextFieldValue("")
        dialog = null
    }
    fun beginAttachment(groupId: String, zipOnly: Boolean) {
        if (!cloudReadOnly && !PhoneBattery.rejectAttachment(context)) {
            attachmentDraft = TopicAttachmentDraft(groupId, zipOnly)
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val draft = attachmentDraft?.takeIf { it.picking } ?: return@rememberLauncherForActivityResult
        attachmentDraft = null
        if (cloudReadOnly) {
            mediaMessage = "Topics are read-only during sync. Finish syncing, then add the attachment again."
        } else if (uri == null) {
            attachmentDraft = draft.copy(picking = false)
        } else if (!PhoneBattery.rejectAttachment(context)) {
            runCatching { TopicLibraryRepository.addAttachment(
                context,
                draft.groupId,
                uri,
                heading = draft.heading,
                notes = draft.notes,
                zipOnly = draft.zipOnly
            ) }.onSuccess { refresh() }.onFailure {
                PhoneStorageFeedback.report(context, it)
                attachmentDraft = draft.copy(picking = false, error = it.message ?: "Could not add this attachment.")
            }
        }
    }
    val replacementPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val itemId = editingItemId
        if (uri != null && cloudReadOnly) {
            mediaMessage = "Topics are read-only during sync. Finish syncing, then replace the attachment again."
        } else if (uri != null && itemId != null && !PhoneBattery.rejectAttachment(context)) {
            runCatching { TopicLibraryRepository.replaceAttachment(context, itemId, uri) }
                .onSuccess { refresh() }.onFailure {
                    PhoneStorageFeedback.report(context, it)
                    mediaMessage = it.message ?: "Could not replace this attachment."
                }
        }
    }
    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            restoreStatus = TopicLibraryRepository.restoreBackup(context, uri)
            onRefreshNotes()
            refresh()
        }
    }

    val currentGroup = library.groups.firstOrNull { it.id == currentGroupId }
    LaunchedEffect(currentGroupId, currentGroup?.id) {
        // A refresh can remove the open folder. Continue browsing from the root.
        if (currentGroupId != null && currentFolderId() == null) currentGroupId = null
    }
    val itemById = library.items.associateBy { it.id }
    val matchingPlacements = library.placements.filter { placement ->
        val item = itemById[placement.itemId] ?: return@filter false
        val linkedNote = item.target?.let { target ->
            savedNotes.firstOrNull { it.audioFile.name == target }
        }
        (filterColor == null || placement.color == filterColor) &&
            (!filterStarred || placement.important) &&
            (searchQuery.isBlank() || topicSearchMatches(item, linkedNote, searchQuery))
    }
    val relevantGroupIds = matchingPlacements.mapTo(mutableSetOf()) { it.groupId }.apply {
        var changed: Boolean
        do {
            changed = false
            library.groups.filter { it.id in this }.mapNotNull { it.parentId }.forEach { parent ->
                if (add(parent)) changed = true
            }
        } while (changed)
    }
    val filtering = filterColor != null || filterStarred || searchQuery.isNotBlank()
    val childGroups = library.childGroupsByName(currentGroup?.id)
        .filter { !filtering || it.id in relevantGroupIds }
    val placements = if (searchQuery.isNotBlank()) {
        library.placementsByLatestEdit(matchingPlacements)
    } else currentGroup?.id?.let { id ->
        library.placementsByLatestEdit(matchingPlacements.filter { it.groupId == id })
    }.orEmpty()
    val mixedFolders = searchQuery.isNotBlank() && placements.any { it.groupId != placements.first().groupId }
    val canMovePoints = !readOnly && !movingPoint && !mixedFolders
    val displayedLibrary = library

    fun movePoint(index: Int, delta: Int) {
        if (!canMovePoints || movingPoint || cloudReadOnly || folderSelection.isPending ||
            library !== displayedLibrary) return
        val selected = placements.getOrNull(index) ?: return
        val neighbor = placements.getOrNull(index + delta) ?: return
        if (selected.groupId != neighbor.groupId) return
        val folder = currentGroupId
        val query = searchQuery
        val color = filterColor
        val starred = filterStarred
        movingPoint = true
        mediaScope.launch {
            try {
                // The repository also rebuilds the backup. Keep that work off the UI thread.
                val (latest, error) = withContext(Dispatchers.IO) {
                    val result = runCatching {
                        if (!cloudReadOnly) TopicLibraryRepository.move(context, selected.id, delta, neighbor.id)
                    }
                    TopicLibraryRepository.load(context) to result.exceptionOrNull()
                }
                if (!cloudReadOnly && library === displayedLibrary) {
                    if (error == null && latest != displayedLibrary && folder == currentGroupId &&
                        query == searchQuery && color == filterColor && starred == filterStarred) {
                        // Keep both rows visible when the top item changes its lazy-list key.
                        val first = listState.firstVisibleItemIndex
                        val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: first
                        val destination = childGroups.size + index + delta + if (mediaMessage != null) 1 else 0
                        when {
                            destination <= first -> listState.requestScrollToItem(destination)
                            destination > last -> listState.requestScrollToItem(first + 1)
                            else -> listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
                        }
                        highlightedPointId = selected.id
                    }
                    library = latest
                }
                if (error != null) {
                    PhoneStorageFeedback.report(context, error)
                    mediaMessage = error.message ?: "Could not move this point."
                }
            } finally {
                movingPoint = false
            }
        }
    }

    LaunchedEffect(requestedPointId) {
        pendingPoint = null
        val id = requestedPointId ?: return@LaunchedEffect
        val latest = withContext(Dispatchers.IO) { TopicLibraryRepository.load(context) }
        val placement = latest.placements.firstOrNull { it.id == id }
        if (placement == null || latest.groups.none { it.id == placement.groupId } ||
            latest.items.none { it.id == placement.itemId }
        ) {
            onPointRequestHandled(id)
            return@LaunchedEffect
        }
        library = latest
        highlightedPointId = null
        searchQuery = ""
        if (filterColor != placement.color) filterColor = null
        if (!placement.important) filterStarred = false
        currentGroupId = placement.groupId
        pendingPoint = placement
    }

    val pointIndex = pendingPoint?.takeIf { it.groupId == currentGroupId }?.let { point ->
        placements.indexOfFirst { it.id == point.id }.takeIf { it >= 0 }
            ?.plus(childGroups.size + if (mediaMessage != null) 1 else 0)
    }
    LaunchedEffect(pendingPoint, pointIndex) {
        val point = pendingPoint ?: return@LaunchedEffect
        val index = pointIndex ?: return@LaunchedEffect
        listState.scrollToItem(index)
        revealedPointId = point.id
        highlightedPointId = point.id
        pendingPoint = null
        onPointRequestHandled(point.id)
    }
    LaunchedEffect(highlightedPointId) {
        if (highlightedPointId != null) {
            delay(1_000L)
            highlightedPointId = null
        }
    }

    legendColor?.let { color ->
        InputDialog(
            title = "Meaning of ${color.lowercase().replaceFirstChar { it.uppercase() }}",
            label = "Legend meaning (blank clears it)",
            value = inputBody,
            onChange = { inputBody = it },
            onCancel = { legendColor = null; inputBody = "" }
        ) {
            TopicLibraryRepository.setLegendMeaning(context, color, inputBody)
            legendColor = null; inputBody = ""; refresh()
        }
    }

    editingItemId?.let { itemId ->
        val item = library.items.firstOrNull { it.id == itemId }
        if (item != null) {
            AlertDialog(
                onDismissRequest = { editingItemId = null },
                title = { Text("Edit Topic point") },
                text = {
                    Column(
                        modifier = Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        OutlinedTextField(
                            value = editTitle,
                            onValueChange = { editTitle = it },
                            label = { Text("Heading") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (item.type == TopicLibraryRepository.TYPE_LINK) {
                            OutlinedTextField(
                                value = editUrl,
                                onValueChange = { editUrl = it },
                                label = { Text("Link URL") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        MobileRichTextField(
                            value = editBody,
                            onValueChange = { editBody = it },
                            label = if (item.type == TopicLibraryRepository.TYPE_TEXT) "Text" else "Additional text"
                        )
                        if (item.type == TopicLibraryRepository.TYPE_ATTACHMENT) {
                            OutlinedButton(
                                onClick = {
                                    if (!PhoneBattery.rejectAttachment(context)) {
                                        replacementPicker.launch(arrayOf("*/*"))
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Replace attachment") }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        TopicLibraryRepository.updateEditablePoint(
                            context = context,
                            itemId = item.id,
                            title = editTitle,
                            body = editBody.text,
                            linkUrl = editUrl,
                            richText = TopicRichText.encode(editBody)
                        )
                        editingItemId = null
                        refresh()
                    }) { Text("Save") }
                },
                dismissButton = { TextButton(onClick = { editingItemId = null }) { Text("Cancel") } }
            )
        }
    }

    if (pendingPointDeleteIds.isNotEmpty()) {
        val deletesTopicRecording = pendingPointDeleteIds.any {
            TopicLibraryRepository.willDeleteTopicRecording(context, it)
        }
        AlertDialog(
            onDismissRequest = { pendingPointDeleteIds = emptySet() },
            title = { Text("Delete selected Topic point(s)?") },
            text = {
                Text(
                    "Remove ${pendingPointDeleteIds.size} selected point(s) from this Topic? " +
                        (if (deletesTopicRecording) {
                            "A Topic-only recording is permanently deleted when this is its final placement."
                        } else {
                            "Original media notes and points linked in other Topic folders remain available."
                        })
                )
            },
            confirmButton = {
                TextButton(
                    playTapSound = false,
                    onClick = {
                        val deleted = TopicLibraryRepository.removePlacements(context, pendingPointDeleteIds)
                        selectedPlacementIds = selectedPlacementIds - pendingPointDeleteIds
                        pendingPointDeleteIds = emptySet()
                        onRefreshNotes()
                        refresh()
                        if (deleted) sound.playDelete(soundEnabled = readingSettings.tapSound)
                    }
                ) { Text("Yes, delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingPointDeleteIds = emptySet() }) { Text("No") }
            }
        )
    }

    if (dialog == "group") InputDialog(
        "New group", "Group name", inputTitle, { inputTitle = it }, ::resetInput,
        enabled = TopicLibraryRepository.isGroupNameAvailable(library, inputTitle, currentGroupId),
        error = if (inputTitle.isNotBlank() && !TopicLibraryRepository.isGroupNameAvailable(library, inputTitle, currentGroupId)) "A folder with this name already exists here" else null
    ) {
        if (inputTitle.isNotBlank()) TopicLibraryRepository.createGroup(context, inputTitle, currentGroupId)
        resetInput(); refresh()
    }
    if (dialog == "text") {
        AlertDialog(
            onDismissRequest = ::resetInput,
            title = { Text("New text point") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    OutlinedTextField(
                        value = inputTitle,
                        onValueChange = { inputTitle = it },
                        label = { Text("Heading") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    MobileRichTextField(
                        value = editBody,
                        onValueChange = { editBody = it },
                        label = "Text"
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editBody.text.isNotBlank(),
                    onClick = {
                        currentGroupId?.let {
                            TopicLibraryRepository.addText(
                                context = context,
                                groupId = it,
                                title = inputTitle,
                                text = editBody.text,
                                richText = TopicRichText.encode(editBody)
                            )
                        }
                        resetInput()
                        refresh()
                    }
                ) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = ::resetInput) { Text("Cancel") } }
        )
    }
    if (dialog == "link") ThreeInputDialog(
        "New web link", "Title", "https://…", "Notes about this link (optional)",
        inputTitle, inputBody, inputNotes,
        { inputTitle = it }, { inputBody = it }, { inputNotes = it }, ::resetInput
    ) {
        currentGroupId?.let {
            TopicLibraryRepository.addLink(
                context, it, inputTitle, inputBody,
                notes = inputNotes
            )
        }
        resetInput(); refresh()
    }
    attachmentDraft?.takeUnless { it.picking || readOnly }?.let { draft ->
        AttachmentPointDialog(
            draft = draft,
            onChange = { attachmentDraft = it },
            onCancel = { attachmentDraft = null },
            onPick = {
                val pending = attachmentDraft?.forPicker()
                if (pending != null && !cloudReadOnly && !PhoneBattery.rejectAttachment(context)) {
                    attachmentDraft = pending
                    runCatching { filePicker.launch(TopicAttachmentPicker.mimeTypes(pending.zipOnly)) }
                        .onFailure { attachmentDraft = draft.copy(error = "Could not open the file picker.") }
                }
            }
        )
    }
    if (dialog == "recordings") {
        AlertDialog(onDismissRequest = { dialog = null }, title = { Text("Add recording") }, text = {
            LazyColumn { items(savedNotes, key = { it.audioFile.absolutePath }) { note ->
                TextButton(onClick = {
                    currentGroupId?.let { TopicLibraryRepository.addRecording(context, it, note.audioFile.name, note.title) }
                    dialog = null; refresh()
                }) { Text("${note.sourceApp}: ${note.title}") }
            } }
        }, confirmButton = { TextButton(onClick = { dialog = null }) { Text("Close") } })
    }
    if (linkItemId != null) {
        val selectedFolder = library.groups.firstOrNull { it.id == linkPickerGroupId }
        val visibleFolders = library.childGroupsByName(linkPickerGroupId)
        val alreadyLinkedHere = selectedFolder?.let { folder ->
            library.placements.any {
                it.itemId == linkItemId && it.groupId == folder.id
            }
        } == true
        AlertDialog(
            onDismissRequest = { linkItemId = null; linkPickerGroupId = null },
            title = {
                Text(selectedFolder?.let { groupPath(library, it) } ?: "Choose destination folder")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (selectedFolder != null) {
                        Button(
                            onClick = {
                                TopicLibraryRepository.linkItem(
                                    context,
                                    linkItemId!!,
                                    selectedFolder.id
                                )
                                linkItemId = null
                                linkPickerGroupId = null
                                refresh()
                            },
                            enabled = !alreadyLinkedHere,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (alreadyLinkedHere) "Already linked here" else "Link to this folder")
                        }
                    }
                    LazyColumn {
                        items(visibleFolders, key = { it.id }) { group ->
                            TextButton(
                                onClick = { linkPickerGroupId = group.id },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("📁 ${group.name}") }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { linkItemId = null; linkPickerGroupId = null }) {
                    Text("Cancel")
                }
            },
            dismissButton = {
                if (selectedFolder != null) {
                    TextButton(onClick = { linkPickerGroupId = selectedFolder.parentId }) {
                        Text("← Back")
                    }
                }
            }
        )
    }
    actionPlacement?.let { placement ->
        val selection = rememberTopicSelection()
        val shownFolderId = currentGroup?.id
        val actionItem = itemById[placement.itemId]
        fun selectOption(action: (() -> Unit)? = null): () -> Unit = {
            selection.afterFeedback {
                if (actionPlacement?.id == placement.id) {
                    actionPlacement = null
                    if (!cloudReadOnly && action != null) {
                        refresh()
                        // A sync or recording can update the folder while feedback is playing.
                        if (currentFolderId() == shownFolderId && actionItem != null &&
                            library.placements.any { it == placement } &&
                            library.items.any { it == actionItem } &&
                            library.groups.any { it.id == placement.groupId }
                        ) {
                            action()
                        }
                    }
                }
            }
        }
        fun openPointFolder() {
            currentGroupId = placement.groupId
            searchQuery = ""
        }
        val sourceNote = actionItem?.takeIf { it.type == TopicLibraryRepository.TYPE_RECORDING }
            ?.target?.let { target -> savedNotes.firstOrNull { it.audioFile.name == target } }
        val originalNote = actionItem?.target?.let { target ->
            savedNotes.firstOrNull { it.audioFile.name == target && !it.topicOnly }
        }
        AlertDialog(onDismissRequest = {
            selection.cancel()
            actionPlacement = null
        }, title = { Text("Point options") }, text = {
            Column(
                modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())
            ) {
                sourceNote?.let { note ->
                    if (note.sourceUrlAtPlaybackPosition != null) {
                        TextButton(onClick = selectOption { onOpenSource(note) }) {
                            Text("Open video at this time")
                        }
                    }
                    if (note.sourceSearchUrl != null) {
                        TextButton(onClick = selectOption { onSearchSource(note) }) {
                            Text(if (note.sourceApp == "YouTube Music") "Search title in YouTube Music"
                                else "Search title in YouTube")
                        }
                    }
                }
                if (actionItem?.type == TopicLibraryRepository.TYPE_LINK) {
                    TextButton(onClick = selectOption {
                        mediaMessage = runCatching {
                            val uri = android.net.Uri.parse(TopicLink.parse(actionItem.target).toString())
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        }.fold(onSuccess = { null }, onFailure = { TopicLink.unavailable })
                    }) { Text("Open link") }
                }
                TextButton(onClick = selectOption {
                    TopicLibraryRepository.setImportant(context, placement.id, !placement.important)
                    refresh()
                }) {
                    Text(if (placement.important) "Remove important star" else "Mark as important")
                }
                TextButton(onClick = selectOption { colorPlacement = placement }) { Text("Set colour") }
                TextButton(onClick = selectOption {
                    openPointFolder()
                    editBody = TextFieldValue("")
                    dialog = "text"
                }) { Text("Add text in this folder") }
                TextButton(onClick = selectOption {
                    openPointFolder()
                    dialog = "link"
                }) { Text("Add web link in this folder") }
                TextButton(onClick = selectOption {
                    openPointFolder()
                    beginAttachment(placement.groupId, zipOnly = false)
                }) { Text("Add file in this folder") }
                TextButton(onClick = selectOption {
                    openPointFolder()
                    beginAttachment(placement.groupId, zipOnly = true)
                }) { Text("Add ZIP archive in this folder") }
                TextButton(onClick = selectOption {
                    openPointFolder()
                    dialog = "recordings"
                }) { Text("Add existing recording in this folder") }
                TextButton(onClick = {
                    if (!selection.isPending && !cloudReadOnly && actionPlacement?.id == placement.id) {
                        openPointFolder()
                        onStartRecording(placement.groupId, null)
                        actionPlacement = null
                    }
                }) { Text("Record new point in this folder") }
                TextButton(onClick = selectOption {
                    linkPickerGroupId = null
                    linkItemId = placement.itemId
                }) { Text("Link this point to another group") }
                TextButton(enabled = actionItem != null, onClick = selectOption {
                    val editable = actionItem ?: return@selectOption
                    editingItemId = editable.id
                    editTitle = editable.title
                    editUrl = editable.target.takeIf { editable.type == TopicLibraryRepository.TYPE_LINK }.orEmpty()
                    val body = if (editable.type == TopicLibraryRepository.TYPE_TEXT) editable.text.orEmpty()
                    else editable.additionalNotes ?: editable.text.orEmpty()
                    editBody = TopicRichText.decode(body, editable.richText)
                    editBold = false; editItalic = false; editUnderline = false; editStrike = false
                    editBullets = false; editFont = null; editTextColor = Color.Unspecified
                }) {
                    Text(
                        when (actionItem?.type) {
                            TopicLibraryRepository.TYPE_LINK -> "Edit heading, link and text"
                            TopicLibraryRepository.TYPE_ATTACHMENT -> "Edit heading, text or attachment"
                            else -> "Edit heading and text"
                        }
                    )
                }
                TextButton(
                    enabled = originalNote != null,
                    onClick = selectOption {
                        originalNote?.let(onGoToOriginalNote)
                    }
                ) { Text("Go to original note") }
                val deletesTopicRecording = TopicLibraryRepository.willDeleteTopicRecording(
                    context,
                    placement.id
                )
                TextButton(onClick = selectOption {
                    pendingPointDeleteIds = setOf(placement.id)
                }) {
                    Text(
                        if (deletesTopicRecording) {
                            "Delete this topic recording permanently"
                        } else {
                            "Remove from this group"
                        }
                    )
                }
            }
        }, confirmButton = { TextButton(onClick = selectOption()) { Text("Close") } })
    }
    colorPlacement?.let { placement ->
        AlertDialog(
            onDismissRequest = { colorPlacement = null },
            title = { Text("Point colour") },
            text = {
                Column {
                    topicColors.forEach { color ->
                        TextButton(onClick = {
                            TopicLibraryRepository.setColor(context, placement.id, color)
                            colorPlacement = null; refresh()
                        }) { Text(if (color == "WHITE") "White — nothing special" else color.lowercase().replaceFirstChar { it.uppercase() }) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { colorPlacement = null }) { Text("Cancel") } }
        )
    }
    deleteGroupTarget?.let { group ->
        AlertDialog(
            onDismissRequest = { deleteGroupTarget = null },
            title = { Text("Delete ${group.name}?") },
            text = { Text("This removes the group, its subgroups, and their placements. Shared points and original recordings remain available elsewhere.") },
            confirmButton = {
                TextButton(
                    playTapSound = false,
                    onClick = {
                        val deleted = TopicLibraryRepository.deleteGroup(context, group.id)
                        deleteGroupTarget = null
                        refresh()
                        if (deleted) sound.playDelete(soundEnabled = readingSettings.tapSound)
                    }
                ) { Text("Delete group") }
            },
            dismissButton = { TextButton(onClick = { deleteGroupTarget = null }) { Text("Cancel") } }
        )
    }
    groupActionTarget?.let { group ->
        val selection = rememberTopicSelection()
        fun selectOption(action: ((TopicGroup) -> Unit)? = null): () -> Unit = {
            selection.afterFeedback {
                if (groupActionTarget?.id == group.id) {
                    groupActionTarget = null
                    if (!cloudReadOnly && action != null) {
                        refresh()
                        currentChild(group.id)?.takeIf { it.parentId == group.parentId }?.let(action)
                    }
                }
            }
        }
        AlertDialog(
            onDismissRequest = {
                selection.cancel()
                groupActionTarget = null
            },
            title = { Text(group.name) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    TextButton(onClick = selectOption { liveGroup ->
                        renameGroupTarget = liveGroup
                        renameGroupName = liveGroup.name
                    }) { Text("Rename") }
                    TextButton(onClick = selectOption { groupTransferTarget = TopicFolderAction(it.id, copy = false) }) {
                        Text("Move into…")
                    }
                    TextButton(onClick = selectOption { groupTransferTarget = TopicFolderAction(it.id, copy = true) }) {
                        Text("Copy into…")
                    }
                    TextButton(onClick = selectOption { deleteGroupTarget = it }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton(onClick = selectOption()) { Text("Cancel") } }
        )
    }
    groupTransferTarget?.let { action ->
        TopicFolderTransferDialog(
            library = library,
            action = action,
            onDismiss = { groupTransferTarget = null },
            onTransfer = { destinationId ->
                if (cloudReadOnly) Result.failure(IllegalStateException("Topics are read-only during sync."))
                else withContext(Dispatchers.IO) {
                    runCatching {
                        TopicLibraryRepository.transferFolder(context, action.sourceId, destinationId, action.copy)
                    }
                }
            },
            onTransferred = {
                groupTransferTarget = null
                refresh()
                val message = if (action.copy) "Folder copied" else "Folder moved"
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        )
    }
    renameGroupTarget?.let { group ->
        val renameAvailable = TopicLibraryRepository.isGroupNameAvailable(
            library, renameGroupName, group.parentId, group.id
        )
        AlertDialog(
            onDismissRequest = { renameGroupTarget = null; renameGroupName = "" },
            title = { Text("Rename folder") },
            text = {
                Column {
                    OutlinedTextField(
                        value = renameGroupName,
                        onValueChange = { renameGroupName = it },
                        label = { Text("Folder name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (renameGroupName.isNotBlank() && !renameAvailable) {
                        Text("A folder with this name already exists here", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = renameAvailable,
                    onClick = {
                        TopicLibraryRepository.renameGroup(context, group.id, renameGroupName)
                        renameGroupTarget = null
                        renameGroupName = ""
                        refresh()
                    }
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameGroupTarget = null; renameGroupName = "" }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showFilterColorDialog) {
        AlertDialog(
            onDismissRequest = { showFilterColorDialog = false },
            title = { Text("Filter Topics by colour") },
            text = {
                LazyColumn {
                    items(topicColors) { color ->
                        val meaning = if (color == "WHITE") "Nothing special"
                        else library.colorLegend[color] ?: "Not defined"
                        TextButton(onClick = {
                            filterColor = color
                            currentGroupId = null
                            showFilterColorDialog = false
                        }) {
                            Text("${color.lowercase().replaceFirstChar { it.uppercase() }} — $meaning")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFilterColorDialog = false }) { Text("Cancel") }
            }
        )
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(mode.gap.dp)) {
        if (readOnly) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(
                    "Read-only until the newer Cloud 1 revision is resolved. Browsing and playback remain available.",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth().padding(8.dp)
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (currentGroup != null) ReadingAction("←", onClick = {
                folderSelection.afterFeedback {
                    if (currentGroupId == currentGroup.id) {
                        currentGroupId = library.groups.firstOrNull { it.id == currentGroup.id }?.parentId
                    }
                }
            }, description = "Back to parent folder")
            Text(
                currentGroup?.let { groupPath(library, it) } ?: "Topic groups",
                fontSize = folderFont, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            ReadingAction("View", onClick = {
                folderSelection.afterFeedback { showTopicsDisplay = true }
            })
            ReadingAction(if (toolsExpanded) "Tools ▴" else "Tools ▾", onClick = {
                folderSelection.afterFeedback { toolsExpanded = !toolsExpanded }
            })
        }
        if (mixedFolders && !readOnly) {
            Text("Open a folder to reorder its points.", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!toolsExpanded && (selectedPlacementIds.isNotEmpty() || filtering || searchQuery.isNotBlank())) {
            Text(
                listOfNotNull(
                    "${selectedPlacementIds.size} selected".takeIf { selectedPlacementIds.isNotEmpty() },
                    "Filter active".takeIf { filtering },
                    "Search active".takeIf { searchQuery.isNotBlank() }
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (toolsExpanded) {
            val selection = rememberTopicSelection()
            val shownFolderId = currentGroup?.id
            fun selectTool(requiresWrite: Boolean = false, action: () -> Unit = {}): () -> Unit = {
                selection.afterFeedback {
                    if (toolsExpanded && (!requiresWrite || !cloudReadOnly)) {
                        toolsExpanded = false
                        if (requiresWrite) refresh()
                        if (!requiresWrite || currentFolderId() == shownFolderId) action()
                    }
                }
            }
            fun useTool(action: () -> Unit): () -> Unit = {
                if (!selection.isPending && toolsExpanded) action()
            }
            AlertDialog(
                onDismissRequest = {
                    selection.cancel()
                    toolsExpanded = false
                },
                title = { Text("Topic tools") },
                text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        ReadingAction("Expand all", onClick = selectTool {
                            expandedPlacements = expandedPlacements + placements.map { it.id }
                            collapsedDetailedPlacements = collapsedDetailedPlacements - placements.map { it.id }.toSet()
                        })
                        ReadingAction("Collapse all", onClick = selectTool {
                            expandedPlacements = expandedPlacements - placements.map { it.id }.toSet()
                            collapsedDetailedPlacements = collapsedDetailedPlacements + placements.map { it.id }
                        })
                    }
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Search Topics (* wildcard)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(enabled = !readOnly, onClick = selectTool(requiresWrite = true) {
                            inputTitle = ""
                            dialog = "group"
                        }) {
                            Text(if (currentGroup == null) "+ Group" else "+ Subgroup", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = useTool { onRefreshNotes(); refresh() }) {
                            Text("Refresh", fontSize = 11.sp)
                        }
                        if (currentGroup == null) {
                            OutlinedButton(enabled = !readOnly, onClick = selectTool(requiresWrite = true) {
                                restorePicker.launch(arrayOf("application/zip", "application/octet-stream"))
                            }) {
                                Text("Restore backup", fontSize = 11.sp)
                            }
                        } else {
                            OutlinedButton(enabled = !readOnly, onClick = selectTool(requiresWrite = true) { addMenuExpanded = true }) {
                                Text("＋ Add point", fontSize = 11.sp)
                            }
                        }
                    }
                    if (currentGroup != null) {
                        OutlinedButton(enabled = !readOnly, onClick = selectTool(requiresWrite = true) {
                            library.groups.firstOrNull { it.id == currentGroup.id }?.let { liveGroup ->
                                renameGroupTarget = liveGroup
                                renameGroupName = liveGroup.name
                            }
                        }) {
                            Text("Rename folder", fontSize = 11.sp)
                        }
                        TextButton(enabled = !readOnly, onClick = selectTool(requiresWrite = true) { legendExpanded = true }) {
                            Text("🎨 Legend", fontSize = 11.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = selectTool { showFilterColorDialog = true }) {
                            Text(
                                filterColor?.let { "🎨 ${it.lowercase().replaceFirstChar { value -> value.uppercase() }}" }
                                    ?: "🎨 Filter colour",
                                fontSize = 11.sp
                            )
                        }
                        OutlinedButton(onClick = useTool {
                            filterStarred = !filterStarred
                            currentGroupId = null
                        }) {
                            Text(if (filterStarred) "★ Starred only" else "☆ Filter starred", fontSize = 11.sp)
                        }
                    }
                    if (filtering) {
                        TextButton(onClick = useTool {
                            filterColor = null
                            filterStarred = false
                            currentGroupId = null
                        }) { Text("Clear filters", fontSize = 11.sp) }
                        Text(
                            "Filtered view: folders show only matching points. Edits apply immediately.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (currentGroup != null) {
                        val selectedIds = selectedPlacementIds
                        val shownSelections = library.placements.filter { it.id in selectedIds }.toSet()
                        Text(
                            "Selected: ${selectedPlacementIds.size}",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                enabled = placements.isNotEmpty() && selectedPlacementIds.size != placements.size,
                                onClick = useTool { selectedPlacementIds = placements.mapTo(mutableSetOf()) { it.id } }
                            ) { Text("Select all", fontSize = 11.sp) }
                            OutlinedButton(
                                enabled = selectedPlacementIds.isNotEmpty(),
                                onClick = useTool { selectedPlacementIds = emptySet() }
                            ) { Text("Clear", fontSize = 11.sp) }
                            Button(
                                enabled = !readOnly && selectedPlacementIds.isNotEmpty(),
                                onClick = selectTool(requiresWrite = true) {
                                    if (shownSelections.size == selectedIds.size && shownSelections.isNotEmpty() &&
                                        library.placements.filter { it.id in selectedIds }.toSet() == shownSelections
                                    ) {
                                        pendingPointDeleteIds = selectedIds
                                    }
                                }
                            ) { Text("Delete selected", fontSize = 11.sp) }
                        }
                    }
                }
                },
                confirmButton = { TextButton(onClick = selectTool()) { Text("Done") } }
            )
        }
        if (currentGroup != null && isRecording) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        if (recordingStartedAtElapsedMs == null) {
                            "🔴 🎙 Preparing topic recording…"
                        } else {
                            "🔴 🎙 RECORDING  ${formatTopicTime(recordingElapsedSeconds * 1_000L)}"
                        },
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Button(onClick = onStopRecording, modifier = Modifier.fillMaxWidth()) {
                        Text("■ Stop topic recording")
                    }
                }
            }
        }
        restoreStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        val cardShape = CardDefaults.shape
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(mode.gap.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            mediaMessage?.let { message -> item { Text(message, style = MaterialTheme.typography.bodySmall) } }
            items(childGroups, key = { "group-${it.id}" }) { group ->
                val feedback = rememberTactileFeedback()
                val openFolderOptions = {
                    folderSelection.afterFeedback {
                        if (!cloudReadOnly) groupActionTarget = currentChild(group.id)
                    }
                }
                Card(
                    modifier = Modifier.fillMaxWidth()
                        .combinedClickable(
                            indication = LocalIndication.current,
                            interactionSource = feedback.interactionSource,
                            onClick = {
                                if (!folderSelection.isPending) feedback.activate {
                                    folderSelection.afterFeedback {
                                        if (currentChild(group.id) != null) currentGroupId = group.id
                                    }
                                }
                            },
                            onLongClick = {
                                if (!cloudReadOnly && !folderSelection.isPending) feedback.activate(openFolderOptions)
                            },
                            hapticFeedbackEnabled = false
                        )
                        .then(feedback.motion(cardShape, pressedScale = .985f)),
                    shape = cardShape,
                    colors = CardDefaults.cardColors(containerColor = readingCardColor(), contentColor = MaterialTheme.colorScheme.onSurface),
                    border = if (mode == ReadingMode.COMPACT) null else readingBorder()
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = mode.padding.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("📁  ${group.name}", fontWeight = FontWeight.Bold, fontSize = folderFont,
                            modifier = Modifier.weight(1f).padding(vertical = 10.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (!readOnly) ReadingAction("⋮", onClick = openFolderOptions, description = "Folder options")
                        else Text("›", fontSize = 18.sp)
                    }
                }
            }
            itemsIndexed(placements, key = { _, placement -> placement.id }) { displayIndex, placement ->
                val item = itemById[placement.itemId] ?: return@itemsIndexed
                val note = if (item.type == TopicLibraryRepository.TYPE_RECORDING) savedNotes.firstOrNull { it.audioFile.name == item.target } else null
                val attachment = if (item.type == TopicLibraryRepository.TYPE_ATTACHMENT) TopicLibraryRepository.attachmentFile(context, item) else null
                val zipAttachment = item.type == TopicLibraryRepository.TYPE_ATTACHMENT &&
                    TopicAttachmentFiles.isZip(item.target)
                val mediaFile = attachment ?: note?.audioFile
                val cloudOnly = remember(mediaFile, pinVersion, mediaFile?.isFile, savedNotes) {
                    mediaFile?.let { PhoneMediaStorage.isCloudOnly(context, it) } == true
                }
                val originalMissing = when (item.type) {
                    TopicLibraryRepository.TYPE_RECORDING -> note == null || (!note.audioFile.isFile && !cloudOnly)
                    TopicLibraryRepository.TYPE_ATTACHMENT -> attachment?.isFile != true && !cloudOnly
                    else -> false
                }
                val expanded = (if (mode == ReadingMode.DETAILED) placement.id !in collapsedDetailedPlacements
                    else placement.id in expandedPlacements) ||
                    placement.id == revealedPointId ||
                    (playingFileName != null && note?.audioFile?.name == playingFileName)
                if (searchQuery.isNotBlank()) {
                    val group = library.groups.firstOrNull { it.id == placement.groupId }
                    TextButton(onClick = {
                        folderSelection.afterFeedback {
                            if (library.groups.any { it.id == placement.groupId } &&
                                library.placements.any { it.id == placement.id && it.groupId == placement.groupId }
                            ) {
                                currentGroupId = placement.groupId
                                searchQuery = ""
                            }
                        }
                    }) {
                        Text("Go to folder: ${group?.let { groupPath(library, it) }.orEmpty()}", fontSize = 11.sp)
                    }
                }
                val feedback = rememberTactileFeedback()
                val openPointOptions = {
                    folderSelection.afterFeedback {
                        if (!cloudReadOnly) {
                            actionPlacement = library.placements.firstOrNull {
                                it.id == placement.id && it.groupId == placement.groupId && it.itemId == placement.itemId
                            }
                        }
                    }
                }
                Card(
                    shape = cardShape,
                    colors = CardDefaults.cardColors(
                        containerColor = topicCardColor(placement.color),
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    border = if (placement.id == highlightedPointId) {
                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    } else if (mode == ReadingMode.COMPACT) null else readingBorder(),
                    modifier = Modifier.fillMaxWidth()
                        .combinedClickable(
                            indication = LocalIndication.current,
                            interactionSource = feedback.interactionSource,
                            onClick = { feedback.activate { toggleExpanded(placement.id, expanded) } },
                            onLongClick = {
                                if (!cloudReadOnly && !folderSelection.isPending) feedback.activate(openPointOptions)
                            },
                            hapticFeedbackEnabled = false
                        )
                        .then(feedback.motion(cardShape, pressedScale = .985f))
                ) {
                    val verticalInset = if (expanded) mode.padding / 2 else mode.padding / 4
                    Column(Modifier.padding(horizontal = mode.padding.dp, vertical = verticalInset.dp),
                        verticalArrangement = Arrangement.spacedBy(mode.gap.dp)) {
                        TopicPointHeader(
                            pointNumber = displayIndex + 1,
                            expanded = expanded,
                            onExpand = { toggleExpanded(placement.id, expanded) },
                            onOptions = if (readOnly) null else openPointOptions,
                            onMoveUp = if (canMovePoints && displayIndex > 0) {
                                { movePoint(displayIndex, -1) }
                            } else null,
                            onMoveDown = if (canMovePoints && displayIndex < placements.lastIndex) {
                                { movePoint(displayIndex, 1) }
                            } else null
                        ) {
                            Checkbox(
                                checked = placement.id in selectedPlacementIds,
                                modifier = Modifier.size(pointControlSize),
                                onCheckedChange = { checked ->
                                    selectedPlacementIds = if (checked) {
                                        selectedPlacementIds + placement.id
                                    } else {
                                        selectedPlacementIds - placement.id
                                    }
                                }
                            )
                            SelectionContainer(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${displayIndex + 1}. ${if (zipAttachment) "🗜 " else ""}${item.title}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = itemFont,
                                    maxLines = if (expanded) Int.MAX_VALUE else if (mode == ReadingMode.COMPACT) 2 else 4,
                                    overflow = TextOverflow.Ellipsis,
                                    textDecoration = if (originalMissing) TextDecoration.LineThrough else TextDecoration.None,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (placement.important) Text("★", color = adaptiveStatusColor(Color(0xFF8A6100), Color(0xFFFFD466)), fontWeight = FontWeight.Bold)
                        }
                        if (!expanded && mode != ReadingMode.COMPACT && item.type == TopicLibraryRepository.TYPE_TEXT) {
                            item.text?.takeIf { it.isNotBlank() }?.let {
                                Text(it, fontSize = bodyFont,
                                    maxLines = if (mode == ReadingMode.DETAILED) 5 else 2,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        if (!expanded && note != null && !originalMissing && !note.textOnly) {
                            ReadingAction("▶ Play recording", onClick = { onPlayRecording(note) })
                        }
                        if (originalMissing) Text("Original content is missing — restore it from backup to reactivate this point.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                        if (expanded) {
                            val isPlaying =
                                playingFileName != null && note?.audioFile?.name == playingFileName
                            val displayBody = if (item.type == TopicLibraryRepository.TYPE_TEXT) item.text
                            else item.additionalNotes ?: item.text
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(onClick = {
                                    context.getSystemService(android.content.ClipboardManager::class.java)
                                        .setPrimaryClip(android.content.ClipData.newPlainText("Topic heading", item.title))
                                }) { Text("Copy heading", fontSize = 11.sp) }
                                displayBody?.takeIf(String::isNotBlank)?.let { body ->
                                    OutlinedButton(onClick = {
                                        context.getSystemService(android.content.ClipboardManager::class.java)
                                            .setPrimaryClip(android.content.ClipData.newPlainText("Topic text", body))
                                    }) { Text("Copy text", fontSize = 11.sp) }
                                }
                            }
                            Text(if (zipAttachment) "ZIP archive" else item.type.lowercase().replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.labelSmall)
                            if (item.type == TopicLibraryRepository.TYPE_ATTACHMENT) {
                                Text("File: ${item.attachmentDisplayName()}",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            displayBody?.takeIf(String::isNotBlank)?.let { body ->
                                if (item.type != TopicLibraryRepository.TYPE_TEXT) {
                                Text("Additional notes", fontWeight = FontWeight.SemiBold, fontSize = bodyFont)
                                }
                                SelectionContainer {
                                    val stored = TopicRichText.decode(body, item.richText).annotatedString
                                    val background = topicCardColor(placement.color)
                                    Text(readableRichText(stored, background, MaterialTheme.colorScheme.onSurface), fontSize = bodyFont)
                                }
                            }
                            item.target?.takeIf { item.type == TopicLibraryRepository.TYPE_LINK }?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                            if (item.type == TopicLibraryRepository.TYPE_ATTACHMENT && attachment?.exists() == true && isImageFile(attachment)) {
                                val bitmap = remember(attachment.absolutePath, attachment.lastModified()) {
                                    decodeThumbnail(attachment)
                                }
                                bitmap?.let {
                                    Image(
                                        bitmap = it.asImageBitmap(),
                                        contentDescription = item.title,
                                        modifier = Modifier.size(96.dp)
                                    )
                                }
                            }
                            note?.let {
                                Text("Source: ${it.sourceApp}", fontSize = bodyFont)
                                it.module?.let { value -> Text("Module: $value", fontSize = bodyFont) }
                                it.chapter?.let { value -> Text("Chapter: $value", fontSize = bodyFont) }
                                it.author?.let { value -> Text("Author / creator: $value", fontSize = bodyFont) }
                                it.playbackPositionLabel?.let { value -> Text("Media time: $value", fontSize = bodyFont) }
                                Text("Recorded: ${it.recordedAtLabel}", fontSize = bodyFont)
                                if (it.sourceUrlAtPlaybackPosition != null) {
                                    OutlinedButton(onClick = { onOpenSource(it) }) {
                                        Text("Open video at this time")
                                    }
                                }
                                if (it.sourceSearchUrl != null) {
                                    OutlinedButton(onClick = { onSearchSource(it) }) {
                                        Text(if (it.sourceApp == "YouTube Music") "Search title in YouTube Music"
                                            else "Search title in YouTube")
                                    }
                                }
                                PlaybackHighlightedTranscript(
                                    transcript = it.transcript ?: "Transcript not available",
                                    segments = it.transcriptSegments,
                                    positionMs = playbackPositionMs.takeIf {
                                        isPlaying && playbackDurationMs > 0L
                                    },
                                    fontSize = bodyFont
                                )
                            }
                            if (cloudOnly) Text("Cloud only", style = MaterialTheme.typography.labelSmall)
                            if (mediaFile != null && !originalMissing && note?.textOnly != true) {
                                val pinned = remember(mediaFile, pinVersion) { PhoneMediaStorage.isPinned(context, mediaFile) }
                                TextButton(onClick = {
                                    mediaScope.launch {
                                        if (cloudOnly) mediaMessage = "Downloading for offline use…"
                                        withContext(Dispatchers.IO) {
                                            runCatching { PhoneMediaStorage.togglePin(context, mediaFile) }
                                        }.onSuccess {
                                            mediaMessage = null
                                            pinVersion++
                                            onRefreshNotes()
                                        }.onFailure {
                                            PhoneStorageFeedback.report(context, it)
                                            mediaMessage = it.message ?: "Could not keep this media offline."
                                        }
                                    }
                                }) { Text(if (pinned) "✓ Kept offline" else "Keep offline") }
                            }
                            when (item.type) {
                                TopicLibraryRepository.TYPE_RECORDING -> {
                                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Button(enabled = note != null && !originalMissing, onClick = { note?.let(onPlayRecording) }) {
                                            Text(if (!isPlaying) "Play recording" else if (playbackPaused) "Resume" else "Pause")
                                        }
                                        if (isPlaying) OutlinedButton(onClick = onStopPlayback) { Text("Stop") }
                                    }
                                    if (isPlaying && playbackDurationMs > 0L) {
                                        Slider(
                                            value = playbackPositionMs.toFloat(),
                                            onValueChange = { onSeekRecording(it.toLong()) },
                                            valueRange = 0f..playbackDurationMs.toFloat()
                                        )
                                        Text("${formatTopicTime(playbackPositionMs)} / ${formatTopicTime(playbackDurationMs)}")
                                    }
                                }
                                TopicLibraryRepository.TYPE_LINK -> {
                                    var unavailable by remember(item.id, item.target) { mutableStateOf(false) }
                                    Button(onClick = {
                                        unavailable = runCatching {
                                            val uri = android.net.Uri.parse(TopicLink.parse(item.target).toString())
                                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                        }.isFailure
                                    }) { Text("Open link") }
                                    if (unavailable) Text(TopicLink.unavailable, color = MaterialTheme.colorScheme.error)
                                }
                                TopicLibraryRepository.TYPE_ATTACHMENT -> Button(enabled = !originalMissing, onClick = {
                                    attachment?.let { file ->
                                        mediaScope.launch {
                                            if (!file.isFile) mediaMessage = "Downloading ${item.title}…"
                                            withContext(Dispatchers.IO) {
                                                runCatching { PhoneMediaStorage.obtain(context, file) }
                                            }.onSuccess { resolved ->
                                                runCatching {
                                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", resolved)
                                                    val target = item.target ?: resolved.name
                                                    val mime = TopicAttachmentFiles.openMimeType(target, context.contentResolver.getType(uri))
                                                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                        .apply { clipData = ClipData.newRawUri(item.attachmentDisplayName(), uri) })
                                                }.onSuccess { mediaMessage = null }
                                                    .onFailure { mediaMessage = if (zipAttachment) "No app could open this ZIP archive." else "No app could open this attachment." }
                                            }.onFailure {
                                                PhoneStorageFeedback.report(context, it)
                                                mediaMessage = it.message ?: if (zipAttachment) {
                                                    "Download failed. Tap Open ZIP to try again."
                                                } else "Download failed. Tap Open file to try again."
                                            }
                                        }
                                    }
                                }) { Text(if (zipAttachment) "Open ZIP" else "Open file") }
                            }
                        }
                        if (mode == ReadingMode.DETAILED || expanded) {
                            Text(if (expanded) "Tap to collapse · Long-press for options" else "Tap to expand · Long-press for options",
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            if (currentGroup == null && childGroups.isEmpty()) item {
                Text(if (filtering) "No Topic points match this filter." else "Create your first topic group, for example Biology.")
            }
        }
    }

    if (addMenuExpanded && currentGroup != null) {
        AlertDialog(
            onDismissRequest = { addMenuExpanded = false },
            title = { Text("Add point") },
            text = {
                Column {
                    TextButton(onClick = { addMenuExpanded = false; editBody = TextFieldValue(""); dialog = "text" }) { Text("Text") }
                    TextButton(onClick = { addMenuExpanded = false; dialog = "link" }) { Text("Web link") }
                    TextButton(onClick = {
                        addMenuExpanded = false
                        beginAttachment(currentGroup.id, zipOnly = false)
                    }) { Text("File or image") }
                    TextButton(onClick = {
                        addMenuExpanded = false
                        beginAttachment(currentGroup.id, zipOnly = true)
                    }) { Text("ZIP archive") }
                    TextButton(onClick = { addMenuExpanded = false; dialog = "recordings" }) { Text("Existing recording") }
                    TextButton(onClick = { addMenuExpanded = false; onStartRecording(currentGroup.id, null) }) { Text("New recording") }
                }
            },
            confirmButton = { TextButton(onClick = { addMenuExpanded = false }) { Text("Cancel") } }
        )
    }

    if (legendExpanded) {
        AlertDialog(
            onDismissRequest = { legendExpanded = false },
            title = { Text("Colour legend") },
            text = {
                LazyColumn {
                    items(topicColors) { color ->
                        val meaning = if (color == "WHITE") "Nothing special" else library.colorLegend[color] ?: "Not defined"
                        if (color == "WHITE") Text("White: $meaning", modifier = Modifier.padding(12.dp))
                        else TextButton(onClick = {
                            legendExpanded = false
                            legendColor = color
                            inputBody = library.colorLegend[color].orEmpty()
                        }) { Text("${color.lowercase().replaceFirstChar { it.uppercase() }}: $meaning") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { legendExpanded = false }) { Text("Close") } }
        )
    }
}

// Keep adjacent controls 48dp apart, including the gap. A phone-width row
// has a checkbox, four actions and room for a numbered heading and star.
private val pointControlSize = 44.dp
private val pointControlGap = 4.dp

internal fun pointHeaderNeedsControlRow(width: Dp, fontScale: Float): Boolean =
    width < pointControlSize * 5 + pointControlGap * 3 + 86.dp * fontScale

@Composable
private fun TopicPointHeader(
    pointNumber: Int,
    expanded: Boolean,
    onExpand: () -> Unit,
    onOptions: (() -> Unit)?,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    heading: @Composable RowScope.() -> Unit
) {
    val controls: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(pointControlGap), verticalAlignment = Alignment.CenterVertically) {
            ReadingAction(
                label = if (expanded) "▴" else "▾",
                onClick = onExpand,
                description = if (expanded) "Collapse point $pointNumber" else "Expand point $pointNumber",
                modifier = Modifier.size(pointControlSize)
            )
            if (onOptions != null) {
                PointMoveArrow(pointNumber, up = true, onClick = onMoveUp)
                PointMoveArrow(pointNumber, up = false, onClick = onMoveDown)
                ReadingAction("⋮", onClick = onOptions, description = "Topic point options", modifier = Modifier.size(pointControlSize))
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep a useful heading width even with large text. All four targets stay together.
        if (onOptions != null && pointHeaderNeedsControlRow(maxWidth, LocalDensity.current.fontScale)) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = heading)
                Box(Modifier.align(Alignment.End).horizontalScroll(rememberScrollState())) { controls() }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                heading()
                controls()
            }
        }
    }
}

@Composable
private fun PointMoveArrow(pointNumber: Int, up: Boolean, onClick: (() -> Unit)?) {
    val color = if (up) adaptiveStatusColor(Color(0xFF006958), Color(0xFF79E8CB))
        else adaptiveStatusColor(Color(0xFF69399C), Color(0xFFE0BFFF))
    TextButton(
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
        modifier = Modifier.size(pointControlSize).semantics {
            contentDescription = if (up) "Move point $pointNumber up" else "Move point $pointNumber down"
        },
        shape = CircleShape,
        colors = ButtonDefaults.textButtonColors(contentColor = color),
        contentPadding = PaddingValues(0.dp)
    ) {
        val tint = LocalContentColor.current
        Canvas(Modifier.size(15.dp)) {
            val tip = Offset(center.x, size.height * (if (up) .12f else .88f))
            val wingY = tip.y + size.height * (if (up) .31f else -.31f)
            val stroke = 1.65.dp.toPx()
            drawLine(tint, tip, Offset(center.x, size.height - tip.y), stroke, StrokeCap.Round)
            drawLine(tint, tip, Offset(size.width * .19f, wingY), stroke, StrokeCap.Round)
            drawLine(tint, tip, Offset(size.width * .81f, wingY), stroke, StrokeCap.Round)
        }
    }
}

@Composable
private fun rememberTopicSelection(): TopicSelection {
    val scope = rememberCoroutineScope()
    return remember(scope) { TopicSelection(scope) }
}

private class TopicSelection(private val scope: CoroutineScope) {
    private var pending: Job? = null
    val isPending: Boolean get() = pending?.isActive == true

    fun afterFeedback(action: () -> Unit) {
        if (isPending) return
        if (!ValueAnimator.areAnimatorsEnabled()) {
            action()
            return
        }
        // Keep a row or dialog on screen long enough for its tap feedback to draw.
        pending = scope.launch {
            delay(120)
            action()
        }
    }

    fun cancel() {
        pending?.cancel()
    }
}

private val topicColors = listOf("WHITE", "RED", "YELLOW", "GREEN", "BLUE", "PURPLE")

/** Correct display-only rich text colors; saved formatting is never rewritten. */
private fun readableRichText(text: AnnotatedString, background: Color, fallback: Color): AnnotatedString {
    val builder = AnnotatedString.Builder(text.text)
    text.spanStyles.forEach { range ->
        val original = range.item.color
        var color = original
        if (original != Color.Unspecified) {
            val bg = background.copy(alpha = 1f).luminance()
            fun ratio(c: Color): Float {
                val lum = c.copy(alpha = 1f).luminance()
                return (maxOf(lum, bg) + .05f) / (minOf(lum, bg) + .05f)
            }
            color = original.copy(alpha = 1f)
            for (step in 1..10) {
                if (ratio(color) >= 4.5f) break
                color = lerp(original.copy(alpha = 1f), fallback, step / 10f)
            }
        }
        builder.addStyle(range.item.copy(color = color), range.start, range.end)
    }
    text.paragraphStyles.forEach { builder.addStyle(it.item, it.start, it.end) }
    return builder.toAnnotatedString()
}

@Composable
private fun topicCardColor(color: String): Color = when (color) {
    "RED" -> adaptiveStatusColor(Color(0xFFFFE5E5), Color(0xFF542C32))
    "YELLOW" -> adaptiveStatusColor(Color(0xFFFFF6CC), Color(0xFF4A3F22))
    "GREEN" -> adaptiveStatusColor(Color(0xFFE2F4E5), Color(0xFF244637))
    "BLUE" -> adaptiveStatusColor(Color(0xFFE2EEFF), Color(0xFF273D5E))
    "PURPLE" -> adaptiveStatusColor(Color(0xFFF0E5FF), Color(0xFF47355D))
    else -> readingCardColor()
}


@Composable
private fun MobileRichTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    label: String
) {
    var bold by remember { mutableStateOf(false) }
    var italic by remember { mutableStateOf(false) }
    var underline by remember { mutableStateOf(false) }
    var strike by remember { mutableStateOf(false) }
    var bullets by remember { mutableStateOf(false) }
    var font by remember { mutableStateOf<FontFamily?>(null) }
    var textColor by remember { mutableStateOf(Color.Unspecified) }

    OutlinedTextField(
        value = value,
        onValueChange = { proposed ->
            val hasTypingStyle = bold || italic || underline || strike ||
                font != null || textColor != Color.Unspecified
            val decoration = when {
                underline && strike -> TextDecoration.combine(
                    listOf(TextDecoration.Underline, TextDecoration.LineThrough)
                )
                underline -> TextDecoration.Underline
                strike -> TextDecoration.LineThrough
                else -> null
            }
            val typingStyle = if (hasTypingStyle) {
                SpanStyle(
                    fontWeight = FontWeight.Bold.takeIf { bold },
                    fontStyle = FontStyle.Italic.takeIf { italic },
                    textDecoration = decoration,
                    fontFamily = font,
                    color = textColor
                )
            } else null
            var next = TopicRichText.reconcileEdit(value, proposed, typingStyle)
            next = TopicRichText.continueBullets(value, next, bullets)
            onValueChange(next)
        },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Color(0xFFF7F8FA), unfocusedContainerColor = Color(0xFFF7F8FA),
            focusedTextColor = Color(0xFF172331), unfocusedTextColor = Color(0xFF172331),
            cursorColor = Color(0xFF28536B), focusedLabelColor = MaterialTheme.colorScheme.primary,
            unfocusedLabelColor = Color(0xFF425668)
        )
    )
    Text("Select text, then format:", style = MaterialTheme.typography.labelSmall)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = {
            val enabled = if (value.selection.collapsed) !bold else !TopicRichText.selectionIsBold(value)
            if (!value.selection.collapsed) onValueChange(TopicRichText.setBold(value, enabled))
            bold = enabled
        }) { Text(if (bold) "✓B" else "B", fontWeight = FontWeight.Bold) }
        TextButton(onClick = {
            val enabled = if (value.selection.collapsed) !italic else !TopicRichText.selectionIsItalic(value)
            if (!value.selection.collapsed) onValueChange(TopicRichText.setItalic(value, enabled))
            italic = enabled
        }) { Text(if (italic) "✓I" else "I", fontStyle = FontStyle.Italic) }
        TextButton(onClick = {
            val enabled = if (value.selection.collapsed) !underline else !TopicRichText.selectionIsUnderlined(value)
            if (!value.selection.collapsed) onValueChange(TopicRichText.setUnderline(value, enabled))
            underline = enabled
        }) { Text(if (underline) "✓U" else "U", textDecoration = TextDecoration.Underline) }
        TextButton(onClick = {
            val enabled = if (value.selection.collapsed) !strike else !TopicRichText.selectionIsStruck(value)
            if (!value.selection.collapsed) onValueChange(TopicRichText.setStrike(value, enabled))
            strike = enabled
        }) { Text(if (strike) "✓S" else "S", textDecoration = TextDecoration.LineThrough) }
        TextButton(onClick = {
            bullets = !bullets
            if (bullets) onValueChange(TopicRichText.bullets(value))
        }) { Text(if (bullets) "✓•" else "•") }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        TextButton(onClick = {
            font = FontFamily.Serif
            onValueChange(TopicRichText.apply(value, SpanStyle(fontFamily = font)))
        }) { Text(if (font == FontFamily.Serif) "✓S" else "S", fontFamily = FontFamily.Serif) }
        TextButton(onClick = {
            font = FontFamily.Monospace
            onValueChange(TopicRichText.apply(value, SpanStyle(fontFamily = font)))
        }) { Text(if (font == FontFamily.Monospace) "✓M" else "M", fontFamily = FontFamily.Monospace) }
        TextButton(onClick = {
            font = FontFamily.Cursive
            onValueChange(TopicRichText.apply(value, SpanStyle(fontFamily = font)))
        }) { Text(if (font == FontFamily.Cursive) "✓𝒮" else "𝒮", fontFamily = FontFamily.Cursive) }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        listOf(
            Color.Black,
            Color(0xFFC62828),
            Color(0xFF1565C0),
            Color(0xFF2E7D32),
            Color(0xFF6A1B9A)
        ).forEach { color ->
            val feedback = rememberTactileFeedback()
            Surface(
                onClick = {
                    feedback.activate {
                        textColor = color
                        onValueChange(TopicRichText.apply(value, SpanStyle(color = color)))
                    }
                },
                modifier = Modifier.size(32.dp).then(feedback.motion(CircleShape)),
                interactionSource = feedback.interactionSource,
                shape = CircleShape,
                color = color,
                border = BorderStroke(2.dp, Color.White)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (textColor == color) Text("✓", color = Color.White)
                }
            }
        }
    }
}

@Composable private fun InputDialog(title: String, label: String, value: String, onChange: (String) -> Unit, onCancel: () -> Unit, enabled: Boolean = true, error: String? = null, onSave: () -> Unit) =
    AlertDialog(onDismissRequest = onCancel, title = { Text(title) }, text = { Column { OutlinedTextField(value, onChange, label = { Text(label) }); error?.let { Text(it, color = MaterialTheme.colorScheme.error) } } }, confirmButton = { TextButton(enabled = enabled, onClick = onSave) { Text("Save") } }, dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } })

@Composable
private fun AttachmentPointDialog(
    draft: TopicAttachmentDraft,
    onChange: (TopicAttachmentDraft) -> Unit,
    onCancel: () -> Unit,
    onPick: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (draft.zipOnly) "Add ZIP archive" else "Add file or image") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draft.heading,
                    onValueChange = { onChange(draft.copy(heading = it)) },
                    label = { Text("Heading") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = draft.notes,
                    onValueChange = { onChange(draft.copy(notes = it)) },
                    label = { Text("Notes (optional)") },
                    minLines = 2,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
                draft.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = draft.heading.isNotBlank(), onClick = onPick) {
                Text(if (draft.zipOnly) "Choose ZIP" else "Choose file")
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}

@Composable private fun ThreeInputDialog(
    title: String,
    firstLabel: String,
    secondLabel: String,
    thirdLabel: String,
    first: String,
    second: String,
    third: String,
    onFirst: (String) -> Unit,
    onSecond: (String) -> Unit,
    onThird: (String) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit
) = AlertDialog(
    onDismissRequest = onCancel,
    title = { Text(title) },
    text = {
        Column {
            OutlinedTextField(first, onFirst, label = { Text(firstLabel) })
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(second, onSecond, label = { Text(secondLabel) })
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(third, onThird, label = { Text(thirdLabel) })
        }
    },
    confirmButton = { TextButton(onClick = onSave) { Text("Save") } },
    dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
)

private data class TopicFolderAction(val sourceId: String, val copy: Boolean)

@Composable
private fun TopicFolderTransferDialog(
    library: TopicLibrary,
    action: TopicFolderAction,
    onDismiss: () -> Unit,
    onTransfer: suspend (String?) -> Result<Unit>,
    onTransferred: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val folders = remember(library) { library.folderNodes() }
    val excluded = remember(folders, action.sourceId) { TopicFolderTree.subtreeIds(folders, action.sourceId) }
    var destinationId by remember(action) { mutableStateOf<String?>(null) }
    var busy by remember(action) { mutableStateOf(false) }
    var failure by remember(action) { mutableStateOf<String?>(null) }
    val destination = library.groups.firstOrNull { it.id == destinationId }
    val children = library.childGroupsByName(destinationId).filterNot { it.id in excluded }
    val validation = TopicFolderTree.destinationError(folders, action.sourceId, destinationId, action.copy)
    val source = library.groups.firstOrNull { it.id == action.sourceId }
    val verb = if (action.copy) "Copy" else "Move"
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("$verb folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                source?.let { Text("$verb ${it.name} and its contents.") }
                Text(TopicFolderTree.path(folders, destinationId), fontWeight = FontWeight.SemiBold)
                if (destinationId != null) {
                    TextButton(enabled = !busy, onClick = {
                        destinationId = destination?.parentId
                        failure = null
                    }) { Text("← Up one folder") }
                }
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(children, key = { it.id }) { child ->
                        TextButton(
                            enabled = !busy,
                            onClick = { destinationId = child.id; failure = null },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("📁 ${child.name}") }
                    }
                }
                (failure ?: validation)?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = validation == null && !busy, onClick = {
                val target = destinationId
                failure = null
                busy = true
                scope.launch {
                    onTransfer(target).onSuccess { onTransferred() }.onFailure { error ->
                        PhoneStorageFeedback.report(context, error)
                        failure = error.message ?: "Could not ${verb.lowercase()} this folder."
                    }
                    busy = false
                }
            }) { Text(if (busy) if (action.copy) "Copying…" else "Moving…" else "$verb here") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } }
    )
}

private fun groupPath(library: TopicLibrary, group: TopicGroup): String {
    val names = mutableListOf(group.name)
    var parent = group.parentId
    while (parent != null) {
        val value = library.groups.firstOrNull { it.id == parent } ?: break
        names.add(0, value.name); parent = value.parentId
    }
    return names.joinToString(" › ")
}

private fun isImageFile(file: java.io.File): Boolean =
    file.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")

private fun decodeThumbnail(file: java.io.File): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    var sample = 1
    while (bounds.outWidth / sample > 256 || bounds.outHeight / sample > 256) sample *= 2
    return BitmapFactory.decodeFile(
        file.absolutePath,
        BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
    )
}

private fun formatTopicTime(valueMs: Long): String {
    val totalSeconds = valueMs.coerceAtLeast(0L) / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}

private fun topicSearchMatches(item: TopicItem?, note: SavedVoiceNote?, query: String): Boolean {
    val searchable = listOfNotNull(
        item?.title,
        item?.text,
        item?.additionalNotes,
        item?.takeIf { it.type == TopicLibraryRepository.TYPE_ATTACHMENT }?.attachmentDisplayName(),
        item?.target,
        note?.sourceApp,
        note?.title,
        note?.module,
        note?.chapter,
        note?.author,
        note?.transcript
    ).joinToString("\n")
    return wildcardSearchMatches(query, searchable)
}

private fun wildcardSearchMatches(query: String, text: String): Boolean {
    val parts = query.trim().split('*').filter(String::isNotBlank)
    if (parts.isEmpty()) return true
    var from = 0
    parts.forEach { part ->
        val found = text.indexOf(part, startIndex = from, ignoreCase = true)
        if (found < 0) return false
        from = found + part.length
    }
    return true
}

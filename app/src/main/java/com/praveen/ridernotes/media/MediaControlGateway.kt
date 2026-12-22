package com.praveen.ridernotes.media

import android.content.ComponentName
import android.content.Context
import android.app.Notification
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Bundle
import android.os.Build
import android.view.KeyEvent
import android.service.notification.StatusBarNotification
import com.praveen.ridernotes.call.CallControlGateway
import com.praveen.ridernotes.input.ButtonEvent
import com.praveen.ridernotes.input.ButtonEventStore
import com.praveen.ridernotes.recording.ControlAction
import com.praveen.ridernotes.recording.ControlLease
import com.praveen.ridernotes.recording.ControlOperation
import com.praveen.ridernotes.recording.ControlOwner
import com.praveen.ridernotes.recording.ControlOwnership
import com.praveen.ridernotes.recording.ControlPhase
import com.praveen.ridernotes.recording.HandsFreeSession
import com.praveen.ridernotes.recording.PlaybackStartConfirmation
import com.praveen.ridernotes.recording.RecordingController
import com.praveen.ridernotes.recording.PhoneSpeakerRoute
import com.praveen.ridernotes.recording.SpeakerMediaState
import com.praveen.ridernotes.recording.SavedVoiceNoteRepository
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

object MediaControlGateway {
    @Volatile var notificationAccessConnected: Boolean = false

    private const val SEEK_STEP_MS = 10_000L
    private const val LINK_GRACE_MS = 12_000L
    private const val HANDS_FREE_LATE_PAUSE_WAIT_MS = 1_000L
    private const val HANDS_FREE_LATE_PAUSE_POLL_MS = 75L
    private const val VOLUME_CONFIRMATION_TIMEOUT_MS = 1_200L
    private const val VOLUME_CONFIRMATION_POLL_MS = 75L
    private const val TIMED_REWIND_CONFIRMATION_POLL_MS = 75L
    private val lastKnownPlayingAt = ConcurrentHashMap<String, Long>()
    private val linkedPlaybackBySession = ConcurrentHashMap<MediaSession.Token, LinkedPlaybackObservation>()

    fun isSupportedPackage(packageName: String?): Boolean =
        packageName != null && androidMediaSourceNames.containsKey(packageName)

    private fun isMediaApp(context: Context, pkg: String): Boolean =
        pkg != context.packageName && pkg != "com.android.systemui"
    private val notificationTextByPackage =
        ConcurrentHashMap<String, List<String>>()
    private val notificationLinkEntriesByPackage =
        ConcurrentHashMap<String, List<Pair<String, String>>>()

    data class Result(val successful: Boolean, val message: String)

    internal enum class VoicePlaybackStatus { SUCCESS, NO_MEDIA, ACCESS_REQUIRED, UNSUPPORTED, FAILED }

    internal data class VoicePlaybackResult(
        val status: VoicePlaybackStatus,
        val message: String,
        val volumeChanged: Boolean? = null,
        val diagnostic: String? = null
    )

    internal sealed interface VoicePlaybackTarget {
        data class Available(
            val media: VoiceCommandMedia,
            val wasPlaying: Boolean
        ) : VoicePlaybackTarget

        data class Unavailable(val result: VoicePlaybackResult) : VoicePlaybackTarget
    }

    internal enum class VoiceRewindAction { SEEK, UNSUPPORTED }

    internal sealed interface TimedRewindRequest {
        data class Ready(
            val target: VoicePlaybackTarget.Available,
            val lease: ControlLease,
            val plan: TimedSeekPlan,
            val packageName: String,
            val appName: String
        ) : TimedRewindRequest

        data class Unavailable(val result: VoicePlaybackResult) : TimedRewindRequest
    }

    internal data class HandsFreeMediaHold(
        val target: VoicePlaybackTarget,
        val pauseRequested: Boolean,
        val pauseFailure: VoicePlaybackResult?,
        val pauseAcknowledgable: Boolean
    )

    data class MediaIdentity(
        val packageName: String,
        val appName: String,
        val title: String,
        val author: String?,
        val isPlaying: Boolean
    )

    data class VoiceNoteMediaContext(
        val packageName: String?,
        val appName: String?,
        val title: String?,
        val module: String?,
        val subtitle: String?,
        val author: String?,
        val playbackPositionMs: Long?,
        val sourceUrl: String?,
        val wasPlaying: Boolean
    ) {
        val isStandalone: Boolean get() = packageName == null
    }

    internal data class VoiceCommandMedia(
        val session: MediaSession.Token,
        val item: VoiceMediaItem?
    ) {
        fun matches(current: VoiceCommandMedia): Boolean =
            session == current.session && (item == null || hasSameItem(current))

        fun hasSameItem(current: VoiceCommandMedia): Boolean =
            session == current.session && item != null && current.item != null && item.matches(current.item)
    }

    internal data class VoiceMediaItem(
        val itemId: String?,
        val queueId: Long?,
        val title: String?,
        val subtitle: String?
    ) {
        fun matches(current: VoiceMediaItem): Boolean = when {
            itemId != null && current.itemId != null ->
                itemId == current.itemId && (queueId == null || current.queueId == null || queueId == current.queueId)
            queueId != null && current.queueId != null -> queueId == current.queueId
            else -> title != null && title == current.title && subtitle == current.subtitle
        }
    }

    internal data class LinkedPlaybackObservation(val lastPlayingAt: Long, val pausedAt: Long? = null) {
        fun observePause(positionUpdatedAt: Long, now: Long): LinkedPlaybackObservation =
            if (pausedAt != null) this else copy(
                pausedAt = positionUpdatedAt.takeIf { it in lastPlayingAt..now } ?: lastPlayingAt
            )

        fun isWithinPauseGrace(now: Long): Boolean =
            pausedAt?.let { now - it in 0L..LINK_GRACE_MS } == true
    }

    @Volatile
    private var voiceNoteContext: VoiceNoteMediaContext? = null
    @Volatile
    private var voiceNoteCommandMedia: VoiceCommandMedia? = null
    internal enum class HandsFreeNoteRoute {
        PHONE_SPEAKER, OTHER;

        fun acceptsOutput(local: Boolean) = this != PHONE_SPEAKER || local

        // The controller and item have already been matched. A stopped item,
        // another active player or a switch away from the speaker ends our hold.
        fun shouldRestore(state: Int?, local: Boolean, anotherPlaying: Boolean) =
            state == PlaybackState.STATE_PAUSED && acceptsOutput(local) && !anotherPlaying
    }

    private var handsFreeNoteRoute: HandsFreeNoteRoute? = null
    private val resumeHandler by lazy { Handler(Looper.getMainLooper()) }
    private var pendingVoiceNoteResume: VoiceNoteResume? = null
    private var resumeApplicationContext: Context? = null
    private val resumeOwnershipListener by lazy {
        ControlOwnership.addListener { state ->
            if (state.lease == null) resumeHandler.post {
                // Input reservations and announcements can outlive a resume timer.
                // Retry only after their owner has actually released the operation.
                if (ControlOwnership.snapshot.lease == null) {
                    resumeApplicationContext?.let(::scheduleVoiceNoteResume)
                }
            }
        }
    }

    private class VoiceNoteResume(
        val packageName: String,
        val appName: String?,
        val firstDelayMs: Long,
        val commandMedia: VoiceCommandMedia?,
        val restoreHandsFreeHold: Boolean = false,
        val noteRoute: HandsFreeNoteRoute? = null,
        val wakeLease: ControlLease? = null
    ) {
        var nextAttempt = 1
        var scheduled: Runnable? = null
    }

    /** Read-only. A controllable player can be paused, buffering, connecting or casting. */
    internal fun hasPlayingLocalSession(context: Context): Boolean? = runCatching {
        val manager = context.getSystemService(MediaSessionManager::class.java)
        val listener = ComponentName(context, RiderNotificationListenerService::class.java)
        manager.getActiveSessions(listener).any { controller ->
            isMediaApp(context, controller.packageName) &&
                isLocalPlayback(controller.playbackState?.state, controller.playbackInfo?.playbackType)
        }
    }.getOrNull()

    internal fun isLocalPlayback(state: Int?, type: Int?): Boolean =
        state == PlaybackState.STATE_PLAYING && type == MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL

    internal fun snapshotVoiceCommandMedia(context: Context): VoiceCommandMedia? = runCatching {
        findControllers(context)
            .filter { isMediaApp(context, it.packageName) && isPlayingState(it.playbackState) }
            .maxByOrNull(::priority)
            ?.let { controller ->
                observeLinkedPlayback(controller, controller.playbackState)
                snapshotVoiceMedia(controller)
            }
    }.getOrNull()

    internal fun prepareForVoiceNote(
        context: Context,
        forceStandalone: Boolean = false,
        voiceCommandMedia: VoiceCommandMedia? = null,
        voiceControlled: Boolean = false,
        speakerAnchor: VoiceCommandMedia? = null,
        handsFree: Boolean = false
    ): VoiceNoteMediaContext {
        voiceNoteCommandMedia = null
        handsFreeNoteRoute = null
        val route = when {
            forceStandalone -> null
            speakerAnchor != null -> HandsFreeNoteRoute.PHONE_SPEAKER
            handsFree -> HandsFreeNoteRoute.OTHER
            else -> null
        }
        val wakeAnchor = if (route == null) null else speakerAnchor ?: voiceCommandMedia
        val controller = if (forceStandalone) null else if (route != null && wakeAnchor != null) {
            // Either transient focus on a headset or our speaker pause can
            // outlast the recent-play grace. Keep the exact pre-cue item.
            val controllers = findControllers(context)
            val same = controllers.firstOrNull {
                isMediaApp(context, it.packageName) && wakeAnchor.hasSameItem(snapshotVoiceMedia(it)) &&
                    isVoicePlaybackState(it.playbackState) &&
                    route.acceptsOutput(it.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL)
            }
            check(same != null && !hasOtherPlayingSession(context, controllers, same)) {
                "The media item changed before recording"
            }
            same
        } else try {
            // A paused or stale session must not turn a spontaneous thought
            // into a media-linked recording.
            val controllers = findControllers(context).filter { isMediaApp(context, it.packageName) }
            val voiceController = if (voiceControlled) {
                controllers.asSequence().filter { isPlayingState(it.playbackState) }.maxByOrNull(::priority)
                    ?: voiceCommandMedia?.let { anchor ->
                        controllers.firstOrNull {
                            it.sessionToken == anchor.session && anchor.hasSameItem(snapshotVoiceMedia(it)) &&
                                isEligibleForLinkedRecording(it, voiceControlled = true)
                        }
                    }
            } else {
                null
            }
            voiceController ?: controllers.asSequence()
                .filter { session -> isEligibleForLinkedRecording(session, voiceControlled) }
                .maxByOrNull(::priority)
        } catch (_: Exception) {
            // Standalone recording must work without notification access too.
            null
        }

        if (controller == null) {
            return VoiceNoteMediaContext(
                packageName = null,
                appName = null,
                title = null,
                module = null,
                subtitle = null,
                author = null,
                playbackPositionMs = null,
                sourceUrl = null,
                wasPlaying = false
            )
                .also { voiceNoteContext = it }
        }

        val state = controller.playbackState
        val currentlyPlaying = isPlayingState(state)
        val commandMedia = if (voiceControlled) snapshotVoiceMedia(controller) else null
        // The command recognizer or assistant can briefly pause the same item before capture.
        val pausedAtHandoff = state?.state == PlaybackState.STATE_PAUSED && commandMedia != null &&
            voiceCommandMedia?.hasSameItem(commandMedia) == true
        if (wakeAnchor != null) check(commandMedia != null && wakeAnchor.hasSameItem(commandMedia) && isVoicePlaybackState(state))
        val wasPlaying = currentlyPlaying || pausedAtHandoff || wakeAnchor != null
        val metadata = controller.metadata
        val (mediaTitle, mediaModule, mediaChapter, mediaAuthor) = mediaFields(
            controller.packageName,
            metadata,
            notificationTextByPackage[controller.packageName].orEmpty()
        )
        if (controller.packageName == "org.coursera.android") {
            val diagnostic = (
                metadataTextEntries(metadata) +
                    notificationTextByPackage[controller.packageName].orEmpty()
                        .mapIndexed { index, value -> "notification.$index" to value }
                )
                .distinctBy { it.first to it.second }
                .joinToString(" | ") { (key, value) -> "$key=${value.take(120)}" }
                .take(1_200)
            ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    "Coursera metadata: course=${mediaTitle.orEmpty()}, " +
                        "module=${mediaModule.orEmpty()}, " +
                        "chapter=${mediaChapter.orEmpty()}, " +
                        "university=${mediaAuthor.orEmpty()}; raw=[$diagnostic]",
                    true
                )
            )
        }
        if (controller.packageName in UDEMY_PACKAGES) {
            val diagnostic = (
                metadataTextEntries(metadata) +
                    notificationTextByPackage[controller.packageName].orEmpty()
                        .mapIndexed { index, value -> "notification.$index" to value }
                )
                .distinctBy { it.first to it.second }
                .joinToString(" | ") { (key, value) -> "$key=${value.take(120)}" }
                .take(1_200)
            ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    "Udemy metadata: course=${mediaTitle.orEmpty()}, " +
                        "module=${mediaModule.orEmpty()}, " +
                        "chapter=${mediaChapter.orEmpty()}, " +
                        "instructor=${mediaAuthor.orEmpty()}; raw=[$diagnostic]",
                    true
                )
            )
        }
        val metadataEntries = (
            mediaLinkEntries(controller, metadata) +
                notificationLinkEntriesByPackage[controller.packageName].orEmpty()
            ).distinctBy { it.first to it.second }
        val metadataSourceUrl = YouTubeSourceLink.fromMetadata(
            controller.packageName,
            metadataEntries
        )
        observeTemporarySharedLink(
            context = context,
            controller = controller,
            title = mediaTitle,
            author = mediaAuthor,
            recordingRequested = metadataSourceUrl == null
        )
        val sharedSourceUrl = if (metadataSourceUrl == null) {
            SharedMediaLinkStore.find(
                context,
                controller.packageName,
                mediaTitle,
                mediaAuthor
            )
        } else {
            null
        }
        val sourceApp = appLabel(context, controller.packageName)
        val reusableSourceUrl = if (
            metadataSourceUrl == null &&
            sharedSourceUrl == null &&
            YouTubeSourceLink.isSupportedSourceApp(sourceApp)
        ) {
            SavedVoiceNoteRepository.findReusableSourceUrl(
                context = context,
                sourceApp = sourceApp,
                title = mediaTitle,
                author = mediaAuthor
            )
        } else {
            null
        }
        val sourceUrl = metadataSourceUrl ?: sharedSourceUrl ?: reusableSourceUrl
        if (sharedSourceUrl != null) {
            ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    "Matched shared link for current ${appLabel(context, controller.packageName)} " +
                        "title and channel",
                    true
                )
            )
        }
        if (reusableSourceUrl != null) {
            ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    "Reused the saved link for the same $sourceApp title and channel",
                    true
                )
            )
        }
        if (sourceUrl != null && YouTubeSourceLink.isSupportedSourceApp(sourceApp)) {
            SavedVoiceNoteRepository.applySourceUrlToMatchingNotes(
                context = context,
                sourceApp = sourceApp,
                title = mediaTitle,
                author = mediaAuthor,
                sourceUrl = sourceUrl
            )
        }
        if (
            controller.packageName in setOf(
                YouTubeSourceLink.YOUTUBE_PACKAGE,
                YouTubeSourceLink.YOUTUBE_MUSIC_PACKAGE
            ) && sourceUrl == null
        ) {
            val diagnostic = metadataEntries.joinToString(" | ") { (key, value) ->
                "$key=${value.take(120)}"
            }.take(1_000)
            ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    "YouTube link unavailable; media metadata=[$diagnostic]",
                    false
                )
            )
        }
        val noteContext = VoiceNoteMediaContext(
            packageName = controller.packageName,
            appName = sourceApp,
            title = mediaTitle,
            module = mediaModule,
            subtitle = mediaChapter,
            author = mediaAuthor,
            playbackPositionMs = state?.let(::estimatedPosition),
            sourceUrl = sourceUrl,
            wasPlaying = wasPlaying
        )
        // Metadata and source lookup can race a chapter change. Check again
        // before taking responsibility for pausing or resuming this item.
        if (wakeAnchor != null) check(wakeAnchor.hasSameItem(snapshotVoiceMedia(controller)))
        voiceNoteContext = noteContext
        voiceNoteCommandMedia = commandMedia
        handsFreeNoteRoute = route

        // The speaker guard uses PAUSE only, never a delayed toggle.
        if (currentlyPlaying && speakerAnchor == null) {
            if (supports(controller, PlaybackState.ACTION_PAUSE)) {
                controller.transportControls.pause()
            } else {
                val keyCode = if (wakeAnchor != null || (voiceControlled && state?.state != PlaybackState.STATE_PLAYING)) {
                    KeyEvent.KEYCODE_MEDIA_PAUSE
                } else {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                }
                dispatchMediaKey(controller, keyCode)
            }
        }
        return noteContext
    }

    private fun snapshotVoiceMedia(controller: MediaController): VoiceCommandMedia {
        val description = controller.metadata?.description
        val itemId = description?.mediaId?.takeIf(String::isNotBlank)
        val title = description?.title?.toString()?.takeIf(String::isNotBlank)
        val queueId = controller.playbackState?.activeQueueItemId?.takeIf { it >= 0L }
        val item = if (itemId == null && title == null && queueId == null) null else VoiceMediaItem(
            itemId, queueId, title, description?.subtitle?.toString()
        )
        return VoiceCommandMedia(controller.sessionToken, item)
    }

    fun currentVoiceNoteContext(): VoiceNoteMediaContext? = voiceNoteContext

    /** A reversible pause is allowed only on the confirmed phone speaker and
     * the same identifiable, previously playing local item. No global media keys.
     * The input lease keeps the deferred resume from running during commands,
     * retries or recording. Explicit playback choices supersede it as usual. */
    internal fun checkSpeakerMedia(
        context: Context, lease: ControlLease, target: VoicePlaybackTarget?,
        requestPause: Boolean, duringWake: Boolean
    ): SpeakerMediaState {
        val manager = context.getSystemService(AudioManager::class.java)
        if (lease.owner != ControlOwner.HANDS_FREE || !ControlOwnership.isCurrent(lease))
            return SpeakerMediaState.ROUTE_CHANGED
        if (PhoneSpeakerRoute.selectedIds(context, manager) == null) return PhoneSpeakerRoute.missingSelection(manager)
        if (target !is VoicePlaybackTarget.Available || !target.wasPlaying || target.media.item == null)
            return SpeakerMediaState.UNAVAILABLE
        var observed = SpeakerMediaState.UNAVAILABLE
        withVoicePlayback(context, target, rejectCompetingPlayback = true) { controller, state, selected ->
            if (controller.playbackInfo?.playbackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL)
                return@withVoicePlayback noVoiceMedia()
            observed = if (state.state == PlaybackState.STATE_PAUSED)
                SpeakerMediaState.PAUSED else SpeakerMediaState.PLAYING
            if (requestPause && observed == SpeakerMediaState.PLAYING &&
                ControlOwnership.isCurrent(lease) && PhoneSpeakerRoute.selectedIds(context, manager) != null) {
                val sent = if (state.actions and PlaybackState.ACTION_PAUSE != 0L) {
                    controller.transportControls.pause()
                    true
                } else dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PAUSE)
                if (sent && duringWake) {
                    pendingVoiceNoteResume?.scheduled?.let(resumeHandler::removeCallbacks)
                    pendingVoiceNoteResume = VoiceNoteResume(controller.packageName, null, 0L,
                        selected.media, noteRoute = HandsFreeNoteRoute.PHONE_SPEAKER, wakeLease = lease)
                    scheduleVoiceNoteResume(context)
                }
            }
            VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
        }
        return observed
    }

    fun currentYouTubeIdentity(context: Context): MediaIdentity? {
        val controller = runCatching {
            findControllers(context)
                .asSequence()
                .filter {
                    it.packageName == YouTubeSourceLink.YOUTUBE_PACKAGE ||
                        it.packageName == YouTubeSourceLink.YOUTUBE_MUSIC_PACKAGE
                }
                .maxWithOrNull(
                    compareBy<MediaController> { priority(it) }
                        .thenBy { lastKnownPlayingAt[it.packageName] ?: 0L }
                )
        }.getOrNull() ?: return null

        val (title, _, _, author) = mediaFields(
            controller.packageName,
            controller.metadata,
            notificationTextByPackage[controller.packageName].orEmpty()
        )
        return MediaIdentity(
            packageName = controller.packageName,
            appName = appLabel(context, controller.packageName),
            title = title?.takeIf { it.isNotBlank() } ?: return null,
            author = author,
            isPlaying = isPlayingState(controller.playbackState)
        )
    }

    fun ensureVoiceNoteMediaPaused(context: Context): Boolean {
        val savedContext = voiceNoteContext ?: return true
        val commandMedia = voiceNoteCommandMedia
        if (savedContext.packageName == null || (!savedContext.wasPlaying && commandMedia == null)) return true

        val controller = try {
            val controllers = findControllers(context)
            val selected = controllers.firstOrNull {
                it.packageName == savedContext.packageName &&
                    (commandMedia == null || commandMedia.matches(snapshotVoiceMedia(it)))
            } ?: return false
            if (handsFreeNoteRoute != null && hasOtherPlayingSession(context, controllers, selected)) return false
            selected
        } catch (_: Exception) {
            null
        } ?: return false

        val state = controller.playbackState
        if (commandMedia != null && !isVoicePlaybackState(state)) return false
        if (!isPlayingState(state)) return true

        if (supports(controller, PlaybackState.ACTION_PAUSE)) {
            controller.transportControls.pause()
        } else {
            dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PAUSE)
        }
        if (commandMedia != null && !savedContext.wasPlaying) {
            voiceNoteContext = savedContext.copy(wasPlaying = true)
        }
        return false
    }

    fun observeActivePlayback(context: Context) {
        runCatching {
            findControllers(context)
                .filter { isMediaApp(context, it.packageName) }
                .forEach { controller ->
                    observeLinkedPlayback(controller, controller.playbackState)
                    if (controller.packageName == YouTubeSourceLink.YOUTUBE_PACKAGE ||
                        controller.packageName == YouTubeSourceLink.YOUTUBE_MUSIC_PACKAGE
                    ) {
                        val (title, _, _, author) = mediaFields(
                            controller.packageName,
                            controller.metadata,
                            notificationTextByPackage[controller.packageName].orEmpty()
                        )
                        observeTemporarySharedLink(context, controller, title, author)
                    }
                }
        }
    }

    private fun observeTemporarySharedLink(
        context: Context,
        controller: MediaController,
        title: String?,
        author: String?,
        recordingRequested: Boolean = false
    ) {
        val observation = if (recordingRequested) {
            SharedMediaLinkStore.bindForRecording(
                context = context,
                packageName = controller.packageName,
                title = title,
                author = author
            )
        } else {
            SharedMediaLinkStore.observe(
                context = context,
                packageName = controller.packageName,
                title = title,
                author = author,
                isPlaying = isPlayingState(controller.playbackState)
            )
        }
        when (observation) {
            SharedMediaLinkStore.Observation.BOUND -> {
                val sourceApp = appLabel(context, controller.packageName)
                SharedMediaLinkStore.find(
                    context = context,
                    packageName = controller.packageName,
                    title = title,
                    author = author
                )?.let { sourceUrl ->
                    SavedVoiceNoteRepository.applySourceUrlToMatchingNotes(
                        context = context,
                        sourceApp = sourceApp,
                        title = title,
                        author = author,
                        sourceUrl = sourceUrl
                    )
                }
                ButtonEventStore.record(
                    ButtonEvent.mediaResult(
                        "Shared link attached temporarily to current $sourceApp item",
                        true
                    )
                )
            }
            SharedMediaLinkStore.Observation.CLEARED -> ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    "Cleared temporary ${appLabel(context, controller.packageName)} link " +
                        "after the title changed; saved recording links were preserved",
                    true
                )
            )
            else -> Unit
        }
    }

    fun updateNotificationMetadata(sbn: StatusBarNotification) {
        if (sbn.packageName == "com.praveen.ridernotes") return
        val extras = sbn.notification.extras
        val values = buildList {
            listOf(
                Notification.EXTRA_TITLE,
                Notification.EXTRA_TITLE_BIG,
                Notification.EXTRA_TEXT,
                Notification.EXTRA_BIG_TEXT,
                Notification.EXTRA_SUB_TEXT,
                Notification.EXTRA_INFO_TEXT,
                Notification.EXTRA_SUMMARY_TEXT
            ).forEach { key ->
                extras.getCharSequence(key)
                    ?.toString()
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::add)
            }
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                .orEmpty()
                .map { it.toString().trim() }
                .filter { it.isNotBlank() }
                .forEach(::add)
        }.distinct()
        if (values.isNotEmpty()) {
            notificationTextByPackage[sbn.packageName] = values
        } else {
            notificationTextByPackage.remove(sbn.packageName)
        }
        val linkEntries = bundleTextEntries(extras, "notification.extra")
        if (linkEntries.isNotEmpty()) {
            notificationLinkEntriesByPackage[sbn.packageName] = linkEntries
        } else {
            notificationLinkEntriesByPackage.remove(sbn.packageName)
        }
    }

    fun removeNotificationMetadata(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.praveen.ridernotes") {
            notificationTextByPackage.remove(sbn.packageName)
            notificationLinkEntriesByPackage.remove(sbn.packageName)
        }
    }

    fun clearNotificationMetadata() {
        notificationTextByPackage.clear()
        notificationLinkEntriesByPackage.clear()
    }

    fun finishVoiceNote(
        context: Context,
        delayMs: Long = 1_500L,
        deferForCall: Boolean = false
    ) {
        val savedContext = voiceNoteContext
        val commandMedia = voiceNoteCommandMedia
        val noteRoute = handsFreeNoteRoute
        handsFreeNoteRoute = null
        voiceNoteContext = null
        voiceNoteCommandMedia = null
        if (savedContext?.wasPlaying == true && savedContext.packageName != null &&
            (commandMedia == null || commandMedia.item != null)
        ) {
            pendingVoiceNoteResume?.scheduled?.let { resumeHandler.removeCallbacks(it) }
            pendingVoiceNoteResume = VoiceNoteResume(savedContext.packageName, savedContext.appName, delayMs,
                commandMedia, noteRoute = noteRoute)
        }
        if (!deferForCall) scheduleVoiceNoteResume(context)
    }

    /**
     * Consume the completed note's original media target for an explicit command.
     * Null means the note was standalone. Missing/stale targets remain unavailable;
     * they must never fall back to another app's current media session.
     */
    internal fun finishVoiceNoteForCommand(lease: ControlLease): VoicePlaybackTarget? {
        val control = ControlOwnership.snapshot
        if (control.lease != lease || lease.owner != ControlOwner.HANDS_FREE ||
            control.operation != ControlOperation.RECORDING || control.phase != ControlPhase.FINISHING) {
            return VoicePlaybackTarget.Unavailable(playbackOwnershipFailure())
        }
        val savedContext = voiceNoteContext
        val media = voiceNoteCommandMedia
        handsFreeNoteRoute = null
        voiceNoteContext = null
        voiceNoteCommandMedia = null
        val pending = pendingVoiceNoteResume
        pendingVoiceNoteResume = null
        pending?.scheduled?.let(resumeHandler::removeCallbacks)
        if (savedContext?.isStandalone == true) return null
        if (savedContext == null || media?.item == null) {
            return VoicePlaybackTarget.Unavailable(noVoiceMedia())
        }
        return VoicePlaybackTarget.Available(media, savedContext.wasPlaying)
    }

    private fun scheduleVoiceNoteResume(context: Context) {
        resumeApplicationContext = context.applicationContext
        resumeOwnershipListener
        val resume = pendingVoiceNoteResume ?: return
        if (resume.scheduled != null || recordingBlocksMediaResume()) return
        val appContext = context.applicationContext
        val callback = Runnable {
            if (pendingVoiceNoteResume !== resume) return@Runnable
            resume.scheduled = null
            // A new recording can start during the delay after the previous announcement.
            if (recordingBlocksMediaResume() || CallControlGateway.hasOngoingCall(appContext)) return@Runnable
            val attempt = resume.nextAttempt
            val finalAttempt = attempt == 3
            val finished = attemptVoiceNoteResume(appContext, resume, attempt, finalAttempt)
            if (finalAttempt || (resume.commandMedia != null && finished)) {
                pendingVoiceNoteResume = null
            } else {
                resume.nextAttempt++
                scheduleVoiceNoteResume(appContext)
            }
        }
        resume.scheduled = callback
        resumeHandler.postDelayed(callback, if (resume.nextAttempt == 1) resume.firstDelayMs else 1_500L)
    }

    private fun recordingBlocksMediaResume(performingPlayback: ControlLease? = null): Boolean =
        (ControlOwnership.snapshot.lease != null &&
            (performingPlayback == null || !ControlOwnership.allows(
                performingPlayback.owner, ControlAction.PLAYBACK, performingPlayback
            ))) || RecordingController.isRecordingOrStarting ||
            RecordingController.isFinishingRecording ||
            RecordingController.hasDeferredStart()

    private fun attemptVoiceNoteResume(
        context: Context,
        resume: VoiceNoteResume,
        attempt: Int,
        finalAttempt: Boolean
    ): Boolean {
        val commandMedia = resume.commandMedia
        try {
            val controllers = findControllers(context)
            val controller = controllers.firstOrNull {
                it.packageName == resume.packageName &&
                    (commandMedia == null || commandMedia.hasSameItem(snapshotVoiceMedia(it)))
            }
            if (controller == null) {
                // A missing session can be transient after a mic handoff.
                // A replacement chapter or a different playing session is definitive.
                if (resume.noteRoute != null && controllers.any {
                        (commandMedia != null && it.sessionToken == commandMedia.session &&
                            snapshotVoiceMedia(it).item != null) ||
                            (isMediaApp(context, it.packageName) && isPlayingState(it.playbackState))
                    }) return true
                ButtonEventStore.record(
                    ButtonEvent.mediaResult(
                        "Media resume attempt $attempt: " +
                            "${resume.appName ?: resume.packageName} session unavailable",
                        false
                    )
                )
                return false
            }

            if (resume.noteRoute != null) {
                if (resume.noteRoute == HandsFreeNoteRoute.PHONE_SPEAKER) {
                    val manager = context.getSystemService(AudioManager::class.java)
                    if (PhoneSpeakerRoute.selectedIds(context, manager) == null)
                        return PhoneSpeakerRoute.missingSelection(manager) != SpeakerMediaState.ROUTE_PENDING
                }
                if (!resume.noteRoute.shouldRestore(
                        controller.playbackState?.state,
                        controller.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL,
                        hasOtherPlayingSession(context, controllers, controller)
                    )) return true
                // Dispatch only once. A later manual Pause must win.
                if (!supports(controller, PlaybackState.ACTION_PLAY))
                    return dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PLAY)
                controller.transportControls.play()
                return true
            }
            if (resume.restoreHandsFreeHold) {
                val state = controller.playbackState ?: return false
                if (state.state != PlaybackState.STATE_PAUSED ||
                    hasOtherPlayingSession(context, controllers, controller)
                ) return true
                return sendVoicePlaybackCommand(controller, state, playing = true) == VoicePlaybackStatus.SUCCESS
            }

            val alreadyPlaying = when (controller.playbackState?.state) {
                PlaybackState.STATE_PLAYING,
                PlaybackState.STATE_BUFFERING,
                PlaybackState.STATE_CONNECTING -> true
                else -> false
            }
            if (alreadyPlaying) {
                ButtonEventStore.record(
                    ButtonEvent.mediaResult(
                        "Media resumed: ${resume.appName ?: resume.packageName}",
                        true
                    )
                )
                return true
            }

            if (supports(controller, PlaybackState.ACTION_PLAY)) {
                controller.transportControls.play()
            } else {
                // PLAY is idempotent; unlike PLAY_PAUSE it cannot accidentally
                // pause media that recovered between retries.
                dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PLAY)
            }
            ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    "Media resume command sent to " +
                        "${resume.appName ?: resume.packageName} " +
                        "(attempt $attempt${if (finalAttempt) ", final" else ""})",
                    true
                )
            )
        } catch (error: Exception) {
            ButtonEventStore.record(
                ButtonEvent.mediaResult(
                    "Media resume attempt $attempt failed: ${error.javaClass.simpleName}",
                    false
                )
            )
        }
        return false
    }

    fun resumeDeferredAfterCall(context: Context) {
        scheduleVoiceNoteResume(context)
    }

    internal fun resumeAfterRecording(context: Context) {
        scheduleVoiceNoteResume(context)
    }

    fun togglePlayPause(context: Context): Result = manualPlaybackResult { togglePlayPauseUnchecked(context) }

    internal fun togglePlayPause(context: Context, lease: ControlLease): Result =
        ownedPlaybackResult(lease) { togglePlayPauseUnchecked(context) }

    private fun togglePlayPauseUnchecked(context: Context): Result {
        val controller = controllerOrResult(context)
        if (controller.second != null) return controller.second!!
        val mediaController = controller.first!!
        val packageLabel = appLabel(context, mediaController.packageName)

        return try {
            when (mediaController.playbackState?.state) {
                PlaybackState.STATE_PLAYING,
                PlaybackState.STATE_BUFFERING,
                PlaybackState.STATE_CONNECTING -> {
                    if (supports(mediaController, PlaybackState.ACTION_PAUSE)) {
                        mediaController.transportControls.pause()
                    } else {
                        dispatchMediaKey(mediaController, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    }
                    Result(true, "Paused $packageLabel")
                }
                else -> {
                    if (supports(mediaController, PlaybackState.ACTION_PLAY)) {
                        mediaController.transportControls.play()
                    } else {
                        dispatchMediaKey(mediaController, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    }
                    Result(true, "Playing $packageLabel")
                }
            }
        } catch (error: RuntimeException) {
            Result(false, "Media control failed: ${error.javaClass.simpleName}")
        }
    }

    internal fun voicePlaybackTarget(
        context: Context,
        requireIdentifiedPaused: Boolean = false,
        rememberPlaying: Boolean = false
    ): VoicePlaybackTarget = try {
        val controller = findControllers(context).asSequence()
            .filter { controller ->
                val state = controller.playbackState
                if (requireIdentifiedPaused) volumeMediaAvailable(
                    isExternalMedia = isMediaApp(context, controller.packageName),
                    isPlaying = state?.state == PlaybackState.STATE_PLAYING,
                    isPaused = state?.state == PlaybackState.STATE_PAUSED,
                    hasItem = snapshotVoiceMedia(controller).item != null
                ) else isMediaApp(context, controller.packageName) && isVoicePlaybackState(state)
            }
            .maxByOrNull(::priority)
        if (controller != null) {
            val state = controller.playbackState
            val playing = isPlayingState(state)
            // Recording handoff checks recent playback for this exact session.
            if (rememberPlaying && playing) observeLinkedPlayback(controller, state)
            VoicePlaybackTarget.Available(snapshotVoiceMedia(controller), playing)
        } else {
            VoicePlaybackTarget.Unavailable(if (notificationAccessConnected) noVoiceMedia() else voiceAccessRequired())
        }
    } catch (_: SecurityException) {
        VoicePlaybackTarget.Unavailable(voiceAccessRequired())
    } catch (error: RuntimeException) {
        VoicePlaybackTarget.Unavailable(voiceMediaFailed(error))
    }

    internal fun pausePlayback(
        context: Context,
        target: VoicePlaybackTarget = voicePlaybackTarget(context),
        lease: ControlLease? = null
    ): VoicePlaybackResult {
        // The player can already be paused because a completed note has queued
        // an automatic resume. Capture that same-item intent before admission
        // cancels the old resume, so an explicit Pause still acknowledges success.
        val pauseTarget = if (target is VoicePlaybackTarget.Available &&
            pendingVoiceNoteResume?.commandMedia?.hasSameItem(target.media) == true) {
            target.copy(wasPlaying = true)
        } else target
        return scopedVoicePlayback(lease) { setPlaying(context, pauseTarget, playing = false) }
    }

    internal fun resumePlayback(
        context: Context,
        target: VoicePlaybackTarget = voicePlaybackTarget(context),
        lease: ControlLease? = null
    ): VoicePlaybackResult = scopedVoicePlayback(lease) {
        if (CallControlGateway.hasOngoingCall(context)) {
            VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Playback is held for a call")
        } else setPlaying(context, target, playing = true)
    }

    /** Changes the selected output, then restores pre-command playing media without taking focus. */
    internal fun adjustPlaybackVolume(
        context: Context,
        increase: Boolean,
        target: VoicePlaybackTarget = voicePlaybackTarget(context, requireIdentifiedPaused = true),
        lease: ControlLease? = null,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            resumeHandler.post { adjustPlaybackVolume(app, increase, target, lease, onFinished) }
            return
        }
        // A volume command does not supersede a previously scheduled media resume.
        // Do not use scopedVoicePlayback, which deliberately cancels that resume.
        val owner = lease ?: ControlOwnership.tryAcquire(ControlOwner.MANUAL, ControlOperation.PLAYBACK)
        if (owner == null) {
            onFinished(playbackOwnershipFailure())
            return
        }
        var finished = false
        fun finish(result: VoicePlaybackResult) {
            if (finished) return
            finished = true
            if (lease == null) {
                ControlOwnership.markFinishing(owner)
                ControlOwnership.release(owner)
            }
            onFinished(result)
        }
        if (lease == null && !ControlOwnership.markActive(owner)) {
            finish(playbackOwnershipFailure())
            return
        }

        var adjustment: MediaVolumeAdjustment? = null
        val requested = withVoiceVolume(app, target, owner) { controller, manager, volume ->
            val change = MediaVolumeAdjustment.create(volume, increase)
                ?: return@withVoiceVolume unsupportedVoiceVolume()
            adjustment = change
            try {
                change.writeIfNeeded { value ->
                    when (change.output) {
                        MediaVolumeOutput.LOCAL -> requireNotNull(manager)
                            .setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
                        MediaVolumeOutput.REMOTE -> controller.setVolumeTo(value, 0)
                    }
                }
                // This is request admission only. Report success after readback below.
                VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
            } catch (_: SecurityException) {
                VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Android did not allow the media volume change")
            }
        }
        if (requested.status != VoicePlaybackStatus.SUCCESS) {
            finish(requested)
            return
        }
        val change = requireNotNull(adjustment)
        val deadline = SystemClock.elapsedRealtime() + VOLUME_CONFIRMATION_TIMEOUT_MS
        val confirm = object : Runnable {
            override fun run() {
                if (finished) return
                var waiting = false
                val result = withVoiceVolume(app, target, owner) { _, _, volume ->
                    when (change.confirm(volume, SystemClock.elapsedRealtime() >= deadline)) {
                        MediaVolumeConfirmation.CONFIRMED -> VoicePlaybackResult(
                            VoicePlaybackStatus.SUCCESS,
                            if (change.changesVolume) "Media volume ${change.percentage}%" else
                                "Media volume is already at ${if (increase) "maximum" else "minimum"} (${change.percentage}%)",
                            volumeChanged = change.changesVolume
                        )
                        MediaVolumeConfirmation.WAITING -> {
                            waiting = true
                            VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
                        }
                        MediaVolumeConfirmation.OUTPUT_CHANGED -> VoicePlaybackResult(
                            VoicePlaybackStatus.FAILED, "Media output changed before volume could be confirmed"
                        )
                        MediaVolumeConfirmation.NOT_CONFIRMED -> VoicePlaybackResult(
                            VoicePlaybackStatus.FAILED, "Media volume change could not be confirmed"
                        )
                    }
                }
                if (waiting) {
                    resumeHandler.postDelayed(this, VOLUME_CONFIRMATION_POLL_MS)
                } else if (result.status == VoicePlaybackStatus.SUCCESS &&
                    target is VoicePlaybackTarget.Available && target.wasPlaying) {
                    // The wake cue, retry prompt or a preceding recording may
                    // have paused this exact item before the volume operation.
                    // Restore once after readback; originally paused media stays paused.
                    resumeAfterMediaCommand(app, target, owner, result, "volume change", ::finish)
                } else finish(result)
            }
        }
        confirm.run()
    }

    private fun withVoiceVolume(
        context: Context,
        target: VoicePlaybackTarget,
        lease: ControlLease,
        action: (MediaController, AudioManager?, MediaVolumeState) -> VoicePlaybackResult
    ): VoicePlaybackResult {
        if (!ControlOwnership.allows(lease.owner, ControlAction.PLAYBACK, lease)) return playbackOwnershipFailure()
        return withVoicePlayback(context, target, rejectCompetingPlayback = true) { controller, state, selected ->
            if (!volumeMediaAvailable(
                    isExternalMedia = isMediaApp(context, controller.packageName),
                    isPlaying = state.state == PlaybackState.STATE_PLAYING,
                    isPaused = state.state == PlaybackState.STATE_PAUSED,
                    hasItem = selected.media.item != null
                )) return@withVoicePlayback noVoiceMedia()
            val info = controller.playbackInfo ?: return@withVoicePlayback unsupportedVoiceVolume()
            val manager: AudioManager?
            val volume = when (info.playbackType) {
                MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL -> {
                    manager = context.getSystemService(AudioManager::class.java)
                        ?: return@withVoicePlayback unsupportedVoiceVolume()
                    MediaVolumeState(
                        output = MediaVolumeOutput.LOCAL,
                        minimum = manager.getStreamMinVolume(AudioManager.STREAM_MUSIC),
                        maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                        current = manager.getStreamVolume(AudioManager.STREAM_MUSIC),
                        canSetAbsolute = !manager.isVolumeFixed &&
                            info.volumeControl == VolumeProvider.VOLUME_CONTROL_ABSOLUTE,
                        routeId = localVolumeRoute(manager, info)
                    )
                }
                MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE -> {
                    manager = null
                    MediaVolumeState(
                        output = MediaVolumeOutput.REMOTE,
                        minimum = 0,
                        maximum = info.maxVolume,
                        current = info.currentVolume,
                        canSetAbsolute = info.volumeControl == VolumeProvider.VOLUME_CONTROL_ABSOLUTE,
                        routeId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) info.volumeControlId else null
                    )
                }
                else -> return@withVoicePlayback unsupportedVoiceVolume()
            }
            // Recheck after the Android reads, immediately before any mutation or acknowledgement.
            if (!ControlOwnership.allows(lease.owner, ControlAction.PLAYBACK, lease)) playbackOwnershipFailure()
            else action(controller, manager, volume)
        }
    }

    private fun localVolumeRoute(manager: AudioManager, info: MediaController.PlaybackInfo): String {
        val selected = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { manager.getAudioDevicesForAttributes(info.audioAttributes) }
                .getOrNull()?.takeIf { it.isNotEmpty() }
        } else null
        // Older Android exposes connected outputs, but not the selected media route.
        // An optional routing query must not turn a usable volume control into an
        // apparent notification-access failure on an OEM implementation.
        val outputs = selected ?: runCatching {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }.getOrDefault(emptyList())
        return "${info.audioAttributes}:${outputs.map { it.id }.sorted().joinToString(",")}"
    }

    private fun unsupportedVoiceVolume() = VoicePlaybackResult(
        VoicePlaybackStatus.UNSUPPORTED, "This media output does not support volume changes"
    )

    internal fun holdHandsFreeMedia(
        context: Context,
        keepPaused: Boolean = false,
        target: VoicePlaybackTarget = voicePlaybackTarget(context),
        acknowledgeAlreadyPaused: Boolean = false
    ): HandsFreeMediaHold {
        if (target !is VoicePlaybackTarget.Available) return HandsFreeMediaHold(target, false, null, false)

        var pauseRequested = false
        var canceledResume = false
        val result = withVoicePlayback(context, target, rejectCompetingPlayback = !keepPaused) { controller, state, selected ->
            if (keepPaused) canceledResume = cancelPendingVoiceResume(selected.media)
            val label = appLabel(context, controller.packageName)
            if (!isPlayingState(state)) {
                return@withVoicePlayback VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "Paused $label")
            }
            if (!keepPaused && !canRestoreHandsFreeMedia(selected.media.item, state.actions)) {
                return@withVoicePlayback VoicePlaybackResult(
                    VoicePlaybackStatus.UNSUPPORTED, "Can't temporarily pause $label and safely resume it"
                )
            }

            val pause = sendVoicePlaybackCommand(controller, state, playing = false)
            if (pause == VoicePlaybackStatus.SUCCESS) {
                pauseRequested = true
                cancelPendingVoiceResume(selected.media)
            }
            voicePlaybackCommandResult(pause, label, playing = false)
        }
        return HandsFreeMediaHold(
            target,
            pauseRequested,
            result.takeUnless { it.status == VoicePlaybackStatus.SUCCESS },
            target.wasPlaying || canceledResume || acknowledgeAlreadyPaused
        )
    }

    internal fun handsFreeMediaIsStillPlaying(context: Context, hold: HandsFreeMediaHold): Boolean {
        var playing = false
        withVoicePlayback(context, hold.target) { _, state, _ ->
            playing = isPlayingState(state)
            VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
        }
        return playing
    }

    internal fun restoreHandsFreeMedia(context: Context, hold: HandsFreeMediaHold) {
        val target = hold.target as? VoicePlaybackTarget.Available ?: return
        if (!hold.pauseRequested || !target.wasPlaying || target.media.item == null) return

        withVoicePlayback(context, target, rejectCompetingPlayback = true) { controller, state, selected ->
            val label = appLabel(context, controller.packageName)
            when {
                isPlayingState(state) -> {
                    // A dispatched pause can reach the player after the announcement is canceled.
                    deferHandsFreeMediaRestore(context, selected, controller.packageName, label, awaitPause = true)
                    VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "Waiting for the previous pause to settle")
                }
                state.state != PlaybackState.STATE_PAUSED ->
                    VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "$label is no longer paused")
                recordingBlocksMediaResume() || CallControlGateway.hasOngoingCall(context) -> {
                    deferHandsFreeMediaRestore(context, selected, controller.packageName, label, awaitPause = false)
                    VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "Playback will resume when ready")
                }
                else -> voicePlaybackCommandResult(
                    sendVoicePlaybackCommand(controller, state, playing = true), label, playing = true
                )
            }
        }
    }

    private fun deferHandsFreeMediaRestore(
        context: Context,
        target: VoicePlaybackTarget.Available,
        packageName: String,
        appName: String,
        awaitPause: Boolean
    ) {
        // A recording may already own the media resume slot. Leave that resume intact.
        if (pendingVoiceNoteResume != null) return
        val resume = VoiceNoteResume(packageName, appName, 0L, target.media, restoreHandsFreeHold = true)
        pendingVoiceNoteResume = resume
        if (!awaitPause) {
            scheduleVoiceNoteResume(context)
            return
        }

        val appContext = context.applicationContext
        val deadline = SystemClock.elapsedRealtime() + HANDS_FREE_LATE_PAUSE_WAIT_MS
        val waitForPause = object : Runnable {
            override fun run() {
                if (pendingVoiceNoteResume !== resume) return
                val remaining = deadline - SystemClock.elapsedRealtime()
                var playback: PlaybackState? = null
                if (remaining > 0L) {
                    withVoicePlayback(appContext, target, rejectCompetingPlayback = true) { _, state, _ ->
                        playback = state
                        VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
                    }
                }
                when {
                    playback?.state == PlaybackState.STATE_PAUSED -> {
                        resume.scheduled = null
                        scheduleVoiceNoteResume(appContext)
                    }
                    remaining > 0L && isPlayingState(playback) ->
                        resumeHandler.postDelayed(this, minOf(remaining, HANDS_FREE_LATE_PAUSE_POLL_MS))
                    else -> {
                        resume.scheduled = null
                        pendingVoiceNoteResume = null
                    }
                }
            }
        }
        resume.scheduled = waitForPause
        resumeHandler.postDelayed(waitForPause, HANDS_FREE_LATE_PAUSE_POLL_MS)
    }

    /** A null observation means the original item still needs to settle.
     * A stale token, changed item or competing playback is a terminal result. */
    internal fun confirmedHandsFreePause(
        context: Context, hold: HandsFreeMediaHold, lease: ControlLease
    ): VoicePlaybackResult? {
        if (!ControlOwnership.allows(lease.owner, ControlAction.PLAYBACK, lease)) return playbackOwnershipFailure()
        var paused = false
        val result = withVoicePlayback(context, hold.target, rejectCompetingPlayback = true) { controller, state, _ ->
            paused = state.state == PlaybackState.STATE_PAUSED
            VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "Paused ${appLabel(context, controller.packageName)}")
        }
        return result.takeIf { it.status != VoicePlaybackStatus.SUCCESS || paused }
    }

    internal fun completeHandsFreePause(context: Context, hold: HandsFreeMediaHold): VoicePlaybackResult {
        val target = when (val selected = hold.target) {
            is VoicePlaybackTarget.Available -> selected
            is VoicePlaybackTarget.Unavailable -> return selected.result
        }
        if (!hold.pauseAcknowledgable) return noVoiceMedia()
        if (hold.pauseRequested && target.media.item == null) {
            // The token was good for the immediate pause, but can't identify the item after the cue.
            return withVoicePlayback(context, target) { controller, state, _ ->
                val label = appLabel(context, controller.packageName)
                if (isPlayingState(state)) VoicePlaybackResult(VoicePlaybackStatus.FAILED, "$label did not pause")
                else VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "Paused $label")
            }
        }
        // A delayed focus gain can restart the same audiobook. Never use
        // a second toggle after a previously dispatched pause.
        return withVoicePlayback(context, target, rejectCompetingPlayback = true) { controller, state, selected ->
            val label = appLabel(context, controller.packageName)
            if (state.state == PlaybackState.STATE_PAUSED) {
                cancelPendingVoiceResume(selected.media)
                return@withVoicePlayback VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "Paused $label")
            }
            val status = when {
                state.actions and PlaybackState.ACTION_PAUSE != 0L -> {
                    controller.transportControls.pause()
                    VoicePlaybackStatus.SUCCESS
                }
                !hold.pauseRequested && state.state == PlaybackState.STATE_PLAYING ->
                    sendVoicePlaybackCommand(controller, state, playing = false)
                else -> VoicePlaybackStatus.UNSUPPORTED
            }
            if (status == VoicePlaybackStatus.SUCCESS) cancelPendingVoiceResume(selected.media)
            voicePlaybackCommandResult(status, label, playing = false)
        }
    }

    internal fun handsFreePlayFailure(
        context: Context,
        target: VoicePlaybackTarget,
        lease: ControlLease? = null
    ): VoicePlaybackResult? {
        if (lease == null || !ControlOwnership.allows(lease.owner, ControlAction.PLAYBACK, lease)) {
            return playbackOwnershipFailure()
        }
        return withVoicePlayback(context, target, rejectCompetingPlayback = true, allowRewinding = true) { controller, state, selected ->
            val label = appLabel(context, controller.packageName)
            when {
                recordingBlocksMediaResume(lease) || CallControlGateway.hasOngoingCall(context) ->
                    VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Playback is held for a call or recording")
                state.state == PlaybackState.STATE_PAUSED && selected.media.item == null ->
                    noVoiceMedia()
                state.actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE) != 0L ||
                    isPlayingState(state) ->
                    VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
                else -> voicePlaybackCommandResult(VoicePlaybackStatus.UNSUPPORTED, label, playing = true)
            }
        }.takeUnless { it.status == VoicePlaybackStatus.SUCCESS }
    }

    internal fun resumeHandsFreeMedia(
        context: Context,
        target: VoicePlaybackTarget,
        lease: ControlLease? = null
    ): VoicePlaybackResult {
        handsFreePlayFailure(context, target, lease)?.let { return it }
        return setPlaying(context, target, playing = true, rejectCompetingPlayback = true)
    }

    /** Null means still waiting; success requires actual playback from the selected item. */
    internal fun confirmedHandsFreePlayback(
        context: Context,
        target: VoicePlaybackTarget,
        lease: ControlLease
    ): VoicePlaybackResult? {
        if (!ControlOwnership.allows(lease.owner, ControlAction.PLAYBACK, lease)) return playbackOwnershipFailure()
        var started = false
        val result = withVoicePlayback(context, target, rejectCompetingPlayback = true, allowRewinding = true) { controller, state, _ ->
            if (recordingBlocksMediaResume(lease) || CallControlGateway.hasOngoingCall(context)) {
                VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Playback is held for a call or recording")
            } else {
                // BUFFERING and CONNECTING are candidates to wait for, not a
                // reason to tell the user that an audiobook is already playing.
                started = state.state == PlaybackState.STATE_PLAYING
                VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "Playing ${appLabel(context, controller.packageName)}")
            }
        }
        return result.takeIf { it.status != VoicePlaybackStatus.SUCCESS || started }
    }

    internal fun canRestoreHandsFreeMedia(item: VoiceMediaItem?, actions: Long): Boolean =
        item != null && actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE) != 0L

    private fun setPlaying(
        context: Context,
        target: VoicePlaybackTarget,
        playing: Boolean,
        rejectCompetingPlayback: Boolean = false
    ): VoicePlaybackResult =
        withVoicePlayback(context, target, rejectCompetingPlayback, allowRewinding = playing) { controller, state, selected ->
            val label = appLabel(context, controller.packageName)
            // Seeking a paused item can briefly report BUFFERING without setting
            // playWhenReady. An explicit Play must still be sent in that state.
            if (playing && state.state == PlaybackState.STATE_PLAYING) {
                return@withVoicePlayback VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "$label is already playing")
            }
            if (!playing && !isPlayingState(state)) {
                return@withVoicePlayback if (cancelPendingVoiceResume(selected.media) || selected.wasPlaying) {
                    VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "Paused $label")
                } else noVoiceMedia()
            }
            val status = sendVoicePlaybackCommand(controller, state, playing)
            if (!playing && status == VoicePlaybackStatus.SUCCESS) cancelPendingVoiceResume(selected.media)
            voicePlaybackCommandResult(status, label, playing)
        }

    private fun sendVoicePlaybackCommand(
        controller: MediaController,
        state: PlaybackState,
        playing: Boolean
    ): VoicePlaybackStatus {
        val action = if (playing) PlaybackState.ACTION_PLAY else PlaybackState.ACTION_PAUSE
        return when {
            state.actions and action != 0L -> {
                if (playing) controller.transportControls.play() else controller.transportControls.pause()
                VoicePlaybackStatus.SUCCESS
            }
            canToggleVoicePlayback(state.state, state.actions, playing) -> {
                if (dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) VoicePlaybackStatus.SUCCESS
                else VoicePlaybackStatus.FAILED
            }
            else -> VoicePlaybackStatus.UNSUPPORTED
        }
    }

    private fun voicePlaybackCommandResult(status: VoicePlaybackStatus, label: String, playing: Boolean): VoicePlaybackResult {
        val labelAction = if (playing) "resume" else "pause"
        val message = when (status) {
            VoicePlaybackStatus.SUCCESS -> if (playing) "Resumed $label" else "Paused $label"
            VoicePlaybackStatus.UNSUPPORTED -> "$label does not expose $labelAction control"
            else -> "Could not send media command to $label"
        }
        return VoicePlaybackResult(status, message)
    }

    private fun cancelPendingVoiceResume(media: VoiceCommandMedia): Boolean {
        val resume = pendingVoiceNoteResume ?: return false
        if (resume.commandMedia?.hasSameItem(media) != true) return false
        pendingVoiceNoteResume = null
        resume.scheduled?.let(resumeHandler::removeCallbacks)
        return true
    }

    /** A new explicit playback decision supersedes any older automatic restoration. */
    internal fun cancelPendingResumeForPlayback(lease: ControlLease, rewind: Boolean = false): Boolean {
        if (!ControlOwnership.allows(lease.owner, ControlAction.PLAYBACK, lease)) return false
        val resume = pendingVoiceNoteResume
        // An unsuccessful seek must still release the pause from this wake.
        // A successful seek resumes the same item before releasing ownership.
        if (rewind && resume?.wakeLease == lease) return true
        pendingVoiceNoteResume = null
        resume?.scheduled?.let(resumeHandler::removeCallbacks)
        return true
    }

    private fun playbackOwnershipFailure() =
        VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Playback command is no longer active")

    private fun <T> withPlaybackOwnership(
        suppliedLease: ControlLease?,
        unavailable: () -> T,
        action: () -> T
    ): T {
        val lease = suppliedLease ?: ControlOwnership.tryAcquire(ControlOwner.MANUAL, ControlOperation.PLAYBACK)
            ?: return unavailable()
        try {
            if (!cancelPendingResumeForPlayback(lease)) return unavailable()
            if (suppliedLease == null && !ControlOwnership.markActive(lease)) return unavailable()
            return action()
        } finally {
            if (suppliedLease == null) {
                ControlOwnership.markFinishing(lease)
                ControlOwnership.release(lease)
            }
        }
    }

    private fun manualPlaybackResult(action: () -> Result): Result =
        withPlaybackOwnership(null, { Result(false, "Another control operation is active") }, action)

    private fun ownedPlaybackResult(lease: ControlLease, action: () -> Result): Result =
        withPlaybackOwnership(lease, { Result(false, "Playback command is no longer active") }, action)

    private fun scopedVoicePlayback(lease: ControlLease?, action: () -> VoicePlaybackResult): VoicePlaybackResult =
        withPlaybackOwnership(lease, ::playbackOwnershipFailure, action)

    internal fun canToggleVoicePlayback(state: Int, actions: Long, playing: Boolean): Boolean {
        val requiredState = if (playing) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        return state == requiredState && actions and PlaybackState.ACTION_PLAY_PAUSE != 0L
    }

    internal fun rewindPlayback(
        context: Context,
        seconds: Int,
        target: VoicePlaybackTarget = voicePlaybackTarget(context),
        lease: ControlLease? = null,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        require(seconds in 10..60 && seconds % 10 == 0)
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            resumeHandler.post { rewindPlayback(app, seconds, target, lease, onFinished) }
            return
        }
        val owner = lease ?: ControlOwnership.tryAcquire(ControlOwner.MANUAL, ControlOperation.PLAYBACK)
        if (owner == null) {
            onFinished(playbackOwnershipFailure().copy(diagnostic = timedRewindDiagnostic(
                seconds, reason = "playback ownership unavailable"
            )))
            return
        }
        if (lease == null && !ControlOwnership.markActive(owner)) {
            ControlOwnership.markFinishing(owner)
            ControlOwnership.release(owner)
            onFinished(playbackOwnershipFailure().copy(diagnostic = timedRewindDiagnostic(
                seconds, reason = "playback ownership expired"
            )))
            return
        }
        fun complete(result: VoicePlaybackResult) {
            if (lease == null) {
                ControlOwnership.markFinishing(owner)
                ControlOwnership.release(owner)
            }
            onFinished(result)
        }
        val request = prepareTimedRewind(app, seconds, target, owner)
        executeTimedRewind(app, request) { result ->
            if (result.status == VoicePlaybackStatus.SUCCESS &&
                target is VoicePlaybackTarget.Available && target.wasPlaying) {
                resumeAfterMediaCommand(app, target, owner, result, "rewind", ::complete)
            } else complete(result)
        }
    }

    /** Restores the same pre-command item after a confirmed volume change or timed seek. */
    private fun resumeAfterMediaCommand(
        context: Context,
        target: VoicePlaybackTarget.Available,
        lease: ControlLease,
        completedCommand: VoicePlaybackResult,
        commandLabel: String,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        fun complete(playback: VoicePlaybackResult) {
            onFinished(completedCommand.copy(
                status = playback.status,
                message = "${completedCommand.message} · ${playback.message}",
                diagnostic = completedCommand.diagnostic?.let { "$it; playback=${playback.message}" }
            ))
        }
        fun interrupted(): VoicePlaybackResult? = when {
            !ControlOwnership.allows(lease.owner, ControlAction.PLAYBACK, lease) -> playbackOwnershipFailure()
            CallControlGateway.hasOngoingCall(context) ->
                VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Playback restoration interrupted by a call")
            lease.owner == ControlOwner.HANDS_FREE && HandsFreeSession.batteryTooLow(context) ->
                VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Hands-free playback restoration interrupted by low battery")
            else -> null
        }
        interrupted()?.let { complete(it); return }
        // This verifies the same session/item and rejects a call, another player,
        // a recording, or an expired command lease before dispatching Play.
        val requested = resumeHandsFreeMedia(context, target, lease)
        if (requested.status != VoicePlaybackStatus.SUCCESS) {
            complete(requested)
            return
        }
        val confirmation = PlaybackStartConfirmation(SystemClock.elapsedRealtime())
        val check = object : Runnable {
            override fun run() {
                interrupted()?.let { complete(it); return }
                val observed = confirmedHandsFreePlayback(context, target, lease)
                if (observed != null && observed.status != VoicePlaybackStatus.SUCCESS) {
                    complete(observed)
                    return
                }
                when (confirmation.observe(observed != null, SystemClock.elapsedRealtime())) {
                    PlaybackStartConfirmation.Result.WAITING ->
                        resumeHandler.postDelayed(this, TIMED_REWIND_CONFIRMATION_POLL_MS)
                    PlaybackStartConfirmation.Result.CONFIRMED -> complete(checkNotNull(observed))
                    PlaybackStartConfirmation.Result.TIMED_OUT -> complete(VoicePlaybackResult(
                        VoicePlaybackStatus.FAILED, "The media app did not confirm that playback resumed after $commandLabel."
                    ))
                }
            }
        }
        check.run()
    }

    /** Read-only planning; the acknowledgement must not move this absolute destination. */
    internal fun prepareTimedRewind(
        context: Context,
        seconds: Int,
        target: VoicePlaybackTarget,
        lease: ControlLease
    ): TimedRewindRequest {
        require(seconds in 10..60 && seconds % 10 == 0)
        timedRewindGuard(context, lease)?.let { failure ->
            return TimedRewindRequest.Unavailable(failure.copy(
                diagnostic = timedRewindDiagnostic(seconds, reason = failure.message)
            ))
        }
        var request: TimedRewindRequest.Ready? = null
        var sourcePackage: String? = null
        var observed: TimedSeekSnapshot? = null
        val result = withVoicePlayback(context, target, rejectCompetingPlayback = true) { controller, state, selected ->
            sourcePackage = controller.packageName
            observed = timedSeekSnapshot(state)
            val label = appLabel(context, controller.packageName)
            if (selected.media.item == null) return@withVoicePlayback VoicePlaybackResult(
                VoicePlaybackStatus.UNSUPPORTED, "$label does not identify the media item for a timed rewind"
            )
            if (voiceRewindAction(state.position, state.actions) != VoiceRewindAction.SEEK) {
                return@withVoicePlayback VoicePlaybackResult(
                    VoicePlaybackStatus.UNSUPPORTED, "$label does not expose timed rewind"
                )
            }
            val plan = TimedSeekPlan.create(seconds, requireNotNull(observed), SystemClock.elapsedRealtime())
                ?: return@withVoicePlayback VoicePlaybackResult(
                    VoicePlaybackStatus.UNSUPPORTED, "$label does not report a reliable position for timed rewind"
                )
            timedRewindGuard(context, lease)?.let { return@withVoicePlayback it }
            request = TimedRewindRequest.Ready(selected, lease, plan, controller.packageName, label)
            VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
        }
        return request ?: TimedRewindRequest.Unavailable(result.copy(diagnostic = timedRewindDiagnostic(
            seconds, packageName = sourcePackage, starting = observed, reason = result.message
        )))
    }

    /** Exactly one seekTo; success is based on a fresh position report, never dispatch alone. */
    internal fun executeTimedRewind(
        context: Context,
        request: TimedRewindRequest,
        onFinished: (VoicePlaybackResult) -> Unit
    ) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            resumeHandler.post { executeTimedRewind(app, request, onFinished) }
            return
        }
        if (request is TimedRewindRequest.Unavailable) {
            onFinished(request.result)
            return
        }
        val ready = request as TimedRewindRequest.Ready
        var attempt: TimedSeekAttempt? = null
        var latest: TimedSeekSnapshot? = null
        var finished = false
        fun finish(result: VoicePlaybackResult, reason: String = result.message) {
            if (finished) return
            finished = true
            onFinished(result.copy(diagnostic = timedRewindDiagnostic(
                ready.plan.seconds, ready.packageName, ready.plan, observed = latest,
                dispatchedAtMs = attempt?.dispatchedAtMs, reason = reason
            )))
        }
        val admitted = withTimedRewind(app, ready) { controller, state ->
            latest = timedSeekSnapshot(state)
            if (voiceRewindAction(state.position, state.actions) != VoiceRewindAction.SEEK) {
                return@withTimedRewind VoicePlaybackResult(
                    VoicePlaybackStatus.UNSUPPORTED, "${ready.appName} no longer exposes timed rewind"
                )
            }
            val pending = ready.plan.beginAttempt(requireNotNull(latest), SystemClock.elapsedRealtime())
                ?: return@withTimedRewind VoicePlaybackResult(
                    VoicePlaybackStatus.FAILED, "The timed rewind request expired or no longer has a stable position"
                )
            attempt = pending
            if (!cancelPendingResumeForPlayback(ready.lease, rewind = true)) return@withTimedRewind playbackOwnershipFailure()
            rememberPauseBeforeSeek(controller, state)
            timedRewindGuard(app, ready.lease)?.let { return@withTimedRewind it }
            pending.dispatchOnce { controller.transportControls.seekTo(it) }
            VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
        }
        if (admitted.status != VoicePlaybackStatus.SUCCESS) {
            finish(admitted)
            return
        }
        val pending = requireNotNull(attempt)
        val check = object : Runnable {
            override fun run() {
                if (finished) return
                var waiting = false
                var reason: String? = null
                val result = withTimedRewind(app, ready) { _, state ->
                    latest = timedSeekSnapshot(state)
                    val assessment = pending.confirm(requireNotNull(latest), SystemClock.elapsedRealtime())
                    reason = assessment.reason
                    when (assessment.outcome) {
                        TimedSeekOutcome.CONFIRMED -> VoicePlaybackResult(
                            VoicePlaybackStatus.SUCCESS,
                            if (ready.plan.targetPositionMs == 0L) "Rewound ${ready.appName} to the start" else
                                "Rewound ${ready.appName} by ${ready.plan.seconds} seconds"
                        )
                        TimedSeekOutcome.WAITING -> {
                            waiting = true
                            VoicePlaybackResult(VoicePlaybackStatus.SUCCESS, "")
                        }
                        TimedSeekOutcome.NOT_CONFIRMED -> VoicePlaybackResult(
                            VoicePlaybackStatus.FAILED,
                            "Could not confirm the requested ${ready.plan.seconds}-second rewind in ${ready.appName}"
                        )
                    }
                }
                if (waiting) {
                    val remaining = TimedSeekAttempt.CONFIRMATION_TIMEOUT_MS -
                        (SystemClock.elapsedRealtime() - pending.dispatchedAtMs)
                    resumeHandler.postDelayed(this, minOf(TIMED_REWIND_CONFIRMATION_POLL_MS, remaining.coerceAtLeast(1L)))
                } else finish(result, reason ?: result.message)
            }
        }
        check.run()
    }

    private fun withTimedRewind(
        context: Context,
        request: TimedRewindRequest.Ready,
        action: (MediaController, PlaybackState) -> VoicePlaybackResult
    ): VoicePlaybackResult {
        timedRewindGuard(context, request.lease)?.let { return it }
        return withVoicePlayback(context, request.target, rejectCompetingPlayback = true, allowRewinding = true) {
                controller, state, _ ->
            if (request.target.media.item == null || !request.target.media.hasSameItem(snapshotVoiceMedia(controller))) {
                noVoiceMedia()
            } else timedRewindGuard(context, request.lease) ?: action(controller, state)
        }
    }

    private fun timedRewindGuard(context: Context, lease: ControlLease): VoicePlaybackResult? = when {
        !ControlOwnership.allows(lease.owner, ControlAction.PLAYBACK, lease) -> playbackOwnershipFailure()
        CallControlGateway.hasOngoingCall(context) ->
            VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Timed rewind interrupted by a call")
        lease.owner == ControlOwner.HANDS_FREE && HandsFreeSession.batteryTooLow(context) ->
            VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Hands-free timed rewind interrupted by low battery")
        else -> null
    }

    private fun timedSeekSnapshot(state: PlaybackState) = TimedSeekSnapshot(
        state.position, state.lastPositionUpdateTime, state.playbackSpeed,
        when (state.state) {
            PlaybackState.STATE_PLAYING -> TimedSeekState.PLAYING
            PlaybackState.STATE_PAUSED -> TimedSeekState.PAUSED
            PlaybackState.STATE_BUFFERING -> TimedSeekState.BUFFERING
            PlaybackState.STATE_CONNECTING -> TimedSeekState.CONNECTING
            PlaybackState.STATE_REWINDING -> TimedSeekState.REWINDING
            else -> TimedSeekState.OTHER
        }
    )

    private fun timedRewindDiagnostic(
        seconds: Int,
        packageName: String? = null,
        plan: TimedSeekPlan? = null,
        starting: TimedSeekSnapshot? = plan?.startingSnapshot,
        observed: TimedSeekSnapshot? = null,
        dispatchedAtMs: Long? = null,
        reason: String
    ): String {
        val now = SystemClock.elapsedRealtime()
        return "Timed rewind: package=${packageName ?: "unavailable"}, seconds=$seconds, method=seekTo, " +
            "startRawMs=${starting?.positionMs}, startEstimatedMs=${plan?.startingEstimatedPositionMs ?: starting?.estimatedPosition(now)}, " +
            "targetMs=${plan?.targetPositionMs}, preparedAtMs=${plan?.preparedAtMs}, dispatchedAtMs=$dispatchedAtMs, " +
            "observedMs=${observed?.positionMs}, state=${observed?.state ?: starting?.state}, " +
            "speed=${observed?.speed ?: starting?.speed}, lastUpdateMs=${observed?.updatedAtMs ?: starting?.updatedAtMs}, " +
            "positionAgeMs=${(observed ?: starting)?.let { now - it.updatedAtMs }}, reason=$reason"
    }

    internal fun voiceRewindAction(position: Long, actions: Long): VoiceRewindAction =
        if (position >= 0L && actions and PlaybackState.ACTION_SEEK_TO != 0L) VoiceRewindAction.SEEK
        else VoiceRewindAction.UNSUPPORTED

    private fun withVoicePlayback(
        context: Context,
        target: VoicePlaybackTarget,
        rejectCompetingPlayback: Boolean = false,
        allowRewinding: Boolean = false,
        action: (MediaController, PlaybackState, VoicePlaybackTarget.Available) -> VoicePlaybackResult
    ): VoicePlaybackResult = when (target) {
        is VoicePlaybackTarget.Unavailable -> target.result
        is VoicePlaybackTarget.Available -> try {
            val controllers = findControllers(context)
            val controller = controllers.firstOrNull {
                it.sessionToken == target.media.session && isMediaApp(context, it.packageName)
            }
            val state = controller?.playbackState
            val allowedState = isVoicePlaybackState(state) ||
                (allowRewinding && state?.state == PlaybackState.STATE_REWINDING)
            if (controller == null || state == null || !allowedState ||
                !target.media.matches(snapshotVoiceMedia(controller))
            ) {
                noVoiceMedia()
            } else if (rejectCompetingPlayback && hasOtherPlayingSession(context, controllers, controller)) {
                VoicePlaybackResult(VoicePlaybackStatus.FAILED, "Playback changed before the media command finished")
            } else {
                action(controller, state, target)
            }
        } catch (_: SecurityException) {
            voiceAccessRequired()
        } catch (error: RuntimeException) {
            voiceMediaFailed(error)
        }
    }

    private fun hasOtherPlayingSession(
        context: Context,
        controllers: List<MediaController>,
        selected: MediaController
    ): Boolean = controllers.any { controller ->
        controller.sessionToken != selected.sessionToken && isMediaApp(context, controller.packageName) &&
            isPlayingState(controller.playbackState)
    }

    private fun isVoicePlaybackState(state: PlaybackState?): Boolean =
        isPlayingState(state) || state?.state == PlaybackState.STATE_PAUSED

    private fun noVoiceMedia() = VoicePlaybackResult(VoicePlaybackStatus.NO_MEDIA, "No media playing")

    private fun voiceAccessRequired() = VoicePlaybackResult(
        VoicePlaybackStatus.ACCESS_REQUIRED, "Enable Rider Notes notification access"
    )

    private fun voiceMediaFailed(error: RuntimeException) = VoicePlaybackResult(
        VoicePlaybackStatus.FAILED, "Media control failed: ${error.javaClass.simpleName}"
    )

    fun rewindTenSeconds(context: Context): Result = manualPlaybackResult { rewindTenSecondsUnchecked(context) }

    internal fun rewindTenSeconds(context: Context, lease: ControlLease): Result =
        ownedPlaybackResult(lease) { rewindTenSecondsUnchecked(context) }

    private fun rewindTenSecondsUnchecked(context: Context): Result {
        val controller = controllerOrResult(context)
        if (controller.second != null) return controller.second!!
        val mediaController = controller.first!!
        val packageLabel = appLabel(context, mediaController.packageName)
        val state = mediaController.playbackState
            ?: return Result(false, "$packageLabel has no playback position")
        return try {
            rememberPauseBeforeSeek(mediaController, state)
            when {
                supports(mediaController, PlaybackState.ACTION_SEEK_TO) -> {
                    val currentPosition = estimatedPosition(state)
                    val targetPosition = max(0L, currentPosition - SEEK_STEP_MS)
                    mediaController.transportControls.seekTo(targetPosition)
                    Result(true, "Rewound $packageLabel by 10 seconds")
                }
                supports(mediaController, PlaybackState.ACTION_REWIND) -> {
                    mediaController.transportControls.rewind()
                    Result(true, "Used $packageLabel rewind command")
                }
                else -> Result(false, "$packageLabel does not expose rewind control")
            }
        } catch (error: RuntimeException) {
            Result(false, "Rewind failed: ${error.javaClass.simpleName}")
        }
    }

    fun forwardTenSeconds(context: Context): Result = manualPlaybackResult { forwardTenSecondsUnchecked(context) }

    internal fun forwardTenSeconds(context: Context, lease: ControlLease): Result =
        ownedPlaybackResult(lease) { forwardTenSecondsUnchecked(context) }

    private fun forwardTenSecondsUnchecked(context: Context): Result {
        val controller = controllerOrResult(context)
        if (controller.second != null) return controller.second!!
        val mediaController = controller.first!!
        val packageLabel = appLabel(context, mediaController.packageName)
        val state = mediaController.playbackState
            ?: return Result(false, "$packageLabel has no playback position")

        return try {
            rememberPauseBeforeSeek(mediaController, state)
            when {
                supports(mediaController, PlaybackState.ACTION_SEEK_TO) -> {
                    val targetPosition = estimatedPosition(state) + SEEK_STEP_MS
                    mediaController.transportControls.seekTo(targetPosition)
                    Result(true, "Forwarded $packageLabel by 10 seconds")
                }
                supports(mediaController, PlaybackState.ACTION_FAST_FORWARD) -> {
                    mediaController.transportControls.fastForward()
                    Result(true, "Used $packageLabel forward command")
                }
                else -> Result(false, "$packageLabel does not expose forward control")
            }
        } catch (error: RuntimeException) {
            Result(false, "Forward failed: ${error.javaClass.simpleName}")
        }
    }

    private fun controllerOrResult(context: Context): Pair<MediaController?, Result?> {
        val controller = try {
            findBestSupportedController(context)
        } catch (_: SecurityException) {
            return null to Result(false, "Notification access required for media control")
        }

        if (controller != null) return controller to null
        val message = if (notificationAccessConnected) {
            "No active or paused supported media session"
        } else {
            "Enable Rider Notes notification access"
        }
        return null to Result(false, message)
    }

    private fun findBestSupportedController(context: Context): MediaController? =
        findControllers(context)
            .asSequence()
            .filter { isMediaApp(context, it.packageName) }
            .maxByOrNull(::priority)

    private fun findControllers(context: Context): List<MediaController> {
        val manager = context.getSystemService(MediaSessionManager::class.java)
        val listener = ComponentName(context, RiderNotificationListenerService::class.java)
        return manager.getActiveSessions(listener).also { controllers ->
            if (linkedPlaybackBySession.isNotEmpty()) {
                linkedPlaybackBySession.keys.retainAll(controllers.mapTo(mutableSetOf()) { it.sessionToken })
            }
        }
    }

    /**
     * Voice commands use the original pause of the same session. Standard
     * recordings retain their existing app-level playback lookup.
     */
    private fun isEligibleForLinkedRecording(controller: MediaController, voiceControlled: Boolean): Boolean {
        val state = controller.playbackState ?: return false
        val now = SystemClock.elapsedRealtime()
        if (state.state == PlaybackState.STATE_PLAYING) {
            observeLinkedPlayback(controller, state, now)
            return true
        }
        if (state.state != PlaybackState.STATE_PAUSED) return false
        val observation = if (voiceControlled) {
            observeLinkedPlayback(controller, state, now)
        } else {
            lastKnownPlayingAt[controller.packageName]?.let { lastPlayingAt ->
                LinkedPlaybackObservation(lastPlayingAt).observePause(state.lastPositionUpdateTime, now)
            }
        }
        return observation?.isWithinPauseGrace(now) == true
    }

    private fun observeLinkedPlayback(
        controller: MediaController,
        state: PlaybackState?,
        now: Long = SystemClock.elapsedRealtime()
    ): LinkedPlaybackObservation? {
        val session = controller.sessionToken
        return when {
            isPlayingState(state) -> {
                lastKnownPlayingAt[controller.packageName] = now
                LinkedPlaybackObservation(now).also { linkedPlaybackBySession[session] = it }
            }
            state?.state == PlaybackState.STATE_PAUSED -> linkedPlaybackBySession.computeIfPresent(session) { _, prior ->
                prior.observePause(state.lastPositionUpdateTime, now)
            }
            else -> {
                linkedPlaybackBySession.remove(session)
                null
            }
        }
    }

    private fun rememberPauseBeforeSeek(controller: MediaController, state: PlaybackState) {
        // A seek can update PlaybackState.lastPositionUpdateTime without restarting playback.
        if (state.state == PlaybackState.STATE_PAUSED) observeLinkedPlayback(controller, state)
    }

    private fun priority(controller: MediaController): Int =
        when (controller.playbackState?.state) {
            PlaybackState.STATE_PLAYING -> 4
            PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING -> 3
            PlaybackState.STATE_PAUSED -> 2
            else -> 1
        }

    private fun isPlayingState(state: PlaybackState?): Boolean =
        when (state?.state) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING -> true
            else -> false
        }

    private fun estimatedPosition(state: PlaybackState): Long {
        var position = state.position
        if (state.state == PlaybackState.STATE_PLAYING && state.lastPositionUpdateTime > 0L) {
            val elapsed = SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
            position += (elapsed * state.playbackSpeed).toLong()
        }
        return max(0L, position)
    }

    private fun supports(controller: MediaController, action: Long): Boolean {
        val actions = controller.playbackState?.actions ?: 0L
        return actions and action != 0L
    }

    private fun dispatchMediaKey(controller: MediaController, keyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val dispatched = controller.dispatchMediaButtonEvent(
            KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        )
        controller.dispatchMediaButtonEvent(
            KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
        )
        return dispatched
    }

    private fun metadataTextValues(metadata: MediaMetadata?): List<String> {
        return metadataTextEntries(metadata).map { (_, value) -> value }.distinct()
    }

    private fun metadataTextEntries(metadata: MediaMetadata?): List<Pair<String, String>> {
        if (metadata == null) return emptyList()
        return metadata.keySet()
            .mapNotNull { key ->
                runCatching { metadata.getString(key) }
                    .getOrNull()
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { value -> key to value }
            }
            .distinctBy { it.first to it.second }
    }

    private fun mediaLinkEntries(
        controller: MediaController,
        metadata: MediaMetadata?
    ): List<Pair<String, String>> {
        val result = metadataTextEntries(metadata).toMutableList()

        fun addDescription(prefix: String, description: android.media.MediaDescription?) {
            description ?: return
            description.mediaId?.trim()?.takeIf { it.isNotBlank() }?.let {
                result += "$prefix.mediaId" to it
            }
            description.mediaUri?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let {
                result += "$prefix.mediaUri" to it
            }
            result += bundleTextEntries(description.extras, "$prefix.extra")
        }

        addDescription("metadata.description", metadata?.description)
        result += bundleTextEntries(controller.extras, "session.extra")
        result += bundleTextEntries(controller.playbackState?.extras, "playback.extra")

        val activeQueueItemId = controller.playbackState?.activeQueueItemId
        controller.queue
            ?.firstOrNull { activeQueueItemId != null && it.queueId == activeQueueItemId }
            ?.description
            ?.let { addDescription("queue.description", it) }

        return result.distinctBy { it.first to it.second }
    }

    @Suppress("DEPRECATION")
    private fun bundleTextEntries(bundle: Bundle?, prefix: String): List<Pair<String, String>> {
        bundle ?: return emptyList()
        return bundle.keySet().mapNotNull { key ->
            val value = runCatching { bundle.get(key) }.getOrNull()
            when (value) {
                is String -> value
                is CharSequence -> value.toString()
                else -> null
            }?.trim()?.takeIf { it.isNotBlank() }?.let { "$prefix.$key" to it }
        }
    }

    private data class MappedMediaFields(
        val title: String?,
        val module: String?,
        val chapter: String?,
        val author: String?
    )

    private fun mediaFields(
        packageName: String,
        metadata: MediaMetadata?,
        notificationText: List<String>
    ): MappedMediaFields {
        fun value(key: String): String? =
            metadata?.getString(key)?.trim()?.takeIf { it.isNotBlank() }

        val title = value(MediaMetadata.METADATA_KEY_TITLE)
        val displayTitle = value(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val displaySubtitle = value(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val displayDescription = value(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)
        val album = value(MediaMetadata.METADATA_KEY_ALBUM)
        val rawAuthor = value(MediaMetadata.METADATA_KEY_AUTHOR)
        val artist = value(MediaMetadata.METADATA_KEY_ARTIST)
        val albumArtist = value(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        val author = rawAuthor ?: artist

        return when (packageName) {
            "com.google.android.apps.books" -> {
                // Play Books publishes the chapter as TITLE and the book as
                // DISPLAY_SUBTITLE/ALBUM, which is the reverse of our generic labels.
                val bookTitle = displaySubtitle ?: album ?: displayTitle ?: title
                val chapter = title
                    ?.takeUnless { it.equals(bookTitle, ignoreCase = true) }
                MappedMediaFields(bookTitle, null, chapter, author)
            }

            "com.audible.application" -> {
                // Audible commonly publishes the author as DISPLAY_SUBTITLE,
                // while chapter/episode text may live in DISPLAY_DESCRIPTION,
                // DISPLAY_TITLE, or only in its playback notification.
                val bookOrEpisodeTitle = title ?: album ?: displayTitle
                    ?: notificationText.firstOrNull()
                val excluded = listOfNotNull(
                    bookOrEpisodeTitle,
                    album,
                    author,
                    displaySubtitle,
                    "Audible"
                )

                fun isUseful(candidate: String?): Boolean {
                    if (candidate.isNullOrBlank() || candidate.length < 2) return false
                    if (excluded.any { it.equals(candidate, ignoreCase = true) }) return false
                    if (candidate.matches(Regex("""\d{1,2}:\d{2}(:\d{2})?"""))) return false
                    if (candidate.matches(Regex("""\d{4}-\d{2}-\d{2}"""))) return false
                    if (candidate.startsWith("http", ignoreCase = true)) return false
                    if (candidate.length > 200) return false
                    if (
                        candidate.equals("WIDEVINE_OFFLINE", ignoreCase = true) ||
                        candidate.equals("Product", ignoreCase = true) ||
                        candidate.equals("ContinuousListen", ignoreCase = true) ||
                        candidate.matches(Regex("""B0[A-Z0-9]+"""))
                    ) return false
                    return true
                }

                val candidates = listOfNotNull(displayDescription, displayTitle) +
                    metadataTextValues(metadata).filter(::isUseful) +
                    notificationText.filter(::isUseful)
                val chapterOrEpisode = candidates
                    .filter(::isUseful)
                    .distinctBy { it.lowercase() }
                    .sortedByDescending { candidate ->
                        when {
                            candidate.matches(Regex("""\d+\s*[:.-]\s*.+""")) -> 4
                            candidate.contains("chapter", ignoreCase = true) -> 3
                            candidate.contains("episode", ignoreCase = true) -> 3
                            candidate.contains("part", ignoreCase = true) -> 2
                            else -> 1
                        }
                    }
                    .firstOrNull()

                MappedMediaFields(bookOrEpisodeTitle, null, chapterOrEpisode, author)
            }

            "org.coursera.android" -> {
                val allText = listOfNotNull(
                    title, displayTitle, displaySubtitle, displayDescription,
                    album, rawAuthor, artist, albumArtist
                ) + notificationText
                val moduleNumber = allText.asSequence()
                    .mapNotNull { value ->
                        Regex("(?i)\\b(?:module|week|unit)\\s*[-:]?\\s*([0-9]+)\\b")
                            .find(value)?.groupValues?.getOrNull(1)
                    }
                    .firstOrNull()
                // Coursera publishes the currently playing video as TITLE.
                // On the tested build ARTIST carries the course name; album and
                // subtitle may repeat the lesson and must not become the course.
                val rawChapter = title ?: displayTitle ?: displayDescription
                val university = albumArtist ?: rawAuthor?.takeUnless { candidate ->
                    candidate.equals(rawChapter, ignoreCase = true) ||
                        candidate.equals(artist, ignoreCase = true)
                }
                val courseTitle = artist?.takeUnless { candidate ->
                    candidate.equals(rawChapter, ignoreCase = true) ||
                        candidate.equals(university, ignoreCase = true) ||
                        candidate.matches(Regex("(?i)^\\s*(?:module|week|unit)\\s*[-:]?\\s*\\d+\\s*$"))
                } ?: notificationText.firstOrNull { candidate ->
                    candidate.isNotBlank() &&
                        !candidate.equals(rawChapter, ignoreCase = true) &&
                        !candidate.equals(university, ignoreCase = true) &&
                        !candidate.contains("module", ignoreCase = true) &&
                        candidate.length <= 160
                }
                val chapter = rawChapter?.let { candidate ->
                    val withoutCourse = courseTitle?.let { course ->
                        candidate.removePrefix(course).trim(' ', '-', ':', '·', '|')
                    } ?: candidate
                    withoutCourse.takeIf { it.isNotBlank() }
                }
                MappedMediaFields(
                    title = courseTitle ?: "Coursera course",
                    module = moduleNumber?.let { "Module $it" },
                    chapter = chapter,
                    author = university
                )
            }

            in UDEMY_PACKAGES -> {
                val allText = listOfNotNull(
                    title, displayTitle, displaySubtitle, displayDescription,
                    album, rawAuthor, artist, albumArtist
                ) + metadataTextValues(metadata) + notificationText
                val rawChapter = title ?: displayTitle ?: displayDescription
                val moduleNumber = allText.asSequence()
                    .mapNotNull { candidate ->
                        Regex("(?i)\\b(?:module|section|unit|week)\\s*[-:]?\\s*([0-9]+)\\b")
                            .find(candidate)?.groupValues?.getOrNull(1)
                    }
                    .firstOrNull()
                // Udemy publishes the lecture/video as TITLE. The course name is
                // usually DISPLAY_SUBTITLE or ALBUM—the reverse of our generic mapper.
                val courseTitle = listOfNotNull(
                    displaySubtitle,
                    album,
                    artist,
                    notificationText.firstOrNull()
                ).firstOrNull { candidate ->
                    candidate.isNotBlank() &&
                        !candidate.equals(rawChapter, ignoreCase = true) &&
                        !candidate.matches(
                            Regex("(?i)^\\s*(?:module|section|unit|week)\\s*[-:]?\\s*\\d+.*$")
                        )
                }
                val instructor = listOfNotNull(albumArtist, rawAuthor, artist)
                    .firstOrNull { candidate ->
                        !candidate.equals(courseTitle, ignoreCase = true) &&
                            !candidate.equals(rawChapter, ignoreCase = true)
                    }
                MappedMediaFields(
                    title = courseTitle ?: "Udemy course",
                    module = moduleNumber?.let { "Module $it" },
                    chapter = rawChapter?.takeUnless {
                        it.equals(courseTitle, ignoreCase = true)
                    },
                    author = instructor
                )
            }

            else -> {
                val chapter = displaySubtitle ?: album
                MappedMediaFields(title, null, chapter, author)
            }
        }
    }

    private fun appLabel(context: Context, packageName: String): String =
        androidMediaSourceNames[packageName] ?: try {
            val application = context.packageManager.getApplicationInfo(packageName, 0)
            context.packageManager.getApplicationLabel(application).toString()
        } catch (_: Exception) {
            packageName
        }

    private val UDEMY_PACKAGES = setOf(
        "com.udemy.android",
        "com.udemy.android.ufb"
    )
}


package com.shiro.reband

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Microsoft Band 2 — Official-Style Music & Media Controller Manager
 * ===================================================================
 * Connects Android's MediaSessionManager & AudioManager to:
 *   1. Our 2-page Metro IconButton Music Tile on Band 2 (Playback + swipe-left Volume),
 *      cloning the look, feel, and ergonomics of the official Band 2 Music player.
 *   2. The Band 2's native firmware Media Push events (PushServicePacketType.MediaEvent = 2).
 *
 * Works across Spotify, YouTube Music, Apple Music, Qobuz, Poweramp, Plexamp, Chrome, etc.
 */
object BandMediaManager {

    private const val TAG = "BandMediaManager"

    val MUSIC_TILE_ID: UUID = BandTileInstaller.MUSIC_TILE_ID
    val MUSIC_PAGE_ID: UUID = BandTileInstaller.MUSIC_PAGE_ID
    val MUSIC_VOLUME_PAGE_ID: UUID = BandTileInstaller.MUSIC_VOLUME_PAGE_ID

    // Playback page element IDs
    const val ELEMENT_TITLE: Short = 11
    const val ELEMENT_ARTIST: Short = 12
    const val ELEMENT_PREV: Short = 21
    const val ELEMENT_PLAY_PAUSE: Short = 22
    const val ELEMENT_NEXT: Short = 23

    // Volume page element IDs (24 & 25 kept identical to Band 1 Cargo layout)
    const val ELEMENT_VOL_DOWN: Short = 24
    const val ELEMENT_VOL_UP: Short = 25
    const val ELEMENT_MUTE: Short = 26
    const val ELEMENT_VOL_HEADER: Short = 31
    const val ELEMENT_VOL_METER: Short = 32

    // Registered RLE icon slots on MUSIC_TILE_ID (slots 0..1 are tile/badge icons)
    const val ICON_PLAY: Short = 2
    const val ICON_PAUSE: Short = 3
    const val ICON_PREV: Short = 4
    const val ICON_NEXT: Short = 5
    const val ICON_VOL_DOWN: Short = 6
    const val ICON_VOL_UP: Short = 7
    const val ICON_MUTE: Short = 8

    // Explicit ARGB colors (raw .lblob elements treat 0x02xxxxxx as dark RGB without theme flag bit)
    private const val COLOR_WHITE: Int = -1                     // 0xFFFFFFFF
    private const val COLOR_ARTIST_GREY: Int = 0xFFB8B8B8.toInt()
    private const val COLOR_VOLUME_BAR_BLUE: Int = 0xFF42A5F5.toInt()

    private var appContext: Context? = null
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var sessionsListenerRegistered: Boolean = false
    private var bleClientProvider: (() -> Band2BleClient?)? = null
    private var mainHandler: Handler? = null
    private var pendingVolumeSyncRunnable: Runnable? = null

    val statusFlow = MutableStateFlow("2-page Metro controls (Playback + swipe Volume)")

    var isTileOpen: Boolean = false
        private set

    var currentTitle: String = "No Media Playing"
        private set
    var currentArtist: String = "Tap Play to start"
        private set
    var isPlaying: Boolean = false
        private set

    private val mediaControllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            val playing = isActivePlaybackState(state?.state)
            Log.d(TAG, "onPlaybackStateChanged: playing=$playing, state=${state?.state}")
            if (playing != isPlaying) {
                isPlaying = playing
                if (isTileOpen) {
                    syncPlaybackPageToBand()
                }
            }
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            val title = extractTitle(metadata)
            val artist = extractArtist(metadata)
            Log.d(TAG, "onMetadataChanged: \"$title\" by \"$artist\"")
            if (title != currentTitle || artist != currentArtist) {
                currentTitle = title
                currentArtist = artist
                if (isTileOpen) {
                    syncPlaybackPageToBand()
                }
            }
        }
    }

    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        Log.i(TAG, "Active media sessions changed: ${controllers?.size ?: 0} sessions available")
        bindPreferredController(controllers)
        if (isTileOpen) {
            syncPlaybackPageToBand()
        }
    }

    fun init(context: Context, clientProvider: (() -> Band2BleClient?)? = null) {
        val app = context.applicationContext
        appContext = app
        mainHandler = Handler(Looper.getMainLooper())
        if (clientProvider != null) {
            bleClientProvider = clientProvider
        }

        try {
            val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            mediaSessionManager = msm

            if (msm != null && BandNotificationListenerService.isNotificationAccessGranted(app)) {
                val componentName = ComponentName(app, BandNotificationListenerService::class.java)
                if (!sessionsListenerRegistered) {
                    msm.addOnActiveSessionsChangedListener(sessionsChangedListener, componentName)
                    sessionsListenerRegistered = true
                }
                val initialSessions = msm.getActiveSessions(componentName)
                bindPreferredController(initialSessions)
                Log.i(TAG, "BandMediaManager initialized. Active session: ${activeController?.packageName}")
            } else {
                statusFlow.value = "Grant Notification Access for track & playback control"
                Log.w(TAG, "Notification Access not granted; active session polling deferred.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing BandMediaManager: ${e.message}", e)
        }
    }

    fun setClientProvider(provider: () -> Band2BleClient?) {
        bleClientProvider = provider
    }

    fun refreshActiveSession() {
        val ctx = appContext ?: return
        try {
            val msm = mediaSessionManager ?: ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            mediaSessionManager = msm
            if (msm != null && BandNotificationListenerService.isNotificationAccessGranted(ctx)) {
                val componentName = ComponentName(ctx, BandNotificationListenerService::class.java)
                if (!sessionsListenerRegistered) {
                    msm.addOnActiveSessionsChangedListener(sessionsChangedListener, componentName)
                    sessionsListenerRegistered = true
                }
                val sessions = msm.getActiveSessions(componentName)
                bindPreferredController(sessions)
            } else {
                statusFlow.value = "Notification Access off · enable in Settings"
            }
        } catch (e: Exception) {
            Log.w(TAG, "refreshActiveSession warning: ${e.message}")
        }
    }

    private fun isActivePlaybackState(state: Int?): Boolean =
        state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING

    /**
     * Scores active MediaControllers so we always control the real music player instead of
     * a stale background browser/system session.
     */
    internal fun scoreControllerState(
        playbackState: Int?,
        actions: Long,
        hasTitle: Boolean
    ): Int {
        var score = 0
        when (playbackState) {
            PlaybackState.STATE_PLAYING -> score += 100
            PlaybackState.STATE_BUFFERING -> score += 90
            PlaybackState.STATE_PAUSED -> score += 50
            PlaybackState.STATE_STOPPED -> score += 10
        }
        if (hasTitle) score += 20
        val controlBits = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT
        if ((actions and controlBits) != 0L) score += 15
        return score
    }

    private fun bindPreferredController(controllers: List<MediaController>?) {
        if (controllers.isNullOrEmpty()) {
            activeController?.unregisterCallback(mediaControllerCallback)
            activeController = null
            currentTitle = "No Media Playing"
            currentArtist = "Tap Play to start"
            isPlaying = false
            statusFlow.value = "No active media session · 0 apps"
            return
        }

        val preferred = controllers.maxByOrNull { c ->
            val st = c.playbackState
            val hasTitle = !c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank() ||
                !c.metadata?.description?.title.isNullOrBlank()
            scoreControllerState(st?.state, st?.actions ?: 0L, hasTitle)
        } ?: controllers.firstOrNull()

        if (preferred?.sessionToken != activeController?.sessionToken) {
            activeController?.unregisterCallback(mediaControllerCallback)
            activeController = preferred
            preferred?.registerCallback(mediaControllerCallback, mainHandler)
        }

        // Always refresh metadata & playback state from the chosen controller
        val md = preferred?.metadata
        currentTitle = extractTitle(md)
        currentArtist = extractArtist(md)
        isPlaying = isActivePlaybackState(preferred?.playbackState?.state)
        val pkgShort = preferred?.packageName?.substringAfterLast('.') ?: "Unknown"
        statusFlow.value = "$pkgShort · ${if (isPlaying) "Playing" else "Paused"} · ${controllers.size} session${if (controllers.size == 1) "" else "s"}"
        Log.i(TAG, "Bound to controller: ${preferred?.packageName} (playing=$isPlaying, \"$currentTitle\" by \"$currentArtist\")")
    }

    fun extractTitle(metadata: MediaMetadata?): String {
        if (metadata == null) return "No Media Playing"
        val t = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: metadata.description?.title?.toString()?.takeIf { it.isNotBlank() }
            ?: "No Media Playing"
        return t.trim().take(28)
    }

    fun extractArtist(metadata: MediaMetadata?): String {
        if (metadata == null) return "Tap Play to start"
        val a = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata.getString(MediaMetadata.METADATA_KEY_AUTHOR)?.takeIf { it.isNotBlank() }
            ?: metadata.getString(MediaMetadata.METADATA_KEY_COMPOSER)?.takeIf { it.isNotBlank() }
            ?: metadata.getString(MediaMetadata.METADATA_KEY_WRITER)?.takeIf { it.isNotBlank() }
            ?: metadata.description?.subtitle?.toString()?.takeIf { it.isNotBlank() }
            ?: metadata.description?.description?.toString()?.takeIf { it.isNotBlank() }
            ?: "Unknown Artist"
        return a.trim().take(28)
    }

    /**
     * Handles real-time tile events received from the Music tile on the wrist.
     */
    fun onTileEvent(event: BandTileInstaller.BandTileEvent, client: Band2BleClient? = bleClientProvider?.invoke()) {
        if (event.tileId != MUSIC_TILE_ID) return

        when (event.eventType) {
            BandTileInstaller.TileEventType.Opened -> {
                isTileOpen = true
                Log.i(TAG, "Music Tile Opened on Band wrist. Refreshing track & volume pages...")
                refreshActiveSession()
                syncTrackToBand(client)
            }
            BandTileInstaller.TileEventType.Closed -> {
                isTileOpen = false
                Log.i(TAG, "Music Tile Closed on Band wrist.")
            }
            BandTileInstaller.TileEventType.ButtonPressed -> {
                Log.i(TAG, "Music Tile Button Pressed: elementId=${event.elementId}")
                handleButtonPressed(event.elementId, client)
            }
        }
    }

    /**
     * Handles Band 2's native firmware Media Control push events (PushServicePacketType.MediaEvent = 2).
     * Event codes match official Microsoft Band SDK DeviceServiceProvider.sendMediaEvent:
     *   1 = Play, 2 = Pause, 3 = Next, 4 = Previous, 5 = Volume Up, 6 = Volume Down.
     */
    fun handleNativeBandMediaEvent(eventCode: Int, client: Band2BleClient? = bleClientProvider?.invoke()) {
        Log.i(TAG, "Native Band Media Event received: code=$eventCode")
        when (eventCode) {
            1 -> dispatchPlay(client)
            2 -> dispatchPause(client)
            3 -> handleButtonPressed(ELEMENT_NEXT.toInt(), client)
            4 -> handleButtonPressed(ELEMENT_PREV.toInt(), client)
            5 -> handleButtonPressed(ELEMENT_VOL_UP.toInt(), client)
            6 -> handleButtonPressed(ELEMENT_VOL_DOWN.toInt(), client)
            else -> Log.w(TAG, "Unhandled native Band media event code: $eventCode")
        }
    }

    private fun getFreshController(): MediaController? {
        refreshActiveSession()
        return activeController
    }

    private fun handleButtonPressed(elementId: Int, client: Band2BleClient?) {
        val audioManager = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        when (elementId.toShort()) {
            ELEMENT_PREV -> {
                Log.i(TAG, "Action: PREVIOUS TRACK")
                dispatchTrackSkip(
                    keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                    actionFlag = PlaybackState.ACTION_SKIP_TO_PREVIOUS
                ) { it.skipToPrevious() }
                scheduleConvergentSync(client, delayMs = 950L)
            }
            ELEMENT_PLAY_PAUSE -> {
                val controller = getFreshController()
                val currentlyPlaying = isActivePlaybackState(controller?.playbackState?.state) ||
                    (controller == null && audioManager?.isMusicActive == true)
                Log.i(TAG, "Action: PLAY/PAUSE TOGGLE (pkg=${controller?.packageName}, playing=$currentlyPlaying)")
                if (currentlyPlaying) {
                    dispatchPause(client, preloadedController = controller)
                } else {
                    dispatchPlay(client, preloadedController = controller)
                }
            }
            ELEMENT_NEXT -> {
                Log.i(TAG, "Action: NEXT TRACK")
                dispatchTrackSkip(
                    keyCode = KeyEvent.KEYCODE_MEDIA_NEXT,
                    actionFlag = PlaybackState.ACTION_SKIP_TO_NEXT
                ) { it.skipToNext() }
                scheduleConvergentSync(client, delayMs = 950L)
            }
            ELEMENT_VOL_DOWN -> {
                Log.i(TAG, "Action: VOLUME DOWN")
                audioManager?.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI
                )
                scheduleDebouncedVolumeSync(client)
            }
            ELEMENT_VOL_UP -> {
                Log.i(TAG, "Action: VOLUME UP")
                audioManager?.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_RAISE,
                    AudioManager.FLAG_SHOW_UI
                )
                scheduleDebouncedVolumeSync(client)
            }
            ELEMENT_MUTE -> {
                Log.i(TAG, "Action: VOLUME MUTE TOGGLE")
                if (audioManager != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        audioManager.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_TOGGLE_MUTE,
                            AudioManager.FLAG_SHOW_UI
                        )
                    } else {
                        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        val target = if (current > 0) 0 else (audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    }
                }
                scheduleDebouncedVolumeSync(client)
            }
            else -> {
                Log.w(TAG, "Unknown music button element ID: $elementId")
            }
        }
    }

    private fun scheduleDebouncedVolumeSync(client: Band2BleClient?) {
        val handler = mainHandler ?: return
        pendingVolumeSyncRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { syncVolumePageToBand(client) }
        pendingVolumeSyncRunnable = r
        // Debounce 350ms so rapid volume taps apply immediately without congesting RFCOMM
        handler.postDelayed(r, 350L)
    }

    private fun dispatchPlay(client: Band2BleClient?, preloadedController: MediaController? = null) {
        val controller = preloadedController ?: getFreshController()
        val stateBefore = controller?.playbackState?.state
        isPlaying = true
        var sentViaController = false
        if (controller != null) {
            try {
                controller.transportControls.play()
                sentViaController = true
                statusFlow.value = "Play → ${controller.packageName.substringAfterLast('.')}"
                Log.i(TAG, "Dispatched transportControls.play() to ${controller.packageName}")
            } catch (e: Exception) {
                Log.w(TAG, "transportControls.play() failed: ${e.message}")
            }
        }
        if (!sentViaController) {
            statusFlow.value = "Play → AudioManager media key"
            dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        } else {
            // Verify after 350ms: if the player ignored transportControls.play(), fall back to AudioManager
            mainHandler?.postDelayed({
                val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val stateAfter = controller?.playbackState?.state
                if (!isActivePlaybackState(stateAfter) && stateAfter == stateBefore && am?.isMusicActive != true) {
                    Log.i(TAG, "Play state unchanged after transportControls; falling back to AudioManager media key")
                    statusFlow.value = "Play fallback → AudioManager"
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                }
            }, 350L)
        }
        syncPlaybackPageToBand(client)
        scheduleConvergentSync(client, delayMs = 800L)
    }

    private fun dispatchPause(client: Band2BleClient?, preloadedController: MediaController? = null) {
        val controller = preloadedController ?: getFreshController()
        val stateBefore = controller?.playbackState?.state
        isPlaying = false
        var sentViaController = false
        if (controller != null) {
            try {
                controller.transportControls.pause()
                sentViaController = true
                statusFlow.value = "Pause → ${controller.packageName.substringAfterLast('.')}"
                Log.i(TAG, "Dispatched transportControls.pause() to ${controller.packageName}")
            } catch (e: Exception) {
                Log.w(TAG, "transportControls.pause() failed: ${e.message}")
            }
        }
        if (!sentViaController) {
            statusFlow.value = "Pause → AudioManager media key"
            dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        } else {
            mainHandler?.postDelayed({
                val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val stateAfter = controller?.playbackState?.state
                if (isActivePlaybackState(stateAfter) && stateAfter == stateBefore && am?.isMusicActive == true) {
                    Log.i(TAG, "Pause state unchanged after transportControls; falling back to AudioManager media key")
                    statusFlow.value = "Pause fallback → AudioManager"
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
                }
            }, 350L)
        }
        syncPlaybackPageToBand(client)
        scheduleConvergentSync(client, delayMs = 800L)
    }

    private fun dispatchTrackSkip(
        keyCode: Int,
        actionFlag: Long,
        transportAction: (MediaController.TransportControls) -> Unit
    ) {
        val controller = getFreshController()
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val label = if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) "Next" else "Prev"
        val controllerIsPlaying = isActivePlaybackState(controller?.playbackState?.state)

        // If music is actively playing in a different app than the bound paused controller,
        // route directly via AudioManager (system active media button session, like BT headphones).
        if (controller == null || (am?.isMusicActive == true && !controllerIsPlaying)) {
            statusFlow.value = "$label → AudioManager media key"
            dispatchMediaKey(keyCode)
            return
        }

        val titleBefore = extractTitle(controller.metadata)
        val mediaIdBefore = controller.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        val posBefore = controller.playbackState?.position ?: 0L
        val actions = controller.playbackState?.actions ?: 0L
        var invoked = false
        try {
            transportAction(controller.transportControls)
            invoked = true
            statusFlow.value = "$label → ${controller.packageName.substringAfterLast('.')}"
            Log.i(TAG, "Dispatched $label transport action to ${controller.packageName} (actions=0x${actions.toString(16)})")
        } catch (e: Exception) {
            Log.w(TAG, "Skip transport action failed: ${e.message}")
        }

        if (!invoked || (actions != 0L && (actions and actionFlag) == 0L)) {
            dispatchMediaKey(keyCode)
        } else {
            // Verify after 350ms: note that playback position naturally advances while playing,
            // so only consider the skip handled if track title/mediaId changed OR Prev rewound near 0s.
            mainHandler?.postDelayed({
                val titleAfter = extractTitle(controller.metadata)
                val mediaIdAfter = controller.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
                val posAfter = controller.playbackState?.position ?: posBefore
                val trackChanged = titleAfter != titleBefore || mediaIdAfter != mediaIdBefore
                val rewoundToStart = keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS &&
                    posBefore >= 3000L && posAfter < 2500L
                if (!trackChanged && !rewoundToStart) {
                    Log.i(TAG, "$label did not change track via transportControls; falling back to AudioManager media key")
                    statusFlow.value = "$label fallback → AudioManager"
                    dispatchMediaKey(keyCode)
                }
            }, 350L)
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            Log.i(TAG, "Dispatched AudioManager media key event: $keyCode")
        } catch (e: Exception) {
            Log.e(TAG, "Failed dispatching media key $keyCode: ${e.message}")
        }
    }

    private fun scheduleConvergentSync(client: Band2BleClient?, delayMs: Long) {
        mainHandler?.postDelayed({
            refreshActiveSession()
            if (isTileOpen) {
                syncPlaybackPageToBand(client)
            }
        }, delayMs)
    }

    private fun readVolumeState(): Pair<Int, Boolean> {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50 to false
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        val muted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.isStreamMute(AudioManager.STREAM_MUSIC) || cur == 0
        } else {
            cur == 0
        }
        val pct = ((cur.toDouble() / max.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        return pct to muted
    }

    /**
     * Pushes both pages to Band 2 (Volume first, Playback last so Playback opens as the main screen),
     * or the compact single-page layout on Band 1 (Cargo).
     */
    fun syncTrackToBand(client: Band2BleClient? = bleClientProvider?.invoke()) {
        val targetClient = client ?: bleClientProvider?.invoke()
        if (targetClient == null || !targetClient.isRfcommConnected) {
            Log.d(TAG, "Cannot sync music to Band: RFCOMM not connected")
            return
        }
        if (targetClient.bandClass == BandClass.CARGO) {
            val packet = BandTileInstaller.buildMusicPagePacket(
                title = currentTitle,
                artist = currentArtist,
                isPlaying = isPlaying,
                tileId = MUSIC_TILE_ID,
                pageId = MUSIC_PAGE_ID
            )
            targetClient.executeRfcommRawBytes(packet, "SetPages_MusicCargo", timeoutMs = 10000L)
            return
        }

        // Band 2 (Envoy): Push Volume page first (sits to the right), then Playback page last (opens first!)
        syncVolumePageToBand(targetClient)
        syncPlaybackPageToBand(targetClient)
    }

    private fun syncPlaybackPageToBand(client: Band2BleClient? = bleClientProvider?.invoke()) {
        val targetClient = client ?: bleClientProvider?.invoke()
        if (targetClient == null || !targetClient.isRfcommConnected) return
        val packet = if (targetClient.bandClass == BandClass.CARGO) {
            BandTileInstaller.buildMusicPagePacket(currentTitle, currentArtist, isPlaying)
        } else {
            BandTileInstaller.buildMusicPlaybackPagePacket(currentTitle, currentArtist, isPlaying)
        }
        targetClient.executeRfcommRawBytes(packet, "SetPages_MusicPlayback", timeoutMs = 10000L)
        Log.i(TAG, "Queued Music playback page: \"$currentTitle\" - \"$currentArtist\" (playing=$isPlaying)")
    }

    private fun syncVolumePageToBand(client: Band2BleClient? = bleClientProvider?.invoke()) {
        val targetClient = client ?: bleClientProvider?.invoke()
        if (targetClient == null || !targetClient.isRfcommConnected) return
        if (targetClient.bandClass == BandClass.CARGO) return
        val (pct, muted) = readVolumeState()
        val packet = BandTileInstaller.buildMusicVolumePagePacket(volumePercent = pct, isMuted = muted)
        targetClient.executeRfcommRawBytes(packet, "SetPages_MusicVolume", timeoutMs = 10000L)
    }

    // ─── OFFICIAL-STYLE BAND 2 LAYOUT BLOBS (2-PAGE METRO ICONBUTTON UI) ────

    /**
     * Band 2 (Envoy) Page 1 — Playback Controls (Layout Index 0, 268 bytes):
     *   - Root Vertical FlowPanel (245×128)
     *   - Title TextBlock (id 11, Medium font, crisp white)
     *   - Artist TextBlock (id 12, Small font, Band Secondary Text theme color)
     *   - Horizontal Controls FlowPanel (245×60, 3 large IconButtons: Prev 78px, Play/Pause 81px, Next 78px)
     */
    fun buildMusicPlaybackLayoutBlob(): ByteArray {
        val totalElements = 7
        val buf = ByteBuffer.allocate(276).order(ByteOrder.LITTLE_ENDIAN)
        writeLayoutHeader(buf, totalElements)

        // Root FlowPanel: Vertical (1001, id 1, 3 children)
        writeLayoutElement(buf, 1001, 1, 3, 15, 0, 245, 128, 0, 0, 0, 0, 0x40001000, 0, COLOR_WHITE)

        // Title TextBlock (3001, id 11, font=0 Small for crisp fit, baseline=21, white)
        val titleCustom = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(21).array()
        writeLayoutElement(buf, 3001, ELEMENT_TITLE, 0, 0, 0, 245, 28, 0, 4, 0, 0, 0x4840, 0, COLOR_WHITE, titleCustom)

        // Artist TextBlock (3001, id 12, font=0 Small, baseline=17, explicit crisp light grey)
        val artCustom = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(17).array()
        writeLayoutElement(buf, 3001, ELEMENT_ARTIST, 0, 0, 0, 245, 24, 0, 0, 0, 0, 0x4840, 0, COLOR_ARTIST_GREY, artCustom)

        // Controls Horizontal FlowPanel (1001, id 2, 3 IconButton children)
        writeLayoutElement(buf, 1001, 2, 3, 0, 0, 245, 58, 0, 6, 0, 0, 0x40000840, 0, COLOR_WHITE)

        // 3 Generous Metro IconButtons (type 3304): Prev (78), Play/Pause (81), Next (78) + 4px gaps = 245px
        val iconBtnStyle = 0x40000140
        writeLayoutElement(buf, 3304, ELEMENT_PREV, 0, 0, 0, 78, 54, 0, 0, 4, 0, iconBtnStyle, 0, 0xFF202020.toInt())
        writeLayoutElement(buf, 3304, ELEMENT_PLAY_PAUSE, 0, 0, 0, 81, 54, 0, 0, 4, 0, iconBtnStyle, 0, 0xFF0078D7.toInt())
        writeLayoutElement(buf, 3304, ELEMENT_NEXT, 0, 0, 0, 78, 54, 0, 0, 0, 0, iconBtnStyle, 0, 0xFF202020.toInt())

        return buf.array()
    }

    /**
     * Band 2 (Envoy) Page 2 — Volume Controls (Layout Index 1, swipe left, 276 bytes):
     *   - Root Vertical FlowPanel (245×128)
     *   - Header TextBlock (id 31, Small font, white: "VOLUME  67%" / "MUTED")
     *   - Meter TextBlock (id 32, Small font, sky blue: visual level bar)
     *   - Horizontal Controls FlowPanel (245×58, 3 large IconButtons: Vol- 78px, Mute 81px, Vol+ 78px)
     */
    fun buildMusicVolumeLayoutBlob(): ByteArray {
        val totalElements = 7
        val buf = ByteBuffer.allocate(276).order(ByteOrder.LITTLE_ENDIAN)
        writeLayoutHeader(buf, totalElements)

        writeLayoutElement(buf, 1001, 1, 3, 15, 0, 245, 128, 0, 0, 0, 0, 0x40001000, 0, COLOR_WHITE)

        val hdrCustom = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(21).array()
        writeLayoutElement(buf, 3001, ELEMENT_VOL_HEADER, 0, 0, 0, 245, 28, 0, 4, 0, 0, 0x4840, 0, COLOR_WHITE, hdrCustom)

        val meterCustom = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(17).array()
        writeLayoutElement(buf, 3001, ELEMENT_VOL_METER, 0, 0, 0, 245, 24, 0, 0, 0, 0, 0x4840, 0, COLOR_VOLUME_BAR_BLUE, meterCustom)

        writeLayoutElement(buf, 1001, 2, 3, 0, 0, 245, 58, 0, 6, 0, 0, 0x40000840, 0, COLOR_WHITE)

        val iconBtnStyle = 0x40000140
        writeLayoutElement(buf, 3304, ELEMENT_VOL_DOWN, 0, 0, 0, 78, 54, 0, 0, 4, 0, iconBtnStyle, 0, 0xFF202020.toInt())
        writeLayoutElement(buf, 3304, ELEMENT_MUTE, 0, 0, 0, 81, 54, 0, 0, 4, 0, iconBtnStyle, 0, 0xFF202020.toInt())
        writeLayoutElement(buf, 3304, ELEMENT_VOL_UP, 0, 0, 0, 78, 54, 0, 0, 0, 0, iconBtnStyle, 0, 0xFF202020.toInt())

        return buf.array()
    }

    /**
     * Legacy single-page 5-TextButton layout (used on Band 1 / Cargo where IconButton is unsupported).
     */
    fun buildMusicPageLayoutBlob(isEnvoy: Boolean = true): ByteArray {
        val totalElements = 9
        val buf = ByteBuffer.allocate(348).order(ByteOrder.LITTLE_ENDIAN)
        writeLayoutHeader(buf, totalElements)

        val screenH: Short = if (isEnvoy) 128 else 105
        val titleH: Short = if (isEnvoy) 30 else 26
        val titleBase: Short = if (isEnvoy) 24 else 20
        val artH: Short = if (isEnvoy) 24 else 20
        val artBase: Short = if (isEnvoy) 18 else 16
        val ctrlH: Short = if (isEnvoy) 52 else 44
        val ctrlMt: Short = if (isEnvoy) 6 else 2
        val btnH: Short = if (isEnvoy) 46 else 40

        writeLayoutElement(buf, 1001, 1, 3, 15, 0, 245, screenH, 0, 0, 0, 0, 0x40001000, 0, COLOR_WHITE)

        val titleCustom = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(titleBase).array()
        writeLayoutElement(buf, 3001, ELEMENT_TITLE, 0, 0, 0, 245, titleH, 0, 0, 0, 0, 0x4840, 0, COLOR_WHITE, titleCustom)

        val artCustom = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(artBase).array()
        writeLayoutElement(buf, 3001, ELEMENT_ARTIST, 0, 0, 0, 245, artH, 0, 0, 0, 0, 0x4840, 0, COLOR_WHITE, artCustom)

        writeLayoutElement(buf, 1001, 2, 5, 0, 0, 245, ctrlH, 0, ctrlMt, 0, 0, 0x40000840, 0, COLOR_WHITE)

        val btnStyle = 0x40000140
        val btnColor = -8355712 // 0xFF808080
        writeLayoutElement(buf, 3303, ELEMENT_PREV, 0, 0, 0, 44, btnH, 0, 0, 4, 0, btnStyle, 0, btnColor)
        writeLayoutElement(buf, 3303, ELEMENT_PLAY_PAUSE, 0, 0, 0, 53, btnH, 0, 0, 4, 0, btnStyle, 0, btnColor)
        writeLayoutElement(buf, 3303, ELEMENT_NEXT, 0, 0, 0, 44, btnH, 0, 0, 4, 0, btnStyle, 0, btnColor)
        writeLayoutElement(buf, 3303, ELEMENT_VOL_DOWN, 0, 0, 0, 44, btnH, 0, 0, 4, 0, btnStyle, 0, btnColor)
        writeLayoutElement(buf, 3303, ELEMENT_VOL_UP, 0, 0, 0, 44, btnH, 0, 0, 0, 0, btnStyle, 0, btnColor)

        return buf.array()
    }

    private fun writeLayoutHeader(buf: ByteBuffer, totalElements: Int) {
        buf.putShort(1.toShort())
        buf.putShort(0.toShort())
        buf.putShort(0.toShort())
        buf.putShort(1.toShort()) // PageHeader
        buf.putShort(0.toShort())
        buf.putShort(1.toShort()) // root count
        buf.putShort(totalElements.toShort())
        buf.putShort(0xFFFE.toShort())
    }

    private fun writeLayoutElement(
        buf: ByteBuffer,
        typeId: Short,
        elemId: Short,
        childCount: Short,
        x: Short,
        y: Short,
        w: Short,
        h: Short,
        ml: Short,
        mt: Short,
        mr: Short,
        mb: Short,
        style: Int,
        status: Int,
        color: Int,
        custom: ByteArray = ByteArray(0)
    ) {
        buf.putShort(typeId)
        buf.putShort(elemId)
        buf.putShort(childCount)
        buf.putShort(x)
        buf.putShort(y)
        buf.putShort((x + w).toShort())
        buf.putShort((y + h).toShort())
        buf.putShort(ml)
        buf.putShort(mt)
        buf.putShort(mr)
        buf.putShort(mb)
        buf.putInt(style)
        buf.putInt(status)
        buf.putInt(color)
        if (custom.isNotEmpty()) {
            buf.put(custom)
        }
        buf.putShort((65535 - (typeId.toInt() and 0xFFFF)).toShort())
    }

    // ─── CRISP VECTOR-DRAWN METRO MEDIA ICONS (RLE SLOTS 0..8) ──────────────

    /**
     * Builds all 9 RLE icons for the Music tile on Band 2:
     *   0 = main tile icon, 1 = small badge icon,
     *   2 = Play, 3 = Pause, 4 = Prev, 5 = Next, 6 = Vol-, 7 = Vol+, 8 = Mute.
     */
    fun buildMusicTileIconsRle(context: Context? = appContext, mainSize: Int = 46): List<ByteArray> {
        val basePair = BandTileInstaller.getStockTileIconRles(MUSIC_TILE_ID, targetSize = mainSize, context = context)
            ?: listOf(
                BandTileInstaller.encodeIconRle(BandTileInstaller.BandIcon.fromBitmap(renderVectorIcon(ICON_PLAY, mainSize), mainSize, mainSize)),
                BandTileInstaller.encodeIconRle(BandTileInstaller.BandIcon.fromBitmap(renderVectorIcon(ICON_PLAY, 24), 24, 24))
            )
        val controlSlots = listOf(ICON_PLAY, ICON_PAUSE, ICON_PREV, ICON_NEXT, ICON_VOL_DOWN, ICON_VOL_UP, ICON_MUTE)
        val controlIcons = controlSlots.map { slot ->
            val bmp = renderVectorIcon(slot, size = 32)
            BandTileInstaller.encodeIconRle(BandTileInstaller.BandIcon.fromBitmap(bmp, 32, 32))
        }
        return basePair + controlIcons
    }

    private fun renderVectorIcon(slot: Short, size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size.toFloat()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = s * 0.095f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        when (slot) {
            ICON_PLAY -> {
                val p = Path().apply {
                    moveTo(s * 0.28f, s * 0.16f)
                    lineTo(s * 0.82f, s * 0.50f)
                    lineTo(s * 0.28f, s * 0.84f)
                    close()
                }
                canvas.drawPath(p, fill)
            }
            ICON_PAUSE -> {
                canvas.drawRect(s * 0.22f, s * 0.18f, s * 0.42f, s * 0.82f, fill)
                canvas.drawRect(s * 0.58f, s * 0.18f, s * 0.78f, s * 0.82f, fill)
            }
            ICON_PREV -> {
                canvas.drawRect(s * 0.16f, s * 0.22f, s * 0.29f, s * 0.78f, fill)
                val p = Path().apply {
                    moveTo(s * 0.82f, s * 0.22f)
                    lineTo(s * 0.34f, s * 0.50f)
                    lineTo(s * 0.82f, s * 0.78f)
                    close()
                }
                canvas.drawPath(p, fill)
            }
            ICON_NEXT -> {
                val p = Path().apply {
                    moveTo(s * 0.18f, s * 0.22f)
                    lineTo(s * 0.66f, s * 0.50f)
                    lineTo(s * 0.18f, s * 0.78f)
                    close()
                }
                canvas.drawPath(p, fill)
                canvas.drawRect(s * 0.71f, s * 0.22f, s * 0.84f, s * 0.78f, fill)
            }
            ICON_VOL_DOWN -> {
                drawSpeakerBody(canvas, s, fill)
                // Minus bar on the right
                canvas.drawLine(s * 0.62f, s * 0.50f, s * 0.88f, s * 0.50f, stroke)
            }
            ICON_VOL_UP -> {
                drawSpeakerBody(canvas, s, fill)
                // Plus sign on the right
                canvas.drawLine(s * 0.62f, s * 0.50f, s * 0.88f, s * 0.50f, stroke)
                canvas.drawLine(s * 0.75f, s * 0.37f, s * 0.75f, s * 0.63f, stroke)
            }
            ICON_MUTE -> {
                drawSpeakerBody(canvas, s, fill)
                // Crisp X on the right
                canvas.drawLine(s * 0.62f, s * 0.36f, s * 0.86f, s * 0.64f, stroke)
                canvas.drawLine(s * 0.86f, s * 0.36f, s * 0.62f, s * 0.64f, stroke)
            }
        }
        return bmp
    }

    private fun drawSpeakerBody(canvas: Canvas, s: Float, paint: Paint) {
        val speaker = Path().apply {
            moveTo(s * 0.12f, s * 0.38f)
            lineTo(s * 0.28f, s * 0.38f)
            lineTo(s * 0.48f, s * 0.20f)
            lineTo(s * 0.48f, s * 0.80f)
            lineTo(s * 0.28f, s * 0.62f)
            lineTo(s * 0.12f, s * 0.62f)
            close()
        }
        canvas.drawPath(speaker, paint)
    }

    fun cleanup() {
        try {
            pendingVolumeSyncRunnable?.let { mainHandler?.removeCallbacks(it) }
            pendingVolumeSyncRunnable = null
            activeController?.unregisterCallback(mediaControllerCallback)
            activeController = null
            if (sessionsListenerRegistered) {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
                sessionsListenerRegistered = false
            }
        } catch (_: Exception) {}
        appContext = null
        bleClientProvider = null
    }
}

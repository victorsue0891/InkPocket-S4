package tw.inkpocket.s4

import android.os.*
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

@androidx.annotation.OptIn(UnstableApi::class)
class PlayerService : MediaSessionService(), Player.Listener {
    private val app get() = application as Pocket
    private lateinit var session: MediaSession
    private lateinit var player: ExoPlayer
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var sleep: Job? = null
    private var completed: String? = null
    private var stationId: String? = null
    private var reconnect: Job? = null
    private val retries = ReconnectBudget()

    override fun onCreate() {
        super.onCreate()
        val source = DefaultDataSource.Factory(this, OkHttpDataSource.Factory(secureClient))
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(source))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(this)
        session = MediaSession.Builder(this, player).build()
        app.playerRunning = true
        app.scope.launch { for (write in writes) write() }
        main.launch {
            while (isActive) {
                delay(15000)
                if (player.isPlaying) save()
            }
        }
        main.launch {
            app.timer.collect { until ->
                sleep?.cancel()
                if (until > 0) sleep = main.launch {
                    while (SystemClock.elapsedRealtime() < until)
                        delay(minOf(10000, until - SystemClock.elapsedRealtime()))
                    if (player.currentMediaItem?.mediaId.isStationId()) player.stopRadio() else player.pause()
                    app.timer.value = 0
                }
            }
        }
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    private fun save(item: MediaItem? = player.currentMediaItem, pos: Long = player.currentPosition,
                     duration: Long = player.duration) {
        val key = item?.mediaId ?: return
        if ('/' !in key) return
        val at = System.currentTimeMillis()
        val position = if (completed == key || (duration > 0 && pos >= duration)) 0L else pos.coerceAtLeast(0)
        writes.trySend { app.shelf.save(key.substringBefore('/'), key.substringAfter('/'), position, duration, at) }
    }
    override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        if (old.mediaItem?.mediaId != new.mediaItem?.mediaId) save(old.mediaItem, old.positionMs, 0)
        else save()
    }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val next = mediaItem?.mediaId?.takeIf { it.isStationId() }
        if (next == stationId) return
        cancelReconnect()
        stationId = next
        player.setWakeMode(if (next == null) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
    }
    private fun cancelReconnect() {
        reconnect?.cancel()
        reconnect = null
        retries.reset()
        app.radioRetry.value = false
    }
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) cancelReconnect()
    }
    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying && stationId != null) {
            retries.playing(SystemClock.elapsedRealtime())
            app.radioRetry.value = false
        }
        save()
    }
    private fun retryRadio(recoverable: Boolean) {
        val item = player.currentMediaItem ?: return
        if (!player.playWhenReady || reconnect != null) return
        val wait = if (recoverable) retries.nextDelay(SystemClock.elapsedRealtime()) else null
        if (wait == null) {
            player.stopRadio()
            app.timer.value = 0
            app.message.tryEmit("無法收聽，請檢查網路或電台網址")
            return
        }
        app.radioRetry.value = true
        reconnect = main.launch {
            delay(wait)
            reconnect = null
            if (player.currentMediaItem != item || !player.playWhenReady || player.isPlaying) return@launch
            val until = app.timer.value
            if (until > 0 && SystemClock.elapsedRealtime() >= until) return@launch
            // Reopen at the live edge. Never request the old byte offset.
            player.setMediaItem(item)
            player.prepare()
            player.play()
        }
    }
    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED) {
            val key = player.currentMediaItem?.mediaId ?: return
            if (key.isStationId()) return retryRadio(true)
            if (key == completed || '/' !in key) return
            completed = key
            save(pos = 0)
            val pocket = app
            writes.trySend {
                val ep = pocket.shelf.episode(key.substringBefore('/'), key.substringAfter('/'))
                if (ep != null) pocket.downloads.removeAudio(ep, ended = true)
            }
        }
        if (state == Player.STATE_READY) {
            completed = null
            save()
        }
    }
    override fun onPlayerError(error: PlaybackException) {
        if (player.currentMediaItem?.mediaId.isStationId()) {
            return retryRadio(error.errorCode in 2000..2999 || error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT)
        }
        app.message.tryEmit("播放失敗，請檢查網路或重新下載")
    }
    override fun onDestroy() {
        cancelReconnect()
        app.playerRunning = false
        save(pos = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition)
        writes.close()
        main.cancel()
        app.timer.value = 0
        player.removeListener(this)
        session.release()
        player.release()
        super.onDestroy()
    }
}

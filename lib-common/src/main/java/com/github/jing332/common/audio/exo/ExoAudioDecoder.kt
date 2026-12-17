package com.github.jing332.common.audio.exo

import android.annotation.SuppressLint
import android.content.Context
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.MediaSource
import com.drake.net.utils.withMain
import com.github.jing332.common.audio.ExoPlayerHelper
import com.github.jing332.common.utils.runOnUI
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@SuppressLint("UnsafeOptInUsageError")
class ExoAudioDecoder(val context: Context) {
    private val mContinuation = AtomicReference<CancellableContinuation<Unit>?>(null)
    var callback: Callback? = null

    private var mExoPlayer: ExoPlayer? = null

    private fun getOrCreatePlayer(): ExoPlayer {
        return mExoPlayer ?: run {
            val rendererFactory = object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean
                ): AudioSink {
                    return DecoderAudioSink(
                        onPcmBuffer = {
                            callback?.onReadPcmAudio(it)
                        },
                        onEndOfStream = {
                        }
                    )
                }
            }

            ExoPlayer.Builder(context, rendererFactory).build().apply {
                addListener(object : Player.Listener {
                    @SuppressLint("SwitchIntDef")
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            ExoPlayer.STATE_ENDED -> {
                                resumeSuccess()
                            }
                        }

                        super.onPlaybackStateChanged(playbackState)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        super.onPlayerError(error)
                        resumeError(error)
                    }
                })

                playWhenReady = true
            }.also { mExoPlayer = it }
        }
    }

    private fun resumeSuccess() {
        val cont = mContinuation.getAndSet(null)
        if (cont != null && cont.isActive) {
            cont.resume(Unit)
        }
    }

    private fun resumeError(error: Throwable) {
        val cont = mContinuation.getAndSet(null)
        if (cont != null && cont.isActive) {
            cont.resumeWithException(error)
        }
    }

    @Throws(ExoPlaybackException::class)
    suspend fun doDecode(bytes: ByteArray) {
        if (bytes.isNotEmpty())
            decodeInternal(ExoPlayerHelper.createMediaSourceFromByteArray(context, bytes))
    }

    @Throws(ExoPlaybackException::class)
    suspend fun doDecode(inputStream: InputStream) {
        decodeInternal(ExoPlayerHelper.createMediaSourceFromInputStream(context, inputStream))
    }

    private suspend fun decodeInternal(mediaSource: MediaSource) {
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                mContinuation.set(continuation)
                continuation.invokeOnCancellation {
                    mContinuation.compareAndSet(continuation, null)
                    runOnUI {
                        mExoPlayer?.let { player ->
                            if (!player.isReleased) player.stop()
                        }
                    }
                }

                runOnUI {
                    try {
                        val player = getOrCreatePlayer()
                        if (player.isReleased) {
                            resumeError(IllegalStateException("ExoPlayer is released"))
                            return@runOnUI
                        }
                        player.setMediaSource(mediaSource)
                        player.prepare()
                    } catch (t: Throwable) {
                        resumeError(t)
                    }
                }
            }
        } finally {
            mContinuation.set(null)
        }
    }

    fun interface Callback {
        fun onReadPcmAudio(byteBuffer: ByteBuffer)
    }

    suspend fun destroy() {
        withMain {
            mExoPlayer?.let { player ->
                if (!player.isReleased) player.release()
            }
            mExoPlayer = null
        }
        mContinuation.getAndSet(null)?.cancel()
        callback = null
    }
}

package br.tvreporter.srt

import android.content.Context
import android.net.Uri
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

class ReturnSrtPlayer(
    context: Context,
    private val videoLayout: VLCVideoLayout,
    private val onStateChanged: (String) -> Unit
) {
    private val libVlc = LibVLC(
        context,
        arrayListOf(
            "--network-caching=200",
            "--live-caching=200",
            "--clock-jitter=0",
            "--clock-synchro=0"
        )
    )

    private val player = MediaPlayer(libVlc)
    private var volume = 100

    init {
        player.attachViews(videoLayout, null, false, false)
        player.setEventListener { event ->
            when (event.type) {
                MediaPlayer.Event.Opening -> onStateChanged("CONECTANDO")
                MediaPlayer.Event.Playing -> {
                    ensureAudioTrack()
                    applyVolume()
                    onStateChanged("RETORNO OK")
                }
                MediaPlayer.Event.ESAdded -> {
                    ensureAudioTrack()
                    applyVolume()
                }
                MediaPlayer.Event.Buffering -> {
                    if (event.buffering < 100f) onStateChanged("BUFFER ${event.buffering.toInt()}%")
                }
                MediaPlayer.Event.EndReached -> onStateChanged("SEM SINAL")
                MediaPlayer.Event.EncounteredError -> onStateChanged("ERRO")
                MediaPlayer.Event.Stopped -> onStateChanged("PARADO")
            }
        }
    }

    fun play(host: String, port: Int, latencyMs: Int = 200) {
        stop()

        // O VLC conecta em SRT como Caller por padrão; o vMix deve estar como Listener.
        val media = Media(libVlc, Uri.parse("srt://$host:$port"))
        media.addOption(":srt-latency=$latencyMs")
        media.addOption(":network-caching=$latencyMs")
        media.addOption(":live-caching=$latencyMs")
        media.addOption(":drop-late-frames")
        media.addOption(":skip-frames")
        player.media = media
        media.release()

        onStateChanged("CONECTANDO")
        player.play()
    }

    /** Volume do áudio do retorno (0 = mudo, 100 = normal). */
    fun setVolume(percent: Int) {
        volume = percent.coerceIn(0, 100)
        applyVolume()
    }

    /** Às vezes o áudio do retorno chega depois do vídeo e o VLC não liga a faixa de áudio. */
    private fun ensureAudioTrack() {
        runCatching {
            if (player.audioTrack == -1 && player.audioTracksCount > 0) {
                player.audioTracks?.firstOrNull { it.id != -1 }?.let { player.audioTrack = it.id }
            }
        }
    }

    private fun applyVolume() {
        runCatching { player.volume = volume }
    }

    fun stop() {
        // Para também quando ainda está conectando/bufferizando, não só quando já toca.
        runCatching { player.stop() }
    }

    fun release() {
        runCatching { player.stop() }
        runCatching { player.detachViews() }
        runCatching { player.release() }
        runCatching { libVlc.release() }
    }
}

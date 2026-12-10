package br.tvreporter.srt

import io.github.thibaultbee.streampack.core.configuration.BitrateRegulatorConfig
import io.github.thibaultbee.streampack.core.elements.metrics.EndpointMetricsTracker
import io.github.thibaultbee.streampack.ext.srt.elements.endpoints.SrtEndpointMetrics
import io.github.thibaultbee.streampack.ext.srt.regulator.SrtBitrateRegulator
import kotlin.math.max
import kotlin.math.min

/**
 * Bitrate adaptativo: baixa rápido quando a rede perde pacotes ou congestiona e
 * sobe devagar quando a rede fica estável por alguns segundos.
 * (Chamado a cada 500 ms pelo StreamPack.)
 */
class AdaptiveSrtBitrateRegulator(
    metricsTracker: EndpointMetricsTracker,
    bitrateRegulatorConfig: BitrateRegulatorConfig,
    onVideoTargetBitrateChange: ((Int) -> Unit),
    onAudioTargetBitrateChange: ((Int) -> Unit)
) : SrtBitrateRegulator(
    metricsTracker,
    bitrateRegulatorConfig,
    onVideoTargetBitrateChange,
    onAudioTargetBitrateChange
) {
    private var stableTicks = 0

    override fun update(currentVideoBitrate: Int, currentAudioBitrate: Int) {
        val metrics = metricsTracker.cumulative as? SrtEndpointMetrics ?: return
        val stats = metrics.rawMetrics.bistatsOrNull(clear = true, instantaneous = true) ?: return
        val range = bitrateRegulatorConfig.videoBitrateRange

        val newBitrate = when {
            stats.pktSndLoss > 0 -> {
                stableTicks = 0
                currentVideoBitrate - max(currentVideoBitrate * 20 / 100, 150_000)
            }
            stats.pktSndBuf > 50 -> {
                stableTicks = 0
                currentVideoBitrate - max(currentVideoBitrate * 10 / 100, 100_000)
            }
            currentVideoBitrate < range.upper -> {
                stableTicks++
                if (stableTicks >= 10) { // ~5 s estável
                    stableTicks = 0
                    currentVideoBitrate + min(range.upper / 10, 400_000)
                } else {
                    0
                }
            }
            else -> {
                stableTicks = 0
                0
            }
        }
        if (newBitrate > 0 && newBitrate != currentVideoBitrate) {
            onVideoTargetBitrateChange(newBitrate)
        }
    }

    class Factory : SrtBitrateRegulator.Factory {
        override fun newBitrateRegulator(
            metricsTracker: EndpointMetricsTracker,
            bitrateRegulatorConfig: BitrateRegulatorConfig,
            onVideoTargetBitrateChange: ((Int) -> Unit),
            onAudioTargetBitrateChange: ((Int) -> Unit)
        ): SrtBitrateRegulator = AdaptiveSrtBitrateRegulator(
            metricsTracker,
            bitrateRegulatorConfig,
            onVideoTargetBitrateChange,
            onAudioTargetBitrateChange
        )
    }
}

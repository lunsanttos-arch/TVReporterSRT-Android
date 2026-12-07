package br.tvreporter.srt

import android.media.AudioDeviceInfo
import android.media.AudioManager

/** Onde o áudio do retorno sai. Mesmas opções do app do iPhone. */
enum class ReturnAudioOutput(val key: String, val label: String, val shortLabel: String) {
    HEADPHONES("fone", "Só no fone (sem fone, fica mudo)", "🎧 FONE"),
    AUTO("auto", "Fone ou alto-falante (automático)", "🔊 AUTO"),
    OFF("mudo", "Sem som", "🔇 MUDO");

    fun next(): ReturnAudioOutput = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromKey(key: String?): ReturnAudioOutput = entries.firstOrNull { it.key == key } ?: HEADPHONES
    }
}

object Headphones {
    private val headphoneTypes = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET
    )

    /** Fone com fio, USB-C ou Bluetooth conectado. */
    fun isConnected(audioManager: AudioManager): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in headphoneTypes }
}

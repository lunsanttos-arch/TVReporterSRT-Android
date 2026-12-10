package br.tvreporter.srt

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Range
import android.view.GestureDetector
import android.view.Surface
import android.widget.AdapterView
import android.widget.Button
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaFormat
import android.os.Bundle
import android.util.Size
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.material.tabs.TabLayout
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import br.tvreporter.srt.databinding.ActivityMainBinding
import io.github.thibaultbee.streampack.core.elements.sources.video.camera.extensions.defaultCameraId
import io.github.thibaultbee.streampack.core.interfaces.releaseBlocking
import io.github.thibaultbee.streampack.core.interfaces.setCameraId
import io.github.thibaultbee.streampack.core.interfaces.startStream
import io.github.thibaultbee.streampack.core.streamers.single.AudioConfig
import io.github.thibaultbee.streampack.core.streamers.single.SingleStreamer
import io.github.thibaultbee.streampack.core.streamers.single.VideoConfig
import io.github.thibaultbee.streampack.core.configuration.BitrateRegulatorConfig
import io.github.thibaultbee.streampack.core.elements.metrics.WithEndpointMetrics
import io.github.thibaultbee.streampack.core.elements.sources.video.camera.ICameraSource
import io.github.thibaultbee.streampack.ext.srt.configuration.mediadescriptor.SrtMediaDescriptor
import io.github.thibaultbee.streampack.ext.srt.elements.endpoints.SrtRawMetrics
import io.github.thibaultbee.streampack.ext.srt.regulator.controllers.intervalSrtBitrateRegulatorControllerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var streamer: SingleStreamer
    private lateinit var returnPlayer: ReturnSrtPlayer
    private lateinit var audioManager: AudioManager
    private val headphoneCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = applyReturnAudio()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = applyReturnAudio()
    }

    private var isStreaming = false
    private var isPrepared = false
    private var isMuted = false
    private var prepareJob: Job? = null

    // Reconexão automática e saúde da conexão
    private var isReconnecting = false
    private var reconnectJob: Job? = null
    private var healthJob: Job? = null
    private var currentDescriptor: SrtMediaDescriptor? = null

    // Bateria e temperatura
    private var batteryPercent = 100
    private var isCharging = false
    private var thermalStatus = 0
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) batteryPercent = level * 100 / scale
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            updateWarning()
        }
    }
    private var thermalListener: Any? = null

    // Foco/exposição travados (toque longo na imagem)
    private var isFocusLocked = false

    private data class CameraChoice(val id: String, val label: String)
    private data class MicrophoneChoice(val id: Int?, val label: String)

    private var cameraChoices: List<CameraChoice> = emptyList()
    private var microphoneChoices: List<MicrophoneChoice> = emptyList()

    private val bitrateOptions = listOf(2, 3, 4, 6, 8)
    private val latencyOptions = listOf(120, 200, 300, 500, 1000)
    private val fpsOptions = listOf(30, 60)
    private val resolutionOptions = listOf(1080, 720)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val cameraGranted = result[Manifest.permission.CAMERA] == true || hasCameraPermission()
            val micGranted = result[Manifest.permission.RECORD_AUDIO] == true || hasMicPermission()
            if (cameraGranted && micGranted) {
                prepareStreamer()
            } else {
                setStatus("SEM PERMISSÃO")
                showToast("Câmera e microfone são necessários para transmitir.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        streamer = SingleStreamer(applicationContext)
        returnPlayer = ReturnSrtPlayer(applicationContext, binding.returnVideo) { state ->
            runOnUiThread {
                binding.returnStatusText.text = state
                binding.returnStatusText.setTextColor(
                    when (state) {
                        "RETORNO OK" -> Color.rgb(129, 199, 132)
                        "ERRO", "SEM SINAL" -> Color.rgb(239, 83, 80)
                        else -> Color.rgb(255, 204, 128)
                    }
                )
            }
        }
        isMuted = getSharedPreferences("stream", MODE_PRIVATE).getBoolean("muted", false)
        binding.audioLevelMeter.muted = isMuted

        audioManager = getSystemService(AudioManager::class.java)
        audioManager.registerAudioDeviceCallback(headphoneCallback, null)
        binding.returnAudioButton.setOnClickListener { cycleReturnAudioOutput() }
        applyReturnAudio()

        refreshDeviceLists()
        setupControls()
        setupReturnDrag()
        setupFocusLock()
        setupDeviceWarnings()
        observeAudioLevel()
        observeStreamHealth()
        requestPermissionsIfNeeded()
    }

    override fun onStart() {
        super.onStart()
        // O retorno só toca com o app na tela; volta sozinho ao reabrir.
        startReturnIfEnabled()
    }

    override fun onStop() {
        returnPlayer.stop()
        super.onStop()
    }

    /** Detecta queda da conexão SRT durante a transmissão e avisa o repórter. */
    private fun observeStreamHealth() {
        lifecycleScope.launch {
            streamer.throwableFlow.collect { error ->
                if (error != null && isStreaming && !isReconnecting) {
                    startReconnect()
                }
            }
        }
        lifecycleScope.launch {
            streamer.isStreamingFlow.collect { streaming ->
                if (!streaming && isStreaming && !isReconnecting) {
                    startReconnect()
                }
            }
        }
    }

    /** A conexão caiu: tenta voltar sozinho a cada 2 s até conseguir ou o repórter encerrar. */
    private fun startReconnect() {
        val descriptor = currentDescriptor ?: return
        isReconnecting = true
        healthJob?.cancel()
        binding.healthText.visibility = View.GONE
        setStatus("RECONECTANDO")
        showToast("Conexão SRT caiu. Reconectando...")
        reconnectJob?.cancel()
        reconnectJob = lifecycleScope.launch {
            var attempt = 0
            while (isActive && isStreaming) {
                attempt++
                runCatching { streamer.stopStream() }
                runCatching { streamer.close() }
                delay(2000)
                if (!isStreaming) break
                val ok = runCatching { streamer.startStream(descriptor) }.isSuccess
                if (ok) {
                    isReconnecting = false
                    setStatus("AO VIVO")
                    showToast("Reconectado.")
                    startHealthMonitor()
                    return@launch
                }
                binding.statusText.text = "RECONECTANDO ($attempt)"
            }
        }
    }

    /** Linha discreta sob o status: bitrate real, atraso (RTT) e perda de pacotes. */
    private fun startHealthMonitor() {
        healthJob?.cancel()
        healthJob = lifecycleScope.launch {
            var lastBytes = -1L
            var lastSent = 0L
            var lastLost = 0L
            while (isActive && isStreaming && !isReconnecting) {
                val stats = withContext(Dispatchers.Default) {
                    runCatching {
                        val metrics = (streamer.endpoint as? WithEndpointMetrics<*>)?.metrics
                        (metrics?.rawMetrics as? SrtRawMetrics)?.bstatsOrNull(clear = false)
                    }.getOrNull()
                }
                if (stats != null) {
                    if (lastBytes >= 0) {
                        val mbps = (stats.byteSentTotal - lastBytes) * 8 / 1_000_000.0
                        val sent = stats.pktSentTotal - lastSent
                        val lost = stats.pktSndLossTotal - lastLost
                        val lossPct = if (sent > 0) lost * 100.0 / sent else 0.0
                        val dotColor = when {
                            lossPct >= 5 || stats.msRTT > 600 -> Color.rgb(244, 67, 54)
                            lossPct >= 1 || stats.msRTT > 300 -> Color.rgb(255, 193, 7)
                            else -> Color.rgb(76, 217, 100)
                        }
                        val text = "● %.1f Mbps · %d ms".format(mbps, stats.msRTT.toInt()) +
                            if (lossPct >= 0.5) " · perda %.0f%%".format(lossPct) else ""
                        val styled = android.text.SpannableString(text)
                        styled.setSpan(android.text.style.ForegroundColorSpan(dotColor), 0, 1, 0)
                        binding.healthText.text = styled
                        binding.healthText.visibility = View.VISIBLE
                    }
                    lastBytes = stats.byteSentTotal
                    lastSent = stats.pktSentTotal
                    lastLost = stats.pktSndLossTotal.toLong()
                }
                delay(1000)
            }
        }
    }

    /** Aviso só aparece com bateria baixa (sem carregar) ou celular esquentando. */
    private fun setupDeviceWarnings() {
        ContextCompat.registerReceiver(
            this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val power = getSystemService(PowerManager::class.java)
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                thermalStatus = status
                runOnUiThread { updateWarning() }
            }
            power.addThermalStatusListener(listener)
            thermalListener = listener
            thermalStatus = power.currentThermalStatus
        }
        updateWarning()
    }

    private fun updateWarning() {
        val hot = when {
            thermalStatus >= 4 -> "SUPERAQUECIDO" // CRITICAL ou pior
            thermalStatus >= 3 -> "CELULAR QUENTE" // SEVERE
            else -> null
        }
        val battery = if (!isCharging && batteryPercent <= 20) "BATERIA $batteryPercent%" else null
        val text = listOfNotNull(hot, battery).joinToString(" · ")
        binding.warningText.text = text
        binding.warningText.setTextColor(
            if (thermalStatus >= 4 || (battery != null && batteryPercent <= 10)) Color.rgb(239, 83, 80) else Color.rgb(255, 204, 128)
        )
        binding.warningText.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    /**
     * A imagem já tem pinça para zoom e toque para focar (do StreamPack).
     * Aqui: toque longo trava foco e exposição; um toque destrava.
     */
    @SuppressLint("ClickableViewAccessibility", "MissingPermission")
    private fun setupFocusLock() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                val camera = streamer.videoInput?.sourceFlow?.value as? ICameraSource ?: return
                val x = e.x
                val y = e.y
                lifecycleScope.launch {
                    runCatching {
                        camera.settings.focusMetering.onTap(
                            this@MainActivity,
                            PointF(x, y),
                            Rect(0, 0, binding.preview.width, binding.preview.height),
                            surfaceRotationDegrees(),
                            0L
                        )
                        camera.settings.exposure.setIsLocked(true)
                    }.onSuccess {
                        isFocusLocked = true
                        binding.preview.enableTapToFocus = false
                        binding.lockText.visibility = View.VISIBLE
                    }
                }
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (isFocusLocked) unlockFocus()
                return false
            }
        })
        binding.preview.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun unlockFocus() {
        isFocusLocked = false
        binding.lockText.visibility = View.GONE
        binding.preview.enableTapToFocus = true
        val camera = streamer.videoInput?.sourceFlow?.value as? ICameraSource ?: return
        lifecycleScope.launch {
            runCatching {
                camera.settings.exposure.setIsLocked(false)
                camera.settings.focusMetering.cancelFocusAndMetering()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun surfaceRotationDegrees(): Int = when (windowManager.defaultDisplay.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun setupControls() {
        binding.settingsButton.setOnClickListener { showSettingsDialog() }
        binding.liveButton.setOnClickListener {
            if (isStreaming) stopLive() else startLive()
        }
        setStatus("OFFLINE")
    }

    private fun observeAudioLevel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AudioLevelMonitor.levelDb.collect { db ->
                    binding.audioLevelMeter.setLevelDb(db)
                }
            }
        }
    }

    private fun requestPermissionsIfNeeded() {
        if (hasCameraPermission() && hasMicPermission()) {
            prepareStreamer()
        } else {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    private fun prepareStreamer(): Job {
        prepareJob?.takeIf { it.isActive }?.let { return it }
        return lifecycleScope.launch {
            try {
                streamer.setAudioConfig(
                    AudioConfig(
                        mimeType = MediaFormat.MIMETYPE_AUDIO_AAC,
                        startBitrate = 128_000,
                        sampleRate = 48_000,
                        channelConfig = AudioFormat.CHANNEL_IN_MONO
                    )
                )
                applySelectedDevices()
                applyVideoConfig()
                binding.preview.setVideoSourceProvider(streamer)
                isPrepared = true
                setStatus("OFFLINE")
            } catch (t: Throwable) {
                setStatus("ERRO")
                showToast("Erro ao preparar câmera/áudio: ${t.message}")
            }
        }.also { prepareJob = it }
    }

    private fun showSettingsDialog() {
        if (isStreaming) {
            showToast("Saia do ar antes de alterar as configurações.")
            return
        }

        refreshDeviceLists()
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)

        val hostEdit = view.findViewById<EditText>(R.id.hostEdit)
        val portEdit = view.findViewById<EditText>(R.id.portEdit)
        val streamIdEdit = view.findViewById<EditText>(R.id.streamIdEdit)
        val passphraseEdit = view.findViewById<EditText>(R.id.passphraseEdit)
        val cameraSpinner = view.findViewById<Spinner>(R.id.cameraSpinner)
        val microphoneSpinner = view.findViewById<Spinner>(R.id.microphoneSpinner)
        val bitrateSpinner = view.findViewById<Spinner>(R.id.bitrateSpinner)
        val resolutionSpinner = view.findViewById<Spinner>(R.id.resolutionSpinner)
        val adaptiveCheckBox = view.findViewById<CheckBox>(R.id.adaptiveCheckBox)
        val profileSpinner = view.findViewById<Spinner>(R.id.profileSpinner)
        val saveProfileButton = view.findViewById<Button>(R.id.saveProfileButton)
        val deleteProfileButton = view.findViewById<Button>(R.id.deleteProfileButton)
        adaptiveCheckBox.isChecked = prefs.getBoolean("adaptiveBitrate", true)
        val profileNames = ProfileStore.names(prefs)
        val activeProfile = prefs.getString("activeProfile", null)
        profileSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Escolher perfil…") + profileNames
        )
        profileSpinner.setSelection((profileNames.indexOf(activeProfile) + 1).coerceAtLeast(0))
        deleteProfileButton.isEnabled = profileNames.isNotEmpty()
        val tabs = view.findViewById<TabLayout>(R.id.settingsTabs)
        val basicGroup = view.findViewById<View>(R.id.basicGroup)
        val advancedGroup = view.findViewById<View>(R.id.advancedGroup)
        tabs.addTab(tabs.newTab().setText("Básico"))
        tabs.addTab(tabs.newTab().setText("Avançado"))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                basicGroup.visibility = if (tab.position == 0) View.VISIBLE else View.GONE
                advancedGroup.visibility = if (tab.position == 1) View.VISIBLE else View.GONE
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        resolutionSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, resolutionOptions.map { if (it == 1080) "1080p (1920×1080)" else "720p (1280×720)" })
        resolutionSpinner.setSelection(resolutionOptions.indexOf(prefs.getInt("resolution", 1080)).coerceAtLeast(0))
        val latencySpinner = view.findViewById<Spinner>(R.id.latencySpinner)
        val fpsSpinner = view.findViewById<Spinner>(R.id.fpsSpinner)
        val muteCheckBox = view.findViewById<CheckBox>(R.id.muteCheckBox)
        val returnEnabledCheckBox = view.findViewById<CheckBox>(R.id.returnEnabledCheckBox)
        val returnHostEdit = view.findViewById<EditText>(R.id.returnHostEdit)
        val returnPortEdit = view.findViewById<EditText>(R.id.returnPortEdit)
        val refreshButton = view.findViewById<View>(R.id.refreshDevicesButton)
        val returnAudioSpinner = view.findViewById<Spinner>(R.id.returnAudioSpinner)
        val returnVolumeSeekBar = view.findViewById<SeekBar>(R.id.returnVolumeSeekBar)
        val returnVolumeLabel = view.findViewById<TextView>(R.id.returnVolumeLabel)

        val audioOutputs = ReturnAudioOutput.entries
        returnAudioSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, audioOutputs.map { it.label })
        returnAudioSpinner.setSelection(audioOutputs.indexOf(ReturnAudioOutput.fromKey(prefs.getString("returnAudioOutput", null))))
        returnVolumeSeekBar.progress = prefs.getInt("returnVolume", 100)
        returnVolumeLabel.text = "Volume do retorno: ${returnVolumeSeekBar.progress}%"
        returnVolumeSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                returnVolumeLabel.text = "Volume do retorno: $progress%"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        hostEdit.setText(prefs.getString("host", "192.168.20.53"))
        portEdit.setText(prefs.getString("port", "6767"))
        streamIdEdit.setText(prefs.getString("streamId", ""))
        passphraseEdit.setText(prefs.getString("passphrase", ""))
        muteCheckBox.isChecked = prefs.getBoolean("muted", false)
        returnEnabledCheckBox.isChecked = prefs.getBoolean("returnEnabled", false)
        returnHostEdit.setText(prefs.getString("returnHost", "192.168.20.53"))
        returnPortEdit.setText(prefs.getString("returnPort", "6777"))

        bitrateSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, bitrateOptions.map { "$it Mbps" })
        latencySpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, latencyOptions.map { "$it ms" })
        fpsSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, fpsOptions.map { "$it fps" })
        bitrateSpinner.setSelection(prefs.getInt("bitrate", bitrateOptions.indexOf(4)).coerceIn(0, bitrateOptions.lastIndex))
        latencySpinner.setSelection(prefs.getInt("latency", latencyOptions.indexOf(200)).coerceIn(0, latencyOptions.lastIndex))
        fpsSpinner.setSelection(prefs.getInt("fps", fpsOptions.indexOf(30)).coerceIn(0, fpsOptions.lastIndex))

        fun populateDevices() {
            val currentCamera = cameraSpinner.selectedItemPosition.takeIf { it >= 0 }
                ?.let { cameraChoices.getOrNull(it)?.id }
                ?: prefs.getString("cameraId", null)
            val currentMic = microphoneSpinner.selectedItemPosition.takeIf { it >= 0 }
                ?.let { microphoneChoices.getOrNull(it)?.id }
                ?: if (prefs.contains("microphoneId")) prefs.getInt("microphoneId", -1) else null

            cameraSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, cameraChoices.map { it.label })
            microphoneSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, microphoneChoices.map { it.label })

            val cameraIndex = cameraChoices.indexOfFirst { it.id == currentCamera }.takeIf { it >= 0 } ?: defaultCameraIndex()
            val micIndex = microphoneChoices.indexOfFirst { it.id == currentMic }.takeIf { it >= 0 } ?: 0
            if (cameraChoices.isNotEmpty()) cameraSpinner.setSelection(cameraIndex)
            if (microphoneChoices.isNotEmpty()) microphoneSpinner.setSelection(micIndex)
        }

        populateDevices()
        refreshButton.setOnClickListener {
            refreshDeviceLists()
            populateDevices()
            showToast("Dispositivos atualizados.")
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Configurações")
            .setView(view)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Salvar", null)
            .create()

        fun trySave(): Boolean {
                val host = hostEdit.text.toString().trim()
                val port = portEdit.text.toString().toIntOrNull()
                if (host.isBlank() || port == null || port !in 1..65535) {
                    showToast("Host ou porta inválidos.")
                    return false
                }

                val passphrase = passphraseEdit.text.toString()
                if (passphrase.isNotEmpty() && passphrase.length !in 10..79) {
                    showToast("A senha SRT precisa ter de 10 a 79 caracteres (ou ficar vazia).")
                    return false
                }

                val returnEnabled = returnEnabledCheckBox.isChecked
                val returnHost = returnHostEdit.text.toString().trim()
                val returnPort = returnPortEdit.text.toString().toIntOrNull()
                if (returnEnabled && (returnHost.isBlank() || returnPort == null || returnPort !in 1..65535)) {
                    showToast("IP ou porta do retorno inválidos.")
                    return false
                }

                val cameraId = cameraChoices.getOrNull(cameraSpinner.selectedItemPosition)?.id
                val microphoneId = microphoneChoices.getOrNull(microphoneSpinner.selectedItemPosition)?.id

                prefs.edit()
                    .putString("host", host)
                    .putString("port", port.toString())
                    .putString("streamId", streamIdEdit.text.toString().trim())
                    .putString("passphrase", passphrase)
                    .putString("cameraId", cameraId)
                    .apply {
                        if (microphoneId == null) remove("microphoneId") else putInt("microphoneId", microphoneId)
                    }
                    .putInt("bitrate", bitrateSpinner.selectedItemPosition)
                    .putInt("latency", latencySpinner.selectedItemPosition)
                    .putInt("fps", fpsSpinner.selectedItemPosition)
                    .putInt("resolution", resolutionOptions[resolutionSpinner.selectedItemPosition.coerceAtLeast(0)])
                    .putBoolean("muted", muteCheckBox.isChecked)
                    .putBoolean("returnEnabled", returnEnabled)
                    .putString("returnHost", returnHost)
                    .putString("returnPort", returnPort?.toString() ?: "")
                    .putString("returnAudioOutput", audioOutputs[returnAudioSpinner.selectedItemPosition.coerceAtLeast(0)].key)
                    .putInt("returnVolume", returnVolumeSeekBar.progress)
                    .putBoolean("adaptiveBitrate", adaptiveCheckBox.isChecked)
                    .apply()
                applyReturnAudio()

                isMuted = muteCheckBox.isChecked
                binding.audioLevelMeter.muted = isMuted
                lifecycleScope.launch {
                    runCatching {
                        applySelectedDevices()
                        applyVideoConfig()
                    }.onFailure { showToast("Erro ao aplicar configuração: ${it.message}") }
                }
                restartReturn()
                return true
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (trySave()) dialog.dismiss()
            }
            saveProfileButton.setOnClickListener {
                if (!trySave()) return@setOnClickListener
                dialog.dismiss()
                askProfileName(activeProfile)
            }
            deleteProfileButton.setOnClickListener {
                val name = profileNames.getOrNull(profileSpinner.selectedItemPosition - 1)
                if (name == null) {
                    showToast("Escolha um perfil para excluir.")
                    return@setOnClickListener
                }
                AlertDialog.Builder(this)
                    .setMessage("Excluir o perfil \"$name\"?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Excluir") { _, _ ->
                        ProfileStore.delete(prefs, name)
                        if (activeProfile == name) prefs.edit().remove("activeProfile").apply()
                        dialog.dismiss()
                        showToast("Perfil excluído.")
                        showSettingsDialog()
                    }
                    .show()
            }
            profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                    val name = profileNames.getOrNull(position - 1) ?: return
                    if (name == activeProfile) return
                    if (ProfileStore.load(prefs, name)) {
                        prefs.edit().putString("activeProfile", name).apply()
                        dialog.dismiss()
                        applyLoadedSettings()
                        showToast("Perfil \"$name\" carregado.")
                        showSettingsDialog()
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        dialog.show()
    }

    private fun askProfileName(suggestion: String?) {
        val input = EditText(this).apply {
            hint = "Ex.: Rua 4G, Estúdio, Evento"
            setText(suggestion ?: "")
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Nome do perfil")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Salvar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    showToast("Digite um nome para o perfil.")
                    return@setPositiveButton
                }
                val prefs = getSharedPreferences("stream", MODE_PRIVATE)
                prefs.edit().putString("activeProfile", name).apply()
                ProfileStore.save(prefs, name)
                showToast("Perfil \"$name\" salvo.")
            }
            .show()
    }

    /** Aplica na hora as configurações que vieram de um perfil. */
    private fun applyLoadedSettings() {
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        isMuted = prefs.getBoolean("muted", false)
        binding.audioLevelMeter.muted = isMuted
        applyReturnAudio()
        lifecycleScope.launch {
            runCatching {
                applySelectedDevices()
                applyVideoConfig()
            }.onFailure { showToast("Erro ao aplicar configuração: ${it.message}") }
        }
        restartReturn()
    }

    private fun startReturnIfEnabled() {
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        val enabled = prefs.getBoolean("returnEnabled", false)
        if (!enabled) {
            returnPlayer.stop()
            binding.returnPanel.visibility = View.GONE
            return
        }

        val host = prefs.getString("returnHost", "192.168.20.53")?.trim().orEmpty()
        val port = prefs.getString("returnPort", "6777")?.toIntOrNull()
        if (host.isBlank() || port == null || port !in 1..65535) {
            binding.returnPanel.visibility = View.GONE
            return
        }

        binding.returnPanel.visibility = View.VISIBLE
        restoreReturnPanelPosition()
        returnPlayer.play(host, port)
        applyReturnAudio()
    }

    /** Liga/desliga o som do retorno conforme a saída escolhida e se há fone conectado. */
    private fun applyReturnAudio() {
        if (!::returnPlayer.isInitialized) return
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        val output = ReturnAudioOutput.fromKey(prefs.getString("returnAudioOutput", null))
        val volume = prefs.getInt("returnVolume", 100)
        val headphones = Headphones.isConnected(audioManager)
        val audible = when (output) {
            ReturnAudioOutput.HEADPHONES -> headphones
            ReturnAudioOutput.AUTO -> true
            ReturnAudioOutput.OFF -> false
        }
        returnPlayer.setVolume(if (audible) volume else 0)

        val noHeadphones = output == ReturnAudioOutput.HEADPHONES && !headphones
        binding.returnAudioButton.text = if (noHeadphones) "🎧 SEM FONE" else output.shortLabel
        binding.returnAudioButton.setTextColor(if (noHeadphones) Color.rgb(255, 204, 128) else Color.WHITE)
    }

    /** Botão rápido no painel do retorno: FONE → AUTO → MUDO (funciona durante a live). */
    private fun cycleReturnAudioOutput() {
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        val next = ReturnAudioOutput.fromKey(prefs.getString("returnAudioOutput", null)).next()
        prefs.edit().putString("returnAudioOutput", next.key).apply()
        applyReturnAudio()
        showToast("Áudio do retorno: ${next.label}")
    }

    private fun restartReturn() {
        returnPlayer.stop()
        startReturnIfEnabled()
    }

    /** Retorno flutuante: arraste tocando em qualquer parte; a posição fica salva. */
    private fun setupReturnDrag() {
        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        val panel = binding.returnPanel

        val listener = View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = panel.translationX
                    startY = panel.translationY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    placeReturnPanel(startX + event.rawX - downX, startY + event.rawY - downY)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    getSharedPreferences("stream", MODE_PRIVATE).edit()
                        .putFloat("returnPanelX", panel.translationX)
                        .putFloat("returnPanelY", panel.translationY)
                        .apply()
                    if (event.actionMasked == MotionEvent.ACTION_UP) view.performClick()
                    true
                }
                else -> false
            }
        }
        panel.setOnTouchListener(listener)
        binding.returnDragHandle.setOnTouchListener(listener)

    }

    private fun placeReturnPanel(x: Float, y: Float) {
        val panel = binding.returnPanel
        if (panel.width == 0 || binding.root.width == 0) return
        val minX = -panel.left.toFloat()
        val minY = -panel.top.toFloat()
        val maxX = (binding.root.width - panel.width - panel.left).toFloat().coerceAtLeast(minX)
        val maxY = (binding.root.height - panel.height - panel.top).toFloat().coerceAtLeast(minY)
        panel.translationX = x.coerceIn(minX, maxX)
        panel.translationY = y.coerceIn(minY, maxY)
    }

    /** Volta o retorno para onde o repórter deixou da última vez. */
    private fun restoreReturnPanelPosition() {
        binding.returnPanel.post {
            val prefs = getSharedPreferences("stream", MODE_PRIVATE)
            placeReturnPanel(prefs.getFloat("returnPanelX", 0f), prefs.getFloat("returnPanelY", 0f))
        }
    }

    private fun refreshDeviceLists() {
        refreshCameraList()
        refreshMicrophoneList()
    }

    private fun refreshCameraList() {
        val cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        cameraChoices = cameraManager.cameraIdList.map { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_FRONT -> "Frontal"
                CameraCharacteristics.LENS_FACING_BACK -> "Traseira"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "Externa"
                else -> "Câmera"
            }
            val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?.joinToString("/") { String.format("%.1f", it) }
                ?.takeIf { it.isNotBlank() }
            val label = buildString {
                append(facing)
                if (focal != null) append(" • ${focal} mm")
                append(" • ID $id")
            }
            CameraChoice(id, label)
        }
    }

    private fun refreshMicrophoneList() {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        microphoneChoices = listOf(MicrophoneChoice(null, "Automático do Android")) + devices.map { device ->
            MicrophoneChoice(device.id, microphoneLabel(device))
        }
    }

    private fun microphoneLabel(device: AudioDeviceInfo): String {
        val type = when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Microfone interno"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset P2"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "Áudio USB"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "Headset USB"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE"
            AudioDeviceInfo.TYPE_TELEPHONY -> "Telefonia"
            else -> "Entrada de áudio"
        }
        val product = device.productName?.toString()?.takeIf { it.isNotBlank() }
        return if (product != null && !product.equals(type, ignoreCase = true)) "$type • $product" else type
    }

    private fun defaultCameraIndex(): Int {
        val defaultId = runCatching { defaultCameraId }.getOrNull()
        return cameraChoices.indexOfFirst { it.id == defaultId }.takeIf { it >= 0 } ?: 0
    }

    private fun selectedCameraId(): String {
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        val saved = prefs.getString("cameraId", null)
        return cameraChoices.firstOrNull { it.id == saved }?.id
            ?: cameraChoices.getOrNull(defaultCameraIndex())?.id
            ?: throw IllegalStateException("Nenhuma câmera disponível")
    }

    private fun selectedMicrophoneId(): Int? {
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        val saved = if (prefs.contains("microphoneId")) prefs.getInt("microphoneId", -1) else null
        return microphoneChoices.firstOrNull { it.id == saved }?.id
    }

    private suspend fun applySelectedDevices() {
        applySelectedMicrophone()
        applySelectedCamera()
    }

    private suspend fun applySelectedCamera() {
        streamer.setCameraId(selectedCameraId())
    }

    private suspend fun applySelectedMicrophone() {
        streamer.setAudioSource(PreferredMicrophoneSourceFactory(selectedMicrophoneId()))
        streamer.audioInput.isMuted = isMuted
        binding.audioLevelMeter.muted = isMuted
    }

    private suspend fun applyVideoConfig() {
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        val bitrateIndex = prefs.getInt("bitrate", bitrateOptions.indexOf(4)).coerceIn(0, bitrateOptions.lastIndex)
        val fpsIndex = prefs.getInt("fps", fpsOptions.indexOf(30)).coerceIn(0, fpsOptions.lastIndex)
        val resolution = if (prefs.getInt("resolution", 1080) == 720) Size(1280, 720) else Size(1920, 1080)
        streamer.setVideoConfig(
            VideoConfig(
                mimeType = MediaFormat.MIMETYPE_VIDEO_AVC,
                startBitrate = bitrateOptions[bitrateIndex] * 1_000_000,
                resolution = resolution,
                fps = fpsOptions[fpsIndex]
            )
        )
    }

    private fun startLive() {
        if (!hasCameraPermission() || !hasMicPermission()) {
            requestPermissionsIfNeeded()
            return
        }
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        val host = prefs.getString("host", "192.168.20.53")?.trim().orEmpty()
        val port = prefs.getString("port", "6767")?.toIntOrNull()
        if (host.isBlank() || port == null || port !in 1..65535) {
            showToast("Abra as configurações e informe um host/porta válidos.")
            return
        }

        val latencyIndex = prefs.getInt("latency", latencyOptions.indexOf(200)).coerceIn(0, latencyOptions.lastIndex)
        val streamId = prefs.getString("streamId", "")?.trim()?.ifBlank { null }
        val passphrase = prefs.getString("passphrase", "")?.ifBlank { null }
        if (passphrase != null && passphrase.length !in 10..79) {
            showToast("A senha SRT precisa ter de 10 a 79 caracteres. Corrija nas configurações.")
            return
        }
        isMuted = prefs.getBoolean("muted", false)

        setStatus("CONECTANDO")
        binding.liveButton.isEnabled = false

        lifecycleScope.launch {
            try {
                if (!isPrepared) {
                    prepareStreamer().join()
                    if (!isPrepared) error("câmera/áudio não foram preparados")
                    setStatus("CONECTANDO")
                }
                applySelectedDevices()
                applyVideoConfig()
                applyBitrateRegulator()
                val descriptor = SrtMediaDescriptor(
                    host = host,
                    port = port,
                    streamId = streamId,
                    passPhrase = passphrase,
                    latency = latencyOptions[latencyIndex]
                )
                streamer.startStream(descriptor)
                currentDescriptor = descriptor
                isStreaming = true
                setStatus("AO VIVO")
                startHealthMonitor()
            } catch (t: Throwable) {
                isStreaming = false
                setStatus("ERRO")
                showToast("Falha SRT/dispositivo: ${t.message}")
            } finally {
                binding.liveButton.isEnabled = true
            }
        }
    }

    /** Bitrate adaptativo: entre ~25% do bitrate escolhido (mín. 0,8 Mbps) e o máximo escolhido. */
    private fun applyBitrateRegulator() {
        val prefs = getSharedPreferences("stream", MODE_PRIVATE)
        if (!prefs.getBoolean("adaptiveBitrate", true)) {
            streamer.bitrateRegulatorControllerFactory = null
            return
        }
        val bitrateIndex = prefs.getInt("bitrate", bitrateOptions.indexOf(4)).coerceIn(0, bitrateOptions.lastIndex)
        val max = bitrateOptions[bitrateIndex] * 1_000_000
        val min = maxOf(800_000, max / 4).coerceAtMost(max)
        streamer.bitrateRegulatorControllerFactory = intervalSrtBitrateRegulatorControllerFactory(
            bitrateRegulatorFactory = AdaptiveSrtBitrateRegulator.Factory(),
            bitrateRegulatorConfig = BitrateRegulatorConfig(videoBitrateRange = Range(min, max))
        )
    }

    private fun stopLive(finalStatus: String = "OFFLINE") {
        isStreaming = false
        isReconnecting = false
        reconnectJob?.cancel()
        healthJob?.cancel()
        binding.healthText.visibility = View.GONE
        binding.liveButton.isEnabled = false
        lifecycleScope.launch {
            try {
                streamer.stopStream()
            } catch (_: Throwable) {
            } finally {
                isStreaming = false
                AudioLevelMonitor.clear()
                setStatus(finalStatus)
                binding.liveButton.isEnabled = true
            }
        }
    }

    private fun setStatus(text: String) {
        binding.statusText.text = text
        val color = when (text) {
            "AO VIVO" -> Color.rgb(244, 67, 54)
            "CONECTANDO", "RECONECTANDO" -> Color.rgb(255, 152, 0)
            "ERRO", "SEM PERMISSÃO" -> Color.rgb(183, 28, 28)
            else -> Color.rgb(110, 35, 35)
        }
        binding.liveButton.backgroundTintList = ColorStateList.valueOf(color)
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        runCatching { audioManager.unregisterAudioDeviceCallback(headphoneCallback) }
        runCatching { unregisterReceiver(batteryReceiver) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let { listener ->
                runCatching { getSystemService(PowerManager::class.java).removeThermalStatusListener(listener) }
            }
        }
        returnPlayer.release()
        try {
            streamer.releaseBlocking()
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}

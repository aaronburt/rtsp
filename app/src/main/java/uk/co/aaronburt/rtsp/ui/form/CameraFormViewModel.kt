package uk.co.aaronburt.rtsp.ui.form

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.data.AppContainer
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraRepository
import uk.co.aaronburt.rtsp.data.Transport
import uk.co.aaronburt.rtsp.data.splitCredentials
import uk.co.aaronburt.rtsp.discovery.CameraDiscovery
import uk.co.aaronburt.rtsp.discovery.DiscoveredCamera
import uk.co.aaronburt.rtsp.discovery.DiscoveredStreams
import uk.co.aaronburt.rtsp.discovery.NoCameraDiscovery
import uk.co.aaronburt.rtsp.discovery.NoLocalNetworkException
import uk.co.aaronburt.rtsp.discovery.StreamLookup
import uk.co.aaronburt.rtsp.player.isRtspUrl
import uk.co.aaronburt.rtsp.playback.RecorderType
import uk.co.aaronburt.rtsp.player.CameraConnectionTester
import uk.co.aaronburt.rtsp.player.ConnectionResult
import uk.co.aaronburt.rtsp.player.NoConnectionTester
import uk.co.aaronburt.rtsp.ui.settings.StreamDefaults

data class FormErrors(
    val nameMissing: Boolean = false,
    val urlInvalid: Boolean = false,
    val subUrlInvalid: Boolean = false,
    val recorderChannelInvalid: Boolean = false,
    val recorderPortInvalid: Boolean = false,
    val remoteUrlInvalid: Boolean = false,
    val remoteSubUrlInvalid: Boolean = false,
) {
    val any: Boolean get() = nameMissing || urlInvalid || subUrlInvalid ||
        recorderChannelInvalid || recorderPortInvalid || remoteUrlInvalid || remoteSubUrlInvalid
}

private fun isValidRtsp(url: String): Boolean {
    val cleaned = splitCredentials(url).url
    return isRtspUrl(cleaned) && cleaned.removePrefix("rtsp://").isNotBlank()
}

fun validateForm(
    name: String,
    url: String,
    subUrl: String = "",
    recorderChannel: String = "",
    recorderPort: String = "",
    remoteUrl: String = "",
    remoteSubUrl: String = "",
): FormErrors = FormErrors(
    nameMissing = name.isBlank(),
    urlInvalid = !isValidRtsp(url),
    subUrlInvalid = subUrl.isNotBlank() && !isValidRtsp(subUrl),
    remoteUrlInvalid = (remoteUrl.isNotBlank() || remoteSubUrl.isNotBlank()) && !isValidRtsp(remoteUrl),
    remoteSubUrlInvalid = remoteSubUrl.isNotBlank() && !isValidRtsp(remoteSubUrl),
    recorderChannelInvalid = recorderChannel.isNotBlank() && recorderChannel.trim().toIntOrNull() !in 1..256,
    recorderPortInvalid = recorderPort.isNotBlank() && recorderPort.trim().toIntOrNull() !in 1..65_535,
)

private fun FormState.validate() = validateForm(name, url, subUrl, recorderChannel, recorderPort, remoteUrl, remoteSubUrl)

data class DiscoveryState(
    val scanning: Boolean = false,
    val scanned: Boolean = false,
    val cameras: List<DiscoveredCamera> = emptyList(),
    /** The camera whose streams are being looked up. */
    val resolvingHost: String? = null,
    /** The camera whose streams were filled into the form. */
    val selectedHost: String? = null,
    val message: String? = null,
)

data class FormState(
    val editingId: String? = null,
    val name: String = "",
    val url: String = "",
    val subUrl: String = "",
    val username: String = "",
    val password: String = "",
    val transport: Transport = Transport.Tcp,
    val latencyMs: Int = 200,
    val autoReconnect: Boolean = true,
    val startMuted: Boolean = true,
    val recorderType: RecorderType = RecorderType.Auto,
    /** Text fields, blank for "work it out". */
    val recorderChannel: String = "",
    val recorderPort: String = "",
    val errors: FormErrors = FormErrors(),
    val showErrors: Boolean = false,
    val testing: Boolean = false,
    val connectionResult: ConnectionResult? = null,
    val discovery: DiscoveryState = DiscoveryState(),
    val remoteUrl: String = "",
    val remoteSubUrl: String = "",
    val testRemote: Boolean = false,
) {
    val isEdit: Boolean get() = editingId != null
}

class CameraFormViewModel(
    private val editingId: String?,
    private val repository: CameraRepository,
    private val connectionTester: CameraConnectionTester = NoConnectionTester,
    defaults: StreamDefaults = StreamDefaults(),
    private val discovery: CameraDiscovery = NoCameraDiscovery,
) : ViewModel() {
    private var testJob: Job? = null
    private var scanJob: Job? = null
    private var lookupJob: Job? = null
    private val existing = editingId?.let(repository::get)
    private val mutableState = MutableStateFlow(
        existing?.let {
            FormState(
                editingId = it.id,
                name = it.name,
                url = it.url,
                subUrl = it.subUrl.orEmpty(),
                remoteUrl = it.remoteUrl.orEmpty(),
                remoteSubUrl = it.remoteSubUrl.orEmpty(),
                username = it.username,
                password = it.password,
                transport = it.transport,
                latencyMs = it.latencyMs,
                autoReconnect = it.autoReconnect,
                startMuted = it.startMuted,
                recorderType = it.recorderType,
                recorderChannel = it.recorderChannel?.toString().orEmpty(),
                recorderPort = it.recorderPort?.toString().orEmpty(),
            )
        } ?: FormState(transport = defaults.transport, latencyMs = defaults.latencyMs, startMuted = defaults.startMuted),
    )

    val state: StateFlow<FormState> = mutableState

    fun setName(value: String) = change { it.copy(name = value) }

    fun setUrl(value: String) = change { it.copy(url = value) }

    fun setSubUrl(value: String) = change { it.copy(subUrl = value) }

    fun setRemoteUrl(value: String) = change { it.copy(remoteUrl = value) }

    fun setRemoteSubUrl(value: String) = change { it.copy(remoteSubUrl = value) }

    fun testRemoteConnection() = testConnection(remote = true)

    fun testConnection() = testConnection(remote = false)

    fun setUsername(value: String) = change { it.copy(username = value) }

    fun setPassword(value: String) = change { it.copy(password = value) }

    fun setTransport(value: Transport) = change { it.copy(transport = value) }

    fun setLatency(value: Int) = change { it.copy(latencyMs = value) }

    fun setAutoReconnect(value: Boolean) = change { it.copy(autoReconnect = value) }

    fun setStartMuted(value: Boolean) = change { it.copy(startMuted = value) }

    fun setRecorderType(value: RecorderType) = change { it.copy(recorderType = value) }

    fun setRecorderChannel(value: String) = change { it.copy(recorderChannel = value.filter(Char::isDigit).take(3)) }

    fun setRecorderPort(value: String) = change { it.copy(recorderPort = value.filter(Char::isDigit).take(5)) }

    fun normaliseUrl() {
        val current = mutableState.value
        val normalised = applyCredentials(current)
        if (current != normalised) change { normalised }
    }

    private fun testConnection(remote: Boolean) {
        testJob?.cancel()
        val current = applyCredentials(mutableState.value)
        val target = if (remote) current.remoteUrl else current.url
        if (!isValidRtsp(target)) {
            val errors = if (remote) current.errors.copy(remoteUrlInvalid = true) else current.errors.copy(urlInvalid = true)
            mutableState.value = current.copy(errors = errors, showErrors = true)
            return
        }
        mutableState.value = current.copy(testing = true, connectionResult = null, testRemote = remote)
        val camera = Camera(
            id = editingId.orEmpty(), name = current.name, url = current.url,
            username = current.username, password = current.password,
            remoteUrl = current.remoteUrl.trim().takeIf { it.isNotEmpty() },
            useRemote = remote,
            transport = current.transport, latencyMs = current.latencyMs,
        )
        testJob = viewModelScope.launch {
            val result = try {
                connectionTester.test(camera)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ConnectionResult.Failed("Could not connect to the camera")
            }
            mutableState.update { it.copy(testing = false, connectionResult = result) }
        }
    }

    /** Scans the local network for cameras. Runs only while the form is open and stops when it closes. */
    fun scanNetwork() {
        scanJob?.cancel()
        lookupJob?.cancel()
        mutableState.update { it.copy(discovery = DiscoveryState(scanning = true)) }
        scanJob = viewModelScope.launch {
            val message = try {
                discovery.scan().collect { found -> updateDiscovery { it.copy(cameras = it.cameras.including(found)) } }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: NoLocalNetworkException) {
                e.message
            } catch (_: Exception) {
                "The network scan stopped early."
            }
            updateDiscovery { current ->
                current.copy(
                    scanning = false,
                    scanned = true,
                    message = message ?: if (current.cameras.isEmpty()) NOTHING_FOUND else null,
                )
            }
        }
    }

    /** Fills the form with [camera]'s stream URLs, asking it over ONVIF with the username and password entered. */
    fun useDiscoveredCamera(camera: DiscoveredCamera) {
        lookupJob?.cancel()
        val current = applyCredentials(mutableState.value)
        mutableState.value = current.copy(
            discovery = current.discovery.copy(resolvingHost = camera.host, message = null),
        )
        lookupJob = viewModelScope.launch {
            val result = try {
                discovery.lookUpStreams(camera, current.username, current.password)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                StreamLookup.Failed("Could not read the camera's streams.")
            }
            when (result) {
                is StreamLookup.Found -> fill(camera, result.streams, result.note)
                is StreamLookup.NeedsCredentials -> fill(camera, result.guess, NEEDS_CREDENTIALS)
                is StreamLookup.Failed -> updateDiscovery { it.copy(resolvingHost = null, message = result.reason) }
            }
        }
    }

    private fun fill(camera: DiscoveredCamera, streams: DiscoveredStreams, message: String?) {
        val main = splitCredentials(streams.mainUrl)
        val sub = splitCredentials(streams.subUrl.orEmpty())
        change { form ->
            form.copy(
                name = form.name.ifBlank { streams.name ?: camera.title },
                url = main.url,
                subUrl = sub.url,
                username = form.username.ifBlank { main.username.orEmpty() },
                password = form.password.ifEmpty { main.password.orEmpty() },
                discovery = form.discovery.copy(resolvingHost = null, selectedHost = camera.host, message = message),
            )
        }
    }

    fun save(): Boolean {
        val current = applyCredentials(mutableState.value)
        val errors = current.validate()
        mutableState.value = current.copy(errors = errors, showErrors = errors.any)
        if (errors.any) return false
        val base = existing ?: Camera(id = repository.newId(), name = "", url = "", lastFrameAt = null)
        repository.save(
            base.copy(
                name = current.name.trim(),
                url = current.url,
                subUrl = splitCredentials(current.subUrl).url.takeIf { it.isNotBlank() },
                remoteUrl = current.remoteUrl.trim().takeIf { it.isNotEmpty() },
                remoteSubUrl = current.remoteSubUrl.trim().takeIf { it.isNotEmpty() },
                useRemote = base.useRemote && current.remoteUrl.isNotBlank(),
                username = current.username.trim(),
                password = current.password,
                transport = current.transport,
                latencyMs = current.latencyMs,
                autoReconnect = current.autoReconnect,
                startMuted = current.startMuted,
                recorderType = current.recorderType,
                recorderChannel = current.recorderChannel.trim().toIntOrNull(),
                recorderPort = current.recorderPort.trim().toIntOrNull(),
            ),
        )
        return true
    }

    fun delete() {
        editingId?.let(repository::delete)
    }

    private fun updateDiscovery(transform: (DiscoveryState) -> DiscoveryState) {
        mutableState.update { it.copy(discovery = transform(it.discovery)) }
    }

    private fun change(transform: (FormState) -> FormState) {
        testJob?.cancel()
        mutableState.update { current ->
            val next = transform(current).copy(testing = false, connectionResult = null)
            if (next.showErrors) next.copy(errors = next.validate()) else next
        }
    }

    private fun applyCredentials(form: FormState): FormState {
        val parts = splitCredentials(form.url)
        return form.copy(
            url = parts.url,
            username = parts.username ?: form.username,
            password = parts.password ?: form.password,
        )
    }

    companion object {
        const val ARG_ID = "id"
        internal const val NEEDS_CREDENTIALS =
            "Filled in the usual address for this camera. Enter its username and password below and tap it again to read its exact stream addresses."
        internal const val NOTHING_FOUND =
            "No cameras found. Check you are on the same Wi-Fi as your cameras, or enter the URL yourself."

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val handle: SavedStateHandle = createSavedStateHandle()
                CameraFormViewModel(
                    handle.get<String>(ARG_ID), container.cameraRepository, container.connectionTester,
                    container.streamDefaults.defaults.value, container.cameraDiscovery,
                )
            }
        }
    }
}

/** Adds [found] to the list, merging it into an earlier report of the same host. ONVIF cameras sort first. */
internal fun List<DiscoveredCamera>.including(found: DiscoveredCamera): List<DiscoveredCamera> {
    val index = indexOfFirst { it.host == found.host }
    val merged = if (index < 0) this + found else toMutableList().also { it[index] = it[index].mergedWith(found) }
    return merged.sortedWith(compareByDescending<DiscoveredCamera> { it.supportsOnvif }.thenBy { hostSortKey(it.host) })
}

private fun hostSortKey(host: String): Long =
    host.split('.').takeIf { it.size == 4 }?.fold(0L) { acc, part -> acc * 256 + (part.toLongOrNull() ?: 0) } ?: Long.MAX_VALUE

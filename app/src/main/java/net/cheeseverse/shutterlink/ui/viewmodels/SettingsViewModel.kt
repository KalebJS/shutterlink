package net.cheeseverse.shutterlink.ui.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.cheeseverse.shutterlink.AppContainer
import net.cheeseverse.shutterlink.data.immich.ImmichUploadWorker

data class SettingsUiState(
    val urlInput: String = "",
    val apiKeyInput: String = "",
    val testing: Boolean = false,
    val testMessage: String? = null,
    val testError: String? = null,
    val infoMessage: String? = null,
)

class SettingsViewModel(
    application: Application,
    private val container: AppContainer,
) : AndroidViewModel(application) {
    val settings = container.settings.settings
    val counts = container.mediaRepository.counts

    private val _ui = MutableStateFlow(SettingsUiState(urlInput = settings.value.immichBaseUrl))
    val ui: StateFlow<SettingsUiState> = _ui.asStateFlow()

    fun onUrlChange(value: String) = _ui.update { it.copy(urlInput = value, testError = null, testMessage = null) }
    fun onApiKeyChange(value: String) = _ui.update { it.copy(apiKeyInput = value, testError = null, testMessage = null) }

    fun testConnectionAndSave() {
        val state = _ui.value
        if (state.testing) return
        viewModelScope.launch {
            _ui.update { it.copy(testing = true, testError = null, testMessage = null, infoMessage = null) }
            try {
                val key = state.apiKeyInput.trim().ifBlank { container.settings.immichApiKey() }
                val info = withContext(Dispatchers.IO) {
                    container.immichClient.testConnection(state.urlInput, key)
                }
                container.settings.saveImmichConfig(info.serverUrl, state.apiKeyInput.trim().takeIf { it.isNotBlank() })
                _ui.update {
                    it.copy(
                        testing = false,
                        urlInput = info.serverUrl,
                        apiKeyInput = "",
                        testMessage = buildString {
                            append("Connected to Immich")
                            info.serverVersion?.let { version -> append(" v$version") }
                            (info.email ?: info.name)?.let { who -> append(" as $who") }
                            append(". Settings saved.")
                        },
                    )
                }
                val requeued = container.mediaRepository.requeueAuthRequired()
                val interrupted = container.mediaRepository.requeueInterruptedImports()
                if (requeued + interrupted > 0) container.maybeDrainImmichQueue()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(testing = false, testError = e.message ?: "Could not connect to Immich.") }
            }
        }
    }

    fun setAutoUpload(enabled: Boolean) = container.settings.setAutoUpload(enabled)
    fun setKeepImportCopies(enabled: Boolean) = container.settings.setKeepImportCopies(enabled)

    fun setUploadWifiOnly(enabled: Boolean) {
        container.settings.setUploadWifiOnly(enabled)
        if (container.mediaRepository.counts.value.waiting > 0) ImmichUploadWorker.enqueue(getApplication(), replace = true)
    }

    fun retryUploads() {
        if (!settings.value.immichConfigured) {
            _ui.update { it.copy(infoMessage = "Set up Immich first, then uploads can be retried.") }
            return
        }
        container.mediaRepository.requeueUploading()
        val requeued = container.mediaRepository.requeueAuthRequired()
        val interrupted = container.mediaRepository.requeueInterruptedImports()
        val failed = container.mediaRepository.requeueFailed()
        ImmichUploadWorker.enqueue(getApplication(), replace = true)
        val total = requeued + interrupted + failed
        _ui.update {
            it.copy(
                infoMessage = if (total > 0) {
                    "Re-queued $total item${if (total == 1) "" else "s"}. Uploads run when Wi-Fi with internet is available."
                } else {
                    "Upload queue checked. Pending items upload on Wi-Fi with internet."
                },
            )
        }
    }

    fun clearImmichConfig() {
        container.settings.clearImmichConfig()
        _ui.update {
            it.copy(
                urlInput = "",
                apiKeyInput = "",
                testMessage = null,
                testError = null,
                infoMessage = "Immich connection removed. Staged files stay until you reconnect Immich or clear app storage.",
            )
        }
    }

    fun dismissInfo() = _ui.update { it.copy(infoMessage = null) }
}

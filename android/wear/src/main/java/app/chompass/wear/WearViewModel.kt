package app.chompass.wear

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.UUID

sealed interface WearUiState {
    data object Ready : WearUiState
    data class Estimating(val request: AnalyzeRequest) : WearUiState
    data class Review(val reply: AnalyzeReply) : WearUiState
    data class Saving(val reply: AnalyzeReply) : WearUiState
    data class Saved(val reply: AnalyzeReply) : WearUiState

    /** [text] is the phone's own message when it has one; [retry] is null when speaking again is the only option. */
    data class Failed(
        @StringRes val message: Int,
        val text: String? = null,
        val retry: WearUiState? = null,
    ) : WearUiState
}

class WearViewModel(app: Application) : AndroidViewModel(app), MessageClient.OnMessageReceivedListener {
    private val messages = Wearable.getMessageClient(app)
    private val capabilities = Wearable.getCapabilityClient(app)
    private val _state = MutableStateFlow<WearUiState>(WearUiState.Ready)
    val state: StateFlow<WearUiState> = _state
    private var job: Job? = null

    init {
        messages.addListener(this)
    }

    override fun onCleared() {
        messages.removeListener(this)
    }

    fun submit(text: String) {
        val trimmed = text.trim().ifEmpty { return }
        analyze(AnalyzeRequest(UUID.randomUUID().toString(), trimmed))
    }

    fun save(reply: AnalyzeReply) = request(
        waiting = WearUiState.Saving(reply),
        path = WearProtocol.PATH_SAVE,
        payload = WearProtocol.encode(SaveRequest(reply.id)),
        timeoutMs = SAVE_TIMEOUT_MS,
        timeoutMessage = R.string.error_save,
    )

    fun retry(state: WearUiState) {
        when (state) {
            is WearUiState.Estimating -> analyze(state.request)
            is WearUiState.Saving -> save(state.reply)
            else -> _state.value = state
        }
    }

    fun reset() {
        job?.cancel()
        _state.value = WearUiState.Ready
    }

    fun voiceUnavailable() {
        _state.value = WearUiState.Failed(R.string.error_no_voice)
    }

    private fun analyze(request: AnalyzeRequest) = request(
        waiting = WearUiState.Estimating(request),
        path = WearProtocol.PATH_ANALYZE,
        payload = WearProtocol.encode(request),
        timeoutMs = ANALYZE_TIMEOUT_MS,
        timeoutMessage = R.string.error_analyze_timeout,
    )

    /** Sends to the phone and waits in [waiting]; the answer arrives in [onMessageReceived]. */
    private fun request(
        waiting: WearUiState,
        path: String,
        payload: ByteArray,
        timeoutMs: Long,
        @StringRes timeoutMessage: Int,
    ) {
        job?.cancel()
        _state.value = waiting
        job = viewModelScope.launch {
            val sent = try {
                val nodes = capabilities
                    .getCapability(WearProtocol.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                    .await().nodes
                val phone = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                if (phone != null) messages.sendMessage(phone.id, path, payload).await()
                phone != null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (sent) delay(timeoutMs)
            // compareAndSet: a reply that already moved the state on wins.
            _state.compareAndSet(
                waiting,
                WearUiState.Failed(if (sent) timeoutMessage else R.string.error_no_phone, retry = waiting),
            )
        }
    }

    // Delivered on the main thread. Replies to an abandoned request are ignored.
    override fun onMessageReceived(event: MessageEvent) {
        val current = _state.value
        val waiting = (current as? WearUiState.Failed)?.retry ?: current
        when (event.path) {
            WearProtocol.PATH_ANALYZED -> {
                val reply = WearProtocol.decode<AnalyzeReply>(event.data) ?: return
                if ((waiting as? WearUiState.Estimating)?.request?.id != reply.id) return
                job?.cancel()
                _state.value = if (reply.error == null) {
                    WearUiState.Review(reply)
                } else {
                    WearUiState.Failed(R.string.error_analyze_timeout, text = reply.error, retry = waiting)
                }
            }
            WearProtocol.PATH_SAVED -> {
                val reply = WearProtocol.decode<SaveReply>(event.data) ?: return
                val saving = waiting as? WearUiState.Saving ?: return
                if (saving.reply.id != reply.id) return
                job?.cancel()
                _state.value = if (reply.saved) {
                    WearUiState.Saved(saving.reply)
                } else {
                    WearUiState.Failed(R.string.error_save, retry = waiting)
                }
            }
        }
    }

    private companion object {
        /** On-device models can need well over a minute. */
        const val ANALYZE_TIMEOUT_MS = 150_000L
        const val SAVE_TIMEOUT_MS = 20_000L
    }
}

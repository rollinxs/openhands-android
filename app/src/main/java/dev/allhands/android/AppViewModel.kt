package dev.allhands.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AppUiState(
    val serverUrl: String = TokenVault.DEFAULT_SERVER_URL,
    val tokenInput: String = "",
    val hasSavedToken: Boolean = false,
    val connected: Boolean = false,
    val loading: Boolean = false,
    val creatingConversation: Boolean = false,
    val sending: Boolean = false,
    val conversations: List<Conversation> = emptyList(),
    val selectedConversation: Conversation? = null,
    val messages: List<ChatMessage> = emptyList(),
    val isNewChat: Boolean = false,
    val error: String? = null,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val api = AllHandsApi()
    private val vault = TokenVault(application)
    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state.asStateFlow()
    private var pollingJob: Job? = null

    init {
        viewModelScope.launch {
            runCatching { vault.token() }
                .onSuccess { savedToken ->
                    _state.update {
                        it.copy(
                            serverUrl = vault.serverUrl(),
                            hasSavedToken = !savedToken.isNullOrBlank(),
                        )
                    }
                    if (!savedToken.isNullOrBlank()) {
                        loadConversations(savedToken)
                    }
                }
                .onFailure { error ->
                    setError("Could not unlock the saved token: ${error.message ?: "unknown error"}")
                }
        }
    }

    fun setServerUrl(value: String) = _state.update { it.copy(serverUrl = value) }
    fun setTokenInput(value: String) = _state.update { it.copy(tokenInput = value) }
    fun clearError() = _state.update { it.copy(error = null) }

    fun connect() {
        viewModelScope.launch {
            val current = _state.value
            _state.update { it.copy(loading = true, error = null) }
            runCatching {
                val serverUrl = AllHandsApi.validateServerUrl(current.serverUrl)
                val token = current.tokenInput.trim().ifBlank {
                    vault.token().orEmpty()
                }
                require(token.isNotBlank()) { "Enter your bearer/API token." }
                vault.save(serverUrl, token)
                serverUrl to token
            }.onSuccess { (serverUrl, token) ->
                _state.update {
                    it.copy(
                        serverUrl = serverUrl,
                        tokenInput = "",
                        hasSavedToken = true,
                        connected = true,
                    )
                }
                loadConversations(token)
            }.onFailure { error ->
                _state.update { it.copy(loading = false, connected = false) }
                setError(error.message ?: "Could not connect.")
            }
        }
    }

    fun refreshConversations() {
        viewModelScope.launch {
            val token = currentToken() ?: return@launch
            loadConversations(token)
        }
    }

    fun startNewChat() {
        stopPolling()
        _state.update {
            it.copy(
                selectedConversation = null,
                messages = emptyList(),
                isNewChat = true,
                error = null,
            )
        }
    }

    fun backToList() {
        stopPolling()
        _state.update {
            it.copy(
                selectedConversation = null,
                messages = emptyList(),
                isNewChat = false,
                creatingConversation = false,
                sending = false,
                error = null,
            )
        }
    }

    fun selectConversation(conversation: Conversation) {
        stopPolling()
        _state.update {
            it.copy(
                selectedConversation = conversation,
                messages = emptyList(),
                isNewChat = false,
                error = null,
            )
        }
        viewModelScope.launch {
            val token = currentToken() ?: return@launch
            val latest = runCatching { resolveRuntime(conversation, token) }
                .onFailure { error ->
                    setError(error.message ?: "Could not load conversation runtime details.")
                }
                .getOrDefault(conversation)
            if (_state.value.selectedConversation?.id != conversation.id) return@launch
            _state.update { current ->
                current.copy(
                    selectedConversation = latest,
                    conversations = current.conversations.replace(latest),
                )
            }
            refreshMessages(latest)
            pollingJob = viewModelScope.launch {
                while (true) {
                    delay(4_000)
                    refreshMessages(latest)
                }
            }
        }
    }

    fun sendMessage(text: String) {
        val message = text.trim()
        if (message.isBlank()) return
        viewModelScope.launch {
            val current = _state.value
            val token = currentToken() ?: return@launch
            _state.update { it.copy(sending = true, creatingConversation = current.isNewChat, error = null) }
            runCatching {
                val conversation = current.selectedConversation
                if (conversation == null) {
                    api.createConversation(current.serverUrl, token, message)
                } else {
                    val latest = resolveRuntime(conversation, token)
                    api.sendMessage(latest, message)
                    latest
                }
            }.onSuccess { conversation ->
                if (current.selectedConversation == null) {
                    _state.update {
                        it.copy(
                            selectedConversation = conversation,
                            isNewChat = false,
                            conversations = listOf(conversation) + it.conversations.filterNot { item ->
                                item.id == conversation.id
                            },
                        )
                    }
                    startMessagePolling(conversation)
                } else {
                    _state.update { currentState ->
                        currentState.copy(
                            selectedConversation = conversation,
                            conversations = currentState.conversations.replace(conversation),
                        )
                    }
                    refreshMessages(conversation)
                    refreshConversations()
                }
            }.onFailure { error ->
                setError(error.message ?: "Message could not be sent.")
            }
            _state.update { it.copy(sending = false, creatingConversation = false) }
        }
    }

    fun disconnect() {
        stopPolling()
        vault.clear()
        _state.value = AppUiState(serverUrl = vault.serverUrl())
    }

    private suspend fun loadConversations(token: String) {
        val serverUrl = _state.value.serverUrl
        _state.update { it.copy(loading = true, error = null) }
        runCatching { api.listConversations(serverUrl, token) }
            .onSuccess { conversations ->
                _state.update {
                    it.copy(
                        loading = false,
                        connected = true,
                        conversations = conversations,
                    )
                }
            }
            .onFailure { error ->
                _state.update { it.copy(loading = false, connected = false) }
                setError(error.message ?: "Could not load conversations.")
            }
    }

    private suspend fun refreshMessages(conversation: Conversation) {
        val token = currentToken() ?: return
        runCatching {
            api.loadMessages(_state.value.serverUrl, token, conversation.id)
        }.onSuccess { messages ->
            if (_state.value.selectedConversation?.id == conversation.id) {
                _state.update { it.copy(messages = messages) }
            }

            private suspend fun resolveRuntime(conversation: Conversation, token: String): Conversation {
                if (!conversation.conversationUrl.isNullOrBlank() &&
                    !conversation.sessionApiKey.isNullOrBlank()
                ) {
                    return conversation
                }
                val latest = api.loadConversation(_state.value.serverUrl, token, conversation.id)
                    ?: throw IllegalStateException("Could not retrieve this conversation from the server.")
                return latest.copy(
                    title = latest.title.ifBlank { conversation.title },
                    conversationUrl = latest.conversationUrl ?: conversation.conversationUrl,
                    sessionApiKey = latest.sessionApiKey ?: conversation.sessionApiKey,
                )
            }

            private fun List<Conversation>.replace(conversation: Conversation): List<Conversation> {
                val index = indexOfFirst { it.id == conversation.id }
                if (index < 0) return this
                return toMutableList().also { it[index] = conversation }
            }
        }.onFailure { error ->
            if (_state.value.selectedConversation?.id == conversation.id) {
                setError(error.message ?: "Could not refresh chat history.")
            }
        }
    }

    private fun startMessagePolling(conversation: Conversation) {
        stopPolling()
        viewModelScope.launch {
            refreshMessages(conversation)
            pollingJob = viewModelScope.launch {
                while (true) {
                    delay(4_000)
                    refreshMessages(conversation)
                }
            }
        }
    }

    private fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    private fun currentToken(): String? = runCatching { vault.token() }
        .getOrElse { error ->
            setError("Could not unlock the saved token: ${error.message ?: "unknown error"}")
            null
        }

    private fun setError(message: String) {
        _state.update { it.copy(error = message) }
    }

    override fun onCleared() {
        stopPolling()
        super.onCleared()
    }
}

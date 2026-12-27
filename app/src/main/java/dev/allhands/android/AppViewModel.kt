package dev.allhands.android

import android.app.Application
import android.provider.OpenableColumns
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
    val attachments: List<PendingAttachment> = emptyList(),
    val isNewChat: Boolean = false,
    val error: String? = null,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val api = AllHandsApi(application.contentResolver)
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

    fun addAttachments(uris: List<android.net.Uri>) {
        val resolver = getApplication<Application>().contentResolver
        val selectionErrors = mutableListOf<String>()
        val additions = uris.mapNotNull { uri ->
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (!cursor.moveToFirst()) throw IllegalArgumentException("Could not read selected file.")
                        val name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                            .orEmpty()
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
                        require(name.isNotBlank()) { "Selected file has no name." }
                        require(size in 0..AllHandsApi.MAX_ATTACHMENT_SIZE) {
                            "$name is larger than 20 MB or its size could not be determined."
                        }
                        PendingAttachment(uri, name, size)
                    } ?: throw IllegalArgumentException("Could not read selected file.")
            }.getOrElse { error ->
                selectionErrors += error.message ?: "Could not read selected file."
                null
            }
        }
        _state.update { current ->
            val combined = (current.attachments + additions)
                .distinctBy { it.uri }
            if (combined.size > AllHandsApi.MAX_ATTACHMENTS) {
                current.copy(error = "Choose no more than ${AllHandsApi.MAX_ATTACHMENTS} files.")
            } else {
                current.copy(
                    attachments = combined,
                    error = selectionErrors.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                )
            }
        }
    }

    fun removeAttachment(uri: android.net.Uri) {
        _state.update { current ->
            current.copy(attachments = current.attachments.filterNot { it.uri == uri })
        }
    }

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
                attachments = emptyList(),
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
                attachments = emptyList(),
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
                attachments = emptyList(),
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
        sendMessage(text, emptyList())
    }

    fun sendMessage(text: String, attachments: List<PendingAttachment>) {
        val message = text.trim()
        if (message.isBlank() && attachments.isEmpty()) return
        if (_state.value.isNewChat && attachments.isNotEmpty()) {
            setError("Create the conversation first, then attach files.")
            return
        }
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
                    val uploadedFiles = if (attachments.isNotEmpty()) {
                        api.uploadAttachments(latest, attachments)
                    } else {
                        emptyList()
                    }
                    val attachmentPrompt = uploadedFiles.takeIf { it.isNotEmpty() }
                        ?.joinToString("\n", prefix = "\n\nAttached files:\n")
                        .orEmpty()
                    val prompt = (message.ifBlank { "Please review the attached files." }) + attachmentPrompt
                    api.sendMessage(latest, prompt)
                    latest
                }
            }.onSuccess { conversation ->
                _state.update { it.copy(attachments = emptyList()) }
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
        }.onFailure { error ->
            if (_state.value.selectedConversation?.id == conversation.id) {
                setError(error.message ?: "Could not refresh chat history.")
            }
        }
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

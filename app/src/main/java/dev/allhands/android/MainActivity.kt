package dev.allhands.android

import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

private val Brand = Color(0xFF087F8C)
private val Page = Color(0xFFF3F6F8)
private val UserBubble = Color(0xFFD9F2EE)
private val AgentBubble = Color.White

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = MaterialTheme.colorScheme.copy(
                    primary = Brand,
                    secondary = Color(0xFF4A9A94),
                    background = Page,
                    surface = Color.White,
                ),
            ) {
                OpenHandsApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenHandsApp(viewModel: AppViewModel = viewModel()) {
    val state by viewModel.state.collectAsState()
    var showingSettings by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val attachmentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addAttachments(uris)
    }
    val selectedConversation = state.selectedConversation
    val inChat = selectedConversation != null || state.isNewChat

    BackHandler(enabled = inChat || showingSettings) {
        if (inChat) viewModel.backToList() else showingSettings = false
    }

    Scaffold(
        containerColor = Page,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            when {
                                showingSettings -> "Connection"
                                selectedConversation != null -> selectedConversation.title
                                state.isNewChat -> "New chat"
                                else -> "All Hands"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (!showingSettings && state.connected && !inChat) {
                            Text(
                                state.serverUrl.removePrefix("https://").removeSuffix("/"),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF5F7278),
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (inChat || showingSettings) {
                        TextButton(onClick = {
                            if (inChat) {
                                viewModel.backToList()
                                draft = ""
                            } else {
                                showingSettings = false
                            }
                        }) {
                            Text("‹", style = MaterialTheme.typography.headlineMedium)
                        }
                    }
                },
                actions = {
                    if (!showingSettings) {
                        Box {
                            TextButton(onClick = { menuExpanded = true }) { Text("Menu") }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                if (state.connected) {
                                    DropdownMenuItem(
                                        text = { Text("New conversation") },
                                        onClick = {
                                            menuExpanded = false
                                            viewModel.startNewChat()
                                            draft = ""
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Refresh conversations") },
                                        onClick = {
                                            menuExpanded = false
                                            viewModel.refreshConversations()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Connection settings") },
                                    onClick = {
                                        menuExpanded = false
                                        showingSettings = true
                                    },
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
            )
        },
        bottomBar = {
            if (inChat && !showingSettings) {
                MessageComposer(
                    value = draft,
                    onValueChange = { draft = it },
                    sending = state.sending || state.creatingConversation,
                    attachments = state.attachments,
                    canAttach = selectedConversation != null && !state.sending,
                    onAttach = { attachmentPicker.launch(arrayOf("*/*")) },
                    onRemoveAttachment = viewModel::removeAttachment,
                    onSend = {
                        val message = draft.trim()
                        if (message.isNotEmpty() || state.attachments.isNotEmpty()) {
                            viewModel.sendMessage(message, state.attachments)
                            draft = ""
                        }
                    },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (state.error != null) {
                ErrorBanner(state.error.orEmpty(), onDismiss = viewModel::clearError)
            }

            when {
                showingSettings || !state.connected -> ConnectionScreen(
                    state = state,
                    onServerUrlChange = viewModel::setServerUrl,
                    onTokenChange = viewModel::setTokenInput,
                    onConnect = viewModel::connect,
                    onDisconnect = viewModel::disconnect,
                    onClose = { showingSettings = false },
                )
                inChat -> ChatScreen(
                    state = state,
                    modifier = Modifier.weight(1f),
                )
                else -> ConversationListScreen(
                    state = state,
                    onOpen = viewModel::selectConversation,
                    onNew = viewModel::startNewChat,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ConnectionScreen(
    state: AppUiState,
    onServerUrlChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Connect to All Hands", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Use a bearer/API token for your All Hands account. The token is encrypted on this device.",
            color = Color(0xFF52656B),
        )
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = state.serverUrl,
            onValueChange = onServerUrlChange,
            label = { Text("Server URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = state.tokenInput,
            onValueChange = onTokenChange,
            label = { Text(if (state.hasSavedToken) "Bearer/API token (blank to reuse saved token)" else "Bearer/API token") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onConnect,
            enabled = !state.loading,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 14.dp),
        ) {
            if (state.loading) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                Spacer(Modifier.width(10.dp))
            }
            Text(if (state.hasSavedToken) "Connect / Save" else "Connect")
        }
        if (state.hasSavedToken) {
            TextButton(onClick = onDisconnect, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Disconnect and remove saved token")
            }
        }
        if (state.connected) {
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Done")
            }
        }
    }
}

@Composable
private fun ConversationListScreen(
    state: AppUiState,
    onOpen: (Conversation) -> Unit,
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.loading && state.conversations.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Brand)
        }
    } else if (state.conversations.isEmpty()) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("No conversations yet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text("Start a conversation with your All Hands agent.", color = Color(0xFF5F7278))
            Spacer(Modifier.height(20.dp))
            Button(onClick = onNew) { Text("Start a chat") }
        }
    } else {
        LazyColumn(modifier = modifier.fillMaxSize()) {
            items(state.conversations, key = Conversation::id) { conversation ->
                ConversationRow(conversation, onClick = { onOpen(conversation) })
            }
        }
    }
}

@Composable
private fun ConversationRow(conversation: Conversation, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Color.White) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(48.dp),
                shape = CircleShape,
                color = Color(0xFFD9EFED),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        conversation.title.firstOrNull()?.uppercase() ?: "A",
                        color = Brand,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(conversation.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(
                    if (conversation.conversationUrl.isNullOrBlank()) "Starting or paused" else "Tap to open chat",
                    maxLines = 1,
                    color = Color(0xFF66777C),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (conversation.updatedAt.isNotBlank()) {
                Text(
                    conversation.updatedAt.take(10),
                    color = Color(0xFF7A898D),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
    androidx.compose.material3.HorizontalDivider(color = Color(0xFFE9EFF1))
}

@Composable
private fun ChatScreen(state: AppUiState, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }
    if (state.creatingConversation) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Brand)
                Spacer(Modifier.height(14.dp))
                Text("Starting your conversation…", color = Color(0xFF52656B))
            }
        }
    } else if (state.messages.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                if (state.isNewChat) "Send a message to start a new conversation." else "No chat messages yet.",
                color = Color(0xFF65777C),
            )
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(state.messages, key = ChatMessage::id) { message ->
                MessageBubble(message)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(message: ChatMessage) {
    var showActions by remember(message.id) { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .combinedClickable(
                    onClick = {},
                    onLongClick = { showActions = true },
                )
                .animateContentSize(),
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomEnd = if (message.fromUser) 5.dp else 18.dp,
                bottomStart = if (message.fromUser) 18.dp else 5.dp,
            ),
            color = if (message.fromUser) UserBubble else AgentBubble,
            shadowElevation = if (message.fromUser) 0.dp else 1.dp,
        ) {
            Text(
                text = message.text,
                modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp),
                color = Color(0xFF1E2B2F),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
    if (showActions) {
        AlertDialog(
            onDismissRequest = { showActions = false },
            title = { Text("Message actions") },
            text = { Text(message.text, maxLines = 5, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(message.text))
                    showActions = false
                }) { Text("Copy text") }
            },
            dismissButton = {
                TextButton(onClick = { showActions = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun MessageComposer(
    value: String,
    onValueChange: (String) -> Unit,
    sending: Boolean,
    attachments: List<PendingAttachment>,
    canAttach: Boolean,
    onAttach: () -> Unit,
    onRemoveAttachment: (android.net.Uri) -> Unit,
    onSend: () -> Unit,
) {
    Surface(color = Color.White, shadowElevation = 6.dp) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            AnimatedVisibility(
                visible = attachments.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 112.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(attachments, key = { it.uri.toString() }) { attachment ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("📎", modifier = Modifier.padding(horizontal = 6.dp))
                            Text(
                                "${attachment.name} · ${attachment.size / 1024} KB",
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(
                                onClick = { onRemoveAttachment(attachment.uri) },
                                enabled = !sending,
                            ) { Text("Remove") }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                TextButton(onClick = onAttach, enabled = canAttach) { Text("＋") }
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Message") },
                    shape = RoundedCornerShape(24.dp),
                    maxLines = 5,
                    enabled = !sending,
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onSend,
                    enabled = (value.isNotBlank() || attachments.isNotEmpty()) && !sending,
                    modifier = Modifier.padding(bottom = 4.dp),
                ) {
                    if (sending) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Text("Send")
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFE8E5)),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(message, modifier = Modifier.weight(1f), color = Color(0xFF8A2921))
            TextButton(onClick = onDismiss) { Text("Dismiss", color = Color(0xFF8A2921)) }
        }
    }
}

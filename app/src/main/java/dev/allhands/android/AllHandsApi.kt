package dev.allhands.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class Conversation(
    val id: String,
    val title: String,
    val updatedAt: String,
    val conversationUrl: String?,
    val sessionApiKey: String?,
)

data class ChatMessage(
    val id: String,
    val text: String,
    val fromUser: Boolean,
    val timestamp: String,
)

class AllHandsApi {
    private val http = OkHttpClient.Builder()
        .callTimeout(35, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun listConversations(serverUrl: String, token: String): List<Conversation> {
        val result = request(
            url(serverUrl, "/api/v1/app-conversations/search?limit=40&sort_order=UPDATED_AT_DESC"),
            token,
        ).asObject("Conversation search")
        val items = result.optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { index ->
            items.optJSONObject(index)?.toConversation()
        }
    }

    suspend fun loadConversation(serverUrl: String, token: String, id: String): Conversation? {
        val queryId = URLEncoder.encode(id, Charsets.UTF_8.name())
        val result = request(
            url(serverUrl, "/api/v1/app-conversations?ids=$queryId"),
            token,
        )
        return when (result) {
            is JSONArray -> result.optJSONObject(0)?.toConversation()
            is JSONObject -> (result.optJSONArray("items") ?: result.optJSONArray("data"))
                ?.optJSONObject(0)
                ?.toConversation()
            else -> null
        }
    }

    suspend fun loadMessages(serverUrl: String, token: String, id: String): List<ChatMessage> {
        val encodedId = URLEncoder.encode(id, Charsets.UTF_8.name())
        val result = request(
            url(serverUrl, "/api/v1/conversation/$encodedId/events/search?limit=100"),
            token,
        ).asObject("Conversation history")
        val items = result.optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { index ->
            items.optJSONObject(index)?.toChatMessage()
        }.sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
    }

    suspend fun createConversation(
        serverUrl: String,
        token: String,
        initialMessage: String,
    ): Conversation {
        val content = JSONArray().put(
            JSONObject()
                .put("type", "text")
                .put("text", initialMessage),
        )
        val payload = JSONObject()
            .put("generate_title_on_submit", true)
            .put(
                "initial_message",
                JSONObject()
                    .put("role", "user")
                    .put("content", content),
            )
            .put("title", JSONObject.NULL)
            .put("trigger", "gui")

        val task = request(
            url(serverUrl, "/api/v1/app-conversations"),
            token,
            method = "POST",
            body = payload,
        ).asObject("Conversation creation")
        val taskId = task.optString("id")
        if (taskId.isBlank()) throw IOException("The server did not return a conversation task ID.")

        repeat(40) {
            val encodedTaskId = URLEncoder.encode(taskId, Charsets.UTF_8.name())
            val tasks = request(
                url(serverUrl, "/api/v1/app-conversations/start-tasks?ids=$encodedTaskId"),
                token,
            )
            val current = when (tasks) {
                is JSONArray -> tasks.optJSONObject(0)
                is JSONObject -> (tasks.optJSONArray("items") ?: tasks.optJSONArray("data"))
                    ?.optJSONObject(0)
                else -> null
            }
            val status = current?.optString("status").orEmpty()
            if (status == "ERROR") {
                throw IOException(current?.optString("detail").orEmpty().ifBlank { "Conversation setup failed." })
            }
            if (status == "READY") {
                val conversationId = current?.optString("app_conversation_id").orEmpty()
                if (conversationId.isBlank()) {
                    throw IOException("Conversation setup finished without a conversation ID.")
                }
                repeat(5) {
                    val conversation = loadConversation(serverUrl, token, conversationId)
                    if (conversation != null) return conversation
                    kotlinx.coroutines.delay(1_000)
                }
                throw IOException("The new conversation is not available yet. Refresh the list and try again.")
            }
            kotlinx.coroutines.delay(3_000)
        }
        throw IOException("Conversation setup timed out. Check the conversation list before retrying.")
    }

    suspend fun sendMessage(conversation: Conversation, text: String) {
        val runtimeUrl = conversation.conversationUrl
            ?: throw IOException("This conversation has no active runtime URL yet.")
        val sessionKey = conversation.sessionApiKey
            ?: throw IOException("This conversation has no runtime session key yet.")
        val runtimeUri = runCatching { URI(runtimeUrl) }.getOrNull()
        if (runtimeUri == null ||
            !runtimeUri.scheme.equals("https", ignoreCase = true) ||
            runtimeUri.host.isNullOrBlank() ||
            runtimeUri.userInfo != null ||
            runtimeUri.query != null ||
            runtimeUri.fragment != null
        ) {
            throw IOException("The conversation runtime did not provide a secure URL.")
        }
        val requestBody = JSONObject()
            .put("role", "user")
            .put(
                "content",
                JSONArray().put(
                    JSONObject()
                        .put("type", "text")
                        .put("text", text),
                ),
            )

        val endpoint = runtimeUrl.trimEnd('/') + "/events?run=true"
        request(endpoint, token = null, sessionApiKey = sessionKey, method = "POST", body = requestBody)
    }

    private suspend fun request(
        requestUrl: String,
        token: String?,
        sessionApiKey: String? = null,
        method: String = "GET",
        body: JSONObject? = null,
    ): Any = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(requestUrl)
            .header("Accept", "application/json")
        if (token != null) builder.header("Authorization", "Bearer $token")
        if (sessionApiKey != null) builder.header("X-Session-API-Key", sessionApiKey)
        if (body != null) builder.method(method, body.toString().toRequestBody(jsonType))
        else builder.method(method, null)

        http.newCall(builder.build()).execute().use { response ->
            val responseText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(responseText).optString("detail") }
                    .getOrNull()
                    .orEmpty()
                val message = detail.ifBlank {
                    "Request failed (${response.code} ${response.message})."
                }
                throw IOException(message.take(240))
            }
            if (responseText.isBlank()) JSONObject()
            else runCatching { JSONTokener(responseText).nextValue() }.getOrElse { JSONObject() }
        }
    }

    private fun url(serverUrl: String, path: String): String =
        serverUrl.trimEnd('/') + path

    private fun JSONObject.toConversation(): Conversation? {
        val id = optString("id")
        if (id.isBlank()) return null
        val title = optString("title").ifBlank { "New conversation" }
        return Conversation(
            id = id,
            title = title,
            updatedAt = optString("updated_at"),
            conversationUrl = optNullableString("conversation_url"),
            sessionApiKey = optNullableString("session_api_key"),
        )
    }

    private fun JSONObject.toChatMessage(): ChatMessage? {
        val event = optJSONObject("event") ?: this
        val message = event.optJSONObject("llm_message")
        val action = event.optString("action")
        if (message == null && action.isNotBlank() && action != "message") return null
        val args = event.optJSONObject("args")
        val contentValue = message?.opt("content") ?: args?.opt("content") ?: return null
        val text = when (contentValue) {
            is String -> contentValue
            is JSONArray -> contentValue.textContent()
            else -> ""
        }
        if (text.isBlank()) return null
        val source = event.optString("source")
        val role = message?.optString("role").orEmpty()
        return ChatMessage(
            id = event.optString("id").ifBlank { "${event.optString("timestamp")}:$text" },
            text = text,
            fromUser = role.equals("user", ignoreCase = true) ||
                source.equals("user", ignoreCase = true),
            timestamp = event.optString("timestamp"),
        )
    }

    private fun JSONArray.textContent(): String = buildString {
        for (index in 0 until length()) {
            val item = optJSONObject(index) ?: continue
            if (item.optString("type") == "text") {
                if (isNotEmpty()) append('\n')
                append(item.optString("text"))
            }
        }
    }

    private fun JSONObject.optNullableString(name: String): String? =
        optString(name).takeIf { it.isNotBlank() && it != "null" }

    companion object {
        fun validateServerUrl(raw: String): String {
            val normalized = raw.trim().trimEnd('/')
            val uri = runCatching { URI(normalized) }
                .getOrElse { throw IllegalArgumentException("Enter a valid server URL.") }
            val host = uri.host ?: throw IllegalArgumentException("Enter a valid server URL.")
            if (uri.userInfo != null || uri.query != null || uri.fragment != null) {
                throw IllegalArgumentException("The server URL cannot contain credentials, query, or fragment.")
            }
            if (!uri.scheme.equals("https", ignoreCase = true)) {
                throw IllegalArgumentException("Use an HTTPS server URL.")
            }
            return normalized
        }
    }
}

private fun Any.asObject(label: String): JSONObject =
    this as? JSONObject ?: throw IOException("$label returned an invalid response.")

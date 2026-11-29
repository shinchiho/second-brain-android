package com.secondbrain.app.data.remote

import com.secondbrain.app.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object SupabaseHttp {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val client: HttpClient by lazy {
        HttpClient(OkHttp)
    }
}

@Serializable
data class MemoDto(
    val id: String = "",
    @SerialName("raw_text") val rawText: String = "",
    @SerialName("source_url") val sourceUrl: String? = null,
    val title: String? = null,
    @SerialName("ai_summary") val aiSummary: String? = null,
    val category: String = "미분류",
    val tags: List<String> = emptyList(),
    @SerialName("is_todo") val isTodo: Boolean = false,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("is_done") val isDone: Boolean = false,
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class IngestRequest(
    @SerialName("raw_text") val rawText: String,
    @SerialName("source_url") val sourceUrl: String? = null,
    @SerialName("shared_title") val sharedTitle: String? = null,
    @SerialName("image_base64") val imageBase64: String? = null
)

@Serializable
data class RagRequest(val query: String)

@Serializable
data class RagResponse(
    val answer: String,
    val references: List<MemoDto> = emptyList()
)

class MemoRepository {
    private val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val anonKey = BuildConfig.SUPABASE_ANON_KEY
    private val client = SupabaseHttp.client
    private val json = SupabaseHttp.json

    suspend fun fetchMemos(): List<MemoDto> {
        val text = client.get("$baseUrl/rest/v1/sb_memos?select=*&order=created_at.desc") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
        }.bodyAsText()
        return json.decodeFromString(text)
    }

    suspend fun ingestMemo(req: IngestRequest) {
        val payload = buildJsonObject {
            put("raw_text", req.rawText)
            req.sourceUrl?.let { put("source_url", it) }
            req.sharedTitle?.let { put("title", it) }
            put("category", "미분류")
            put("ai_summary", "저장됨 (AI 분류 전)")
        }.toString()
        client.post("$baseUrl/rest/v1/sb_memos") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            header("Prefer", "return=minimal")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
    }

    suspend fun searchRag(query: String): RagResponse {
        val text = client.post("$baseUrl/functions/v1/search-rag") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(RagRequest(query)))
        }.bodyAsText()
        return json.decodeFromString(text)
    }

    suspend fun toggleTodo(id: String, done: Boolean) {
        val payload = buildJsonObject { put("is_done", done) }.toString()
        client.patch("$baseUrl/rest/v1/sb_memos?id=eq.$id") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
    }

    suspend fun updateCategory(id: String, category: String) {
        val payload = buildJsonObject { put("category", category) }.toString()
        client.patch("$baseUrl/rest/v1/sb_memos?id=eq.$id") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
    }
}

package com.secondbrain.app.data.remote

import com.secondbrain.app.BuildConfig
import com.secondbrain.app.classifier.RuleClassifier
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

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
) {
    val imageUrl: String?
        get() = tags.firstOrNull { it.startsWith("img:") }?.removePrefix("img:")

    val colorHex: String?
        get() = tags.firstOrNull { it.startsWith("color:") }?.removePrefix("color:")

    val isPinnedMeta: Boolean
        get() = tags.contains("pin:1")

    val displayTags: List<String>
        get() = tags.filterNot { it.startsWith("img:") || it.startsWith("color:") || it == "pin:1" }
}

@Serializable
data class IngestRequest(
    @SerialName("raw_text") val rawText: String,
    @SerialName("source_url") val sourceUrl: String? = null,
    @SerialName("shared_title") val sharedTitle: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    val forceCategory: String? = null
)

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

    suspend fun uploadImage(jpegBytes: ByteArray): String? {
        val fileName = "memo_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg"
        val resp = client.post("$baseUrl/storage/v1/object/sb-images/$fileName") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            header("x-upsert", "true")
            contentType(ContentType.Image.JPEG)
            setBody(jpegBytes)
        }
        return if (resp.status.isSuccess()) {
            "$baseUrl/storage/v1/object/public/sb-images/$fileName"
        } else {
            null
        }
    }

    suspend fun ingestMemo(req: IngestRequest) {
        val classified = RuleClassifier.classify(req.rawText, req.sourceUrl, req.sharedTitle)
        val finalCat = req.forceCategory ?: classified.category
        val finalTodo = finalCat == "할 일" || classified.isTodo
        val finalTags = classified.tags.toMutableList()
        if (!req.imageUrl.isNullOrBlank()) {
            finalTags.add("img:${req.imageUrl}")
        }
        val payload = buildJsonObject {
            put("raw_text", req.rawText)
            req.sourceUrl?.let { put("source_url", it) }
            put("title", classified.title)
            put("ai_summary", classified.summary)
            put("category", finalCat)
            put("is_todo", finalTodo)
            put("tags", JsonArray(finalTags.map { JsonPrimitive(it) }))
        }.toString()
        client.post("$baseUrl/rest/v1/sb_memos") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            header("Prefer", "return=minimal")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
    }

    fun searchByKeywords(query: String, memos: List<MemoDto>): RagResponse {
        val tokens = query.replace("?", " ")
            .split(Regex("""\s+"""))
            .map { it.trim().lowercase() }
            .filter { it.length >= 2 && it !in listOf("어디", "뭐였", "찾아", "보여줘", "알려줘") }

        val matched = if (tokens.isEmpty()) emptyList() else memos.filter { m ->
            val hay = "${m.title} ${m.rawText} ${m.category} ${m.displayTags.joinToString(" ")} ${m.sourceUrl}".lowercase()
            tokens.any { hay.contains(it) }
        }

        val answer = if (matched.isEmpty()) {
            "'$query'와 일치하는 메모를 찾지 못했습니다."
        } else {
            val preview = matched.take(5).joinToString("\n") { "• [${it.category}] ${it.title ?: it.rawText.take(30)}" }
            "총 ${matched.size}건 찾았습니다:\n$preview"
        }
        return RagResponse(answer = answer, references = matched)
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
        val payload = buildJsonObject {
            put("category", category)
            put("is_todo", category == "할 일")
        }.toString()
        client.patch("$baseUrl/rest/v1/sb_memos?id=eq.$id") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
    }

    suspend fun updateTags(id: String, tags: List<String>) {
        val payload = buildJsonObject {
            put("tags", JsonArray(tags.map { JsonPrimitive(it) }))
        }.toString()
        client.patch("$baseUrl/rest/v1/sb_memos?id=eq.$id") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
    }

    suspend fun updateText(id: String, rawText: String, title: String) {
        val payload = buildJsonObject {
            put("raw_text", rawText)
            put("title", title)
            put("ai_summary", rawText.replace("\n", " ").trim().take(90))
        }.toString()
        client.patch("$baseUrl/rest/v1/sb_memos?id=eq.$id") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
    }

    suspend fun deleteMemo(id: String) {
        client.delete("$baseUrl/rest/v1/sb_memos?id=eq.$id") {
            header("apikey", anonKey)
            header("Authorization", "Bearer $anonKey")
        }
    }
}

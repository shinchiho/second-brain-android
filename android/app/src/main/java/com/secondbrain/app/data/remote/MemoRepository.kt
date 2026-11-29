package com.secondbrain.app.data.remote

import com.secondbrain.app.BuildConfig
import io.github.jan.tennert.supabase.SupabaseClient
import io.github.jan.tennert.supabase.auth.Auth
import io.github.jan.tennert.supabase.createSupabaseClient
import io.github.jan.tennert.supabase.functions.Functions
import io.github.jan.tennert.supabase.functions.functions
import io.github.jan.tennert.supabase.postgrest.Postgrest
import io.github.jan.tennert.supabase.postgrest.postgrest
import io.github.jan.tennert.supabase.postgrest.query.Order
import io.ktor.client.call.body
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object SupabaseClientProvider {
    val client: SupabaseClient by lazy {
        createSupabaseClient(
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseKey = BuildConfig.SUPABASE_ANON_KEY
        ) {
            install(Auth)
            install(Postgrest)
            install(Functions)
        }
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
    private val client = SupabaseClientProvider.client

    suspend fun fetchMemos(): List<MemoDto> =
        client.postgrest["memos"]
            .select { order("created_at", Order.DESCENDING) }
            .decodeList()

    suspend fun ingestMemo(req: IngestRequest) {
        client.functions.invoke(
            function = "ingest-memo",
            body = req,
            headers = Headers.build { append(HttpHeaders.ContentType, "application/json") }
        )
    }

    suspend fun searchRag(query: String): RagResponse {
        val res = client.functions.invoke(
            function = "search-rag",
            body = RagRequest(query),
            headers = Headers.build { append(HttpHeaders.ContentType, "application/json") }
        )
        return res.body()
    }

    suspend fun toggleTodo(id: String, done: Boolean) {
        client.postgrest["memos"].update({ set("is_done", done) }) {
            filter { eq("id", id) }
        }
    }

    suspend fun updateCategory(id: String, category: String) {
        client.postgrest["memos"].update({ set("category", category) }) {
            filter { eq("id", id) }
        }
    }
}

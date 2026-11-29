package com.secondbrain.app.ui

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.secondbrain.app.billing.BillingManager
import com.secondbrain.app.classifier.RuleClassifier
import com.secondbrain.app.data.local.AppDatabase
import com.secondbrain.app.data.local.PendingShareEntity
import com.secondbrain.app.data.remote.IngestRequest
import com.secondbrain.app.data.remote.MemoDto
import com.secondbrain.app.data.remote.MemoRepository
import com.secondbrain.app.parser.KakaoTxtParser
import com.secondbrain.app.worker.ShareUploadWorker
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var billingManager: BillingManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        billingManager = BillingManager(this) { }
        billingManager.startConnection()

        setContent {
            MaterialTheme {
                SecondBrainRootScreen(
                    onUpgradeClick = { billingManager.launchSubscription(this, "second_brain_pro_monthly") }
                )
            }
        }
    }
}

private val FOLDER_CATEGORIES = listOf("장소", "읽을거리", "쇼핑", "할 일", "아이디어", "문서/정보", "일상", "미분류")
private val ALL_CATEGORIES = listOf("전체") + FOLDER_CATEGORIES

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SecondBrainRootScreen(onUpgradeClick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val repo = remember { MemoRepository() }
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val dao = remember { AppDatabase.getInstance(context).pendingShareDao() }

    var selectedTab by remember { mutableIntStateOf(0) }
    var remoteMemos by remember { mutableStateOf<List<MemoDto>>(emptyList()) }
    var localPending by remember { mutableStateOf<List<PendingShareEntity>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var showSearchBar by remember { mutableStateOf(false) }
    var ragAnswer by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var selectedCategory by remember { mutableStateOf("전체") }
    var detailMemo by remember { mutableStateOf<MemoDto?>(null) }

    suspend fun refreshAll() {
        localPending = runCatching { dao.getPending() }.getOrDefault(emptyList())
        runCatching { remoteMemos = repo.fetchMemos() }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { refreshAll() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val memos: List<MemoDto> = remember(localPending, remoteMemos) {
        val pendingAsDto = localPending.reversed().map { p ->
            val cls = RuleClassifier.classify(p.rawText, p.sourceUrl, p.sharedTitle)
            MemoDto(
                id = "local-${p.id}",
                rawText = p.rawText,
                sourceUrl = p.sourceUrl,
                title = cls.title,
                aiSummary = cls.summary,
                category = cls.category,
                tags = cls.tags + "대기중",
                isTodo = cls.isTodo
            )
        }
        pendingAsDto + remoteMemos
    }

    val visibleMemos = remember(memos, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) memos
        else memos.filter { m ->
            "${m.title} ${m.rawText} ${m.category} ${m.tags.joinToString(" ")} ${m.sourceUrl}".lowercase().contains(q)
        }
    }

    val txtPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val raw = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                if (raw.isBlank()) {
                    statusMessage = "파일 내용을 읽지 못했습니다."
                    return@launch
                }
                val parsed = KakaoTxtParser.parseAndMerge(raw)
                if (parsed.isEmpty()) {
                    statusMessage = "가져올 대화 내용이 없습니다."
                    return@launch
                }
                var uploaded = 0
                parsed.forEach { item ->
                    runCatching {
                        repo.ingestMemo(IngestRequest(rawText = item.text, sourceUrl = item.url))
                        uploaded++
                    }.onFailure {
                        dao.insert(
                            PendingShareEntity(
                                rawText = item.text,
                                sourceUrl = item.url,
                                sharedTitle = null,
                                imageUri = null,
                                createdAtMillis = item.timestampMillis
                            )
                        )
                    }
                }
                if (uploaded < parsed.size) ShareUploadWorker.enqueueWithDebounce(context)
                refreshAll()
                statusMessage = "카톡 대화 ${parsed.size}건 가져오기·자동분류 완료!"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("세컨드브레인 v4 (${memos.size})") },
                actions = {
                    IconButton(onClick = { showSearchBar = !showSearchBar; if (!showSearchBar) searchQuery = "" }) {
                        Icon(Icons.Default.Search, contentDescription = "검색")
                    }
                    IconButton(onClick = { scope.launch { refreshAll() } }) {
                        Icon(Icons.Default.Refresh, contentDescription = "새로고침")
                    }
                    TextButton(onClick = onUpgradeClick) { Text("Pro") }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Default.Chat, null) }, label = { Text("피드") })
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Icon(Icons.Default.Folder, null) }, label = { Text("폴더") })
                NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Icon(Icons.Default.CheckCircle, null) }, label = { Text("할 일") })
                NavigationBarItem(selected = selectedTab == 3, onClick = { selectedTab = 3 }, icon = { Icon(Icons.Default.Inbox, null) }, label = { Text("가져오기") })
            }
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (showSearchBar) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    singleLine = true,
                    placeholder = { Text("키워드·태그·URL 즉시 필터...") },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Default.Close, null) }
                        }
                    }
                )
            }

            statusMessage?.let {
                AssistChip(onClick = { statusMessage = null }, label = { Text(it) }, modifier = Modifier.padding(horizontal = 12.dp))
            }

            when (selectedTab) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ragAnswer?.let { ans ->
                            item {
                                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                                        Text(ans, modifier = Modifier.weight(1f))
                                        IconButton(onClick = { ragAnswer = null }) { Icon(Icons.Default.Close, null) }
                                    }
                                }
                            }
                        }
                        items(visibleMemos, key = { it.id }) { memo ->
                            CompactMemoCard(memo = memo, onClick = { detailMemo = memo })
                        }
                    }
                    Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text("메모 던지기 또는 질문(? 포함)...") }
                        )
                        IconButton(onClick = {
                            val text = inputText.trim()
                            if (text.isBlank()) return@IconButton
                            inputText = ""
                            scope.launch {
                                val isQuestion = text.endsWith("?") || text.contains("어디") || text.contains("뭐였") || text.contains("찾아")
                                if (isQuestion) {
                                    ragAnswer = repo.searchByKeywords(text, memos).answer
                                } else {
                                    runCatching {
                                        repo.ingestMemo(IngestRequest(rawText = text))
                                        refreshAll()
                                        statusMessage = "자동 분류·저장 완료!"
                                    }.onFailure { err ->
                                        dao.insert(PendingShareEntity(rawText = text, sourceUrl = null, sharedTitle = text.take(30), imageUri = null))
                                        ShareUploadWorker.enqueueWithDebounce(context)
                                        refreshAll()
                                        statusMessage = "오프라인 임시 저장 (${err.message})"
                                    }
                                }
                            }
                        }) { Icon(Icons.Default.Send, contentDescription = "전송") }
                    }
                }
                1 -> {
                    LazyRow(modifier = Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ALL_CATEGORIES) { cat ->
                            val count = if (cat == "전체") visibleMemos.size else visibleMemos.count { it.category == cat }
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat },
                                label = { Text("$cat ($count)") }
                            )
                        }
                    }
                    val filtered = if (selectedCategory == "전체") visibleMemos else visibleMemos.filter { it.category == selectedCategory }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filtered, key = { it.id }) { memo ->
                            CompactMemoCard(memo = memo, onClick = { detailMemo = memo })
                        }
                    }
                }
                2 -> {
                    val todos = visibleMemos.filter { it.isTodo }
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(todos, key = { it.id }) { todo ->
                            Card(modifier = Modifier.fillMaxWidth().clickable { detailMemo = todo }) {
                                Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = todo.isDone, onCheckedChange = { checked ->
                                        if (!todo.id.startsWith("local-")) {
                                            scope.launch {
                                                runCatching {
                                                    repo.toggleTodo(todo.id, checked)
                                                    refreshAll()
                                                }
                                            }
                                        }
                                    })
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(todo.title ?: todo.rawText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        todo.dueDate?.let { Text("마감: $it", style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                            }
                        }
                    }
                }
                3 -> {
                    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                        Button(onClick = { txtPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Text("카카오톡 대화(.txt / .eml) 일괄 가져오기")
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        val inbox = visibleMemos.filter { it.category == "미분류" }
                        Text("미분류 (${inbox.size}건)", style = MaterialTheme.typography.labelLarge)
                        Spacer(modifier = Modifier.height(6.dp))
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(inbox, key = { it.id }) { memo ->
                                CompactMemoCard(memo = memo, onClick = { detailMemo = memo })
                            }
                        }
                    }
                }
            }
        }
    }

    detailMemo?.let { m ->
        AlertDialog(
            onDismissRequest = { detailMemo = null },
            title = { Text(m.title ?: "메모 상세", maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(m.rawText, style = MaterialTheme.typography.bodyMedium)
                    m.sourceUrl?.let { url ->
                        TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                            Text("링크 열기: $url", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (!m.id.startsWith("local-")) {
                        Text("폴더 이동", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            FOLDER_CATEGORIES.forEach { cat ->
                                FilterChip(
                                    selected = m.category == cat,
                                    onClick = {
                                        scope.launch {
                                            runCatching {
                                                repo.updateCategory(m.id, cat)
                                                refreshAll()
                                                detailMemo = m.copy(category = cat)
                                            }
                                        }
                                    },
                                    label = { Text(cat) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { detailMemo = null }) { Text("닫기") }
            },
            dismissButton = {
                if (!m.id.startsWith("local-")) {
                    TextButton(onClick = {
                        scope.launch {
                            runCatching {
                                repo.deleteMemo(m.id)
                                detailMemo = null
                                refreshAll()
                            }
                        }
                    }) { Text("삭제", color = MaterialTheme.colorScheme.error) }
                }
            }
        )
    }
}

@Composable
fun CompactMemoCard(memo: MemoDto, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("[${memo.category}]", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    memo.title ?: memo.rawText.take(30),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            val bodyPreview = (memo.aiSummary ?: memo.rawText).replace("\n", " ")
            Text(bodyPreview, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (memo.tags.isNotEmpty() || memo.sourceUrl != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    memo.tags.take(3).forEach { tag ->
                        Text("#$tag", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    }
                    memo.sourceUrl?.let {
                        Text("🔗 링크", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

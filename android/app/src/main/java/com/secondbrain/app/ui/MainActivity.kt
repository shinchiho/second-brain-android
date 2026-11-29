package com.secondbrain.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.secondbrain.app.billing.BillingManager
import com.secondbrain.app.classifier.RuleClassifier
import com.secondbrain.app.data.local.AppDatabase
import com.secondbrain.app.data.local.PendingShareEntity
import com.secondbrain.app.data.remote.IngestRequest
import com.secondbrain.app.data.remote.MemoDto
import com.secondbrain.app.data.remote.MemoRepository
import com.secondbrain.app.notify.LockScreenNotifier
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

private fun categoryPastelColor(category: String): Color = when (category) {
    "장소" -> Color(0xFFE8F5E9)
    "읽을거리" -> Color(0xFFE3F2FD)
    "쇼핑" -> Color(0xFFFFF3E0)
    "할 일" -> Color(0xFFFCE4EC)
    "아이디어" -> Color(0xFFF3E5F5)
    "문서/정보" -> Color(0xFFE0F7FA)
    "일상" -> Color(0xFFFFFDE7)
    else -> Color(0xFFF5F5F5)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SecondBrainRootScreen(onUpgradeClick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val repo = remember { MemoRepository() }
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val dao = remember { AppDatabase.getInstance(context).pendingShareDao() }
    val prefs = remember { context.getSharedPreferences("sb_prefs", Context.MODE_PRIVATE) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var remoteMemos by remember { mutableStateOf<List<MemoDto>>(emptyList()) }
    var localPending by remember { mutableStateOf<List<PendingShareEntity>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var showSearchBar by remember { mutableStateOf(false) }
    var isGridMode by remember { mutableStateOf(true) }
    var lockPinEnabled by remember { mutableStateOf(prefs.getBoolean("lock_pin", false)) }
    var pinnedIds by remember { mutableStateOf(prefs.getStringSet("pinned_ids", emptySet()) ?: emptySet()) }
    var ragAnswer by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var selectedCategory by remember { mutableStateOf("전체") }
    var detailMemo by remember { mutableStateOf<MemoDto?>(null) }
    var editingText by remember { mutableStateOf("") }
    var isEditing by remember { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            lockPinEnabled = true
            prefs.edit().putBoolean("lock_pin", true).apply()
            LockScreenNotifier.showPinnedSummary(context, remoteMemos, true)
            statusMessage = "잠금화면 고정 메모 켜짐!"
        } else {
            statusMessage = "알림 권한이 필요합니다."
        }
    }

    suspend fun refreshAll() {
        localPending = runCatching { dao.getPending() }.getOrDefault(emptyList())
        runCatching { remoteMemos = repo.fetchMemos() }
        if (lockPinEnabled) {
            LockScreenNotifier.showPinnedSummary(context, remoteMemos, true)
        }
    }

    fun togglePin(id: String) {
        val next = if (pinnedIds.contains(id)) pinnedIds - id else pinnedIds + id
        pinnedIds = next
        prefs.edit().putStringSet("pinned_ids", next).apply()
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

    val memos: List<MemoDto> = remember(localPending, remoteMemos, pinnedIds) {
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
        val combined = pendingAsDto + remoteMemos
        combined.sortedByDescending { pinnedIds.contains(it.id) }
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
                title = { Text("세컨드브레인 v5 (${memos.size})") },
                actions = {
                    IconButton(onClick = { isGridMode = !isGridMode }) {
                        Icon(
                            if (isGridMode) Icons.Default.ViewAgenda else Icons.Default.GridView,
                            contentDescription = "보기 전환"
                        )
                    }
                    IconButton(onClick = { showSearchBar = !showSearchBar; if (!showSearchBar) searchQuery = "" }) {
                        Icon(Icons.Default.Search, contentDescription = "검색")
                    }
                    IconButton(onClick = {
                        if (!lockPinEnabled) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                lockPinEnabled = true
                                prefs.edit().putBoolean("lock_pin", true).apply()
                                LockScreenNotifier.showPinnedSummary(context, memos, true)
                                statusMessage = "잠금화면 고정 메모 켜짐!"
                            }
                        } else {
                            lockPinEnabled = false
                            prefs.edit().putBoolean("lock_pin", false).apply()
                            LockScreenNotifier.showPinnedSummary(context, memos, false)
                            statusMessage = "잠금화면 고정 메모 꺼짐"
                        }
                    }) {
                        Icon(
                            if (lockPinEnabled) Icons.Default.Lock else Icons.Default.LockOpen,
                            contentDescription = "잠금화면 고정",
                            tint = if (lockPinEnabled) MaterialTheme.colorScheme.primary else LocalContentColor.current
                        )
                    }
                    IconButton(onClick = { scope.launch { refreshAll() } }) {
                        Icon(Icons.Default.Refresh, contentDescription = "새로고침")
                    }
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

            ragAnswer?.let { ans ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                        Text(ans, modifier = Modifier.weight(1f))
                        IconButton(onClick = { ragAnswer = null }) { Icon(Icons.Default.Close, null) }
                    }
                }
            }

            when (selectedTab) {
                0 -> {
                    Box(modifier = Modifier.weight(1f)) {
                        MemoListOrGrid(
                            memos = visibleMemos,
                            isGridMode = isGridMode,
                            pinnedIds = pinnedIds,
                            onSelect = { m ->
                                detailMemo = m
                                editingText = m.rawText
                                isEditing = false
                            }
                        )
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
                    MemoListOrGrid(
                        memos = filtered,
                        isGridMode = isGridMode,
                        pinnedIds = pinnedIds,
                        onSelect = { m ->
                            detailMemo = m
                            editingText = m.rawText
                            isEditing = false
                        }
                    )
                }
                2 -> {
                    val todos = visibleMemos.filter { it.isTodo }
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(todos, key = { it.id }) { todo ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    detailMemo = todo
                                    editingText = todo.rawText
                                    isEditing = false
                                },
                                colors = CardDefaults.cardColors(containerColor = categoryPastelColor("할 일"))
                            ) {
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
                        MemoListOrGrid(
                            memos = inbox,
                            isGridMode = isGridMode,
                            pinnedIds = pinnedIds,
                            onSelect = { m ->
                                detailMemo = m
                                editingText = m.rawText
                                isEditing = false
                            }
                        )
                    }
                }
            }
        }
    }

    detailMemo?.let { m ->
        val isPinned = pinnedIds.contains(m.id)
        AlertDialog(
            onDismissRequest = { detailMemo = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.title ?: "메모 상세", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = { togglePin(m.id) }) {
                        Icon(
                            Icons.Default.PushPin,
                            contentDescription = "고정",
                            tint = if (isPinned) MaterialTheme.colorScheme.primary else Color.Gray
                        )
                    }
                    IconButton(onClick = {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, m.rawText)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "메모 공유"))
                    }) {
                        Icon(Icons.Default.Share, contentDescription = "공유")
                    }
                }
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isEditing) {
                        OutlinedTextField(
                            value = editingText,
                            onValueChange = { editingText = it },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp)
                        )
                        Button(onClick = {
                            scope.launch {
                                val newTitle = editingText.lines().firstOrNull { it.isNotBlank() }?.take(42) ?: "메모"
                                runCatching {
                                    repo.updateText(m.id, editingText, newTitle)
                                    refreshAll()
                                    detailMemo = m.copy(rawText = editingText, title = newTitle)
                                    isEditing = false
                                }
                            }
                        }) { Text("수정 저장") }
                    } else {
                        Text(m.rawText, style = MaterialTheme.typography.bodyMedium)
                        if (!m.id.startsWith("local-")) {
                            TextButton(onClick = { isEditing = true }) { Text("✏️ 본문 수정") }
                        }
                    }
                    m.sourceUrl?.let { url ->
                        TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                            Text("🔗 링크 열기: $url", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
fun MemoListOrGrid(
    memos: List<MemoDto>,
    isGridMode: Boolean,
    pinnedIds: Set<String>,
    onSelect: (MemoDto) -> Unit
) {
    if (isGridMode) {
        LazyVerticalStaggeredGrid(
            columns = StaggeredGridCells.Fixed(2),
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalItemSpacing = 8.dp
        ) {
            items(memos, key = { it.id }) { memo ->
                KeepStyleCard(memo = memo, isPinned = pinnedIds.contains(memo.id), onClick = { onSelect(memo) })
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(memos, key = { it.id }) { memo ->
                KeepStyleCard(memo = memo, isPinned = pinnedIds.contains(memo.id), onClick = { onSelect(memo) })
            }
        }
    }
}

@Composable
fun KeepStyleCard(memo: MemoDto, isPinned: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = categoryPastelColor(memo.category))
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    memo.category,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF4A3F78),
                    modifier = Modifier.weight(1f)
                )
                if (isPinned) {
                    Icon(Icons.Default.PushPin, contentDescription = "고정됨", modifier = Modifier.size(14.dp), tint = Color(0xFF4A3F78))
                }
            }
            Text(
                memo.title ?: memo.rawText.take(30),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val bodyPreview = (memo.aiSummary ?: memo.rawText).replace("\n", " ")
            Text(bodyPreview, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (memo.tags.isNotEmpty() || memo.sourceUrl != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    memo.tags.take(2).forEach { tag ->
                        Text("#$tag", style = MaterialTheme.typography.labelSmall, color = Color(0xFF555555))
                    }
                    if (memo.sourceUrl != null) {
                        Text("🔗", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

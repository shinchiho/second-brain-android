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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.compose.AsyncImage
import com.secondbrain.app.billing.BillingManager
import com.secondbrain.app.classifier.RuleClassifier
import com.secondbrain.app.data.local.AppDatabase
import com.secondbrain.app.data.local.PendingShareEntity
import com.secondbrain.app.data.remote.IngestRequest
import com.secondbrain.app.data.remote.MemoDto
import com.secondbrain.app.data.remote.MemoRepository
import com.secondbrain.app.notify.LockScreenNotifier
import com.secondbrain.app.parser.KakaoTxtParser
import com.secondbrain.app.widget.SecondBrainWidgetProvider
import com.secondbrain.app.worker.ShareUploadWorker
import kotlinx.coroutines.launch
import java.io.File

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

private val COLOR_NOTE_PALETTE = listOf(
    "기본" to null,
    "노랑" to "#FFF59D",
    "주황" to "#FFE0B2",
    "분홍" to "#F8BBD0",
    "초록" to "#DCEDC8",
    "하늘" to "#B3E5FC",
    "보라" to "#E1BEE7"
)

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

private fun resolveMemoColor(memo: MemoDto): Color {
    val hex = memo.colorHex
    if (!hex.isNullOrBlank()) {
        runCatching { return Color(android.graphics.Color.parseColor(hex)) }
    }
    return categoryPastelColor(memo.category)
}

private fun formatShortDate(createdAt: String): String {
    if (createdAt.length < 16) return ""
    return createdAt.substring(5, 16).replace("T", " ")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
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
    var newTodoText by remember { mutableStateOf("") }
    var hideDoneTodos by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showSearchBar by remember { mutableStateOf(false) }
    var isGridMode by remember { mutableStateOf(prefs.getBoolean("grid_mode", true)) }
    var sortMode by remember { mutableStateOf("최신순") }
    var showSortMenu by remember { mutableStateOf(false) }
    var lockPinEnabled by remember { mutableStateOf(prefs.getBoolean("lock_pin", false)) }
    var pinnedIds by remember { mutableStateOf(prefs.getStringSet("pinned_ids", emptySet()) ?: emptySet()) }
    var ragAnswer by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var selectedCategory by remember { mutableStateOf("전체") }
    var detailMemo by remember { mutableStateOf<MemoDto?>(null) }
    var longPressMemo by remember { mutableStateOf<MemoDto?>(null) }
    var editingText by remember { mutableStateOf("") }
    var undoStack by remember { mutableStateOf<List<String>>(emptyList()) }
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

    fun isMemoPinned(m: MemoDto): Boolean = m.isPinnedMeta || pinnedIds.contains(m.id)

    fun togglePin(m: MemoDto) {
        val currentlyPinned = isMemoPinned(m)
        val nextSet = if (currentlyPinned) pinnedIds - m.id else pinnedIds + m.id
        pinnedIds = nextSet
        prefs.edit().putStringSet("pinned_ids", nextSet).apply()
        if (!m.id.startsWith("local-")) {
            val nextTags = if (currentlyPinned) m.tags.filterNot { it == "pin:1" } else (m.tags + "pin:1").distinct()
            scope.launch {
                runCatching {
                    repo.updateTags(m.id, nextTags)
                    refreshAll()
                }
            }
        }
    }

    fun setMemoColor(m: MemoDto, hex: String?) {
        if (m.id.startsWith("local-")) {
            statusMessage = "서버 동기화 후 색상을 바꿀 수 있습니다."
            return
        }
        val cleaned = m.tags.filterNot { it.startsWith("color:") }
        val nextTags = if (hex == null) cleaned else cleaned + "color:$hex"
        scope.launch {
            runCatching {
                repo.updateTags(m.id, nextTags)
                refreshAll()
                statusMessage = "카드 색상 변경됨"
            }
        }
    }

    fun sendToHomeWidget(m: MemoDto) {
        val title = m.title ?: m.category
        val body = m.rawText.take(300)
        prefs.edit()
            .putString("widget_memo_id", m.id)
            .putString("widget_memo_title", title)
            .putString("widget_memo_text", body)
            .apply()
        SecondBrainWidgetProvider.refreshAllWidgets(context)
        statusMessage = "홈 위젯에 포스트잇으로 띄웠습니다!"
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

    val memos: List<MemoDto> = remember(localPending, remoteMemos, pinnedIds, sortMode) {
        val pendingAsDto = localPending.reversed().map { p ->
            val cls = RuleClassifier.classify(p.rawText, p.sourceUrl, p.sharedTitle)
            val tags = cls.tags.toMutableList().apply {
                add("대기중")
                if (!p.imageUri.isNullOrBlank()) add("img:${p.imageUri}")
            }
            MemoDto(
                id = "local-${p.id}",
                rawText = p.rawText,
                sourceUrl = p.sourceUrl,
                title = cls.title,
                aiSummary = cls.summary,
                category = cls.category,
                tags = tags,
                isTodo = cls.isTodo
            )
        }
        val combined = pendingAsDto + remoteMemos
        val sorted = when (sortMode) {
            "색상순" -> combined.sortedWith(compareByDescending<MemoDto> { it.isPinnedMeta || pinnedIds.contains(it.id) }.thenBy { it.colorHex ?: it.category })
            "제목순" -> combined.sortedWith(compareByDescending<MemoDto> { it.isPinnedMeta || pinnedIds.contains(it.id) }.thenBy { it.title ?: it.rawText })
            else -> combined.sortedByDescending { it.isPinnedMeta || pinnedIds.contains(it.id) }
        }
        sorted
    }

    val visibleMemos = remember(memos, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) memos
        else memos.filter { m ->
            "${m.title} ${m.rawText} ${m.category} ${m.displayTags.joinToString(" ")} ${m.sourceUrl}".lowercase().contains(q)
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
                title = { Text("세컨드브레인 v6 (${memos.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    IconButton(onClick = {
                        isGridMode = !isGridMode
                        prefs.edit().putBoolean("grid_mode", isGridMode).apply()
                    }) {
                        Icon(
                            if (isGridMode) Icons.Default.ViewAgenda else Icons.Default.GridView,
                            contentDescription = "보기 전환"
                        )
                    }
                    Box {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(Icons.Default.Sort, contentDescription = "정렬")
                        }
                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                            listOf("최신순", "색상순", "제목순").forEach { mode ->
                                DropdownMenuItem(
                                    text = { Text(if (sortMode == mode) "✓ $mode" else mode) },
                                    onClick = {
                                        sortMode = mode
                                        showSortMenu = false
                                    }
                                )
                            }
                        }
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
                            isPinnedFn = ::isMemoPinned,
                            onSelect = { m ->
                                detailMemo = m
                                editingText = m.rawText
                                undoStack = emptyList()
                                isEditing = false
                            },
                            onLongPress = { m -> longPressMemo = m }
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
                                        SecondBrainWidgetProvider.refreshAllWidgets(context)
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
                        isPinnedFn = ::isMemoPinned,
                        onSelect = { m ->
                            detailMemo = m
                            editingText = m.rawText
                            undoStack = emptyList()
                            isEditing = false
                        },
                        onLongPress = { m -> longPressMemo = m }
                    )
                }
                2 -> {
                    val allTodos = visibleMemos.filter { it.isTodo }
                    val todos = if (hideDoneTodos) allTodos.filter { !it.isDone } else allTodos
                    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = newTodoText,
                                onValueChange = { newTodoText = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                placeholder = { Text("새 할 일 바로 추가...") }
                            )
                            Button(onClick = {
                                val t = newTodoText.trim()
                                if (t.isBlank()) return@Button
                                newTodoText = ""
                                scope.launch {
                                    runCatching {
                                        repo.ingestMemo(IngestRequest(rawText = t, forceCategory = "할 일"))
                                        refreshAll()
                                        statusMessage = "할 일 추가됨!"
                                    }.onFailure {
                                        statusMessage = "할 일 저장 실패"
                                    }
                                }
                            }) {
                                Icon(Icons.Default.Add, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("추가")
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text("체크리스트 (${allTodos.count { !it.isDone }}개 남음)", style = MaterialTheme.typography.labelLarge)
                            FilterChip(
                                selected = hideDoneTodos,
                                onClick = { hideDoneTodos = !hideDoneTodos },
                                label = { Text(if (hideDoneTodos) "완료 항목 숨김" else "완료 포함") }
                            )
                        }
                        if (todos.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("할 일이 없습니다. 위에서 바로 추가해 보세요!", color = Color.Gray)
                            }
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(todos, key = { it.id }) { todo ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth().combinedClickable(
                                            onClick = {
                                                detailMemo = todo
                                                editingText = todo.rawText
                                                undoStack = emptyList()
                                                isEditing = false
                                            },
                                            onLongClick = { longPressMemo = todo }
                                        ),
                                        colors = CardDefaults.cardColors(containerColor = resolveMemoColor(todo))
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
                                                Text(
                                                    todo.title ?: todo.rawText,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    textDecoration = if (todo.isDone) TextDecoration.LineThrough else TextDecoration.None,
                                                    color = if (todo.isDone) Color.Gray else Color.Unspecified
                                                )
                                                todo.dueDate?.let { Text("마감: $it", style = MaterialTheme.typography.bodySmall) }
                                            }
                                        }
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
                            isPinnedFn = ::isMemoPinned,
                            onSelect = { m ->
                                detailMemo = m
                                editingText = m.rawText
                                undoStack = emptyList()
                                isEditing = false
                            },
                            onLongPress = { m -> longPressMemo = m }
                        )
                    }
                }
            }
        }
    }

    // 꾹 누르기(Long Press) 빠른 액션 메뉴
    longPressMemo?.let { m ->
        AlertDialog(
            onDismissRequest = { longPressMemo = null },
            title = { Text(m.title ?: "메모 작업", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            sendToHomeWidget(m)
                            longPressMemo = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Widgets, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("홈 위젯에 이 메모 띄우기")
                    }
                    OutlinedButton(
                        onClick = {
                            togglePin(m)
                            longPressMemo = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.PushPin, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isMemoPinned(m)) "상단 고정 해제" else "상단에 고정(핀)")
                    }
                    if (!m.id.startsWith("local-")) {
                        Text("카드 색상 (컬러노트 스타일)", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            COLOR_NOTE_PALETTE.forEach { (label, hex) ->
                                val swatch = if (hex == null) categoryPastelColor(m.category) else Color(android.graphics.Color.parseColor(hex))
                                val selected = m.colorHex == hex
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(swatch)
                                        .border(if (selected) 2.dp else 1.dp, if (selected) Color.Black else Color.Gray, CircleShape)
                                        .clickable {
                                            setMemoColor(m, hex)
                                            longPressMemo = null
                                        }
                                )
                            }
                        }
                        TextButton(
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        repo.deleteMemo(m.id)
                                        longPressMemo = null
                                        refreshAll()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("삭제하기", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { longPressMemo = null }) { Text("닫기") }
            }
        )
    }

    // 메모 상세 & 편집(실행 취소 지원 + 긴 글 ANR 방지 + 사진 썸네일)
    detailMemo?.let { m ->
        val isPinned = isMemoPinned(m)
        AlertDialog(
            onDismissRequest = { detailMemo = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.title ?: "메모 상세", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = { sendToHomeWidget(m) }) {
                        Icon(Icons.Default.Widgets, contentDescription = "위젯으로 보내기")
                    }
                    IconButton(onClick = { togglePin(m) }) {
                        Icon(
                            Icons.Default.PushPin,
                            contentDescription = "고정",
                            tint = if (isPinned) MaterialTheme.colorScheme.primary else Color.Gray
                        )
                    }
                    IconButton(onClick = {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, m.rawText.take(4000))
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "메모 공유"))
                    }) {
                        Icon(Icons.Default.Share, contentDescription = "공유")
                    }
                }
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    m.imageUrl?.let { img ->
                        val model: Any = if (img.startsWith("/")) File(img) else img
                        AsyncImage(
                            model = model,
                            contentDescription = "첨부 사진",
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )
                    }
                    if (isEditing) {
                        OutlinedTextField(
                            value = editingText,
                            onValueChange = { next ->
                                if (next != editingText) {
                                    undoStack = (undoStack + editingText).takeLast(15)
                                    editingText = next
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    if (undoStack.isNotEmpty()) {
                                        editingText = undoStack.last()
                                        undoStack = undoStack.dropLast(1)
                                    }
                                },
                                enabled = undoStack.isNotEmpty()
                            ) {
                                Icon(Icons.Default.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("실행 취소")
                            }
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
                            }) { Text("저장") }
                        }
                    } else {
                        val safeText = if (m.rawText.length > 3500) {
                            m.rawText.take(3500) + "\n\n… (긴 글이라 앞 3,500자만 표시합니다)"
                        } else {
                            m.rawText
                        }
                        Text(safeText, style = MaterialTheme.typography.bodyMedium)
                        val dt = formatShortDate(m.createdAt)
                        if (dt.isNotBlank()) {
                            Text("작성: $dt", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        }
                        if (!m.id.startsWith("local-")) {
                            TextButton(onClick = {
                                editingText = m.rawText.take(6000)
                                undoStack = emptyList()
                                isEditing = true
                            }) { Text("✏️ 본문 수정") }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MemoListOrGrid(
    memos: List<MemoDto>,
    isGridMode: Boolean,
    isPinnedFn: (MemoDto) -> Boolean,
    onSelect: (MemoDto) -> Unit,
    onLongPress: (MemoDto) -> Unit
) {
    if (isGridMode) {
        LazyVerticalStaggeredGrid(
            columns = StaggeredGridCells.Fixed(2),
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalItemSpacing = 8.dp
        ) {
            items(memos, key = { it.id }) { memo ->
                KeepStyleCard(
                    memo = memo,
                    isPinned = isPinnedFn(memo),
                    onClick = { onSelect(memo) },
                    onLongClick = { onLongPress(memo) }
                )
            }
        }
    } else {
        // 메모장(atomczak) 오마주: 1열 줄노트 리스트 + 마지막 편집 일시
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(memos, key = { it.id }) { memo ->
                NotepadRowItem(
                    memo = memo,
                    isPinned = isPinnedFn(memo),
                    onClick = { onSelect(memo) },
                    onLongClick = { onLongPress(memo) }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KeepStyleCard(
    memo: MemoDto,
    isPinned: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = CardDefaults.cardColors(containerColor = resolveMemoColor(memo))
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            memo.imageUrl?.let { img ->
                val model: Any = if (img.startsWith("/")) File(img) else img
                AsyncImage(
                    model = model,
                    contentDescription = "메모 사진",
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp)
                        .clip(RoundedCornerShape(6.dp)),
                    contentScale = ContentScale.Crop
                )
            }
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
            val bodyPreview = (memo.aiSummary ?: memo.rawText.take(120)).replace("\n", " ")
            Text(bodyPreview, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (memo.displayTags.isNotEmpty() || memo.sourceUrl != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    memo.displayTags.take(2).forEach { tag ->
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NotepadRowItem(
    memo: MemoDto,
    isPinned: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        color = resolveMemoColor(memo),
        tonalElevation = 1.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            memo.imageUrl?.let { img ->
                val model: Any = if (img.startsWith("/")) File(img) else img
                AsyncImage(
                    model = model,
                    contentDescription = "썸네일",
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)),
                    contentScale = ContentScale.Crop
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isPinned) {
                        Icon(Icons.Default.PushPin, contentDescription = null, modifier = Modifier.size(13.dp), tint = Color(0xFF4A3F78))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        memo.title ?: memo.rawText.take(36),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    memo.rawText.take(80).replace("\n", " "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF444444),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(memo.category, style = MaterialTheme.typography.labelSmall, color = Color(0xFF4A3F78))
                val dt = formatShortDate(memo.createdAt)
                if (dt.isNotBlank()) {
                    Text(dt, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                }
            }
        }
    }
}

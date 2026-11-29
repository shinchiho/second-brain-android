package com.secondbrain.app.ui

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.secondbrain.app.billing.BillingManager
import com.secondbrain.app.data.remote.IngestRequest
import com.secondbrain.app.data.remote.MemoDto
import com.secondbrain.app.data.remote.MemoRepository
import com.secondbrain.app.parser.KakaoTxtParser
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var billingManager: BillingManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        billingManager = BillingManager(this) { /* sync purchase to Supabase */ }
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

private val FIXED_CATEGORIES = listOf("전체", "장소", "읽을거리", "쇼핑", "할 일", "아이디어", "문서/정보", "일상", "미분류")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecondBrainRootScreen(onUpgradeClick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val repo = remember { MemoRepository() }
    val context = LocalContext.current

    var selectedTab by remember { mutableIntStateOf(0) }
    var memos by remember { mutableStateOf<List<MemoDto>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var ragAnswer by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var selectedCategory by remember { mutableStateOf("전체") }

    val txtPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                val parsed = KakaoTxtParser.parseAndMerge(raw)
                statusMessage = "카톡 대화 ${parsed.size}개 묶음 파싱 완료! (서버 배치 전송 준비됨)"
            }
        }
    }

    LaunchedEffect(Unit) {
        runCatching { memos = repo.fetchMemos() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("세컨드브레인") },
                actions = {
                    TextButton(onClick = onUpgradeClick) { Text("Pro 업그레이드") }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Default.Chat, null) }, label = { Text("피드") })
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Icon(Icons.Default.Folder, null) }, label = { Text("폴더") })
                NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Icon(Icons.Default.CheckCircle, null) }, label = { Text("할 일") })
                NavigationBarItem(selected = selectedTab == 3, onClick = { selectedTab = 3 }, icon = { Icon(Icons.Default.Inbox, null) }, label = { Text("미분류") })
            }
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            statusMessage?.let {
                AssistChip(onClick = { statusMessage = null }, label = { Text(it) }, modifier = Modifier.padding(horizontal = 12.dp))
            }

            when (selectedTab) {
                0 -> {
                    LazyColumn(modifier = Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ragAnswer?.let { ans ->
                            item {
                                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                                    Text(ans, modifier = Modifier.padding(12.dp))
                                }
                            }
                        }
                        items(memos) { memo -> MemoCard(memo) }
                    }
                    Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("메모 던지기 또는 자연어 질문...") }
                        )
                        IconButton(onClick = {
                            val text = inputText.trim()
                            if (text.isBlank()) return@IconButton
                            inputText = ""
                            scope.launch {
                                val isQuestion = text.endsWith("?") || text.contains("어디") || text.contains("뭐였") || text.contains("찾아")
                                if (isQuestion) {
                                    runCatching { ragAnswer = repo.searchRag(text).answer }
                                } else {
                                    runCatching {
                                        repo.ingestMemo(IngestRequest(rawText = text))
                                        memos = repo.fetchMemos()
                                    }
                                }
                            }
                        }) { Icon(Icons.Default.Send, contentDescription = "전송") }
                    }
                }
                1 -> {
                    LazyRow(modifier = Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(FIXED_CATEGORIES) { cat ->
                            FilterChip(selected = selectedCategory == cat, onClick = { selectedCategory = cat }, label = { Text(cat) })
                        }
                    }
                    val filtered = if (selectedCategory == "전체") memos else memos.filter { it.category == selectedCategory }
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(filtered) { memo -> MemoCard(memo) }
                    }
                }
                2 -> {
                    val todos = memos.filter { it.isTodo }
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(todos) { todo ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = todo.isDone, onCheckedChange = { checked ->
                                    scope.launch {
                                        runCatching {
                                            repo.toggleTodo(todo.id, checked)
                                            memos = repo.fetchMemos()
                                        }
                                    }
                                })
                                Column {
                                    Text(todo.title ?: todo.rawText)
                                    todo.dueDate?.let { Text("마감: $it", style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                        }
                    }
                }
                3 -> {
                    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                        Button(onClick = { txtPicker.launch(arrayOf("text/plain")) }, modifier = Modifier.fillMaxWidth()) {
                            Text("카카오톡 대화(.txt) 일괄 가져오기")
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        val inbox = memos.filter { it.category == "미분류" }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(inbox) { memo -> MemoCard(memo) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MemoCard(memo: MemoDto) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = {}, label = { Text(memo.category) })
                memo.tags.forEach { tag -> Text("#$tag", style = MaterialTheme.typography.labelMedium) }
            }
            Text(memo.title ?: memo.rawText.take(30), style = MaterialTheme.typography.titleSmall)
            memo.aiSummary?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            memo.sourceUrl?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

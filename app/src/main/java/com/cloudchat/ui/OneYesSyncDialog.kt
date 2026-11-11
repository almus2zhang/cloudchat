package com.cloudchat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cloudchat.oneyes.*
import com.cloudchat.repository.SettingsRepository
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OneYesSyncDialog(
    onDismissRequest: () -> Unit,
    settingsRepository: SettingsRepository,
    oneYesStore: OneYesStore,
    onSyncSuccess: () -> Unit = {}
) {
    val coroutineScope = rememberCoroutineScope()
    val oneYesConfig by oneYesStore.config.collectAsState(initial = OneYesConfig())

    var serverUrl by remember(oneYesConfig) { mutableStateOf(oneYesConfig.serverUrl) }
    var email by remember(oneYesConfig) { mutableStateOf(oneYesConfig.email) }
    var password by remember(oneYesConfig) { mutableStateOf(oneYesConfig.password) }
    var rememberPassword by remember(oneYesConfig) { mutableStateOf(oneYesConfig.rememberPassword) }
    var passwordVisible by remember { mutableStateOf(false) }

    var isLoading by remember { mutableStateOf(false) }
    var loadingText by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    // 对比状态
    var diffResult by remember { mutableStateOf<ConfigDiffResult?>(null) }
    var selectedAccountKeys by remember { mutableStateOf(setOf<String>()) }
    var syncAiChecked by remember { mutableStateOf(false) }
    var syncCategoriesChecked by remember { mutableStateOf(false) }
    var expandedKeys by remember { mutableStateOf(setOf<String>()) }

    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }

    fun validate(): OneYesClient {
        val sUrl = serverUrl.trim()
        val em = email.trim()
        val pwd = password.trim()
        if (sUrl.isBlank()) throw IllegalArgumentException("请输入 OneYes 配置中心服务地址")
        if (em.isBlank()) throw IllegalArgumentException("请输入 OneYes 账号邮箱")
        if (pwd.isBlank()) throw IllegalArgumentException("请输入 OneYes 密码")
        return OneYesClient(sUrl, em, pwd)
    }

    // 执行对比
    val triggerCompare = {
        coroutineScope.launch {
            try {
                isLoading = true
                loadingText = "正在拉取云端配置并执行 Diff 对比..."
                statusMessage = null
                isError = false

                val client = validate()
                oneYesStore.saveCredentials(serverUrl, email, password, rememberPassword)

                val (diff, _) = client.compare(settingsRepository)

                val defaultSelected = mutableSetOf<String>()
                val defaultExpanded = mutableSetOf<String>()
                diff.accounts.forEach { a ->
                    if (a.status == ConfigDiffStatus.REMOTE_NEW || a.status == ConfigDiffStatus.MODIFIED) {
                        defaultSelected.add(a.key)
                    }
                    if (a.status == ConfigDiffStatus.MODIFIED) {
                        defaultExpanded.add(a.key)
                    }
                }
                selectedAccountKeys = defaultSelected
                expandedKeys = defaultExpanded

                syncAiChecked = diff.aiConfig != null &&
                    (diff.aiConfig.status == ConfigDiffStatus.REMOTE_NEW || diff.aiConfig.status == ConfigDiffStatus.MODIFIED)

                syncCategoriesChecked = diff.categories.any { it.status == ConfigDiffStatus.REMOTE_NEW }

                diffResult = diff
                statusMessage = "对比完成！云端版本 v${diff.version}，发现 ${diff.remoteNewCount} 个新增，${diff.modifiedCount} 个变更"
                isError = false
            } catch (e: Exception) {
                isError = true
                statusMessage = e.message ?: "对比失败"
                diffResult = null
            } finally {
                isLoading = false
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!isLoading) onDismissRequest() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .padding(vertical = 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // ================= 对比视图 =================
                if (diffResult != null) {
                    val diff = diffResult!!
                    val selectedCount = selectedAccountKeys.size + (if (syncAiChecked) 1 else 0)

                    // 顶部标题导航栏
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { diffResult = null },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "配置差异对比与按需合并",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Text(
                                            text = "云端 v${diff.version}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "勾选需要取回本地的条目，未勾选的项目保持本地原状",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(
                            onClick = { triggerCompare() },
                            enabled = !isLoading,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "重新对比")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // 统计与快捷勾选栏
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("新增: ${diff.remoteNewCount}", fontSize = 12.sp, color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold)
                                    Text("变更: ${diff.modifiedCount}", fontSize = 12.sp, color = Color(0xFFE65100), fontWeight = FontWeight.Bold)
                                    Text("一致: ${diff.identicalCount}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("本地独有: ${diff.localOnlyCount}", fontSize = 12.sp, color = Color(0xFF1565C0))
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                TextButton(
                                    onClick = {
                                        val next = mutableSetOf<String>()
                                        diff.accounts.forEach { a ->
                                            if (a.status == ConfigDiffStatus.REMOTE_NEW || a.status == ConfigDiffStatus.MODIFIED) next.add(a.key)
                                        }
                                        selectedAccountKeys = next
                                        if (diff.aiConfig != null && (diff.aiConfig.status == ConfigDiffStatus.REMOTE_NEW || diff.aiConfig.status == ConfigDiffStatus.MODIFIED)) {
                                            syncAiChecked = true
                                        }
                                    },
                                    modifier = Modifier.height(28.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("全选变更", fontSize = 11.sp)
                                }
                                TextButton(
                                    onClick = {
                                        val next = mutableSetOf<String>()
                                        diff.accounts.forEach { a ->
                                            if (a.remoteAccount != null) next.add(a.key)
                                        }
                                        selectedAccountKeys = next
                                        if (diff.aiConfig?.remoteConfig != null) syncAiChecked = true
                                        if (diff.categories.isNotEmpty()) syncCategoriesChecked = true
                                    },
                                    modifier = Modifier.height(28.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("全选云端", fontSize = 11.sp)
                                }
                                TextButton(
                                    onClick = {
                                        selectedAccountKeys = emptySet()
                                        syncAiChecked = false
                                        syncCategoriesChecked = false
                                    },
                                    modifier = Modifier.height(28.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("清空", fontSize = 11.sp)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "存储账户条目 (${diff.accounts.size}) · 已选 ${selectedAccountKeys.size} 项",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    // 账户卡片列表
                    diff.accounts.forEach { item ->
                        val isSelected = selectedAccountKeys.contains(item.key)
                        val isExpanded = expandedKeys.contains(item.key)
                        val canSelect = item.remoteAccount != null

                        Card(
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                                 else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else Color.Transparent,
                                    shape = RoundedCornerShape(10.dp)
                                )
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Checkbox(
                                            checked = isSelected,
                                            enabled = canSelect,
                                            onCheckedChange = {
                                                selectedAccountKeys = if (isSelected) {
                                                    selectedAccountKeys - item.key
                                                } else {
                                                    selectedAccountKeys + item.key
                                                }
                                            },
                                            modifier = Modifier.size(24.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = item.title,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                DiffBadge(item.status)
                                            }
                                            val urlDesc = item.remoteAccount?.webDavUrl?.ifBlank { item.remoteAccount.endpoint }
                                                ?: item.localAccount?.webDavUrl?.ifBlank { item.localAccount.endpoint } ?: ""
                                            if (urlDesc.isNotBlank()) {
                                                Text(
                                                    text = urlDesc,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }

                                    if (item.status == ConfigDiffStatus.MODIFIED && item.changes.isNotEmpty()) {
                                        TextButton(
                                            onClick = {
                                                expandedKeys = if (isExpanded) expandedKeys - item.key else expandedKeys + item.key
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text("${item.changes.size} 项变更", fontSize = 11.sp, color = Color(0xFFE65100))
                                            Icon(
                                                imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = Color(0xFFE65100)
                                            )
                                        }
                                    }
                                }

                                // 展开的修改明细列表
                                if (isExpanded && item.changes.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            item.changes.forEach { ch ->
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 2.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(ch.label, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(76.dp))
                                                    Text(
                                                        if (ch.isSecret) "******" else ch.localVal.ifEmpty { "<空>" },
                                                        fontSize = 11.sp,
                                                        color = Color(0xFFC62828),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        fontFamily = FontFamily.Monospace,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Text(" → ", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    Text(
                                                        if (ch.isSecret) "******" else ch.remoteVal.ifEmpty { "<空>" },
                                                        fontSize = 11.sp,
                                                        color = Color(0xFF2E7D32),
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        fontFamily = FontFamily.Monospace,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // AI 配置对比项
                    if (diff.aiConfig != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        val isExpanded = expandedKeys.contains("ai_config")
                        Card(
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (syncAiChecked) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f)
                                                 else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    width = 1.dp,
                                    color = if (syncAiChecked) MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f) else Color.Transparent,
                                    shape = RoundedCornerShape(10.dp)
                                )
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Checkbox(
                                            checked = syncAiChecked,
                                            enabled = diff.aiConfig.remoteConfig != null,
                                            onCheckedChange = { syncAiChecked = it },
                                            modifier = Modifier.size(24.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("AI 大模型配置", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                                Spacer(modifier = Modifier.width(6.dp))
                                                DiffBadge(diff.aiConfig.status)
                                            }
                                            Text(
                                                "协议: ${diff.aiConfig.remoteConfig?.provider ?: diff.aiConfig.localConfig?.provider ?: "未配置"}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    if (diff.aiConfig.status == ConfigDiffStatus.MODIFIED && diff.aiConfig.changes.isNotEmpty()) {
                                        TextButton(
                                            onClick = {
                                                expandedKeys = if (isExpanded) expandedKeys - "ai_config" else expandedKeys + "ai_config"
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text("${diff.aiConfig.changes.size} 项变更", fontSize = 11.sp, color = Color(0xFFE65100))
                                            Icon(
                                                imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = Color(0xFFE65100)
                                            )
                                        }
                                    }
                                }

                                if (isExpanded && diff.aiConfig.changes.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            diff.aiConfig.changes.forEach { ch ->
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(ch.label, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(76.dp))
                                                    Text(if (ch.isSecret) "******" else ch.localVal.ifEmpty { "<空>" }, fontSize = 11.sp, color = Color(0xFFC62828), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                                    Text(" → ", fontSize = 10.sp)
                                                    Text(if (ch.isSecret) "******" else ch.remoteVal.ifEmpty { "<空>" }, fontSize = 11.sp, color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // 底部操作栏
                    Button(
                        onClick = {
                            coroutineScope.launch {
                                try {
                                    isLoading = true
                                    loadingText = "正在按需应用所选配置..."
                                    statusMessage = null
                                    isError = false

                                    val client = validate()
                                    val res = client.applySelected(
                                        settingsRepository = settingsRepository,
                                        oneYesStore = oneYesStore,
                                        diffResult = diff,
                                        selectedAccountKeys = selectedAccountKeys,
                                        syncAi = syncAiChecked,
                                        syncCategories = syncCategoriesChecked
                                    )

                                    statusMessage = res.message
                                    isError = false
                                    diffResult = null
                                    onSyncSuccess()
                                } catch (e: Exception) {
                                    isError = true
                                    statusMessage = e.message ?: "应用所选配置失败"
                                } finally {
                                    isLoading = false
                                }
                            }
                        },
                        enabled = !isLoading && selectedCount > 0,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.DoneAll, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("应用所选至本地 (已选 $selectedCount 项)", fontWeight = FontWeight.Bold)
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    OutlinedButton(
                        onClick = { diffResult = null },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("返回常规视图")
                    }

                } else {
                    // ================= 常规主视图 =================
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.CloudSync,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "OneYes 云端配置同步",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        IconButton(
                            onClick = onDismissRequest,
                            enabled = !isLoading,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "零知识端到端加密（E2EE），配置在本地经 PBKDF2 与 AES-256-GCM 加密后再上传，服务端无法窥见密钥明文与数据内容。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 16.sp
                    )

                    // Sync info badge
                    if (oneYesConfig.lastSyncTime > 0L) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.History,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "上次同步: ${dateFormat.format(Date(oneYesConfig.lastSyncTime))} (云端 v${oneYesConfig.lastSyncVersion})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Server URL
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("服务地址 (URL)") },
                        placeholder = { Text("http://192.168.10.66:8890") },
                        singleLine = true,
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth(),
                        leadingIcon = { Icon(Icons.Default.Dns, contentDescription = null) }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // Email
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("账号邮箱") },
                        placeholder = { Text("user@example.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth(),
                        leadingIcon = { Icon(Icons.Default.Email, contentDescription = null) }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // Password
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("密码 / 密钥") },
                        placeholder = { Text("输入加密密码") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth(),
                        leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = null
                                )
                            }
                        }
                    )

                    // Remember password checkbox
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    ) {
                        Checkbox(
                            checked = rememberPassword,
                            onCheckedChange = { rememberPassword = it },
                            enabled = !isLoading
                        )
                        Text(
                            text = "记住密码以便快速同步",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Status message
                    if (!statusMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isError) MaterialTheme.colorScheme.errorContainer else Color(0xFFE8F5E9),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = if (isError) MaterialTheme.colorScheme.error else Color(0xFF2E7D32),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = statusMessage!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isError) MaterialTheme.colorScheme.onErrorContainer else Color(0xFF1B5E20)
                                )
                            }
                        }
                    }

                    // Loading spinner
                    if (isLoading) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = loadingText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // 重点功能 1: 对比云端配置 (按需取条目)
                    Button(
                        onClick = { triggerCompare() },
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Icon(Icons.Default.Difference, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("对比云端配置 (按需取条目)", fontWeight = FontWeight.Bold)
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // 重点功能 2: 一键全量同步合并
                    OutlinedButton(
                        onClick = {
                            coroutineScope.launch {
                                try {
                                    isLoading = true
                                    loadingText = "正在进行端到端双向智能同步..."
                                    statusMessage = null
                                    isError = false

                                    val client = validate()
                                    oneYesStore.saveCredentials(serverUrl, email, password, rememberPassword)
                                    val result = client.sync(settingsRepository, oneYesStore, "remote_first")

                                    statusMessage = result.message
                                    isError = false
                                    onSyncSuccess()
                                } catch (e: Exception) {
                                    isError = true
                                    statusMessage = e.message ?: "同步失败"
                                } finally {
                                    isLoading = false
                                }
                            }
                        },
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("一键全量同步合并", fontSize = 13.sp)
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Secondary Actions Row: 仅覆盖拉取 & 上传覆盖
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                coroutineScope.launch {
                                    try {
                                        isLoading = true
                                        loadingText = "正在从云端拉取配置..."
                                        statusMessage = null
                                        isError = false

                                        val client = validate()
                                        oneYesStore.saveCredentials(serverUrl, email, password, rememberPassword)
                                        val result = client.pullAndOverwrite(settingsRepository, oneYesStore)

                                        statusMessage = result.message
                                        isError = false
                                        onSyncSuccess()
                                    } catch (e: Exception) {
                                        isError = true
                                        statusMessage = e.message ?: "拉取失败"
                                    } finally {
                                        isLoading = false
                                    }
                                }
                            },
                            enabled = !isLoading,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("全量覆盖拉取", fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                coroutineScope.launch {
                                    try {
                                        isLoading = true
                                        loadingText = "正在上传本地配置到云端..."
                                        statusMessage = null
                                        isError = false

                                        val client = validate()
                                        oneYesStore.saveCredentials(serverUrl, email, password, rememberPassword)
                                        val result = client.pushLocal(settingsRepository, oneYesStore)

                                        statusMessage = result.message
                                        isError = false
                                    } catch (e: Exception) {
                                        isError = true
                                        statusMessage = e.message ?: "上传失败"
                                    } finally {
                                        isLoading = false
                                    }
                                }
                            },
                            enabled = !isLoading,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("上传本地覆盖", fontSize = 12.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    // Register button
                    TextButton(
                        onClick = {
                            coroutineScope.launch {
                                try {
                                    isLoading = true
                                    loadingText = "正在注册 OneYes 账号..."
                                    statusMessage = null
                                    isError = false

                                    val client = validate()
                                    val ok = client.register()
                                    if (ok) {
                                        oneYesStore.saveCredentials(serverUrl, email, password, rememberPassword)
                                        statusMessage = "注册成功！已为您自动登录 OneYes"
                                        isError = false
                                    }
                                } catch (e: Exception) {
                                    isError = true
                                    statusMessage = e.message ?: "注册失败"
                                } finally {
                                    isLoading = false
                                }
                            }
                        },
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("无账号？使用此邮箱与密码注册", fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffBadge(status: ConfigDiffStatus) {
    val (text, bgColor, textColor) = when (status) {
        ConfigDiffStatus.REMOTE_NEW -> Triple("云端新增", Color(0xFFE8F5E9), Color(0xFF2E7D32))
        ConfigDiffStatus.MODIFIED -> Triple("存在变更", Color(0xFFFFF3E0), Color(0xFFE65100))
        ConfigDiffStatus.IDENTICAL -> Triple("两端一致", Color(0xFFF5F5F5), Color(0xFF757575))
        ConfigDiffStatus.LOCAL_ONLY -> Triple("本地独有", Color(0xFFE3F2FD), Color(0xFF1565C0))
    }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = bgColor
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = textColor,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

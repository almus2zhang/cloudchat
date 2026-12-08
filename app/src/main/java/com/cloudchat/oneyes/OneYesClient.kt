package com.cloudchat.oneyes

import android.util.Base64
import com.cloudchat.model.AiConfig
import com.cloudchat.model.ChatCategory
import com.cloudchat.model.ServerConfig
import com.cloudchat.model.StorageType
import com.cloudchat.repository.SettingsRepository
import com.cloudchat.utils.NetworkUtils
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class CloudChatBackupContent(
    val app: String = "cloudchat",
    val version: Int = 1,
    val updatedAt: Long = System.currentTimeMillis(),
    val accounts: List<ServerConfig> = emptyList(),
    val categories: List<ChatCategory> = emptyList(),
    val aiConfig: AiConfig? = null
)

data class OneYesSyncResult(
    val accountsCount: Int,
    val version: Int,
    val pushedToCloud: Boolean,
    val message: String
)

enum class ConfigDiffStatus {
    REMOTE_NEW,   // 云端新增 (本地无)
    MODIFIED,     // 存在变更
    IDENTICAL,    // 两端一致
    LOCAL_ONLY    // 本地独有 (云端无)
}

data class FieldDiff(
    val field: String,
    val label: String,
    val localVal: String,
    val remoteVal: String,
    val isSecret: Boolean = false
)

data class AccountDiffItem(
    val key: String,
    val title: String,
    val status: ConfigDiffStatus,
    val remoteAccount: ServerConfig?,
    val localAccount: ServerConfig?,
    val matchedLocalId: String? = null,
    val changes: List<FieldDiff> = emptyList()
)

data class AiConfigDiff(
    val status: ConfigDiffStatus,
    val remoteConfig: AiConfig?,
    val localConfig: AiConfig?,
    val changes: List<FieldDiff> = emptyList()
)

data class CategoryDiffItem(
    val key: String,
    val status: ConfigDiffStatus,
    val category: ChatCategory
)

data class ConfigDiffResult(
    val version: Int,
    val accounts: List<AccountDiffItem>,
    val aiConfig: AiConfigDiff?,
    val categories: List<CategoryDiffItem>,
    val remoteNewCount: Int,
    val modifiedCount: Int,
    val identicalCount: Int,
    val localOnlyCount: Int
)

class OneYesClient(
    serverUrl: String,
    email: String,
    password: String,
    val appName: String = "cloudchat"
) {
    val serverUrl: String = serverUrl.trim().trimEnd('/')
    val email: String = email.trim().lowercase()
    private val password: String = password

    private val authKeyB64: String
    private val dataKeyBytes: ByteArray
    private val gson: Gson = GsonBuilder().create()

    private val okHttpClient: OkHttpClient by lazy {
        NetworkUtils.getUnsafeOkHttpClient().build()
    }

    init {
        val (authKey, dataKey) = deriveKeys(this.email, this.password)
        this.authKeyB64 = authKey
        this.dataKeyBytes = dataKey
    }

    /**
     * 用户昵称 (username) 与头像 (avatarUrl) 均为每个客户端的本地个性化设置，不参与 OneYes 配置同步与对比：
     * - 推送云端时清除昵称与头像，避免把所有设备的昵称和头像统一成推送方的值。
     * - 拉取/合并云端配置时保留本地昵称与本地头像。
     * - 云端新增项落到本地时使用当前设备默认昵称 ("Android") 且不带云端头像。
     */
    private fun stripLocalPersonalFields(acc: ServerConfig): ServerConfig =
        acc.copy(username = "", avatarUrl = "")

    private fun initNewRemoteAccountForLocal(remote: ServerConfig): ServerConfig =
        remote.copy(username = "Android", avatarUrl = "")

    /** 合并远端配置时始终保留本地昵称与本地头像；若无本地匹配项则按新增项初始化本地默认昵称 */
    private fun keepLocalPersonalFields(remote: ServerConfig, local: ServerConfig?): ServerConfig =
        if (local != null) {
            remote.copy(
                username = local.username.ifBlank { "Android" },
                avatarUrl = local.avatarUrl
            )
        } else {
            initNewRemoteAccountForLocal(remote)
        }

    /**
     * 校验登录
     */
    suspend fun login(): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("email", email)
            put("auth_key", authKeyB64)
        }
        val req = Request.Builder()
            .url("$serverUrl/api/auth/login")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) {
                true
            } else if (resp.code == 401) {
                throw IOException("OneYes 邮箱或密码错误")
            } else {
                val errBody = resp.body?.string() ?: ""
                throw IOException("登录验证失败 [HTTP ${resp.code}]: $errBody")
            }
        }
    }

    /**
     * 注册新账号
     */
    suspend fun register(): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("email", email)
            put("auth_key", authKeyB64)
        }
        val req = Request.Builder()
            .url("$serverUrl/api/auth/register")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) {
                true
            } else {
                val errBody = resp.body?.string() ?: ""
                throw IOException("注册失败 [HTTP ${resp.code}]: $errBody")
            }
        }
    }

    /**
     * 从 OneYes 拉取并解密云端最新配置
     */
    suspend fun pull(): Pair<CloudChatBackupContent?, Int> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$serverUrl/api/config/$appName")
            .get()
            .header("X-Email", email)
            .header("X-Auth-Key", authKeyB64)
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string() ?: ""
                throw IOException("拉取云端配置失败 [HTTP ${resp.code}]: $errBody")
            }
            val jsonStr = resp.body?.string() ?: throw IOException("云端响应为空")
            val obj = JSONObject(jsonStr)
            val exists = obj.optBoolean("exists", false)
            val version = obj.optInt("version", 0)
            val encryptedData = obj.optString("encrypted_data", "")

            if (!exists || encryptedData.isBlank()) {
                return@withContext Pair(null, 0)
            }

            val decryptedJson = decryptData(encryptedData)
            val content = parseBackupContent(decryptedJson)
            Pair(content, version)
        }
    }

    /**
     * 加密并推送配置到 OneYes 服务器
     */
    suspend fun push(content: CloudChatBackupContent, remark: String = "Update from Android"): Int = withContext(Dispatchers.IO) {
        val plainJson = serializeBackupContent(content)
        val encryptedData = encryptData(plainJson)

        val body = JSONObject().apply {
            put("encrypted_data", encryptedData)
            put("remark", remark)
        }

        val req = Request.Builder()
            .url("$serverUrl/api/config/$appName")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("X-Email", email)
            .header("X-Auth-Key", authKeyB64)
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string() ?: ""
                throw IOException("推送配置失败 [HTTP ${resp.code}]: $errBody")
            }
            val resObj = JSONObject(resp.body?.string() ?: "{}")
            resObj.optInt("version", 1)
        }
    }

    /**
     * 一键双向智能合并同步
     */
    suspend fun sync(
        settingsRepository: SettingsRepository,
        oneYesStore: OneYesStore,
        mergeStrategy: String = "remote_first"
    ): OneYesSyncResult = withContext(Dispatchers.IO) {
        val localAccounts = settingsRepository.accounts.first()
        val localCategories = settingsRepository.categories.first()
        val localAiConfig = settingsRepository.aiConfig.first()

        val (remoteContent, remoteVer) = pull()

        if (remoteContent == null) {
            // 云端尚无配置
            if (localAccounts.isEmpty()) {
                return@withContext OneYesSyncResult(
                    accountsCount = 0,
                    version = 0,
                    pushedToCloud = false,
                    message = "本地与云端均无任何配置"
                )
            }
            val localBackup = CloudChatBackupContent(
                app = "cloudchat",
                version = 1,
                updatedAt = System.currentTimeMillis(),
                accounts = localAccounts,
                categories = localCategories,
                aiConfig = localAiConfig
            )
            val newVer = push(localBackup, "首次从 Android 同步 (${localAccounts.size} 个账户)")
            oneYesStore.updateSyncRecord(newVer)
            return@withContext OneYesSyncResult(
                accountsCount = localAccounts.size,
                version = newVer,
                pushedToCloud = true,
                message = "已将本地 ${localAccounts.size} 个账户配置初始化上传至 OneYes 云端 (v$newVer)"
            )
        }

        // 双向智能合并
        val mergedAccounts = localAccounts.toMutableList()
        val remoteAccounts = remoteContent.accounts

        remoteAccounts.forEach { rAcc ->
            val idx = mergedAccounts.indexOfFirst {
                it.id == rAcc.id ||
                (it.name.isNotBlank() && it.name == rAcc.name) ||
                (it.webDavUrl.isNotBlank() && it.webDavUrl == rAcc.webDavUrl) ||
                (it.endpoint.isNotBlank() && it.endpoint == rAcc.endpoint)
            }
            if (idx >= 0) {
                if (mergeStrategy == "remote_first") {
                    // 云端覆盖本地，但保留本地现有 ID、本地昵称与本地头像（昵称与头像均按客户端各自保留）
                    val localAcc = mergedAccounts[idx]
                    mergedAccounts[idx] = keepLocalPersonalFields(rAcc, localAcc).copy(id = localAcc.id)
                }
            } else {
                // 云端新增项：赋予当前设备默认昵称且不带入云端头像
                mergedAccounts.add(initNewRemoteAccountForLocal(rAcc))
            }
        }

        // 检查本地是否有云端不存在的独有项
        val hasLocalOnly = localAccounts.any { lAcc ->
            remoteAccounts.none { rAcc ->
                lAcc.id == rAcc.id ||
                (lAcc.name.isNotBlank() && lAcc.name == rAcc.name) ||
                (lAcc.webDavUrl.isNotBlank() && lAcc.webDavUrl == rAcc.webDavUrl) ||
                (lAcc.endpoint.isNotBlank() && lAcc.endpoint == rAcc.endpoint)
            }
        }

        // 合并分类列表
        val mergedCategories = localCategories.toMutableList()
        remoteContent.categories.forEach { rCat ->
            if (mergedCategories.none { it.id == rCat.id || it.name == rCat.name }) {
                mergedCategories.add(rCat)
            }
        }

        // 合并 AI 配置
        val mergedAiConfig = if (mergeStrategy == "remote_first" && remoteContent.aiConfig != null &&
            (remoteContent.aiConfig.geminiApiKey.isNotBlank() || remoteContent.aiConfig.openaiApiKey.isNotBlank())
        ) {
            remoteContent.aiConfig
        } else {
            localAiConfig
        }

        // 写回本地存储
        mergedAccounts.forEach { settingsRepository.saveAccount(it) }
        settingsRepository.saveCategories(mergedCategories)
        settingsRepository.saveAiConfig(mergedAiConfig)

        var finalVer = remoteVer
        var pushed = false

        if (hasLocalOnly) {
            val finalBackup = CloudChatBackupContent(
                app = "cloudchat",
                version = 1,
                updatedAt = System.currentTimeMillis(),
                accounts = mergedAccounts,
                categories = mergedCategories,
                aiConfig = mergedAiConfig
            )
            finalVer = push(finalBackup, "Android 双向合并同步 (${mergedAccounts.size} 个配置)")
            pushed = true
        }

        oneYesStore.updateSyncRecord(finalVer)

        val desc = if (pushed) {
            "同步成功！本地合并更新，并回推云端新版本 (v$finalVer，共 ${mergedAccounts.size} 个配置)"
        } else {
            "同步成功！已同步至最新云端配置 (v$finalVer，共 ${mergedAccounts.size} 个配置)"
        }

        OneYesSyncResult(
            accountsCount = mergedAccounts.size,
            version = finalVer,
            pushedToCloud = pushed,
            message = desc
        )
    }

    /**
     * 仅从云端拉取并全量覆盖本地
     */
    suspend fun pullAndOverwrite(
        settingsRepository: SettingsRepository,
        oneYesStore: OneYesStore
    ): OneYesSyncResult = withContext(Dispatchers.IO) {
        val (remoteContent, remoteVer) = pull()
        if (remoteContent == null || remoteContent.accounts.isEmpty()) {
            throw IOException("云端尚无可用的配置")
        }

        // 覆盖本地，但用户昵称与头像均按客户端各自保留：用名称/地址等匹配到旧配置时沿用本地昵称与头像
        val localAccounts = settingsRepository.accounts.first()
        remoteContent.accounts.forEach { rAcc ->
            val matchedLocal = localAccounts.firstOrNull { lAcc ->
                lAcc.id == rAcc.id ||
                (lAcc.name.isNotBlank() && lAcc.name == rAcc.name) ||
                (lAcc.webDavUrl.isNotBlank() && lAcc.webDavUrl == rAcc.webDavUrl) ||
                (lAcc.endpoint.isNotBlank() && lAcc.endpoint == rAcc.endpoint)
            }
            val toSave = if (matchedLocal != null) {
                keepLocalPersonalFields(rAcc, matchedLocal).copy(id = matchedLocal.id)
            } else {
                initNewRemoteAccountForLocal(rAcc)
            }
            settingsRepository.saveAccount(toSave)
        }
        if (remoteContent.categories.isNotEmpty()) {
            settingsRepository.saveCategories(remoteContent.categories)
        }
        if (remoteContent.aiConfig != null) {
            settingsRepository.saveAiConfig(remoteContent.aiConfig)
        }

        oneYesStore.updateSyncRecord(remoteVer)

        OneYesSyncResult(
            accountsCount = remoteContent.accounts.size,
            version = remoteVer,
            pushedToCloud = false,
            message = "已成功从云端拉取并覆盖本地 (v$remoteVer，共 ${remoteContent.accounts.size} 个配置)"
        )
    }

    /**
     * 仅将本地配置全量推送到云端覆盖
     */
    suspend fun pushLocal(
        settingsRepository: SettingsRepository,
        oneYesStore: OneYesStore
    ): OneYesSyncResult = withContext(Dispatchers.IO) {
        val localAccounts = settingsRepository.accounts.first()
        val localCategories = settingsRepository.categories.first()
        val localAiConfig = settingsRepository.aiConfig.first()

        if (localAccounts.isEmpty()) {
            throw IOException("本地无任何账户配置可上传")
        }

        val backup = CloudChatBackupContent(
            app = "cloudchat",
            version = 1,
            updatedAt = System.currentTimeMillis(),
            accounts = localAccounts,
            categories = localCategories,
            aiConfig = localAiConfig
        )

        val newVer = push(backup, "Android 全量覆盖上传 (${localAccounts.size} 个配置)")
        oneYesStore.updateSyncRecord(newVer)

        OneYesSyncResult(
            accountsCount = localAccounts.size,
            version = newVer,
            pushedToCloud = true,
            message = "已成功将本地配置推送至云端 (v$newVer，共 ${localAccounts.size} 个配置)"
        )
    }

    /**
     * 对比云端最新配置与本地配置，返回详细 Diff 结果
     */
    suspend fun compare(settingsRepository: SettingsRepository): Pair<ConfigDiffResult, CloudChatBackupContent> = withContext(Dispatchers.IO) {
        val (remoteContent, remoteVer) = pull()
        if (remoteContent == null || (remoteContent.accounts.isEmpty() && remoteContent.aiConfig == null)) {
            throw IOException("云端尚无可用配置，无需对比")
        }

        val localAccounts = settingsRepository.accounts.first()
        val localCategories = settingsRepository.categories.first()
        val localAiConfig = settingsRepository.aiConfig.first()

        val accountDiffs = mutableListOf<AccountDiffItem>()
        val matchedLocalIds = mutableSetOf<String>()

        remoteContent.accounts.forEachIndexed { idx, rAcc ->
            val rKey = rAcc.id.ifBlank { "remote_$idx" }
            val matchedLocal = localAccounts.firstOrNull { lAcc ->
                !matchedLocalIds.contains(lAcc.id) && (
                    lAcc.id == rAcc.id ||
                    (lAcc.name.isNotBlank() && lAcc.name == rAcc.name) ||
                    (lAcc.webDavUrl.isNotBlank() && lAcc.webDavUrl == rAcc.webDavUrl) ||
                    (lAcc.endpoint.isNotBlank() && lAcc.endpoint == rAcc.endpoint)
                )
            }

            if (matchedLocal == null) {
                accountDiffs.add(
                    AccountDiffItem(
                        key = rKey,
                        title = rAcc.name.ifBlank { rAcc.saveDir.ifBlank { rAcc.webDavUrl.ifBlank { rAcc.endpoint.ifBlank { "未命名配置" } } } },
                        status = ConfigDiffStatus.REMOTE_NEW,
                        remoteAccount = stripLocalPersonalFields(rAcc),
                        localAccount = null
                    )
                )
            } else {
                matchedLocalIds.add(matchedLocal.id)
                val changes = mutableListOf<FieldDiff>()

                fun check(field: String, label: String, l: String, r: String, isSecret: Boolean = false) {
                    if (l.trim() != r.trim()) {
                        changes.add(FieldDiff(field, label, l, r, isSecret))
                    }
                }

                check("name", "配置名称", matchedLocal.name, rAcc.name)
                check("type", "存储类型", matchedLocal.type.name, rAcc.type.name)
                // 用户昵称 (username) 与头像 (avatarUrl) 为各客户端本地个性化设置，不参与对比与同步
                check("webDavUrl", "WebDAV 地址", matchedLocal.webDavUrl, rAcc.webDavUrl)
                check("webDavUser", "WebDAV 账号", matchedLocal.webDavUser, rAcc.webDavUser)
                check("webDavPass", "WebDAV 密码", matchedLocal.webDavPass, rAcc.webDavPass, isSecret = true)
                check("webDavFallbackUrl", "备用地址", matchedLocal.webDavFallbackUrl, rAcc.webDavFallbackUrl)
                check("serverPath", "根路径", matchedLocal.serverPath, rAcc.serverPath)
                check("saveDir", "存储目录", matchedLocal.saveDir, rAcc.saveDir)
                check("endpoint", "S3 Endpoint", matchedLocal.endpoint, rAcc.endpoint)
                check("bucket", "S3 Bucket", matchedLocal.bucket, rAcc.bucket)
                check("accessKey", "S3 AccessKey", matchedLocal.accessKey, rAcc.accessKey)
                check("secretKey", "S3 SecretKey", matchedLocal.secretKey, rAcc.secretKey, isSecret = true)
                check("diaryBaseUrl", "日记根地址", matchedLocal.diaryBaseUrl, rAcc.diaryBaseUrl)
                check("shareBaseUrl", "分享根地址", matchedLocal.shareBaseUrl, rAcc.shareBaseUrl)
                check("messageTemplate", "消息模板", matchedLocal.messageTemplate, rAcc.messageTemplate)

                accountDiffs.add(
                    AccountDiffItem(
                        key = rKey,
                        title = rAcc.name.ifBlank { matchedLocal.name.ifBlank { rAcc.saveDir.ifBlank { "未命名配置" } } },
                        status = if (changes.isNotEmpty()) ConfigDiffStatus.MODIFIED else ConfigDiffStatus.IDENTICAL,
                        remoteAccount = stripLocalPersonalFields(rAcc),
                        localAccount = matchedLocal,
                        matchedLocalId = matchedLocal.id,
                        changes = changes
                    )
                )
            }
        }

        localAccounts.forEach { lAcc ->
            if (!matchedLocalIds.contains(lAcc.id)) {
                accountDiffs.add(
                    AccountDiffItem(
                        key = lAcc.id,
                        title = lAcc.name.ifBlank { lAcc.username.ifBlank { "本地配置" } },
                        status = ConfigDiffStatus.LOCAL_ONLY,
                        remoteAccount = null,
                        localAccount = lAcc
                    )
                )
            }
        }

        // AI 配置
        val aiDiff = remoteContent.aiConfig?.let { rAi ->
            val changes = mutableListOf<FieldDiff>()
            fun checkAi(field: String, label: String, l: String, r: String, isSecret: Boolean = false) {
                if (l.trim() != r.trim()) changes.add(FieldDiff(field, label, l, r, isSecret))
            }
            checkAi("provider", "平台类型", localAiConfig.provider, rAi.provider)
            checkAi("geminiApiKey", "Gemini Key", localAiConfig.geminiApiKey, rAi.geminiApiKey, isSecret = true)
            checkAi("geminiBaseUrl", "Gemini URL", localAiConfig.geminiBaseUrl, rAi.geminiBaseUrl)
            checkAi("geminiModel", "Gemini 模型", localAiConfig.geminiModel, rAi.geminiModel)
            checkAi("openaiApiKey", "OpenAI Key", localAiConfig.openaiApiKey, rAi.openaiApiKey, isSecret = true)
            checkAi("openaiBaseUrl", "OpenAI URL", localAiConfig.openaiBaseUrl, rAi.openaiBaseUrl)
            checkAi("openaiWhisperModel", "Whisper 模型", localAiConfig.openaiWhisperModel, rAi.openaiWhisperModel)
            checkAi("openaiChatModel", "Chat 模型", localAiConfig.openaiChatModel, rAi.openaiChatModel)
            checkAi("summaryPrompt", "总结提示词", localAiConfig.summaryPrompt, rAi.summaryPrompt)

            AiConfigDiff(
                status = if (changes.isNotEmpty()) ConfigDiffStatus.MODIFIED else ConfigDiffStatus.IDENTICAL,
                remoteConfig = rAi,
                localConfig = localAiConfig,
                changes = changes
            )
        }

        val catDiffs = remoteContent.categories.map { rc ->
            val isSame = localCategories.any { it.id == rc.id || it.name == rc.name }
            CategoryDiffItem(
                key = rc.id,
                status = if (isSame) ConfigDiffStatus.IDENTICAL else ConfigDiffStatus.REMOTE_NEW,
                category = rc
            )
        }

        val result = ConfigDiffResult(
            version = remoteVer,
            accounts = accountDiffs,
            aiConfig = aiDiff,
            categories = catDiffs,
            remoteNewCount = accountDiffs.count { it.status == ConfigDiffStatus.REMOTE_NEW },
            modifiedCount = accountDiffs.count { it.status == ConfigDiffStatus.MODIFIED },
            identicalCount = accountDiffs.count { it.status == ConfigDiffStatus.IDENTICAL },
            localOnlyCount = accountDiffs.count { it.status == ConfigDiffStatus.LOCAL_ONLY }
        )

        Pair(result, remoteContent)
    }

    /**
     * 将勾选的云端条目按需应用合并到本地
     */
    suspend fun applySelected(
        settingsRepository: SettingsRepository,
        oneYesStore: OneYesStore,
        diffResult: ConfigDiffResult,
        selectedAccountKeys: Set<String>,
        syncAi: Boolean,
        syncCategories: Boolean
    ): OneYesSyncResult = withContext(Dispatchers.IO) {
        var appliedCount = 0
        diffResult.accounts.forEach { item ->
            if (selectedAccountKeys.contains(item.key) && item.remoteAccount != null) {
                if (item.status == ConfigDiffStatus.REMOTE_NEW) {
                    // 云端新增项赋予本机默认昵称且不带头像
                    settingsRepository.saveAccount(initNewRemoteAccountForLocal(item.remoteAccount))
                    appliedCount++
                } else if (item.status == ConfigDiffStatus.MODIFIED || item.status == ConfigDiffStatus.IDENTICAL) {
                    // 保留本地昵称与本地头像，只同步其它字段
                    val localId = item.matchedLocalId ?: item.remoteAccount.id
                    val toSave = keepLocalPersonalFields(item.remoteAccount, item.localAccount).copy(id = localId)
                    settingsRepository.saveAccount(toSave)
                    appliedCount++
                }
            }
        }

        if (syncAi && diffResult.aiConfig?.remoteConfig != null) {
            settingsRepository.saveAiConfig(diffResult.aiConfig.remoteConfig)
        }

        if (syncCategories && diffResult.categories.isNotEmpty()) {
            val localCats = settingsRepository.categories.first().toMutableList()
            diffResult.categories.forEach { cd ->
                if (cd.status == ConfigDiffStatus.REMOTE_NEW && localCats.none { it.id == cd.category.id || it.name == cd.category.name }) {
                    localCats.add(cd.category)
                }
            }
            settingsRepository.saveCategories(localCats)
        }

        oneYesStore.updateSyncRecord(diffResult.version)

        val aiText = if (syncAi) "及 AI 配置" else ""
        OneYesSyncResult(
            accountsCount = appliedCount,
            version = diffResult.version,
            pushedToCloud = false,
            message = "按需合并成功！已应用 $appliedCount 个账户配置$aiText (云端版本: v${diffResult.version})"
        )
    }

    private fun serializeBackupContent(content: CloudChatBackupContent): String {
        val root = JsonObject()
        root.addProperty("app", content.app)
        root.addProperty("version", content.version)
        root.addProperty("updatedAt", content.updatedAt)

        val accountsArr = JsonArray()
        content.accounts.forEach { acc ->
            // 用户昵称与头像均属于每个客户端的本地个性化设置，不随配置同步到云端，
            // 否则某个客户端推送后会把所有设备的昵称与头像统一成同一个。
            val safeAcc = stripLocalPersonalFields(acc)
            val obj = gson.toJsonTree(safeAcc).asJsonObject
            // 显式写入空值，接收端不会误读旧昵称与旧头像
            obj.addProperty("username", "")
            obj.addProperty("avatarUrl", "")
            obj.addProperty("avatar", "")
            accountsArr.add(obj)
        }
        root.add("accounts", accountsArr)

        if (content.categories.isNotEmpty()) {
            root.add("categories", gson.toJsonTree(content.categories))
        }
        if (content.aiConfig != null) {
            root.add("aiConfig", gson.toJsonTree(content.aiConfig))
        }

        return root.toString()
    }

    private fun parseBackupContent(jsonStr: String): CloudChatBackupContent {
        val root = JsonParser.parseString(jsonStr).asJsonObject
        val app = root.get("app")?.asString ?: "cloudchat"
        val version = root.get("version")?.asInt ?: 1
        val updatedAt = root.get("updatedAt")?.asLong ?: System.currentTimeMillis()

        val accountsList = mutableListOf<ServerConfig>()
        // 兼容 accounts 字段或 profiles 字段
        val accountsArr = root.getAsJsonArray("accounts") ?: root.getAsJsonArray("profiles")
        if (accountsArr != null) {
            for (element in accountsArr) {
                try {
                    val obj = element.asJsonObject
                    // 兼容 avatar 与 avatarUrl
                    val avatarUrlVal = obj.get("avatarUrl")?.asString
                        ?: obj.get("avatar")?.asString
                        ?: ""
                    
                    val typeStr = obj.get("type")?.asString ?: "WEBDAV"
                    val storageType = try {
                        StorageType.valueOf(typeStr.uppercase())
                    } catch (e: Exception) {
                        StorageType.WEBDAV
                    }

                    val config = ServerConfig(
                        id = obj.get("id")?.asString ?: java.util.UUID.randomUUID().toString(),
                        name = obj.get("name")?.asString ?: "",
                        type = storageType,
                        endpoint = obj.get("endpoint")?.asString ?: "",
                        bucket = obj.get("bucket")?.asString ?: "",
                        accessKey = obj.get("accessKey")?.asString ?: "",
                        secretKey = obj.get("secretKey")?.asString ?: "",
                        saveDir = obj.get("saveDir")?.asString ?: "",
                        username = obj.get("username")?.asString ?: "",
                        avatarUrl = avatarUrlVal,
                        serverPath = obj.get("serverPath")?.asString ?: "",
                        webDavUrl = obj.get("webDavUrl")?.asString ?: "",
                        webDavUser = obj.get("webDavUser")?.asString ?: "",
                        webDavPass = obj.get("webDavPass")?.asString ?: "",
                        webDavFallbackUrl = obj.get("webDavFallbackUrl")?.asString ?: "",
                        autoDownloadLimit = obj.get("autoDownloadLimit")?.asLong ?: (5 * 1024 * 1024L),
                        webDavIgnoreCert = obj.get("webDavIgnoreCert")?.asBoolean ?: false,
                        webDavChunkSize = obj.get("webDavChunkSize")?.asLong ?: 0L,
                        diaryBaseUrl = obj.get("diaryBaseUrl")?.asString ?: "",
                        shareBaseUrl = obj.get("shareBaseUrl")?.asString ?: "",
                        messageTemplate = obj.get("messageTemplate")?.asString ?: "default"
                    )
                    accountsList.add(config)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        val categoriesList = mutableListOf<ChatCategory>()
        val catArr = root.getAsJsonArray("categories")
        if (catArr != null) {
            for (element in catArr) {
                try {
                    val cat = gson.fromJson(element, ChatCategory::class.java)
                    if (cat != null) categoriesList.add(cat)
                } catch (e: Exception) {}
            }
        }

        val aiConfigObj = root.getAsJsonObject("aiConfig")
        val aiConfig = if (aiConfigObj != null) {
            try {
                gson.fromJson(aiConfigObj, AiConfig::class.java)
            } catch (e: Exception) {
                null
            }
        } else null

        return CloudChatBackupContent(
            app = app,
            version = version,
            updatedAt = updatedAt,
            accounts = accountsList,
            categories = categoriesList,
            aiConfig = aiConfig
        )
    }

    private fun encryptData(plainJson: String): String {
        val random = SecureRandom()
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = SecretKeySpec(dataKeyBytes, "AES")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        val ciphertext = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        val packaged = nonce + ciphertext
        return Base64.encodeToString(packaged, Base64.NO_WRAP)
    }

    private fun decryptData(encryptedB64: String): String {
        val raw = Base64.decode(encryptedB64, Base64.DEFAULT)
        if (raw.size < 12) throw IOException("加密数据长度异常")
        val nonce = raw.sliceArray(0 until 12)
        val ciphertext = raw.sliceArray(12 until raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = SecretKeySpec(dataKeyBytes, "AES")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        val decrypted = cipher.doFinal(ciphertext)
        return String(decrypted, Charsets.UTF_8)
    }

    companion object {
        private const val ITERATIONS = 100000
        private const val KEY_LEN_BITS = 256

        fun deriveKeys(email: String, password: String): Pair<String, ByteArray> {
            val emailClean = email.trim().lowercase()
            val pwdChars = password.toCharArray()
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")

            // 1. Auth Key: salt = "oneyes_auth_" + email
            val authSalt = ("oneyes_auth_$emailClean").toByteArray(Charsets.UTF_8)
            val authSpec = PBEKeySpec(pwdChars, authSalt, ITERATIONS, KEY_LEN_BITS)
            val authBytes = factory.generateSecret(authSpec).encoded
            val authKeyB64 = Base64.encodeToString(authBytes, Base64.NO_WRAP)

            // 2. Data Key: salt = "oneyes_data_" + email
            val dataSalt = ("oneyes_data_$emailClean").toByteArray(Charsets.UTF_8)
            val dataSpec = PBEKeySpec(pwdChars, dataSalt, ITERATIONS, KEY_LEN_BITS)
            val dataKeyBytes = factory.generateSecret(dataSpec).encoded

            return Pair(authKeyB64, dataKeyBytes)
        }
    }
}

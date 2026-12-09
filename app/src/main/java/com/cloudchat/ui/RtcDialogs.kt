package com.cloudchat.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat

data class OnlineClientInfo(
    val deviceId: String = "",
    val username: String = "",
    val platform: String = "android",
    val isStreaming: Boolean = false,
    val streamPath: String = "",
    val streamType: String = "",
    val allowRemoteCamera: Boolean = true,
    val lastSeen: Long = 0L
)

data class RemoteCameraCmd(
    val cmdId: String = "",
    val action: String = "",
    val fromDeviceId: String = "",
    val fromName: String = "",
    val streamPath: String = "",
    val ts: Long = 0L
)

object RtcConfigStore {
    private const val PREF = "rtc_prefs"
    const val DEFAULT_SERVER_URL = "https://rtc.yy.nasnas.site:55555"
    const val DEFAULT_USERNAME = "cloudchat"
    const val DEFAULT_PASSWORD = "0bPucavDW7YC5LLOo8PM"

    fun getServerUrl(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("server_url", DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL

    fun getUsername(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("username", DEFAULT_USERNAME) ?: DEFAULT_USERNAME

    fun getPassword(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("password", DEFAULT_PASSWORD) ?: DEFAULT_PASSWORD

    fun getAllowRemoteCamera(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean("allow_remote_camera", true)

    fun setAllowRemoteCamera(context: Context, allow: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean("allow_remote_camera", allow).apply()
    }

    fun saveServerConfig(context: Context, url: String, user: String, pass: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("server_url", url.trim().trimEnd('/'))
            .putString("username", user.trim())
            .putString("password", pass)
            .apply()
    }

    fun buildStreamPath(saveDir: String?, deviceId: String): String {
        val dir = (saveDir ?: "default").ifBlank { "default" }.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val dev = deviceId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return "cam_${dir}_${dev}"
    }
}

@Composable
fun OnlineClientsDialog(
    clients: List<OnlineClientInfo>,
    myDeviceId: String,
    isStreaming: Boolean,
    allowRemoteCamera: Boolean,
    onToggleAllowRemote: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onStartMyStream: () -> Unit,
    onStopMyStream: () -> Unit,
    onWatchClient: (OnlineClientInfo) -> Unit,
    onWakeClient: (OnlineClientInfo) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 620.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF10B981))
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "在线客户端 (${clients.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row {
                        IconButton(onClick = onRefresh, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新")
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }
                }

                Divider()

                // Local permission & broadcast action
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "允许其他在线设备远程打开我的摄像头",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = allowRemoteCamera,
                            onCheckedChange = onToggleAllowRemote
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (isStreaming) {
                            Button(
                                onClick = onStopMyStream,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("停止本机推流", fontSize = 13.sp)
                            }
                        } else {
                            Button(onClick = {
                                onDismiss()
                                onStartMyStream()
                            }) {
                                Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("共享本机摄像头 / 视频", fontSize = 13.sp)
                            }
                        }
                    }
                }

                Divider()

                // Clients list
                if (clients.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "暂无检测到在线设备，请稍等心跳同步...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(clients, key = { it.deviceId }) { client ->
                            val isMe = client.deviceId == myDeviceId
                            val agoSec = ((System.currentTimeMillis() - client.lastSeen) / 1000L).coerceAtLeast(0L)
                            val isLive = client.isStreaming && client.streamPath.isNotBlank()
                            val platformLabel = when (client.platform.lowercase()) {
                                "desktop" -> "桌面端"
                                "web" -> "Web端"
                                else -> "Android"
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (isMe) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                                    )
                                    .border(
                                        1.dp,
                                        if (isMe) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                        else MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(12.dp)
                                    )
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.size(40.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = (client.username.firstOrNull() ?: 'U').uppercaseChar().toString(),
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .align(Alignment.BottomEnd)
                                            .clip(CircleShape)
                                            .background(if (isLive) Color(0xFFEF4444) else Color(0xFF10B981))
                                            .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                    )
                                }

                                Spacer(modifier = Modifier.width(10.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = client.username.ifBlank { "未命名设备" },
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (isMe) {
                                            Text(
                                                text = "本机",
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
                                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                        Text(
                                            text = platformLabel,
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier
                                                .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
                                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    val statusText = when {
                                        isLive && client.streamType == "file" -> "视频推流中"
                                        isLive -> "摄像头直播中"
                                        agoSec <= 5 -> "刚刚活跃"
                                        else -> "${agoSec}秒前活跃"
                                    }
                                    Text(
                                        text = "${client.deviceId} · $statusText",
                                        fontSize = 11.sp,
                                        color = if (isLive) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (!isMe) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    if (isLive) {
                                        Button(
                                            onClick = { onWatchClient(client) },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                                        ) {
                                            Text("观看", fontSize = 12.sp)
                                        }
                                    } else {
                                        Button(
                                            onClick = { onWakeClient(client) },
                                            enabled = client.allowRemoteCamera,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Text(if (client.allowRemoteCamera) "打开摄像头" else "已禁用", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun RtcLiveDialog(
    mode: String, // "publish" | "watch"
    autoStartCamera: Boolean,
    targetClient: OnlineClientInfo?,
    saveDir: String?,
    myDeviceId: String,
    onStreamingStateChanged: (isStreaming: Boolean, streamPath: String, streamType: String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val serverUrl = remember { RtcConfigStore.getServerUrl(context) }
    val rtcUser = remember { RtcConfigStore.getUsername(context) }
    val rtcPass = remember { RtcConfigStore.getPassword(context) }
    val myStreamPath = remember(saveDir, myDeviceId) { RtcConfigStore.buildStreamPath(saveDir, myDeviceId) }
    val targetStreamPath = targetClient?.streamPath?.ifBlank { null }
        ?: targetClient?.let { RtcConfigStore.buildStreamPath(saveDir, it.deviceId) }
        ?: myStreamPath

    var permissionsGranted by remember {
        mutableStateOf(
            mode == "watch" || (
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            )
        )
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        permissionsGranted = grants[Manifest.permission.CAMERA] == true
    }

    LaunchedEffect(mode) {
        if (mode == "publish" && !permissionsGranted) {
            permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    var fileChooserCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val videoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val cb = fileChooserCallback
        fileChooserCallback = null
        if (uri != null) cb?.onReceiveValue(arrayOf(uri)) else cb?.onReceiveValue(null)
    }

    val webViewRef = remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            onStreamingStateChanged(false, "", "")
            try {
                webViewRef.value?.evaluateJavascript("if(window.stopAllRtc) window.stopAllRtc();", null)
                webViewRef.value?.destroy()
            } catch (_: Exception) {}
        }
    }

    val htmlContent = remember(mode, autoStartCamera, targetStreamPath, myStreamPath, serverUrl, rtcUser, rtcPass) {
        buildRtcBridgeHtml(
            mode = mode,
            autoStart = autoStartCamera,
            serverUrl = serverUrl,
            rtcUser = rtcUser,
            rtcPass = rtcPass,
            myStreamPath = myStreamPath,
            targetStreamPath = targetStreamPath,
            targetName = targetClient?.username ?: targetClient?.deviceId ?: ""
        )
    }

    Dialog(
        onDismissRequest = {
            onStreamingStateChanged(false, "", "")
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .fillMaxHeight(0.84f),
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF0F172A)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1E293B))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (mode == "watch") "实时观看 · ${targetClient?.username ?: targetClient?.deviceId ?: ""}" else "实时音视频推送 (WebRTC)",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            onStreamingStateChanged(false, "", "")
                            onDismiss()
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "关闭", tint = Color.White)
                    }
                }

                if (!permissionsGranted && mode == "publish") {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("需要摄像头和麦克风权限才能推流", color = Color.White)
                            Button(onClick = {
                                permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                            }) {
                                Text("授予权限")
                            }
                        }
                    }
                } else {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                webViewRef.value = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mediaPlaybackRequiresUserGesture = false
                                settings.allowFileAccess = true
                                settings.allowContentAccess = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

                                addJavascriptInterface(object {
                                    @JavascriptInterface
                                    fun onStreamState(isStreaming: Boolean, streamPath: String, streamType: String) {
                                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                                            onStreamingStateChanged(isStreaming, streamPath, streamType)
                                        }
                                    }
                                }, "AndroidBridge")

                                webViewClient = WebViewClient()
                                webChromeClient = object : WebChromeClient() {
                                    override fun onPermissionRequest(request: PermissionRequest?) {
                                        request?.grant(request.resources)
                                    }

                                    override fun onShowFileChooser(
                                        webView: WebView?,
                                        filePathCallback: ValueCallback<Array<Uri>>?,
                                        fileChooserParams: FileChooserParams?
                                    ): Boolean {
                                        fileChooserCallback?.onReceiveValue(null)
                                        fileChooserCallback = filePathCallback
                                        videoPickerLauncher.launch("video/*")
                                        return true
                                    }
                                }
                                loadDataWithBaseURL(
                                    "${serverUrl.trimEnd('/')}/",
                                    htmlContent,
                                    "text/html",
                                    "UTF-8",
                                    null
                                )
                            }
                        }
                    )
                }
            }
        }
    }
}

private fun escapeJs(s: String): String =
    s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "")

private fun buildRtcBridgeHtml(
    mode: String,
    autoStart: Boolean,
    serverUrl: String,
    rtcUser: String,
    rtcPass: String,
    myStreamPath: String,
    targetStreamPath: String,
    targetName: String
): String {
    return """
<!DOCTYPE html>
<html>
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; font-family: system-ui, -apple-system, sans-serif; }
  body { background: #0f172a; color: #f8fafc; display: flex; flex-direction: column; height: 100vh; overflow: hidden; }
  .tabs { display: flex; gap: 8px; padding: 10px 12px; background: #1e293b; border-bottom: 1px solid #334155; }
  .tab { padding: 7px 14px; border-radius: 8px; border: 1px solid #334155; background: #0f172a; color: #cbd5e1; font-size: 13px; font-weight: 600; }
  .tab.active { background: #6366f1; color: #fff; border-color: #6366f1; }
  .stage { position: relative; flex: 1; background: #000; display: flex; align-items: center; justify-content: center; overflow: hidden; }
  video { width: 100%; height: 100%; object-fit: contain; }
  .overlay { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; text-align: center; padding: 16px; background: rgba(0,0,0,0.45); color: #cbd5e1; font-size: 13px; pointer-events: none; }
  .overlay.hidden { display: none; }
  .bar { padding: 10px 12px; background: #1e293b; border-top: 1px solid #334155; display: flex; flex-wrap: wrap; gap: 8px; align-items: center; justify-content: space-between; }
  button, label.btn { padding: 8px 14px; border-radius: 8px; border: none; font-size: 13px; font-weight: 600; cursor: pointer; display: inline-flex; align-items: center; gap: 6px; }
  .btn-green { background: #059669; color: #fff; }
  .btn-red { background: #dc2626; color: #fff; }
  .btn-dark { background: #334155; color: #f8fafc; }
  .status { font-size: 12px; color: #94a3b8; width: 100%; }
</style>
</head>
<body>
  <div class="tabs" id="tabsBar" style="${if (mode == "watch") "display:none;" else ""}">
    <button class="tab active" id="tabCam" onclick="switchTab('camera')">摄像头直播</button>
    <button class="tab" id="tabFile" onclick="switchTab('file')">视频文件推送</button>
  </div>

  <div class="stage">
    <video id="camVideo" autoplay playsinline ${if (mode == "publish") "muted" else "controls"}></video>
    <video id="fileVideo" playsinline controls style="display:none;"></video>
    <div class="overlay" id="overlayMsg">准备就绪</div>
  </div>

  <div class="bar" id="controlsBar"></div>

<script>
const CFG = {
  mode: '${escapeJs(mode)}',
  autoStart: $autoStart,
  serverUrl: '${escapeJs(serverUrl.trimEnd('/'))}',
  user: '${escapeJs(rtcUser)}',
  pass: '${escapeJs(rtcPass)}',
  myPath: '${escapeJs(myStreamPath)}',
  targetPath: '${escapeJs(targetStreamPath)}',
  targetName: '${escapeJs(targetName)}'
};

let sourceType = 'camera';
let facingMode = 'environment';
let micEnabled = true;
let pc = null;
let resourceUrl = null;
let localStream = null;
let retryTimer = null;
let selectedFileUrl = null;

function setMsg(text, hideOverlay = false) {
  const ov = document.getElementById('overlayMsg');
  ov.textContent = text;
  if (hideOverlay) ov.classList.add('hidden');
  else ov.classList.remove('hidden');
}

function notifyAndroid(isStreaming, path, type) {
  try {
    if (window.AndroidBridge && window.AndroidBridge.onStreamState) {
      window.AndroidBridge.onStreamState(!!isStreaming, path || '', type || '');
    }
  } catch (e) {}
}

function authHeader() {
  return 'Basic ' + btoa(unescape(encodeURIComponent(CFG.user + ':' + CFG.pass)));
}

function waitIce(peer) {
  return new Promise(resolve => {
    if (peer.iceGatheringState === 'complete') return resolve();
    let done = false;
    let hasCand = false;
    const fin = () => { if (!done) { done = true; resolve(); } };
    peer.onicegatheringstatechange = () => { if (peer.iceGatheringState === 'complete') fin(); };
    peer.onicecandidate = (e) => {
      if (e.candidate) {
        hasCand = true;
        setTimeout(() => { if (hasCand) fin(); }, 80);
      } else {
        fin();
      }
    };
    setTimeout(fin, 350);
  });
}

window.stopAllRtc = async function() {
  if (retryTimer) { clearTimeout(retryTimer); retryTimer = null; }
  if (resourceUrl) {
    const u = resourceUrl; resourceUrl = null;
    fetch(u, { method: 'DELETE', headers: { 'Authorization': authHeader() } }).catch(() => {});
  }
  if (pc) { try { pc.close(); } catch (e) {} pc = null; }
  if (localStream) { localStream.getTracks().forEach(t => { try { t.stop(); } catch (e) {} }); localStream = null; }
  document.getElementById('camVideo').srcObject = null;
  const fv = document.getElementById('fileVideo');
  try { fv.pause(); } catch (e) {}
  notifyAndroid(false, '', '');
  renderControls(false);
};

async function startCamera() {
  await window.stopAllRtc();
  setMsg('正在打开摄像头并连接服务器...');
  try {
    localStream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: facingMode, width: { ideal: 1280 }, height: { ideal: 720 } },
      audio: micEnabled
    });
    document.getElementById('camVideo').srcObject = localStream;
    await publishStream(localStream, 'camera');
  } catch (e) {
    setMsg('摄像头开启失败: ' + (e.message || e));
    renderControls(false);
  }
}

async function startFilePublish() {
  if (!selectedFileUrl) { setMsg('请先选择一个本地视频文件'); return; }
  await window.stopAllRtc();
  setMsg('正在加载视频文件并推流...');
  try {
    const fv = document.getElementById('fileVideo');
    fv.src = selectedFileUrl;
    fv.loop = true;
    await fv.play();
    const fn = fv.captureStream || fv.mozCaptureStream;
    if (!fn) throw new Error('当前 WebView 不支持视频 captureStream');
    localStream = fn.call(fv);
    await publishStream(localStream, 'file');
  } catch (e) {
    setMsg('视频推送失败: ' + (e.message || e));
    renderControls(false);
  }
}

async function publishStream(stream, type) {
  pc = new RTCPeerConnection({ iceServers: [] });
  stream.getTracks().forEach(t => pc.addTrack(t, stream));
  const offer = await pc.createOffer();
  await pc.setLocalDescription(offer);
  await waitIce(pc);

  const whipUrl = CFG.serverUrl + '/' + encodeURIComponent(CFG.myPath) + '/whip';
  const res = await fetch(whipUrl, {
    method: 'POST',
    headers: { 'Content-Type': 'application/sdp', 'Authorization': authHeader() },
    body: pc.localDescription.sdp
  });
  if (!res.ok) throw new Error('WHIP 握手失败 HTTP ' + res.status);
  const ans = await res.text();
  const loc = res.headers.get('location');
  if (loc) resourceUrl = loc.startsWith('http') ? loc : (new URL(loc, CFG.serverUrl)).toString();
  await pc.setRemoteDescription({ type: 'answer', sdp: ans });
  setMsg('推流中', true);
  notifyAndroid(true, CFG.myPath, type);
  renderControls(true);
}

async function startWatch(attempt = 0) {
  if (attempt === 0) {
    await window.stopAllRtc();
    setMsg('正在连接对方实时画面...');
  }
  try {
    pc = new RTCPeerConnection({ iceServers: [] });
    const remote = new MediaStream();
    pc.ontrack = (ev) => {
      const tracks = ev.streams && ev.streams[0] ? ev.streams[0].getTracks() : [ev.track];
      tracks.forEach(t => { if (t && !remote.getTracks().some(rt => rt.id === t.id)) remote.addTrack(t); });
      const v = document.getElementById('camVideo');
      v.srcObject = remote;
      v.play().catch(() => {});
    };
    pc.addTransceiver('video', { direction: 'recvonly' });
    pc.addTransceiver('audio', { direction: 'recvonly' });
    const offer = await pc.createOffer();
    await pc.setLocalDescription(offer);
    await waitIce(pc);

    const whepUrl = CFG.serverUrl + '/' + encodeURIComponent(CFG.targetPath) + '/whep';
    const res = await fetch(whepUrl, {
      method: 'POST',
      headers: { 'Content-Type': 'application/sdp', 'Authorization': authHeader() },
      body: pc.localDescription.sdp
    });
    if (!res.ok) {
      pc.close(); pc = null;
      if (res.status === 404 && attempt < 25) {
        setMsg('等待对方摄像头就绪 (' + (attempt + 1) + '/25)...');
        retryTimer = setTimeout(() => startWatch(attempt + 1), 1000);
        return;
      }
      throw new Error('拉流失败 HTTP ' + res.status);
    }
    const ans = await res.text();
    const loc = res.headers.get('location');
    if (loc) resourceUrl = loc.startsWith('http') ? loc : (new URL(loc, CFG.serverUrl)).toString();
    await pc.setRemoteDescription({ type: 'answer', sdp: ans });
    setMsg('观看中', true);
    renderControls(true);
  } catch (e) {
    setMsg(e.message || '连接失败');
    renderControls(false);
  }
}

function switchTab(t) {
  window.stopAllRtc();
  sourceType = t;
  document.getElementById('tabCam').className = 'tab' + (t === 'camera' ? ' active' : '');
  document.getElementById('tabFile').className = 'tab' + (t === 'file' ? ' active' : '');
  document.getElementById('camVideo').style.display = t === 'camera' ? 'block' : 'none';
  document.getElementById('fileVideo').style.display = t === 'file' ? 'block' : 'none';
  setMsg(t === 'camera' ? '点击下方开启摄像头推流' : '选择本地视频文件后点击开始推送');
  renderControls(false);
}

function onPickVideo(input) {
  const f = input.files && input.files[0];
  if (!f) return;
  if (selectedFileUrl) URL.revokeObjectURL(selectedFileUrl);
  selectedFileUrl = URL.createObjectURL(f);
  document.getElementById('fileVideo').src = selectedFileUrl;
  setMsg('已选视频: ' + f.name + '，点击“开始推送”');
}

function renderControls(isLive) {
  const bar = document.getElementById('controlsBar');
  if (CFG.mode === 'watch') {
    bar.innerHTML = '<button class="btn-dark" onclick="startWatch(0)">重连画面</button>';
    return;
  }
  if (sourceType === 'camera') {
    bar.innerHTML =
      '<div style="display:flex;gap:8px;">' +
      '<button class="btn-dark" onclick="facingMode=(facingMode===\'environment\'?\'user\':\'environment\');if(pc)startCamera();">切换前后摄</button>' +
      '<button class="btn-dark" onclick="micEnabled=!micEnabled;if(localStream)localStream.getAudioTracks().forEach(t=>t.enabled=micEnabled);renderControls(!!pc);">' + (micEnabled ? '麦克风开' : '已静音') + '</button>' +
      '</div>' +
      (isLive ? '<button class="btn-red" onclick="window.stopAllRtc()">停止推流</button>' : '<button class="btn-green" onclick="startCamera()">开启摄像头推流</button>');
  } else {
    bar.innerHTML =
      '<label class="btn btn-dark">选择视频<input type="file" accept="video/*" style="display:none" onchange="onPickVideo(this)"></label>' +
      (isLive ? '<button class="btn-red" onclick="window.stopAllRtc()">停止推送</button>' : '<button class="btn-green" onclick="startFilePublish()">开始推送视频</button>');
  }
}

if (CFG.mode === 'watch') {
  renderControls(false);
  startWatch(0);
} else {
  renderControls(false);
  if (CFG.autoStart) startCamera();
  else setMsg('点击下方“开启摄像头推流”开始');
}
</script>
</body>
</html>
    """.trimIndent()
}

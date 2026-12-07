package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.json.JSONObject

private const val ASSET_HOST = "appassets.androidplatform.net"
private const val WEB_URL = "https://$ASSET_HOST/index.html"
private const val EXTERNAL_EPUB_PATH_PREFIX = "/__external_epub/"
private const val EXIT_CONFIRM_WINDOW_MS = 2000L
private const val MAX_EXPORT_BYTES = 150 * 1024 * 1024
private const val MAX_EXPORT_DATA_URL_CHARS = 210 * 1024 * 1024
private const val MAX_EXTERNAL_EPUB_BYTES = 120 * 1024 * 1024

data class PendingExternalEpub(
    val token: String,
    val fileName: String,
    val file: File,
)

class MainActivity : ComponentActivity() {
  @Volatile private var isReaderActiveInWeb: Boolean = false
  @Volatile private var isKeepScreenOnEnabled: Boolean = false
  @Volatile private var isWebAppReady: Boolean = false
  @Volatile private var pendingExternalEpub: PendingExternalEpub? = null
  private val externalEpubsByToken = ConcurrentHashMap<String, PendingExternalEpub>()
  private val mainHandler = Handler(Looper.getMainLooper())
  private val epubImportExecutor = Executors.newSingleThreadExecutor()
  private var activeWebView: WebView? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    configureImmersiveFullscreen()

    setContent {
      FullscreenWebViewScreen(
          url = WEB_URL,
          onWebViewReady = { webView -> activeWebView = webView },
          onReaderActiveChanged = { active ->
            isReaderActiveInWeb = active
            updateKeepScreenOnFlag()
          },
          onKeepScreenOnChanged = { enabled ->
            isKeepScreenOnEnabled = enabled
            updateKeepScreenOnFlag()
          },
          onReaderAppReady = { webView ->
            isWebAppReady = true
            dispatchPendingExternalEpub(webView)
          },
          externalEpubProvider = { token -> externalEpubsByToken.remove(token) },
      )
    }

    handleIncomingEpubIntent(intent)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncomingEpubIntent(intent)
  }

  override fun onDestroy() {
    super.onDestroy()
    epubImportExecutor.shutdownNow()
    externalEpubsByToken.values.forEach { it.file.delete() }
    externalEpubsByToken.clear()
    pendingExternalEpub?.file?.delete()
    pendingExternalEpub = null
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) {
      configureImmersiveFullscreen()
      updateKeepScreenOnFlag()
    }
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    val keyCode = event.keyCode
    if (
        isReaderActiveInWeb &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)
    ) {
      if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
        val dir = if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1
        activeWebView?.evaluateJavascript(
            "window.__nyxenPageStep && window.__nyxenPageStep($dir);",
            null,
        )
      }
      return true
    }
    return super.dispatchKeyEvent(event)
  }

  private fun configureImmersiveFullscreen() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      window.attributes =
          window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
          }
    }
    val controller = WindowInsetsControllerCompat(window, window.decorView)
    controller.hide(WindowInsetsCompat.Type.systemBars())
    controller.systemBarsBehavior =
        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
  }

  private fun updateKeepScreenOnFlag() {
    if (isReaderActiveInWeb && isKeepScreenOnEnabled) {
      window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    } else {
      window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
  }

  private fun handleIncomingEpubIntent(incomingIntent: Intent?) {
    if (incomingIntent == null) return
    val targetUri: Uri? =
        when (incomingIntent.action) {
          Intent.ACTION_VIEW -> incomingIntent.data
          Intent.ACTION_SEND ->
              IntentCompat.getParcelableExtra(incomingIntent, Intent.EXTRA_STREAM, Uri::class.java)
          else -> null
        }
    if (targetUri == null) return
    val scheme = targetUri.scheme?.lowercase()
    if (scheme != "content" && scheme != "file") return

    epubImportExecutor.execute {
      val imported = copyIncomingEpubToCache(targetUri)
      if (imported == null) {
        mainHandler.post {
          activeWebView?.evaluateJavascript(
              "window.__nyxenShowToast && window.__nyxenShowToast('__EPUB_OPEN_ERROR__');",
              null,
          )
        }
        return@execute
      }
      externalEpubsByToken[imported.token] = imported
      pendingExternalEpub = imported
      mainHandler.post {
        val wv = activeWebView
        if (isWebAppReady && wv != null) {
          dispatchPendingExternalEpub(wv)
        }
      }
    }
  }

  private fun dispatchPendingExternalEpub(webView: WebView) {
    val entry = pendingExternalEpub ?: return
    pendingExternalEpub = null
    val js =
        "window.__nyxenOpenExternalEpub && window.__nyxenOpenExternalEpub(${JSONObject.quote(entry.token)}, ${JSONObject.quote(entry.fileName)});"
    webView.evaluateJavascript(js, null)
  }

  private fun copyIncomingEpubToCache(uri: Uri): PendingExternalEpub? {
    return runCatching {
          val resolver = contentResolver
          var displayName = "book.epub"
          var declaredSize = -1L
          resolver.query(
                  uri,
                  arrayOf(
                      android.provider.OpenableColumns.DISPLAY_NAME,
                      android.provider.OpenableColumns.SIZE,
                  ),
                  null,
                  null,
                  null,
              )
              ?.use { cursor ->
                if (cursor.moveToFirst()) {
                  val nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                  if (nameIdx >= 0) {
                    val candidate = cursor.getString(nameIdx)
                    if (!candidate.isNullOrBlank()) displayName = candidate
                  }
                  val sizeIdx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                  if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    declaredSize = cursor.getLong(sizeIdx)
                  }
                }
              }

          if (displayName == "book.epub") {
            val seg = uri.lastPathSegment
            if (!seg.isNullOrBlank()) displayName = seg
          }
          if (declaredSize > MAX_EXTERNAL_EPUB_BYTES) return null

          val token = UUID.randomUUID().toString()
          val outFile = File(cacheDir, "ext_import_$token.epub")
          cacheDir.listFiles()?.forEach { stale ->
            if (
                stale.name.startsWith("ext_import_") &&
                    stale.name.endsWith(".epub") &&
                    stale.name != outFile.name &&
                    externalEpubsByToken.values.none { it.file.absolutePath == stale.absolutePath }
            ) {
              stale.delete()
            }
          }

          var totalBytes = 0L
          var hasZipMagic = false
          val input = resolver.openInputStream(uri) ?: return null
          input.use { stream ->
            FileOutputStream(outFile).use { fos ->
              val buffer = ByteArray(64 * 1024)
              var firstChunk = true
              while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                if (firstChunk) {
                  firstChunk = false
                  hasZipMagic =
                      read >= 4 &&
                          buffer[0] == 0x50.toByte() &&
                          buffer[1] == 0x4B.toByte() &&
                          buffer[2] == 0x03.toByte() &&
                          buffer[3] == 0x04.toByte()
                  if (!hasZipMagic) {
                    outFile.delete()
                    return null
                  }
                }
                totalBytes += read
                if (totalBytes > MAX_EXTERNAL_EPUB_BYTES) {
                  outFile.delete()
                  return null
                }
                fos.write(buffer, 0, read)
              }
            }
          }

          if (!hasZipMagic || totalBytes <= 0L) {
            outFile.delete()
            return null
          }

          val cleanedName =
              sanitizeExportFilename(displayName).let { base ->
                if (base.lowercase().endsWith(".epub")) base else "$base.epub"
              }
          PendingExternalEpub(token = token, fileName = cleanedName, file = outFile)
        }
        .getOrNull()
  }
}

private class NyxenExportBridge(
    private val webViewProvider: () -> WebView?,
    private val onExportReady: (bytes: ByteArray, filename: String) -> Unit,
) {
  private val mainHandler = Handler(Looper.getMainLooper())

  @JavascriptInterface
  fun saveDataUrl(dataUrl: String?, filename: String?) {
    if (dataUrl.isNullOrBlank() || !dataUrl.startsWith("data:") || dataUrl.length > MAX_EXPORT_DATA_URL_CHARS) return
    mainHandler.post {
      val currentUrl = webViewProvider()?.url ?: return@post
      if (!currentUrl.startsWith("https://$ASSET_HOST/")) return@post
      val bytes = decodeDataUrlBytes(dataUrl) ?: return@post
      if (bytes.size > MAX_EXPORT_BYTES) return@post
      val safeName = sanitizeExportFilename(filename)
      onExportReady(bytes, safeName)
    }
  }
}

private class NyxenNavigationBridge(
    private val webViewProvider: () -> WebView?,
    private val onReaderActiveChanged: (Boolean) -> Unit,
    private val onKeepScreenOnChanged: (Boolean) -> Unit,
    private val onReaderAppReady: (WebView) -> Unit,
) {
  private val mainHandler = Handler(Looper.getMainLooper())

  @JavascriptInterface
  fun setReaderActive(active: Boolean) {
    mainHandler.post {
      val currentUrl = webViewProvider()?.url ?: return@post
      if (!currentUrl.startsWith("https://$ASSET_HOST/")) return@post
      onReaderActiveChanged(active)
    }
  }

  @JavascriptInterface
  fun setKeepScreenOn(enabled: Boolean) {
    mainHandler.post {
      val currentUrl = webViewProvider()?.url ?: return@post
      if (!currentUrl.startsWith("https://$ASSET_HOST/")) return@post
      onKeepScreenOnChanged(enabled)
    }
  }

  @JavascriptInterface
  fun notifyReaderReady() {
    mainHandler.post {
      val wv = webViewProvider() ?: return@post
      val currentUrl = wv.url ?: return@post
      if (!currentUrl.startsWith("https://$ASSET_HOST/")) return@post
      onReaderAppReady(wv)
    }
  }
}

@SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
@Composable
fun FullscreenWebViewScreen(
    url: String,
    onWebViewReady: (WebView?) -> Unit = {},
    onReaderActiveChanged: (Boolean) -> Unit = {},
    onKeepScreenOnChanged: (Boolean) -> Unit = {},
    onReaderAppReady: (WebView) -> Unit = {},
    externalEpubProvider: (String) -> PendingExternalEpub? = { null },
) {
  val context = LocalContext.current
  var webViewRef by remember { mutableStateOf<WebView?>(null) }
  var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
  var pendingExportBytes by remember { mutableStateOf<ByteArray?>(null) }
  var lastBackPressAt by remember { mutableLongStateOf(0L) }

  val filePickerLauncher =
      rememberLauncherForActivityResult(
          contract = ActivityResultContracts.StartActivityForResult()
      ) { result ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (callback == null) return@rememberLauncherForActivityResult

        val uris: Array<Uri>? =
            if (result.resultCode == Activity.RESULT_OK) {
              val data = result.data
              val clipData = data?.clipData
              if (clipData != null && clipData.itemCount > 0) {
                Array(clipData.itemCount) { index -> clipData.getItemAt(index).uri }
              } else {
                WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
              }
            } else {
              null
            }
        callback.onReceiveValue(uris)
      }

  val createDocumentLauncher =
      rememberLauncherForActivityResult(
          contract = ActivityResultContracts.CreateDocument("*/*")
      ) { targetUri ->
        val bytes = pendingExportBytes
        pendingExportBytes = null
        if (targetUri != null && bytes != null) {
          runCatching {
            context.contentResolver.openOutputStream(targetUri)?.use { stream ->
              stream.write(bytes)
              stream.flush()
            }
          }
        }
      }

  BackHandler(enabled = true) {
    val wv = webViewRef
    if (wv == null) {
      (context as? Activity)?.finish()
      return@BackHandler
    }

    wv.evaluateJavascript(
        "(function(){ return !!(window.__nyxenHandleNativeBack && window.__nyxenHandleNativeBack()); })();"
    ) { result ->
      if (result == "true") {
        lastBackPressAt = 0L
      } else if (wv.canGoBack()) {
        lastBackPressAt = 0L
        wv.goBack()
      } else {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackPressAt < EXIT_CONFIRM_WINDOW_MS) {
          (context as? Activity)?.finish()
        } else {
          lastBackPressAt = now
          wv.evaluateJavascript(
              "window.__nyxenShowToast && window.__nyxenShowToast('__EXIT_CONFIRM__', 2000);",
              null,
          )
        }
      }
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      pendingFileCallback?.onReceiveValue(null)
      pendingFileCallback = null
      pendingExportBytes = null
      onReaderActiveChanged(false)
      onWebViewReady(null)
      webViewRef?.apply {
        stopLoading()
        destroy()
      }
      webViewRef = null
    }
  }

  AndroidView(
      modifier = Modifier.fillMaxSize().testTag("main_webview"),
      factory = { viewContext ->
        WebView(viewContext).apply {
          layoutParams =
              ViewGroup.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT,
                  ViewGroup.LayoutParams.MATCH_PARENT,
              )
          setBackgroundColor(Color.parseColor("#121212"))
          overScrollMode = WebView.OVER_SCROLL_NEVER

          settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            allowContentAccess = true
            setGeolocationEnabled(false)
            @Suppress("DEPRECATION")
            saveFormData = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
              safeBrowsingEnabled = true
            }
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
          }

          addJavascriptInterface(
              NyxenExportBridge(
                  webViewProvider = { this },
                  onExportReady = { bytes, safeName ->
                    pendingExportBytes = bytes
                    createDocumentLauncher.launch(safeName)
                  },
              ),
              "NyxenAndroidExport",
          )

          addJavascriptInterface(
              NyxenNavigationBridge(
                  webViewProvider = { this },
                  onReaderActiveChanged = onReaderActiveChanged,
                  onKeepScreenOnChanged = onKeepScreenOnChanged,
                  onReaderAppReady = onReaderAppReady,
              ),
              "NyxenAndroidNav",
          )

          setDownloadListener { downloadUrl, _, contentDisposition, mimeType, _ ->
            if (downloadUrl.isNullOrBlank()) return@setDownloadListener
            val guessedName =
                sanitizeExportFilename(
                    URLUtil.guessFileName(downloadUrl, contentDisposition, mimeType)
                )
            when {
              downloadUrl.startsWith("data:") -> {
                if (downloadUrl.length > MAX_EXPORT_DATA_URL_CHARS) return@setDownloadListener
                val bytes = decodeDataUrlBytes(downloadUrl) ?: return@setDownloadListener
                if (bytes.size > MAX_EXPORT_BYTES) return@setDownloadListener
                pendingExportBytes = bytes
                createDocumentLauncher.launch(guessedName)
              }
              downloadUrl.startsWith("blob:https://$ASSET_HOST/") -> {
                val quotedUrl = JSONObject.quote(downloadUrl)
                val quotedName = JSONObject.quote(guessedName)
                val js =
                    """
                    (function(){
                      fetch($quotedUrl)
                        .then(function(r){ return r.blob(); })
                        .then(function(b){
                          var fr = new FileReader();
                          fr.onloadend = function(){
                            if (window.NyxenAndroidExport && typeof fr.result === 'string') {
                              window.NyxenAndroidExport.saveDataUrl(fr.result, $quotedName);
                            }
                          };
                          fr.readAsDataURL(b);
                        })
                        .catch(function(){});
                    })();
                    """.trimIndent()
                evaluateJavascript(js, null)
              }
              downloadUrl.startsWith("https://") -> {
                runCatching {
                  val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl)).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                  }
                  viewContext.startActivity(viewIntent)
                }
              }
            }
          }

          webChromeClient =
              object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?,
                ): Boolean {
                  pendingFileCallback?.onReceiveValue(null)
                  pendingFileCallback = filePathCallback

                  val intent =
                      runCatching {
                            fileChooserParams?.createIntent()?.apply {
                              if (
                                  fileChooserParams.mode ==
                                      FileChooserParams.MODE_OPEN_MULTIPLE
                              ) {
                                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                              }
                            }
                          }
                          .getOrNull()
                          ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            if (
                                fileChooserParams?.mode ==
                                    FileChooserParams.MODE_OPEN_MULTIPLE
                            ) {
                              putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                            }
                          }

                  val launched = runCatching { filePickerLauncher.launch(intent) }.isSuccess
                  if (!launched) {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = null
                  }
                  return launched
                }
              }

          webViewClient =
              object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                  val reqUrl = request?.url ?: return null
                  if (
                      reqUrl.scheme?.lowercase() != "https" ||
                          reqUrl.host?.lowercase() != ASSET_HOST
                  ) {
                    return null
                  }
                  val reqPath = reqUrl.path.orEmpty()
                  if (reqPath.startsWith(EXTERNAL_EPUB_PATH_PREFIX)) {
                    val token = reqPath.removePrefix(EXTERNAL_EPUB_PATH_PREFIX)
                    return openExternalEpubResponse(token, externalEpubProvider)
                  }
                  return openLocalAssetResponse(viewContext, reqPath)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                  val targetUri: Uri = request?.url ?: return true
                  val scheme = targetUri.scheme?.lowercase() ?: return true
                  val host = targetUri.host?.lowercase()

                  if (scheme == "https" && host == ASSET_HOST) {
                    return false
                  }
                  if (targetUri.toString() == "about:blank") {
                    return false
                  }

                  // Only permit external HTTP/HTTPS navigation triggered by a genuine user gesture in the main frame
                  if ((scheme == "https" || scheme == "http") && request.isForMainFrame && request.hasGesture()) {
                    runCatching {
                      val externalIntent = Intent(Intent.ACTION_VIEW, targetUri).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                      }
                      viewContext.startActivity(externalIntent)
                    }
                  }
                  return true
                }
              }

          loadUrl(url)
          webViewRef = this
          onWebViewReady(this)
        }
      },
      update = { webView ->
        webViewRef = webView
        onWebViewReady(webView)
      },
  )
}

private fun decodeDataUrlBytes(dataUrl: String): ByteArray? {
  val commaIdx = dataUrl.indexOf(',')
  if (commaIdx <= 0 || commaIdx >= dataUrl.length - 1) return null
  val header = dataUrl.substring(0, commaIdx).lowercase()
  val payload = dataUrl.substring(commaIdx + 1)
  return runCatching {
        if (header.contains(";base64")) {
          Base64.decode(payload, Base64.DEFAULT)
        } else {
          Uri.decode(payload).toByteArray(Charsets.UTF_8)
        }
      }
      .getOrNull()
}

private fun sanitizeExportFilename(rawName: String?): String {
  val cleaned =
      rawName
          ?.substringAfterLast('/')
          ?.substringAfterLast('\\')
          ?.replace(Regex("[^A-Za-z0-9._ -]"), "_")
          ?.trim()
          .orEmpty()
  return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") "nyxen_export" else cleaned
}

private fun openExternalEpubResponse(
    token: String,
    externalEpubProvider: (String) -> PendingExternalEpub?,
): WebResourceResponse {
  val isUuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
      .matches(token)
  val entry = if (isUuid) externalEpubProvider(token) else null
  val securityHeaders =
      mapOf(
          "Access-Control-Allow-Origin" to "https://$ASSET_HOST",
          "X-Content-Type-Options" to "nosniff",
          "Referrer-Policy" to "no-referrer",
          "Cache-Control" to "no-store",
      )
  if (entry == null || !entry.file.exists()) {
    return WebResourceResponse(
        "text/plain",
        "UTF-8",
        404,
        "Not Found",
        securityHeaders,
        ByteArrayInputStream(ByteArray(0)),
    )
  }
  val autoDeletingStream: InputStream =
      object : FilterInputStream(FileInputStream(entry.file)) {
        override fun close() {
          try {
            super.close()
          } finally {
            entry.file.delete()
          }
        }
      }
  return WebResourceResponse(
      "application/epub+zip",
      null,
      200,
      "OK",
      securityHeaders,
      autoDeletingStream,
  )
}

private fun openLocalAssetResponse(
    context: Context,
    rawPath: String?,
): WebResourceResponse? {
  val normalized = rawPath?.trimStart('/').orEmpty().ifEmpty { "index.html" }
  if (normalized.contains("..")) return null

  val assetManager = context.assets
  val resolvedPath =
      try {
        assetManager.open(normalized).close()
        normalized
      } catch (_: IOException) {
        if (!normalized.substringAfterLast('/', "").contains('.')) {
          "index.html"
        } else {
          return null
        }
      }

  return try {
    val stream = assetManager.open(resolvedPath)
    val mimeType = mimeTypeForPath(resolvedPath)
    val encoding = if (isTextMimeType(mimeType)) "UTF-8" else null
    WebResourceResponse(
        mimeType,
        encoding,
        200,
        "OK",
        mapOf(
            "Access-Control-Allow-Origin" to "https://$ASSET_HOST",
            "X-Content-Type-Options" to "nosniff",
            "Referrer-Policy" to "no-referrer",
            "Cache-Control" to "no-cache",
        ),
        stream,
    )
  } catch (_: IOException) {
    null
  }
}

private fun mimeTypeForPath(path: String): String {
  return when (path.substringAfterLast('.', "").lowercase()) {
    "html",
    "htm" -> "text/html"
    "js",
    "mjs" -> "application/javascript"
    "css" -> "text/css"
    "json" -> "application/json"
    "webmanifest" -> "application/manifest+json"
    "svg" -> "image/svg+xml"
    "png" -> "image/png"
    "jpg",
    "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "ico" -> "image/x-icon"
    "woff2" -> "font/woff2"
    "woff" -> "font/woff"
    "ttf" -> "font/ttf"
    "otf" -> "font/otf"
    else -> "application/octet-stream"
  }
}

private fun isTextMimeType(mimeType: String): Boolean {
  return mimeType.startsWith("text/") ||
      mimeType == "application/javascript" ||
      mimeType == "application/json" ||
      mimeType == "application/manifest+json" ||
      mimeType == "image/svg+xml"
}

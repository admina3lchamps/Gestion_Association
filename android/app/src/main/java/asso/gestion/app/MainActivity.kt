package asso.gestion.app

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.app.AlertDialog
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.io.FileOutputStream

/**
 * Application Android native de l'association.
 * Encapsule l'application web de l'association ([BuildConfig.APP_URL], adresse donnée à la construction) avec :
 * - conservation des cookies de session et de l'authentification Microsoft Entra ID ;
 * - ouverture directe des liens du mail récapitulatif (?ouvrir=presences, etc.) ;
 * - dépôt de fichiers / photos / CSV (SharePoint, Adhérents, CR, avatar) ;
 * - téléchargement des sauvegardes JSON et exports CSV (y compris liens blob:) ;
 * - gestion du geste retour Android qui ferme les fenêtres internes sans quitter l'application ;
 * - écran hors-ligne dédié avec bouton « Réessayer » ;
 * - notifications (voir [OrgNotifications]) : autorisation Android, jeton de l'appareil remis à la page web.
 *
 * Les noms par lesquels elle se fait connaître de la page (agent utilisateur, pont JavaScript, événements) sont
 * dans [OrgProtocol].
 */
class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var offlineView: LinearLayout

    private val appBaseUrl: String = BuildConfig.APP_URL.trimEnd('/')
    private val appHost: String = Uri.parse(appBaseUrl).host?.lowercase().orEmpty()
    private var lastLoadedUrl: String = appBaseUrl + BuildConfig.START_PATH
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    /** Réaffiche le message épinglé à chaque ouverture de l'application Android, même si le cookie JSESSIONID persiste. */
    private var resetPinnedOnLaunch: Boolean = true
    /** Hôte de la page affichée : le jeton de l'appareil n'est remis qu'aux pages de l'application de l'association. */
    @Volatile
    private var currentPageHost: String = ""

    /** Réponse à la demande d'autorisation des notifications : la page web est prévenue (Paramètres › Notifications). */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            OrgNotifications.checkNow(this)
        }
        notifyWebNotificationStatus()
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileCallback ?: return@registerForActivityResult
        pendingFileCallback = null
        val uris = mutableListOf<Uri>()
        if (result.resultCode == RESULT_OK) {
            val data = result.data
            val clipData = data?.clipData
            if (clipData != null) {
                for (i in 0 until clipData.itemCount) {
                    clipData.getItemAt(i)?.uri?.let { uris.add(it) }
                }
            } else {
                data?.data?.let { uris.add(it) }
            }
            // Photo prise avec l'appareil photo : aucun fichier renvoyé, la photo est dans le fichier temporaire prévu
            val photo = pendingCameraFile
            if (uris.isEmpty() && photo != null && photo.length() > 0) {
                uris.add(androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", photo))
            }
        }
        pendingCameraFile = null
        callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    /** Fichier temporaire où l'appareil photo écrit la photo demandée par un champ « image » de la page */
    private var pendingCameraFile: java.io.File? = null

    /** Indique si une application d'appareil photo du téléphone accepte de prendre une photo pour une autre application. */
    private fun canCapturePhoto(): Boolean {
        return Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(packageManager) != null
    }

    /** Prise d'une photo vers un fichier temporaire de l'application (anciennes photos supprimées) ; null sans appareil photo. */
    private fun cameraIntent(): Intent? {
        return try {
            val dir = java.io.File(cacheDir, "photos").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val file = java.io.File(dir, "photo-${System.currentTimeMillis()}.jpg")
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", file)
            val intent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                clipData = android.content.ClipData.newRawUri("", uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (intent.resolveActivity(packageManager) == null) {
                return null
            }
            pendingCameraFile = file
            intent
        } catch (e: Exception) {
            android.util.Log.w("OrgApp", "Fichier de la photo indisponible", e)
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        rootContainer = findViewById(R.id.rootContainer)
        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        offlineView = findViewById(R.id.offlineView)

        // Marges système (barre d'état, barre de navigation et clavier virtuel sur Android 15+)
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            WindowInsetsCompat.CONSUMED
        }

        findViewById<Button>(R.id.retryButton).setOnClickListener {
            if (isOnline()) {
                offlineView.visibility = View.GONE
                webView.visibility = View.VISIBLE
                webView.loadUrl(lastLoadedUrl)
            } else {
                Toast.makeText(this, R.string.offline_title, Toast.LENGTH_SHORT).show()
            }
        }

        // APK de test local : page inspectable depuis Chrome (chrome://inspect)
        WebView.setWebContentsDebuggingEnabled(BuildConfig.LOCAL_TEST)
        configureCookies()
        configureWebView()
        configureBackNavigation()
        OrgNotifications.schedule(this)
        OrgPush.syncToken(this)
        handleNotificationIntent(intent)

        val initialUrl = resolveIntentUrl(intent) ?: lastLoadedUrl
        lastLoadedUrl = initialUrl
        if (isOnline()) {
            webView.loadUrl(initialUrl)
        } else {
            showOfflineScreen()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
        val targetUrl = resolveIntentUrl(intent) ?: return
        lastLoadedUrl = targetUrl
        if (isOnline()) {
            offlineView.visibility = View.GONE
            webView.visibility = View.VISIBLE
            webView.loadUrl(targetUrl)
        }
    }

    override fun onResume() {
        super.onResume()
        val host = webView.url?.let { Uri.parse(it).host?.lowercase() }.orEmpty()
        if (host == appHost) {
            notifyWeb(OrgProtocol.EVENT_RESUME)
            // Retour des réglages du téléphone : l'autorisation des notifications a pu changer
            notifyWebNotificationStatus()
            OrgNotifications.checkNow(this)
        }
    }

    /** Notification ouverte : elle est terminée côté serveur (son lien est chargé par resolveIntentUrl). */
    private fun handleNotificationIntent(intent: Intent?) {
        val id = intent?.getLongExtra(OrgNotifications.EXTRA_NOTIFICATION_ID, -1) ?: -1
        if (id >= 0) {
            intent?.removeExtra(OrgNotifications.EXTRA_NOTIFICATION_ID)
            OrgNotifications.cancel(this, id)
            OrgNotifications.enqueueAction(this, id, "dismiss")
        }
    }

    private fun notifyWebNotificationStatus() {
        val host = webView.url?.let { Uri.parse(it).host?.lowercase() }.orEmpty()
        if (host == appHost) {
            notifyWeb(OrgProtocol.EVENT_NOTIFICATIONS)
        }
    }

    /** Prévient la page d'un événement de l'application (« org:resume », « org:notifications »). */
    private fun notifyWeb(event: String) {
        webView.evaluateJavascript(OrgProtocol.eventScript(event), null)
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        webView.destroy()
        super.onDestroy()
    }

    private fun configureCookies() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            userAgentString = userAgentString + " " + OrgProtocol.userAgentSuffix(BuildConfig.VERSION_NAME)
        }

        webView.addJavascriptInterface(AndroidDownloadBridge(), OrgProtocol.BRIDGE)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                return handleUriNavigation(request.url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                val host = url?.let { Uri.parse(it).host?.lowercase() }.orEmpty()
                currentPageHost = host
                if (host == appHost && resetPinnedOnLaunch) {
                    injectPinnedStartupHook()
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                val host = url?.let { Uri.parse(it).host?.lowercase() }.orEmpty()
                if (host == appHost) {
                    lastLoadedUrl = url ?: lastLoadedUrl
                    val restorePinned = resetPinnedOnLaunch
                    resetPinnedOnLaunch = false
                    injectClientHelpers(restorePinned)
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    showOfflineScreen()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback ?: return false

                val acceptTypes = fileChooserParams?.acceptTypes
                    ?.filter { it.isNotBlank() }
                    ?.toTypedArray()
                    ?: emptyArray()

                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (acceptTypes.size == 1 && acceptTypes[0].contains('/')) {
                        acceptTypes[0]
                    } else {
                        "*/*"
                    }
                    if (acceptTypes.size > 1 && acceptTypes.all { it.contains('/') }) {
                        putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes)
                    }
                    putExtra(
                        Intent.EXTRA_ALLOW_MULTIPLE,
                        fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                    )
                }

                pendingCameraFile = null
                val launchPicker = {
                    try {
                        fileChooserLauncher.launch(Intent.createChooser(intent, null))
                    } catch (_: ActivityNotFoundException) {
                        pendingFileCallback?.onReceiveValue(null)
                        pendingFileCallback = null
                    }
                }
                // Champ acceptant des images : choix explicite entre l'appareil photo et la galerie uniquement si le téléphone
                // dispose d'une application d'appareil photo compatible ; sinon ouverture directe de la galerie / des fichiers
                if (acceptTypes.any { it.startsWith("image/") } && canCapturePhoto()) {
                    var chosen = false
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(R.string.photo_source_title)
                        .setItems(arrayOf(getString(R.string.photo_source_camera), getString(R.string.photo_source_gallery))) { _, which ->
                            chosen = true
                            val camera = if (which == 0) cameraIntent() else null
                            if (camera != null) {
                                try {
                                    fileChooserLauncher.launch(camera)
                                } catch (_: ActivityNotFoundException) {
                                    pendingCameraFile = null
                                    launchPicker()
                                }
                            } else {
                                launchPicker()
                            }
                        }
                        .setOnDismissListener {
                            if (!chosen) {
                                pendingFileCallback?.onReceiveValue(null)
                                pendingFileCallback = null
                            }
                        }
                        .show()
                } else {
                    launchPicker()
                }
                return true
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (!isUserGesture || resultMsg == null) return false
                val tempWebView = WebView(this@MainActivity)
                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        v: WebView,
                        request: WebResourceRequest
                    ): Boolean {
                        val target = request.url
                        if (!handleUriNavigation(target)) {
                            webView.loadUrl(target.toString())
                        }
                        v.destroy()
                        return true
                    }
                }
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                downloadBlobFromPage(url, mimeType, URLUtil.guessFileName(url, contentDisposition, mimeType))
            } else {
                enqueueHttpDownload(url, userAgent, contentDisposition, mimeType)
            }
        }
    }

    /**
     * Geste / bouton retour Android : ferme d'abord les listes déroulantes, fenêtres modales
     * (dont « Mes tâches à venir »), menus, puis revient à l'Accueil avant de mettre l'application en arrière-plan.
     */
    private fun configureBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (offlineView.visibility == View.VISIBLE) {
                    moveTaskToBack(true)
                    return
                }
                val currentHost = webView.url?.let { Uri.parse(it).host?.lowercase() }.orEmpty()
                if (currentHost != appHost) {
                    if (webView.canGoBack()) {
                        webView.goBack()
                    } else {
                        moveTaskToBack(true)
                    }
                    return
                }
                val js = """
                    (function() {
                      if (document.querySelector('.ms-panel, .cp-panel')) {
                        document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
                        return 'closed';
                      }
                      var overlays = document.querySelectorAll('.user-pop, .notif-pop, .season-pop, .palette-wrap, .modal-backdrop');
                      if (overlays.length > 0) {
                        var top = overlays[overlays.length - 1];
                        var spb = top.querySelector('.sp-back-hook');
                        if (spb) { spb.click(); return 'closed'; }
                        var btn = top.querySelector('.modal-close, .overlay-close');
                        if (btn) { btn.click(); return 'closed'; }
                        var bd = document.querySelector('.menu-backdrop');
                        if (bd) { bd.click(); return 'closed'; }
                      }
                      // Documents : dossier parent ; Notes : retour à la liste des pages
                      var spm = document.querySelector('.main .sp-back-hook');
                      if (spm) { spm.click(); return 'closed'; }
                      var nb = document.querySelector('.notes-mobile-back button');
                      if (nb) { nb.click(); return 'closed'; }
                      // Depuis une rubrique : retour à l'Accueil avant de quitter l'application
                      if (location.hash && location.hash !== '#/home') { location.hash = '#/home'; return 'closed'; }
                      return 'root';
                    })();
                """.trimIndent()
                webView.evaluateJavascript(js) { res ->
                    if (res != "\"closed\"") {
                        moveTaskToBack(true)
                    }
                }
            }
        })
    }

    /**
     * Garde dans l'application le site de l'association et le parcours d'authentification Microsoft Entra ID ;
     * ouvre les liens externes (SharePoint, sites tiers, mailto:, tel:) dans l'application adaptée du téléphone.
     */
    private fun handleUriNavigation(uri: Uri?): Boolean {
        if (uri == null) return false
        val scheme = uri.scheme?.lowercase() ?: return true
        if (scheme != "https" && scheme != "http") {
            openExternalUri(uri)
            return true
        }
        val host = uri.host?.lowercase().orEmpty()
        if (isInternalOrAuthHost(host)) {
            return false
        }
        openExternalUri(uri)
        return true
    }

    private fun isInternalOrAuthHost(host: String): Boolean {
        if (host.isEmpty()) return false
        if (host == appHost) return true
        val authDomains = listOf(
            "login.microsoftonline.com",
            "login.live.com",
            "login.windows.net",
            "account.activedirectory.windowsazure.com",
            "autologon.microsoftazuread-sso.com",
            "device.login.microsoftonline.com",
            "aadcdn.msftauth.net",
            "aadcdn.msauth.net"
        )
        return authDomains.any { host == it || host.endsWith(".$it") }
    }

    private fun openExternalUri(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_app_found, Toast.LENGTH_SHORT).show()
        }
    }

    private fun resolveIntentUrl(intent: Intent?): String? {
        val data = intent?.data ?: return null
        val host = data.host?.lowercase().orEmpty()
        return if (data.scheme == "https" && host == appHost) data.toString() else null
    }

    private fun showOfflineScreen() {
        progressBar.visibility = View.GONE
        webView.visibility = View.GONE
        offlineView.visibility = View.VISIBLE
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Réactive le message épinglé lors du démarrage de l'application Android même si la session
     * JSESSIONID a été conservée sur l'appareil (y compris avant mise à jour du serveur).
     */
    private fun injectPinnedStartupHook() {
        val js = """
            (function() {
              window.__orgResetPinnedOnce = true;
              if (window.__orgPinnedHooked) return;
              window.__orgPinnedHooked = true;
              var origOpen = XMLHttpRequest.prototype.open;
              var origSend = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.open = function(method, url) {
                this.__orgUrl = String(url || '');
                return origOpen.apply(this, arguments);
              };
              XMLHttpRequest.prototype.send = function() {
                if (window.__orgResetPinnedOnce && this.__orgUrl && this.__orgUrl.indexOf('/api/messages/active') !== -1) {
                  this.addEventListener('readystatechange', function() {
                    if (this.readyState === 4 && this.status === 200 && window.__orgResetPinnedOnce) {
                      try {
                        var arr = JSON.parse(this.responseText);
                        if (Array.isArray(arr)) {
                          window.__orgResetPinnedOnce = false;
                          arr.forEach(function(m) { if (m && m.pinned) m.pinDismissed = false; });
                          var patched = JSON.stringify(arr);
                          Object.defineProperty(this, 'responseText', { configurable: true, get: function() { return patched; } });
                          Object.defineProperty(this, 'response', { configurable: true, get: function() { return patched; } });
                        }
                      } catch (e) {}
                    }
                  });
                }
                return origSend.apply(this, arguments);
              };
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    /**
     * Synchronise les couleurs de la barre d'état avec le thème choisi dans l'application web,
     * garantit l'affichage du message épinglé à l'ouverture et intercepte les exports CSV/JSON client.
     */
    private fun injectClientHelpers(restorePinned: Boolean) {
        val restoreFlag = if (restorePinned) "true" else "false"
        val js = """
            (function() {
              if ($restoreFlag) {
                setTimeout(function() {
                  if (window.__orgResetPinnedOnce === false || document.querySelector('.pinned-message')) return;
                  fetch('/api/messages/active', { credentials: 'same-origin' })
                    .then(function(r) { return r.ok ? r.json() : []; })
                    .then(function(list) {
                      if (!Array.isArray(list) || window.__orgResetPinnedOnce === false || document.querySelector('.pinned-message')) return;
                      window.__orgResetPinnedOnce = false;
                      var pm = list.find(function(m) { return m && m.pinned; });
                      var topbar = document.querySelector('header.topbar');
                      if (!pm || !topbar || !topbar.parentNode) return;
                      var bar = document.createElement('div');
                      bar.className = 'pinned-message';
                      bar.setAttribute('role', 'status');
                      var icon = document.createElement('span');
                      icon.className = 'pinned-icon';
                      icon.textContent = '📌';
                      var text = document.createElement('div');
                      text.className = 'pinned-text';
                      var strong = document.createElement('strong');
                      strong.textContent = pm.title || '';
                      text.appendChild(strong);
                      if (pm.body) {
                        var body = document.createElement('span');
                        body.className = 'pinned-body';
                        body.textContent = ' — ' + pm.body;
                        text.appendChild(body);
                      }
                      var closeBtn = document.createElement('button');
                      closeBtn.type = 'button';
                      closeBtn.className = 'pinned-close';
                      closeBtn.title = 'Fermer ce message';
                      closeBtn.setAttribute('aria-label', 'Fermer ce message');
                      closeBtn.textContent = '✕';
                      closeBtn.addEventListener('click', function() {
                        bar.remove();
                        document.documentElement.style.setProperty('--pinned-h', '0px');
                        var m = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
                        var headers = m ? { 'X-XSRF-TOKEN': decodeURIComponent(m[1]) } : {};
                        fetch('/api/messages/' + encodeURIComponent(pm.id) + '/dismiss?kind=pinned', {
                          method: 'POST', credentials: 'same-origin', headers: headers
                        }).catch(function() {});
                      });
                      bar.appendChild(icon);
                      bar.appendChild(text);
                      bar.appendChild(closeBtn);
                      topbar.parentNode.insertBefore(bar, topbar.nextSibling);
                    }).catch(function() {});
                }, 1500);
              }
              if (window.__orgAndroidReady) return;
              window.__orgAndroidReady = true;

              function syncTheme() {
                try {
                  var meta = document.querySelector('meta[name="theme-color"]');
                  var color = meta ? meta.getAttribute('content') : '';
                  var dark = document.documentElement.classList.contains('dark');
                  if (window.${OrgProtocol.BRIDGE} && window.${OrgProtocol.BRIDGE}.onThemeChanged) {
                    window.${OrgProtocol.BRIDGE}.onThemeChanged(color || '', dark);
                  }
                } catch (e) {}
              }
              syncTheme();
              new MutationObserver(syncTheme).observe(document.documentElement, { attributes: true, attributeFilter: ['class'] });
              new MutationObserver(syncTheme).observe(document.head, { subtree: true, childList: true, attributes: true });

              document.addEventListener('click', function(ev) {
                var a = ev.target && ev.target.closest ? ev.target.closest('a[download]') : null;
                if (!a || !a.href || a.href.indexOf('blob:') !== 0) return;
                ev.preventDefault();
                var name = a.getAttribute('download') || 'export.csv';
                fetch(a.href).then(function(r) { return r.blob(); }).then(function(blob) {
                  var reader = new FileReader();
                  reader.onloadend = function() {
                    var res = String(reader.result || '');
                    var comma = res.indexOf(',');
                    if (comma > 0 && window.${OrgProtocol.BRIDGE}) {
                      window.${OrgProtocol.BRIDGE}.saveBase64File(res.substring(comma + 1), blob.type || 'text/csv', name);
                    }
                  };
                  reader.readAsDataURL(blob);
                });
              }, true);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun downloadBlobFromPage(blobUrl: String, mimeType: String?, fallbackName: String) {
        val safeUrl = blobUrl.replace("\\", "\\\\").replace("'", "\\'")
        val safeMime = (mimeType ?: "application/octet-stream").replace("'", "")
        val safeName = fallbackName.replace("'", "")
        val js = """
            fetch('$safeUrl').then(function(r) { return r.blob(); }).then(function(blob) {
              var reader = new FileReader();
              reader.onloadend = function() {
                var res = String(reader.result || '');
                var comma = res.indexOf(',');
                if (comma > 0 && window.${OrgProtocol.BRIDGE}) {
                  window.${OrgProtocol.BRIDGE}.saveBase64File(res.substring(comma + 1), blob.type || '$safeMime', '$safeName');
                }
              };
              reader.readAsDataURL(blob);
            });
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun enqueueHttpDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                addRequestHeader("User-Agent", userAgent)
                setTitle(fileName)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            openExternalUri(Uri.parse(url))
        }
    }

    private fun applySystemBarColors(cssColor: String, isDark: Boolean) {
        val parsed = parseCssColor(cssColor) ?: Color.parseColor(if (isDark) "#0D1117" else "#FFFFFF")
        rootContainer.setBackgroundColor(parsed)
        @Suppress("DEPRECATION")
        window.statusBarColor = parsed
        @Suppress("DEPRECATION")
        window.navigationBarColor = parsed
        val luminance = (0.299 * Color.red(parsed) + 0.587 * Color.green(parsed) + 0.114 * Color.blue(parsed)) / 255.0
        val lightBars = luminance > 0.55
        WindowInsetsControllerCompat(window, rootContainer).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    private fun parseCssColor(raw: String): Int? {
        val value = raw.trim()
        if (value.startsWith("#")) {
            return runCatching { Color.parseColor(value) }.getOrNull()
        }
        val rgb = Regex("""rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)""").find(value) ?: return null
        val (r, g, b) = rgb.destructured
        return Color.rgb(
            r.toInt().coerceIn(0, 255),
            g.toInt().coerceIn(0, 255),
            b.toInt().coerceIn(0, 255)
        )
    }

    inner class AndroidDownloadBridge {
        /** « granted », « prompt » (jamais demandé) ou « denied » */
        @JavascriptInterface
        fun notificationsStatus(): String = OrgNotifications.status(this@MainActivity)

        /** Demande l'autorisation Android (13+) ; la page est prévenue par l'événement « org:notifications ». */
        @JavascriptInterface
        fun requestNotifications() {
            runOnUiThread {
                val currentHost = webView.url?.let { Uri.parse(it).host?.lowercase() }.orEmpty()
                if (currentHost != appHost) return@runOnUiThread
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    OrgNotifications.status(this@MainActivity) != "granted"
                ) {
                    OrgNotifications.markPermissionAsked(this@MainActivity)
                    notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    notifyWebNotificationStatus()
                }
            }
        }

        /** Réglages Android des notifications de l'application (autorisation refusée ou bloquée). */
        @JavascriptInterface
        fun openNotificationSettings() {
            runOnUiThread {
                val settings = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                try {
                    startActivity(settings)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, R.string.no_app_found, Toast.LENGTH_SHORT).show()
                }
            }
        }

        /** Jeton de l'appareil, remis uniquement aux pages de l'application de l'association (vide sinon). */
        @JavascriptInterface
        fun deviceToken(): String =
            if (currentPageHost == appHost) OrgNotifications.deviceToken(this@MainActivity) else ""

        @JavascriptInterface
        fun deviceLabel(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(120)

        /** Appareil tout juste enregistré : le serveur reçoit son jeton de push et est interrogé tout de suite. */
        @JavascriptInterface
        fun checkNotificationsNow() {
            if (currentPageHost == appHost) {
                OrgPush.syncToken(this@MainActivity, force = true)
                OrgNotifications.checkNow(this@MainActivity)
            }
        }

        /** Vrai si cette version reçoit les notifications immédiatement (push Firebase compilé dans l'application). */
        @JavascriptInterface
        fun pushSupported(): Boolean = OrgPush.enabled

        @JavascriptInterface
        fun onThemeChanged(cssColor: String, isDark: Boolean) {
            runOnUiThread {
                val currentHost = webView.url?.let { Uri.parse(it).host?.lowercase() }.orEmpty()
                if (currentHost == appHost) {
                    applySystemBarColors(cssColor, isDark)
                }
            }
        }

        @JavascriptInterface
        fun saveBase64File(base64Data: String, mimeType: String, rawFileName: String) {
            if (base64Data.length > 34_000_000) return
            runOnUiThread {
                val currentHost = webView.url?.let { Uri.parse(it).host?.lowercase() }.orEmpty()
                if (currentHost != appHost) return@runOnUiThread

                val cleanName = File(rawFileName).name
                    .replace(Regex("""[^\p{L}\p{N}._\- ()]"""), "_")
                    .ifBlank { "export.csv" }

                runCatching {
                    val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                    val safeMime = mimeType.ifBlank { "application/octet-stream" }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, cleanName)
                            put(MediaStore.Downloads.MIME_TYPE, safeMime)
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        val resolver = contentResolver
                        val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: error("insert failed")
                        resolver.openOutputStream(itemUri)?.use { it.write(bytes) }
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(itemUri, values, null, null)
                    } else {
                        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        dir.mkdirs()
                        FileOutputStream(File(dir, cleanName)).use { it.write(bytes) }
                    }
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.download_saved, cleanName),
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure {
                    Toast.makeText(this@MainActivity, R.string.download_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

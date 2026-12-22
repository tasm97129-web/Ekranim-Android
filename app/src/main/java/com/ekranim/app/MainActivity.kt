package com.ekranim.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingWebPermission: PermissionRequest? = null
    private val siteUrl = "https://tasm97129-web.github.io/Ekran-m22/"

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val svcIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, svcIntent)
            runOnUiThread {
                webView.evaluateJavascript("window.__ekranimOnCaptureStarted && window.__ekranimOnCaptureStarted();", null)
            }
        } else {
            runOnUiThread {
                webView.evaluateJavascript("window.__ekranimOnCaptureDenied && window.__ekranimOnCaptureDenied();", null)
            }
        }
    }

    private val runtimePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        pendingWebPermission?.let { req ->
            req.grant(req.resources)
            pendingWebPermission = null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.setBackgroundColor(0xFF09090B.toInt())
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.userAgentString = settings.userAgentString.replace("; wv", "")

        webView.addJavascriptInterface(AndroidBridge(), "EkranimAndroid")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectDisplayMediaBridge()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val needed = mutableListOf<String>()
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        needed.add(Manifest.permission.CAMERA)
                    }
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        needed.add(Manifest.permission.RECORD_AUDIO)
                    }
                    if (needed.isNotEmpty()) {
                        pendingWebPermission = request
                        runtimePermissionsLauncher.launch(needed.toTypedArray())
                    } else {
                        request.grant(request.resources)
                    }
                }
            }
        }

        ScreenCaptureService.onFrameReady = { b64, w, h ->
            runOnUiThread {
                if (::webView.isInitialized) {
                    webView.evaluateJavascript(
                        "window.__ekranimPushFrame && window.__ekranimPushFrame('$b64', $w, $h);",
                        null
                    )
                }
            }
        }

        ScreenCaptureService.onCaptureStopped = {
            runOnUiThread {
                if (::webView.isInitialized) {
                    webView.evaluateJavascript(
                        "window.__ekranimOnCaptureStopped && window.__ekranimOnCaptureStopped();",
                        null
                    )
                }
            }
        }

        requestNotificationPermissionIfNeeded()
        webView.loadUrl(siteUrl)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runtimePermissionsLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
        }
    }

    private fun injectDisplayMediaBridge() {
        val js = """
            (function() {
              if (window.__ekranimBridgeInstalled) return;
              window.__ekranimBridgeInstalled = true;

              const canvas = document.createElement('canvas');
              canvas.width = 960;
              canvas.height = 540;
              const ctx = canvas.getContext('2d');
              const img = new Image();
              let pendingResolve = null;
              let pendingReject = null;
              let activeStream = null;

              img.onload = function() {
                if (canvas.width !== img.naturalWidth || canvas.height !== img.naturalHeight) {
                  canvas.width = img.naturalWidth || 960;
                  canvas.height = img.naturalHeight || 540;
                }
                ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
              };

              window.__ekranimPushFrame = function(b64, w, h) {
                img.src = 'data:image/jpeg;base64,' + b64;
              };

              window.__ekranimOnCaptureStarted = function() {
                if (!pendingResolve) return;
                const resolve = pendingResolve;
                pendingResolve = null;
                pendingReject = null;
                const stream = canvas.captureStream(12);
                activeStream = stream;
                const track = stream.getVideoTracks()[0];
                if (track) {
                  const origStop = track.stop.bind(track);
                  track.stop = function() {
                    try { window.EkranimAndroid.stopScreenCapture(); } catch (e) {}
                    origStop();
                  };
                }
                resolve(stream);
              };

              window.__ekranimOnCaptureDenied = function() {
                if (!pendingReject) return;
                const reject = pendingReject;
                pendingResolve = null;
                pendingReject = null;
                reject(new DOMException('Ekran paylaşımı izni reddedildi.', 'NotAllowedError'));
              };

              window.__ekranimOnCaptureStopped = function() {
                if (activeStream) {
                  activeStream.getTracks().forEach(t => {
                    try { t.stop(); } catch (e) {}
                  });
                  activeStream = null;
                }
              };

              if (!navigator.mediaDevices) navigator.mediaDevices = {};
              navigator.mediaDevices.getDisplayMedia = function() {
                return new Promise(function(resolve, reject) {
                  pendingResolve = resolve;
                  pendingReject = reject;
                  window.EkranimAndroid.startScreenCapture();
                });
              };
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun startScreenCapture() {
            runOnUiThread {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }

        @JavascriptInterface
        fun stopScreenCapture() {
            val stopIntent = Intent(this@MainActivity, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_STOP
            }
            startService(stopIntent)
        }
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        ScreenCaptureService.onFrameReady = null
        ScreenCaptureService.onCaptureStopped = null
        super.onDestroy()
    }
}

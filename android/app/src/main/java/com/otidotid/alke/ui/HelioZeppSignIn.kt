package com.otidotid.alke.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.openstrap.app.zepp.BoundDevice
import com.otidotid.alke.helio.TrexIdentity
import org.openstrap.app.zepp.ZeppCloud

/** User-initiated sign-in on Zepp's own web page, based on pinned Unstrap ZeppSignIn.
 * The password stays on that page; the account session is not persisted by ALKE.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun HelioZeppSignIn(onDismiss: () -> Unit, onSelect: (BoundDevice) -> Unit) {
    var ready by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf<List<BoundDevice>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    val cookies = remember { CookieManager.getInstance() }
    fun clearSession() { cookies.removeAllCookies(null); cookies.flush() }
    DisposableEffect(Unit) { onDispose { clearSession() } }
    LaunchedEffect(attempt) {
        ready = false
        failure = null
        devices = null
        fetching = false
        cookies.removeAllCookies { ready = true }
        cookies.flush()
    }
    LaunchedEffect(ready, attempt) {
        if (!ready) return@LaunchedEffect
        while (failure == null && devices == null) {
            val session = ZeppCloud.sessionFromCookies(ZeppCloud.COOKIE_URLS.mapNotNull { cookies.getCookie(it) }.joinToString("; "))
            if (session != null) {
                fetching = true
                try {
                    val result = ZeppCloud.listDevices(session, null)
                    devices = result.devices.filter { TrexIdentity.acceptsSource(it.deviceSource) && it.authKey != null && it.bindingStatus == 1 }
                    if (devices.isNullOrEmpty()) failure = "No bound T-Rex Ultra 2 with a usable key found in this account."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { failure = "Could not retrieve T-Rex from Zepp. Check account and connection, then retry." }
                finally { fetching = false; clearSession() }
                break
            }
            delay(1000)
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Sign in with Zepp", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Text("Use the Zepp account that already owns your T-Rex Ultra 2. Your password stays on Zepp's page. ALKE saves only the device key after you confirm.")
                val error = failure
                val found = devices
                when {
                    error != null -> {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { attempt++ }) { Text("Retry sign-in") }
                        Text("Email/password accounts are supported. Google or Apple sign-in may be blocked in the embedded browser; use your linked Zepp email or enter the key manually.")
                    }
                    found != null -> {
                        Text("Select your T-Rex Ultra 2")
                        found.forEach { device ->
                            OutlinedButton(onClick = { onSelect(device) }, modifier = Modifier.fillMaxWidth()) {
                                Text("T-Rex Ultra 2 · " + device.macAddress.takeLast(5) + " · Key found")
                            }
                        }
                    }
                    fetching || !ready -> {
                        CircularProgressIndicator()
                        Text(if (fetching) "Finding your T-Rex Ultra 2…" else "Opening Zepp…")
                    }
                    else -> key(attempt) {
                        AndroidView(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            factory = { context ->
                                WebView(context).apply {
                                    layoutParams = android.view.ViewGroup.LayoutParams(-1, -1)
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.setSupportMultipleWindows(false)
                                    cookies.setAcceptCookie(true)
                                    cookies.setAcceptThirdPartyCookies(this, true)
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                            if (!request.isForMainFrame) return false
                                            val url = request.url
                                            val host = url.host.orEmpty().lowercase()
                                            val trusted = url.scheme == "https" && (host == "zepp.com" || host.endsWith(".zepp.com") || host == "huami.com" || host.endsWith(".huami.com"))
                                            if (!trusted) failure = "External sign-in is not supported here. Use your linked Zepp email or manual key."
                                            return !trusted
                                        }
                                    }
                                    loadUrl(ZeppCloud.SIGN_IN_URL)
                                }
                            },
                            onRelease = { it.stopLoading(); it.destroy() }
                        )
                    }
                }
            }
        }
    }
}

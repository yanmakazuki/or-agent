package dev.oragent.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.oragent.app.bridge.LocationPermissionGate
import dev.oragent.app.ui.ChatScreen
import dev.oragent.app.ui.ChatViewModel
import dev.oragent.app.ui.OpenRouterTheme
import dev.oragent.app.ui.ThemeMode
import dev.oragent.app.ui.extractSharedImageUris
import dev.oragent.app.ui.extractSharedText
import dev.oragent.app.ui.resolveStrings

class MainActivity : ComponentActivity() {
    private val chatViewModel: ChatViewModel by viewModels {
        ChatViewModel.factory(applicationContext)
    }

    private var locationPermissionCallback: ((Map<String, Boolean>) -> Unit)? = null

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val callback = locationPermissionCallback
        locationPermissionCallback = null
        callback?.invoke(results)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LocationPermissionGate.attach { permissions, callback ->
            locationPermissionCallback = callback
            locationPermissionLauncher.launch(permissions)
        }
        if (savedInstanceState == null) {
            handleShareIntent(intent)
        }
        enableEdgeToEdge()
        setContent {
            val state by chatViewModel.uiState.collectAsStateWithLifecycle()

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> chatViewModel.setAppForeground(true)
                        Lifecycle.Event.ON_PAUSE -> chatViewModel.setAppForeground(false)
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val darkTheme = state.themeMode == ThemeMode.DARK
            val strings = resolveStrings(state.language)

            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                )
            }

            OpenRouterTheme(darkTheme = darkTheme) {
                ChatScreen(viewModel = chatViewModel, strings = strings)
            }
        }
    }

    override fun onDestroy() {
        LocationPermissionGate.detach()
        locationPermissionCallback?.invoke(emptyMap())
        locationPermissionCallback = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val sharedText = extractSharedText(intent, this)
        val sharedImages = extractSharedImageUris(intent)
        if (sharedText != null) {
            chatViewModel.receiveSharedText(sharedText)
        }
        if (sharedImages.isNotEmpty()) {
            // Read immediately while the temporary FLAG_GRANT_READ_URI_PERMISSION grant is still valid.
            chatViewModel.attachImageUris(sharedImages, this, fromShareIntent = true)
        }
        if (sharedText == null && sharedImages.isEmpty()) return
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_SUBJECT)
        // Do not clear clipData synchronously before the async read starts; action = null prevents re-triggering.
        intent.action = null
    }
}

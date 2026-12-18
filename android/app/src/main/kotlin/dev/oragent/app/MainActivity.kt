package dev.oragent.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.os.ConfigurationCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.oragent.app.bridge.RuntimePermissionGate
import dev.oragent.app.ui.ChatScreen
import dev.oragent.app.ui.ChatViewModel
import dev.oragent.app.ui.OpenRouterTheme
import dev.oragent.app.ui.ThemeMode
import dev.oragent.app.ui.resolveStrings
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var pendingPermissionCallback: ((Map<String, Boolean>) -> Unit)? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        pendingPermissionCallback?.invoke(results)
        pendingPermissionCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        RuntimePermissionGate.attach { permissions, onResult ->
            pendingPermissionCallback = onResult
            permissionLauncher.launch(permissions)
        }

        enableEdgeToEdge()
        setContent {
            val vm: ChatViewModel = viewModel(
                factory = ChatViewModel.factory(applicationContext),
            )
            val state by vm.uiState.collectAsStateWithLifecycle()

            val systemInDark = isSystemInDarkTheme()
            val darkTheme = when (state.themeMode) {
                ThemeMode.SYSTEM -> systemInDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            val configuration = LocalConfiguration.current
            val systemLang = ConfigurationCompat.getLocales(configuration)[0]?.language
                ?: Locale.getDefault().language
            val strings = resolveStrings(state.language, systemLang)

            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                )
            }

            OpenRouterTheme(darkTheme = darkTheme) {
                ChatScreen(viewModel = vm, strings = strings)
            }
        }
    }

    override fun onDestroy() {
        RuntimePermissionGate.detach()
        super.onDestroy()
    }
}

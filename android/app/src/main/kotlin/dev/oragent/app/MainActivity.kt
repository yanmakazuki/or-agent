package dev.oragent.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.oragent.app.ui.ChatScreen
import dev.oragent.app.ui.ChatViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                val vm: ChatViewModel = viewModel(
                    factory = ChatViewModel.factory(applicationContext),
                )
                ChatScreen(viewModel = vm)
            }
        }
    }
}

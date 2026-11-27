package ro.arhideea.desfasurata

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Orientation.start(applicationContext)
        val session = Session(applicationContext).apply { load() }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var screen by remember { mutableStateOf("camera") }
                // bumped whenever the session changes, so screens recompose
                var version by remember { mutableIntStateOf(0) }
                val changed: () -> Unit = { session.save(); version++ }
                when (screen) {
                    "camera" -> CameraScreen(session, version, changed, onEdit = { screen = "editor" })
                    else -> {
                        BackHandler { screen = "camera" }
                        EditorScreen(session, version, changed, onBack = { screen = "camera" })
                    }
                }
            }
        }
    }
}

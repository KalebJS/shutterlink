package net.cheeseverse.shutterlink

import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.ui.ShutterlinkApp
import net.cheeseverse.shutterlink.ui.theme.ShutterlinkTheme

class MainActivity : ComponentActivity() {
    private lateinit var container: AppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as ShutterlinkApplication).container
        enableEdgeToEdge()
        setContent {
            ShutterlinkTheme {
                ShutterlinkApp(container)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::container.isInitialized) container.onAppForeground()
    }

    /** Preserves Shutterlink's remote shutter: volume up/down fires the camera while connected. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val isVolume = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (isVolume && ::container.isInitialized && container.cameraRepository.isConnected) {
            lifecycleScope.launch {
                val result = container.cameraRepository.capturePhoto()
                val message = if (result.isSuccess) {
                    "Shutter released. Refresh the gallery to see new photos."
                } else {
                    "Shutter failed: ${result.exceptionOrNull()?.message ?: "camera did not answer"}"
                }
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

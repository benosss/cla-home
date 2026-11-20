package app.clahome.media

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

/**
 * Spotify sign-in (owner: media builder). Stub: the real one hosts a WebView on accounts.spotify.com
 * and catches the clahome://callback redirect inside it.
 */
class SpotifyAuthActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF060608))
                    .clickable { finish() },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = "Spotify sign-in is not available yet",
                    style = TextStyle(color = Color.White, fontSize = 24.sp),
                )
            }
        }
    }
}

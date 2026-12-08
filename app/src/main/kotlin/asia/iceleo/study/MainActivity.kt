package asia.iceleo.study

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import asia.iceleo.study.ui.StudyApp
import asia.iceleo.study.ui.ZhixueTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ZhixueTheme {
                StudyApp()
            }
        }
    }
}

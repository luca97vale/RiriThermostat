package it.riri.thermostat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import it.riri.thermostat.ui.RiriRoot
import it.riri.thermostat.ui.theme.RiriTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as RiriApplication).container
        setContent {
            RiriTheme {
                RiriRoot(container)
            }
        }
    }
}

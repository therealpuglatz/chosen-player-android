package com.chosenplayer.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.chosenplayer.tv.ui.ChosenPlayerAppRoot
import com.chosenplayer.tv.ui.theme.ChosenPlayerTheme

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by viewModel.ui.collectAsState()
            val layoutDir = if (state.language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr

            BackHandler(enabled = state.isFullscreen) {
                viewModel.setFullscreen(false)
            }

            CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
                ChosenPlayerTheme {
                    ChosenPlayerAppRoot(vm = viewModel)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.player.exoPlayer.pause()
    }
}

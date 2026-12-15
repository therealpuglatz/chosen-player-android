package com.chosenplayer.tv

import android.app.PictureInPictureParams
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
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
        // Fix #7: Prevent Android TV screensaver/sleep at all times while Chosen Player is active
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        vm.onRequestPip = { enterPipIfSupported() }
        setContent {
            val state by viewModel.ui.collectAsState()
            val layoutDir = if (state.language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr

            // Fix #3: Intercept Back press cleanly — exit fullscreen first, otherwise ask "Exit Chosen Player? Yes/No"
            BackHandler(enabled = true) {
                when {
                    state.isFullscreen -> viewModel.setFullscreen(false)
                    state.showExitDialog -> viewModel.dismissExitDialog()
                    else -> viewModel.requestExitDialog()
                }
            }

            CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
                ChosenPlayerTheme(themeId = state.themeId) {
                    ChosenPlayerAppRoot(
                        vm = viewModel,
                        onConfirmExit = { finish() }
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.player.exoPlayer.pause()
    }
}

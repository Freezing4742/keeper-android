package com.librecrate.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.librecrate.app.data.AppPreferencesStore
import com.librecrate.app.keeper.KeeperRoot
import com.librecrate.app.keeper.KeeperTheme

/** «Хранитель»: интерфейс keeper поверх ядра LibreCrate. FragmentActivity нужна для окна отпечатка. */
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        updateScreenCaptureFlag()
        setContent { KeeperTheme { KeeperRoot() } }
    }

    override fun onResume() {
        super.onResume()
        updateScreenCaptureFlag()
    }

    private fun updateScreenCaptureFlag() {
        if (AppPreferencesStore.isScreenshotsEnabled(this)) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

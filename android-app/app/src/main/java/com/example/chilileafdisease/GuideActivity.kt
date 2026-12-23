package com.example.chilileafdisease

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.example.chilileafdisease.domain.NavigationGuard
import com.example.chilileafdisease.ui.ChiliLeafTheme
import com.example.chilileafdisease.ui.GuideScreen
import com.example.chilileafdisease.ui.GuideViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class GuideActivity : ComponentActivity() {

    private val viewModel: GuideViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ChiliLeafTheme {
                GuideScreen(
                    viewModel = viewModel,
                    onBack = { finish() },
                    onNavigate = { route -> navigateTo(route) }
                )
            }
        }
    }

    private fun navigateTo(route: NavigationGuard.Route) {
        when (route) {
            NavigationGuard.Route.HOME -> {
                startActivity(
                    Intent(this, HomeActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                )
                finish()
            }
            NavigationGuard.Route.DETECT -> {
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                )
                finish()
            }
            NavigationGuard.Route.HISTORY -> {
                startActivity(
                    Intent(this, HistoryActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                )
                finish()
            }
            NavigationGuard.Route.GUIDE -> Unit
        }
    }
}

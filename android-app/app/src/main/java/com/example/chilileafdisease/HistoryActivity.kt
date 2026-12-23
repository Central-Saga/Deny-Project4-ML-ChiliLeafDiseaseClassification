package com.example.chilileafdisease

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.example.chilileafdisease.domain.NavigationGuard
import com.example.chilileafdisease.ui.ChiliLeafTheme
import com.example.chilileafdisease.ui.HistoryScreen
import com.example.chilileafdisease.ui.HistoryViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class HistoryActivity : ComponentActivity() {

    private val viewModel: HistoryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ChiliLeafTheme {
                HistoryScreen(
                    viewModel = viewModel,
                    onStartDetect = { openDetectionPage() },
                    onStatusMessage = { msg ->
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    },
                    onNavigate = { route -> navigateTo(route) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshHistory()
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
            NavigationGuard.Route.DETECT -> openDetectionPage()
            NavigationGuard.Route.HISTORY -> Unit
            NavigationGuard.Route.GUIDE -> {
                startActivity(Intent(this, GuideActivity::class.java))
                finish()
            }
        }
    }

    private fun openDetectionPage() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
        finish()
    }
}

package com.example.chilileafdisease

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.example.chilileafdisease.ui.ChiliLeafTheme
import com.example.chilileafdisease.ui.HomeScreen
import com.example.chilileafdisease.ui.HomeViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class HomeActivity : ComponentActivity() {

    private val viewModel: HomeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ChiliLeafTheme {
                HomeScreen(
                    viewModel = viewModel,
                    onOpenDetect = { startActivity(Intent(this, MainActivity::class.java)) },
                    onOpenHistory = { startActivity(Intent(this, HistoryActivity::class.java)) },
                    onOpenGuide = { startActivity(Intent(this, GuideActivity::class.java)) },
                    onAlreadyHome = {
                        Toast.makeText(
                            this,
                            "Kamu sudah berada di Beranda",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSummary()
    }
}

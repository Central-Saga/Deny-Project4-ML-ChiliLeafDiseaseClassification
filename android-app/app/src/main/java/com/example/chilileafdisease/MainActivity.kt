package com.example.chilileafdisease

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.example.chilileafdisease.core.DiagnosticRedactor
import com.example.chilileafdisease.domain.NavigationGuard
import com.example.chilileafdisease.ui.ChiliLeafTheme
import com.example.chilileafdisease.ui.InspectionScreen
import com.example.chilileafdisease.ui.InspectionViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: InspectionViewModel by viewModels()

    private val galleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.classifyImage(uri)
        } else {
            val message = "Pemilihan gambar dibatalkan."
            viewModel.onActionCancelled(message)
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        val uri = viewModel.pendingCameraUri
        viewModel.pendingCameraUri = null
        if (success && uri != null) {
            viewModel.classifyImage(uri)
        } else {
            val message = "Pengambilan foto dibatalkan."
            viewModel.onActionCancelled(message)
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("pending_camera_uri")?.let {
            if (viewModel.pendingCameraUri == null) {
                viewModel.pendingCameraUri = Uri.parse(it)
            }
        }

        setContent {
            ChiliLeafTheme {
                InspectionScreen(
                    viewModel = viewModel,
                    onPickGallery = { launchGallery() },
                    onTakePhoto = { launchCamera() },
                    onNavigate = { route -> navigateTo(route) }
                )
            }
        }
    }

    private fun launchGallery() {
        try {
            galleryLauncher.launch("image/*")
        } catch (_: Exception) {
            val message = "Galeri tidak dapat dibuka. Silakan coba kembali."
            viewModel.onActionCancelled(message)
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchCamera() {
        lifecycleScope.launch {
            try {
                val photoUri = viewModel.createTempCameraUri()
                cameraLauncher.launch(photoUri)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val message = "Gagal membuka kamera. Periksa akses kamera dan coba kembali."
                viewModel.onCameraLaunchError(message, DiagnosticRedactor.sanitizeForUi(e))
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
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
            NavigationGuard.Route.DETECT -> Unit
            NavigationGuard.Route.HISTORY -> {
                startActivity(Intent(this, HistoryActivity::class.java))
                finish()
            }
            NavigationGuard.Route.GUIDE -> {
                startActivity(Intent(this, GuideActivity::class.java))
                finish()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pending_camera_uri", viewModel.pendingCameraUri?.toString())
        super.onSaveInstanceState(outState)
    }
}

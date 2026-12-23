package com.example.chilileafdisease

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.chilileafdisease.ui.ChiliBottomNavigationBar
import com.example.chilileafdisease.ui.ChiliColors
import com.example.chilileafdisease.ui.ChiliLeafTheme
import com.example.chilileafdisease.ui.ChiliTopBrandingHeader
import com.example.chilileafdisease.ui.DiseaseReferenceGrid
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: InspectionViewModel by lazy {
        ViewModelProvider(this)[InspectionViewModel::class.java]
    }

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
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                DetectionScreen(
                    uiState = uiState,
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
        try {
            cameraLauncher.launch(viewModel.createTempCameraUri(this))
        } catch (e: Exception) {
            val message = "Gagal membuka kamera. Periksa akses kamera dan coba kembali."
            viewModel.onCameraLaunchError(message, DiagnosticRedactor.sanitizeForUi(e))
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun navigateTo(route: NavigationGuard.Route) {
        when (route) {
            NavigationGuard.Route.HOME -> {
                startActivity(Intent(this, HomeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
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

@Composable
fun DetectionScreen(
    uiState: InspectionUiState,
    onPickGallery: () -> Unit,
    onTakePhoto: () -> Unit,
    onNavigate: (NavigationGuard.Route) -> Unit
) {
    val isLoading = uiState is InspectionUiState.Loading
    val statusText = when (uiState) {
        is InspectionUiState.Idle -> "Silakan pilih gambar atau ambil foto daun cabai."
        is InspectionUiState.Loading -> uiState.statusMessage
        is InspectionUiState.Result -> uiState.statusMessage
        is InspectionUiState.Error -> uiState.statusMessage
    }
    val resultText = when (uiState) {
        is InspectionUiState.Idle -> "Hasil analisis akan ditampilkan di sini setelah foto dipilih."
        is InspectionUiState.Loading -> "Sedang menganalisis citra daun..."
        is InspectionUiState.Result -> uiState.reportText
        is InspectionUiState.Error -> uiState.detailMessage.ifBlank {
            "Gambar tidak dapat diproses. Pastikan file gambar valid dan coba kembali."
        }
    }

    Scaffold(
        containerColor = ChiliColors.SurfaceBackground,
        bottomBar = {
            ChiliBottomNavigationBar(
                activeRoute = NavigationGuard.Route.DETECT,
                onNavigate = onNavigate
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp)
        ) {
            ChiliTopBrandingHeader(
                subtitle = "Smart Plant Diagnosis",
                badgeText = "AI Detector"
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = ChiliColors.SurfaceCard,
                border = BorderStroke(1.dp, ChiliColors.CardBorder),
                shadowElevation = 2.dp
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Foto Daun Cabai",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = ChiliColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = ChiliColors.BrandPrimaryLight
                        ) {
                            Text(
                                text = "Offline",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = ChiliColors.BrandPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(ChiliColors.BrandPrimaryLight),
                        contentAlignment = Alignment.Center
                    ) {
                        val previewBitmap = (uiState as? InspectionUiState.Result)?.bitmap
                        if (previewBitmap != null) {
                            Image(
                                bitmap = previewBitmap.asImageBitmap(),
                                contentDescription = "Preview gambar daun cabai",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(8.dp)
                            )
                        } else {
                            Text(
                                text = "Gunakan foto daun tunggal yang jelas\ndengan pencahayaan cukup.",
                                fontSize = 13.sp,
                                color = ChiliColors.TextSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = onPickGallery,
                            enabled = !isLoading,
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .semantics { contentDescription = "Pilih Gambar" },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, ChiliColors.BrandPrimary)
                        ) {
                            Text(
                                text = "Pilih Gambar",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = ChiliColors.BrandPrimary
                            )
                        }

                        Button(
                            onClick = onTakePhoto,
                            enabled = !isLoading,
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .semantics { contentDescription = "Buka Kamera" },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ChiliColors.BrandPrimary,
                                contentColor = Color.White
                            )
                        ) {
                            Text(
                                text = "Buka Kamera",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (isLoading) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = ChiliColors.BrandPrimary,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = statusText,
                        fontSize = 13.sp,
                        color = ChiliColors.TextSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))
            Text(
                text = "Hasil Analisis",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = ChiliColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = ChiliColors.SurfaceCard,
                border = BorderStroke(1.dp, ChiliColors.CardBorder),
                shadowElevation = 2.dp
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = "HASIL KLASIFIKASI MODEL",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = ChiliColors.BrandPrimary
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = resultText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = ChiliColors.TextPrimary,
                        lineHeight = 22.sp
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 14.dp),
                        color = ChiliColors.Divider
                    )
                    Text(
                        text = "Prediksi AI merupakan panduan awal. Lakukan konfirmasi langsung di lapangan untuk keputusan budidaya.",
                        fontSize = 12.sp,
                        color = ChiliColors.TextTertiary
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Kenali Kondisi Daun",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = ChiliColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))
            DiseaseReferenceGrid()
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

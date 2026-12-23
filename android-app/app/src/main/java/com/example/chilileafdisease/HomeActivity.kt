package com.example.chilileafdisease

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chilileafdisease.ui.ChiliBottomNavigationBar
import com.example.chilileafdisease.ui.ChiliColors
import com.example.chilileafdisease.ui.ChiliLeafTheme
import com.example.chilileafdisease.ui.ChiliTopBrandingHeader
import com.example.chilileafdisease.ui.DiseaseReferenceGrid
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class HomeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ChiliLeafTheme {
                HomeScreen(
                    onOpenDetect = { openDetectionPage() },
                    onOpenHistory = { openHistoryPage() },
                    onOpenGuide = { openGuidePage() },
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

    private fun openDetectionPage() {
        startActivity(Intent(this, MainActivity::class.java))
    }

    private fun openHistoryPage() {
        startActivity(Intent(this, HistoryActivity::class.java))
    }

    private fun openGuidePage() {
        startActivity(Intent(this, GuideActivity::class.java))
    }
}

@Composable
fun HomeScreen(
    onOpenDetect: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenGuide: () -> Unit,
    onAlreadyHome: () -> Unit
) {
    Scaffold(
        containerColor = ChiliColors.SurfaceBackground,
        bottomBar = {
            ChiliBottomNavigationBar(
                activeRoute = NavigationGuard.Route.HOME,
                onNavigate = { route ->
                    when (route) {
                        NavigationGuard.Route.HOME -> onAlreadyHome()
                        NavigationGuard.Route.DETECT -> onOpenDetect()
                        NavigationGuard.Route.HISTORY -> onOpenHistory()
                        NavigationGuard.Route.GUIDE -> onOpenGuide()
                    }
                }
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
                subtitle = "Smart Plant Health Diagnosis",
                badgeText = "Offline AI"
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                shadowElevation = 2.dp
            ) {
                Column(
                    modifier = Modifier
                        .background(
                            Brush.linearGradient(
                                listOf(ChiliColors.BrandPrimaryLight, Color(0xFFDDF0E4))
                            )
                        )
                        .padding(22.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = ChiliColors.SurfaceCard
                    ) {
                        Text(
                            text = "ASISTEN TANAMAN CABAI",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = ChiliColors.BrandPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Rawat Cabai,\nPanen Lebih Hebat.",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = ChiliColors.BrandPrimaryDark,
                        lineHeight = 32.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Kenali kondisi daun cabai menggunakan Machine Learning secara langsung di perangkat Anda tanpa perlu internet.",
                        fontSize = 13.sp,
                        color = ChiliColors.TextSecondary,
                        lineHeight = 19.sp
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    Button(
                        onClick = onOpenDetect,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .semantics { contentDescription = "Mulai Deteksi Sekarang" },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ChiliColors.BrandPrimary,
                            contentColor = Color.White
                        )
                    ) {
                        Text(
                            text = "Mulai Deteksi Sekarang",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Jelajahi Fitur",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = ChiliColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))

            HomeFeatureCard(
                title = "Riwayat Deteksi",
                subtitle = "Pantau hasil analisis daun sebelumnya",
                iconRes = R.drawable.ic_nav_history_modern,
                contentDesc = "Buka Riwayat Deteksi",
                onClick = onOpenHistory
            )
            Spacer(modifier = Modifier.height(12.dp))
            HomeFeatureCard(
                title = "Panduan Penyakit",
                subtitle = "Gejala visual dan solusi perawatan",
                iconRes = R.drawable.ic_nav_guide_modern,
                contentDesc = "Buka Panduan Penyakit",
                onClick = onOpenGuide
            )

            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Kenali Kondisi Daun",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = ChiliColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Empat kelas kondisi yang dipelajari model AI",
                fontSize = 13.sp,
                color = ChiliColors.TextSecondary
            )
            Spacer(modifier = Modifier.height(14.dp))
            DiseaseReferenceGrid()
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun HomeFeatureCard(
    title: String,
    subtitle: String,
    iconRes: Int,
    contentDesc: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = contentDesc }
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = ChiliColors.SurfaceCard,
        border = BorderStroke(1.dp, ChiliColors.CardBorder),
        shadowElevation = 1.dp
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(ChiliColors.BrandPrimaryLight),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = iconRes),
                    contentDescription = title,
                    colorFilter = ColorFilter.tint(ChiliColors.BrandPrimary),
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = ChiliColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = ChiliColors.TextSecondary
                )
            }
        }
    }
}

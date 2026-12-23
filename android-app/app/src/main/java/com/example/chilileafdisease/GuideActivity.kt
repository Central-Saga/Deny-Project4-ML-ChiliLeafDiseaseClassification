package com.example.chilileafdisease

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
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
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class GuideActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ChiliLeafTheme {
                GuideScreen(
                    onBack = { finish() },
                    onNavigate = { route -> navigateTo(route) }
                )
            }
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
            NavigationGuard.Route.DETECT -> {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
                finish()
            }
            NavigationGuard.Route.HISTORY -> {
                startActivity(Intent(this, HistoryActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
                finish()
            }
            NavigationGuard.Route.GUIDE -> Unit
        }
    }
}

private data class DiseaseGuideItem(
    val title: String,
    val badge: String,
    val drawableRes: Int,
    val summary: String,
    val advice: String
)

@Composable
fun GuideScreen(
    onBack: () -> Unit,
    onNavigate: (NavigationGuard.Route) -> Unit
) {
    val guides = listOf(
        DiseaseGuideItem(
            title = "Fresh Leaf",
            badge = "Sehat",
            drawableRes = R.drawable.guide_fresh_leaf,
            summary = "Daun berwarna hijau merata, permukaan halus tanpa bercak nekrotik atau keriting abnormal.",
            advice = TreatmentAdvisor.getShortAdvice("Fresh Leaf")
        ),
        DiseaseGuideItem(
            title = "Leaf Curl Disease",
            badge = "Penyakit",
            drawableRes = R.drawable.guide_leaf_curl,
            summary = "Daun menggulung atau mengeriting ke atas/bawah, sering disertai kerdil dan serangan hama pengisap.",
            advice = TreatmentAdvisor.getShortAdvice("Leaf Curl Disease")
        ),
        DiseaseGuideItem(
            title = "Cercospora Leaf Spot",
            badge = "Penyakit",
            drawableRes = R.drawable.guide_cercospora,
            summary = "Bercak melingkar cokelat dengan pusat keabu-abuan (mata katak) yang dapat menyebabkan daun menguning dan gugur.",
            advice = TreatmentAdvisor.getShortAdvice("Cercospora Leaf Spot")
        ),
        DiseaseGuideItem(
            title = "Anthracnose",
            badge = "Penyakit",
            drawableRes = R.drawable.guide_anthracnose,
            summary = "Bercak gelap meluas dengan tepi jelas yang berisiko menyebar cepat pada kondisi lembap tinggi.",
            advice = TreatmentAdvisor.getShortAdvice("Anthracnose")
        )
    )

    Scaffold(
        containerColor = ChiliColors.SurfaceBackground,
        bottomBar = {
            ChiliBottomNavigationBar(
                activeRoute = NavigationGuard.Route.GUIDE,
                onNavigate = onNavigate
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ChiliTopBrandingHeader(
                subtitle = "Panduan Penyakit Daun Cabai",
                badgeText = "4 Kelas"
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = ChiliColors.BrandPrimaryLight
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Tips Pengambilan Foto Daun",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = ChiliColors.BrandPrimaryDark
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "1. Fokus pada satu helai daun cabai dominan.\n2. Gunakan pencahayaan alami yang cukup tanpa silau.\n3. Hindari foto buram atau latar belakang terlalu ramai.",
                        fontSize = 13.sp,
                        color = ChiliColors.TextPrimary,
                        lineHeight = 19.sp
                    )
                }
            }

            guides.forEach { item ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = ChiliColors.SurfaceCard,
                    border = BorderStroke(1.dp, ChiliColors.CardBorder),
                    shadowElevation = 1.dp
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(id = item.drawableRes),
                                contentDescription = "Ilustrasi ${item.title}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(72.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = ChiliColors.TextPrimary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = item.badge,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (item.badge == "Sehat") ChiliColors.StatusHealthy else ChiliColors.StatusWarning
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = item.summary,
                            fontSize = 13.sp,
                            color = ChiliColors.TextSecondary,
                            lineHeight = 19.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = item.advice,
                            fontSize = 12.sp,
                            color = ChiliColors.TextPrimary,
                            lineHeight = 18.sp
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onBack,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .semantics { contentDescription = "Kembali" },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ChiliColors.BrandPrimary)
            ) {
                Text(
                    text = "Kembali",
                    color = ChiliColors.BrandPrimary,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

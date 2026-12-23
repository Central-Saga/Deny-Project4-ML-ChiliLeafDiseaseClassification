package com.example.chilileafdisease.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chilileafdisease.NavigationGuard
import com.example.chilileafdisease.R

object ChiliColors {
    val BrandPrimary = Color(0xFF1E6B42)
    val BrandPrimaryDark = Color(0xFF134D2E)
    val BrandPrimaryLight = Color(0xFFEAF5EE)
    val BrandPrimaryContainer = Color(0xFFD4EDDC)
    val SurfaceBackground = Color(0xFFF6FAF7)
    val SurfaceCard = Color(0xFFFFFFFF)
    val CardBorder = Color(0xFFE2ECE4)
    val Divider = Color(0xFFE6EEE8)
    val TextPrimary = Color(0xFF17281D)
    val TextSecondary = Color(0xFF526558)
    val TextTertiary = Color(0xFF7F9386)
    val StatusHealthy = Color(0xFF2E7D32)
    val StatusWarning = Color(0xFFD97706)
    val StatusDanger = Color(0xFFDC2626)
}

private val ChiliLightColorScheme = lightColorScheme(
    primary = ChiliColors.BrandPrimary,
    onPrimary = Color.White,
    primaryContainer = ChiliColors.BrandPrimaryContainer,
    onPrimaryContainer = ChiliColors.BrandPrimaryDark,
    secondary = ChiliColors.StatusHealthy,
    background = ChiliColors.SurfaceBackground,
    surface = ChiliColors.SurfaceCard,
    onBackground = ChiliColors.TextPrimary,
    onSurface = ChiliColors.TextPrimary,
    onSurfaceVariant = ChiliColors.TextSecondary,
    outline = ChiliColors.CardBorder
)

@Composable
fun ChiliLeafTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ChiliLightColorScheme,
        content = content
    )
}

@Composable
fun ChiliTopBrandingHeader(
    subtitle: String,
    badgeText: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(ChiliColors.BrandPrimaryLight)
                .padding(6.dp),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.logo_chilileaf),
                contentDescription = "Logo ChiliLeaf AI",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(36.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "ChiliLeaf AI",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = ChiliColors.TextPrimary
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = ChiliColors.TextTertiary
            )
        }
        Surface(
            shape = RoundedCornerShape(50),
            color = ChiliColors.BrandPrimaryLight
        ) {
            Text(
                text = badgeText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = ChiliColors.BrandPrimary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
fun ChiliBottomNavigationBar(
    activeRoute: NavigationGuard.Route,
    onNavigate: (NavigationGuard.Route) -> Unit
) {
    val items = listOf(
        Triple(NavigationGuard.Route.HOME, "Beranda", R.drawable.ic_nav_home_modern),
        Triple(NavigationGuard.Route.DETECT, "Deteksi", R.drawable.ic_nav_detect_modern),
        Triple(NavigationGuard.Route.HISTORY, "Riwayat", R.drawable.ic_nav_history_modern),
        Triple(NavigationGuard.Route.GUIDE, "Panduan", R.drawable.ic_nav_guide_modern)
    )

    NavigationBar(
        containerColor = ChiliColors.SurfaceCard,
        tonalElevation = 8.dp
    ) {
        items.forEach { (route, label, iconRes) ->
            val selected = route == activeRoute
            NavigationBarItem(
                selected = selected,
                onClick = { onNavigate(route) },
                modifier = Modifier.semantics { contentDescription = label },
                icon = {
                    Image(
                        painter = painterResource(id = iconRes),
                        contentDescription = label,
                        colorFilter = ColorFilter.tint(
                            if (selected) ChiliColors.BrandPrimary else ChiliColors.TextTertiary
                        ),
                        modifier = Modifier.size(22.dp)
                    )
                },
                label = {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedTextColor = ChiliColors.BrandPrimary,
                    unselectedTextColor = ChiliColors.TextTertiary,
                    indicatorColor = ChiliColors.BrandPrimaryLight
                )
            )
        }
    }
}

@Composable
fun DiseaseReferenceGrid() {
    val cards = listOf(
        Triple("Fresh Leaf", "Sehat", R.drawable.guide_fresh_leaf),
        Triple("Leaf Curl Disease", "Penyakit", R.drawable.guide_leaf_curl),
        Triple("Cercospora Spot", "Penyakit", R.drawable.guide_cercospora),
        Triple("Anthracnose", "Penyakit", R.drawable.guide_anthracnose)
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cards.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                rowItems.forEach { (title, status, drawableRes) ->
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                        color = ChiliColors.SurfaceCard,
                        shadowElevation = 1.dp
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Image(
                                painter = painterResource(id = drawableRes),
                                contentDescription = "Ilustrasi $title",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(110.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = ChiliColors.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = status,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (status == "Sehat") ChiliColors.StatusHealthy else ChiliColors.StatusWarning
                            )
                        }
                    }
                }
            }
        }
    }
}

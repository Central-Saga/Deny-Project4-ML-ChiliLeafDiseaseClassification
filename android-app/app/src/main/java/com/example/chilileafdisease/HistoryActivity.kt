package com.example.chilileafdisease

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class HistoryActivity : ComponentActivity() {

    @Inject
    lateinit var historyRepository: HistoryRepository

    private var recordsState = mutableStateOf<List<HistoryRecord>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ChiliLeafTheme {
                HistoryScreen(
                    records = recordsState.value,
                    resolvePhoto = { name ->
                        historyRepository.resolvePhotoFile(name)?.let { loadThumbnail(it) }
                    },
                    onStartDetect = { openDetectionPage() },
                    onClearAll = {
                        if (historyRepository.clearHistory()) {
                            recordsState.value = historyRepository.getHistory()
                            Toast.makeText(this, "Riwayat berhasil dihapus", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Gagal menghapus riwayat", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onNavigate = { route -> navigateTo(route) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        recordsState.value = historyRepository.getHistory()
    }

    private fun navigateTo(route: NavigationGuard.Route) {
        when (route) {
            NavigationGuard.Route.HOME -> {
                startActivity(Intent(this, HomeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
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
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
        finish()
    }

    private fun loadThumbnail(file: File): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 300 || bounds.outHeight / sample > 300) {
                sample *= 2
            }
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = sample
            })
        } catch (_: Exception) {
            null
        }
    }
}

@Composable
fun HistoryScreen(
    records: List<HistoryRecord>,
    resolvePhoto: (String) -> Bitmap?,
    onStartDetect: () -> Unit,
    onClearAll: () -> Unit,
    onNavigate: (NavigationGuard.Route) -> Unit
) {
    var showConfirmClear by remember { mutableStateOf(false) }
    val dateFormat = remember {
        SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.forLanguageTag("id-ID"))
    }

    if (showConfirmClear) {
        AlertDialog(
            onDismissRequest = { showConfirmClear = false },
            title = { Text("Hapus Semua Riwayat?") },
            text = {
                Text("Semua catatan beserta foto hasil scan yang disimpan aplikasi akan dihapus. Tindakan ini tidak dapat dibatalkan.")
            },
            confirmButton = {
                TextButton(onClick = {
                    showConfirmClear = false
                    onClearAll()
                }) {
                    Text("Hapus", color = ChiliColors.StatusDanger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmClear = false }) {
                    Text("Batal")
                }
            }
        )
    }

    Scaffold(
        containerColor = ChiliColors.SurfaceBackground,
        bottomBar = {
            ChiliBottomNavigationBar(
                activeRoute = NavigationGuard.Route.HISTORY,
                onNavigate = onNavigate
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp, vertical = 20.dp)
        ) {
            ChiliTopBrandingHeader(
                subtitle = "Riwayat Analisis Daun",
                badgeText = "${records.size} Catatan"
            )

            if (records.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = ChiliColors.SurfaceCard,
                    border = BorderStroke(1.dp, ChiliColors.CardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Belum Ada Riwayat Deteksi",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = ChiliColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Hasil klasifikasi daun cabai yang telah dianalisis akan muncul secara otomatis di sini.",
                            fontSize = 13.sp,
                            color = ChiliColors.TextSecondary
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Button(
                            onClick = onStartDetect,
                            modifier = Modifier.semantics { contentDescription = "Mulai Deteksi" },
                            colors = ButtonDefaults.buttonColors(containerColor = ChiliColors.BrandPrimary)
                        ) {
                            Text("Mulai Deteksi", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(records, key = { "${it.timestamp}_${it.photoFileName}_${it.label}" }) { record ->
                        HistoryRecordCard(
                            record = record,
                            dateText = if (record.timestamp > 0L) {
                                dateFormat.format(Date(record.timestamp))
                            } else {
                                "Tanggal tidak tersedia"
                            },
                            thumbnail = remember(record.photoFileName) {
                                resolvePhoto(record.photoFileName)
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { showConfirmClear = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .semantics { contentDescription = "Hapus Semua Riwayat" },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, ChiliColors.StatusDanger)
                ) {
                    Text(
                        text = "Hapus Semua Riwayat",
                        color = ChiliColors.StatusDanger,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryRecordCard(
    record: HistoryRecord,
    dateText: String,
    thumbnail: Bitmap?
) {
    var expanded by remember { mutableStateOf(false) }
    val confidenceText = String.format(Locale.getDefault(), "%.2f%%", record.confidence * 100)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Hasil deteksi ${record.label}, confidence $confidenceText" }
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(18.dp),
        color = ChiliColors.SurfaceCard,
        border = BorderStroke(1.dp, ChiliColors.CardBorder),
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(ChiliColors.BrandPrimaryLight),
                    contentAlignment = Alignment.Center
                ) {
                    if (thumbnail != null) {
                        Image(
                            bitmap = thumbnail.asImageBitmap(),
                            contentDescription = "Foto daun hasil scan ${record.label}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text(
                            text = "Foto",
                            fontSize = 11.sp,
                            color = ChiliColors.BrandPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = record.label,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = ChiliColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = dateText,
                        fontSize = 12.sp,
                        color = ChiliColors.TextSecondary
                    )
                }
                Text(
                    text = confidenceText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = ChiliColors.BrandPrimary
                )
            }

            if (expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = ChiliColors.Divider
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ChiliColors.BrandPrimaryLight,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = TreatmentAdvisor.getShortAdvice(record.label),
                        fontSize = 13.sp,
                        color = ChiliColors.TextPrimary,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    }
}

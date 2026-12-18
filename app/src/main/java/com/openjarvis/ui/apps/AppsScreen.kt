package com.openjarvis.ui.apps

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openjarvis.ui.theme.VoidColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AppEntry(val label: String, val pkg: String, val icon: ImageBitmap?)

private fun loadApps(ctx: Context): List<AppEntry> {
    val pm = ctx.packageManager
    val intent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
    return pm.queryIntentActivities(intent, 0).map { ri ->
        val icon = try {
            val d = ri.loadIcon(pm)
            val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            d.setBounds(0, 0, 96, 96)
            d.draw(c)
            bmp.asImageBitmap()
        } catch (e: Exception) {
            null
        }
        AppEntry(ri.loadLabel(pm).toString(), ri.activityInfo.packageName, icon)
    }.distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
}

@Composable
fun AppsScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadApps(ctx) }
        loading = false
    }

    val filtered = apps.filter { it.label.contains(query, ignoreCase = true) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(VoidColor.Void950)
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        Text(
            "Apps (${apps.size})",
            color = VoidColor.TextPrimary,
            fontSize = 22.sp,
            modifier = Modifier.padding(top = 14.dp)
        )
        Text(
            "Jarvis puede abrir todas las apps instaladas. Toca una para abrirla.",
            color = VoidColor.TextSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(vertical = 6.dp)
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Buscar app...", color = VoidColor.TextDisabled) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = VoidColor.TextPrimary,
                unfocusedTextColor = VoidColor.TextPrimary,
                focusedBorderColor = VoidColor.Violet,
                unfocusedBorderColor = VoidColor.BorderSubtle,
                cursorColor = VoidColor.Violet
            )
        )
        Spacer(Modifier.height(8.dp))
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = VoidColor.Violet)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(filtered, key = { it.pkg }) { app ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                ctx.packageManager.getLaunchIntentForPackage(app.pkg)?.let {
                                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    ctx.startActivity(it)
                                }
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (app.icon != null) {
                            Image(
                                bitmap = app.icon,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp)
                            )
                        } else {
                            Spacer(Modifier.size(40.dp))
                        }
                        Spacer(Modifier.width(14.dp))
                        Text(app.label, color = VoidColor.TextPrimary, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

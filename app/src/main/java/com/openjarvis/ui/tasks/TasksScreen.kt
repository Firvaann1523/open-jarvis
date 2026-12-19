package com.openjarvis.ui.tasks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openjarvis.graphify.GraphifyRepository
import com.openjarvis.graphify.nodes.TaskNode
import com.openjarvis.ui.theme.VoidColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TasksScreen(graphifyRepo: GraphifyRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var tasks by remember { mutableStateOf<List<TaskNode>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val fmt = remember { SimpleDateFormat("d MMM, HH:mm", Locale("es")) }

    LaunchedEffect(Unit) {
        try {
            tasks = graphifyRepo.getRecentTasks(500)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
        loading = false
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(VoidColor.Void950)
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "←",
                color = VoidColor.Violet,
                fontSize = 24.sp,
                modifier = Modifier.clickable(onClick = onBack).padding(end = 14.dp)
            )
            Text("Tareas (${tasks.size})", color = VoidColor.TextPrimary, fontSize = 22.sp)
        }
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = VoidColor.Violet)
            }
            error != null -> Text("No se pudieron cargar las tareas: $error", color = VoidColor.Red, fontSize = 13.sp)
            tasks.isEmpty() -> Text(
                "Aún no hay tareas. Pídele algo a Jarvis, por ejemplo «abre WhatsApp».",
                color = VoidColor.TextSecondary,
                fontSize = 14.sp
            )
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(tasks, key = { it.id }) { t ->
                    val failed = t.result.startsWith("failed", true) || t.result.startsWith("error", true)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(VoidColor.Void800)
                            .padding(14.dp)
                    ) {
                        Text(t.command, color = VoidColor.TextPrimary, fontSize = 15.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            t.result,
                            color = if (failed) VoidColor.Red else VoidColor.TextSecondary,
                            fontSize = 12.sp
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            fmt.format(Date(t.timestamp)) +
                                (t.providerUsed?.let { " · $it" } ?: "") +
                                (if (t.latencyMs > 0) " · ${t.latencyMs} ms" else ""),
                            color = VoidColor.TextDisabled,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

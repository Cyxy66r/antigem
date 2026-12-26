package ai.antigem.ui.settings

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.theme.QuotaGreen
import ai.antigem.theme.QuotaRed
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.components.bouncyPress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private data class JanviDoctorRow(val name: String, val ok: Boolean, val detail: String)

/**
 * JanviOS 3.0 System Doctor & Backup/Restore card wired to the `/api/janvi` endpoints on the local Go bridge.
 */
@Composable
internal fun JanviSystemCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backupFile = remember(context) {
        File(context.filesDir, "home/janvios-backups/janvios-backup.tar.gz")
    }

    var checking by remember { mutableStateOf(false) }
    var busyBackup by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<JanviDoctorRow>>(emptyList()) }
    var summary by remember { mutableStateOf<String?>(null) }

    val doctorInteraction = remember { MutableInteractionSource() }
    val doctorPressed by doctorInteraction.collectIsPressedAsState()
    val exportInteraction = remember { MutableInteractionSource() }
    val exportPressed by exportInteraction.collectIsPressedAsState()
    val restoreInteraction = remember { MutableInteractionSource() }
    val restorePressed by restoreInteraction.collectIsPressedAsState()

    fun baseUrl() = AuthPreferences.currentBridgeHttpUrl.trimEnd('/')

    fun runDoctor() {
        checking = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = URL("${baseUrl()}/api/janvi/doctor?ssh=1").openConnection() as HttpURLConnection
                    conn.connectTimeout = 4000
                    conn.readTimeout = 6000
                    try {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val json = JSONObject(body)
                        val arr = json.optJSONArray("checks")
                        val list = buildList {
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val o = arr.getJSONObject(i)
                                    add(JanviDoctorRow(o.optString("name"), o.optBoolean("ok"), o.optString("detail")))
                                }
                            }
                        }
                        Triple(json.optInt("okCount"), json.optInt("total"), list)
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            res.onSuccess { (okCount, total, list) ->
                rows = list
                summary = "$okCount / $total checks online"
            }.onFailure { err ->
                summary = "Doctor failed: ${err.message ?: err.javaClass.simpleName}"
            }
            checking = false
        }
    }

    fun exportBackup() {
        busyBackup = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = URL("${baseUrl()}/api/janvi/backup").openConnection() as HttpURLConnection
                    conn.connectTimeout = 5000
                    conn.readTimeout = 20000
                    try {
                        backupFile.parentFile?.mkdirs()
                        conn.inputStream.use { input ->
                            backupFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        backupFile.length()
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            res.onSuccess { bytes ->
                Toast.makeText(context, "Saved backup (${bytes / 1024} KB) to janvios-backups/", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(context, "Backup failed: ${err.message ?: "error"}", Toast.LENGTH_LONG).show()
            }
            busyBackup = false
        }
    }

    fun restoreBackup() {
        if (!backupFile.exists()) {
            Toast.makeText(context, "No backup found in janvios-backups/", Toast.LENGTH_SHORT).show()
            return
        }
        busyBackup = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = URL("${baseUrl()}/api/janvi/backup/restore").openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.connectTimeout = 5000
                    conn.readTimeout = 20000
                    conn.setRequestProperty("Content-Type", "application/gzip")
                    try {
                        backupFile.inputStream().use { input ->
                            conn.outputStream.use { output -> input.copyTo(output) }
                        }
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        JSONObject(body).optInt("restoredFiles", 0)
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            res.onSuccess { count ->
                Toast.makeText(context, "Restored $count file(s)", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(context, "Restore failed: ${err.message ?: "error"}", Toast.LENGTH_LONG).show()
            }
            busyBackup = false
        }
    }

    ClaudeCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("JanviOS System Doctor", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(
                    summary ?: "Check local AI services, CLI tools, and Altare SSH.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                )
            }
            Button(
                onClick = { runDoctor() },
                enabled = !checking,
                interactionSource = doctorInteraction,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.bouncyPress(doctorPressed, scaleDown = 0.94f)
            ) {
                if (checking) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("Run")
                }
            }
        }

        if (rows.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { row ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (row.ok) QuotaGreen else QuotaRed)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(row.name, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(88.dp))
                        Text(
                            row.detail,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
        Spacer(Modifier.height(10.dp))

        Text("Memory & Config Backup", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(
            "Saves .antigem/memory and .config/janvios (excludes SSH keys & tokens).",
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.60f)
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { exportBackup() },
                enabled = !busyBackup,
                interactionSource = exportInteraction,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).bouncyPress(exportPressed, scaleDown = 0.95f)
            ) {
                Text("Export")
            }
            OutlinedButton(
                onClick = { restoreBackup() },
                enabled = !busyBackup,
                interactionSource = restoreInteraction,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).bouncyPress(restorePressed, scaleDown = 0.95f)
            ) {
                Text("Restore")
            }
        }
    }
}

package ai.antigem.ui.homescreen

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Home-screen Glance widget showing live TCP status for JanviOS local services.
 */
class ServicesStatusWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    data class ServiceState(val name: String, val port: Int, val up: Boolean)

    companion object {
        private val SERVICES = listOf(
            "Bridge" to 1238,
            "RPC" to 1239,
            "Jarvis" to 8768,
            "Netcap" to 8777,
            "Browser" to 8867,
            "Ollama" to 11434
        )

        private fun isPortOpen(port: Int): Boolean = try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 250)
                true
            }
        } catch (_: Exception) {
            false
        }

        suspend fun probeAll(): List<ServiceState> = withContext(Dispatchers.IO) {
            SERVICES.map { (name, port) -> ServiceState(name, port, isPortOpen(port)) }
        }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val states = probeAll()
        provideContent { HomeWidgetTheme { ServicesContent(states) } }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val sample = listOf(
            ServiceState("Bridge", 1238, true),
            ServiceState("RPC", 1239, true),
            ServiceState("Jarvis", 8768, false),
            ServiceState("Netcap", 8777, true),
            ServiceState("Browser", 8867, false),
            ServiceState("Ollama", 11434, false)
        )
        provideContent { HomeWidgetTheme { ServicesContent(sample) } }
    }
}

class ServicesStatusWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ServicesStatusWidget()
}

class RefreshServicesAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        ServicesStatusWidget().update(context, glanceId)
    }
}

@Composable
private fun ServicesContent(states: List<ServicesStatusWidget.ServiceState>) {
    val c = GlanceTheme.colors
    val upCount = states.count { it.up }
    val upColor = ColorProvider(Color(0xFF22C55E))
    val downColor = ColorProvider(Color(0xFF6B7280))

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(c.widgetBackground)
            .cornerRadius(20.dp)
            .padding(12.dp)
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Services · $upCount/${states.size} up",
                style = TextStyle(color = c.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                modifier = GlanceModifier.defaultWeight()
            )
            Box(
                modifier = GlanceModifier
                    .cornerRadius(12.dp)
                    .background(c.secondaryContainer)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .clickable(actionRunCallback<RefreshServicesAction>()),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "⟳",
                    style = TextStyle(color = c.onSecondaryContainer, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                )
            }
        }
        Spacer(GlanceModifier.height(6.dp))
        states.forEach { svc ->
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (svc.up) "●" else "○",
                    style = TextStyle(
                        color = if (svc.up) upColor else downColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                Spacer(GlanceModifier.width(6.dp))
                Text(
                    text = svc.name,
                    style = TextStyle(color = c.onSurface, fontSize = 12.sp),
                    modifier = GlanceModifier.defaultWeight()
                )
                Text(
                    text = ":${svc.port}",
                    style = TextStyle(color = c.onSurfaceVariant, fontSize = 11.sp)
                )
            }
        }
    }
}

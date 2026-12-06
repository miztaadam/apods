package com.fenix.apods.system

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.fenix.apods.R
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.ui.components.modeLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ApodsQsTileService : TileService() {

    private var tileScope: CoroutineScope? = null
    private var clickJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        tileScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        tileScope = scope
        val engine = ApodsEngine.getInstance(application)
        updateTileFromSnapshot(engine.snapshot.value)
        scope.launch {
            engine.snapshot.collect { snap ->
                updateTileFromSnapshot(snap)
            }
        }
    }

    override fun onStopListening() {
        tileScope?.cancel()
        tileScope = null
        super.onStopListening()
    }

    override fun onDestroy() {
        tileScope?.cancel()
        tileScope = null
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        val engine = ApodsEngine.getInstance(application)
        val snap = engine.snapshot.value
        val prefs = ApodsPreferences(this)

        if (snap.connectionPhase != ConnectionPhase.READY || prefs.isQsTileOpensSheet()) {
            val intent = Intent(this, QsDialogActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQ_OPEN_SHEET,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
            return
        }

        val nextMode = nextCycleMode(
            currentMode = snap.listeningMode,
            pendingMode = snap.pendingListeningMode,
            allowOffMode = snap.allowOffMode
        )
        val appContext = applicationContext
        clickJob?.cancel()
        clickJob = tileActionScope.launch {
            try {
                engine.setListeningMode(nextMode)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Keep tile responsive even if transport throws unexpectedly.
            }
            updateTileFromSnapshot(engine.snapshot.value)
            requestUpdate(appContext)
        }
    }

    private fun updateTileFromSnapshot(snap: ApodsSnapshot) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_pods_tile)
        tile.label = snap.targetName

        when (snap.connectionPhase) {
            ConnectionPhase.READY -> {
                tile.state = Tile.STATE_ACTIVE
                val bat = buildList {
                    snap.leftBattery?.let { add("L${it.level}") }
                    snap.rightBattery?.let { add("R${it.level}") }
                }.joinToString(" ")
                val modeText = snap.pendingListeningMode?.let { "${modeLabel(it)}…" }
                    ?: modeLabel(snap.listeningMode)
                tile.subtitle = if (bat.isNotEmpty()) "$modeText · $bat" else modeText
            }

            ConnectionPhase.BLE_NEARBY -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Nearby · Tap to open"
            }

            ConnectionPhase.CONNECTING_AUDIO,
            ConnectionPhase.CONNECTING_AACP,
            ConnectionPhase.HANDSHAKING,
            ConnectionPhase.RECONNECTING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "Connecting…"
            }

            ConnectionPhase.DISCONNECTED -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Disconnected"
            }
        }
        tile.updateTile()
    }

    companion object {
        private const val REQ_OPEN_SHEET = 6101
        private val tileActionScope: CoroutineScope by lazy {
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        }

        internal fun nextCycleMode(
            currentMode: ListeningMode,
            pendingMode: ListeningMode?,
            allowOffMode: Boolean
        ): ListeningMode {
            val cycleOrder = buildList {
                add(ListeningMode.ANC)
                add(ListeningMode.TRANSPARENCY)
                add(ListeningMode.ADAPTIVE)
                if (allowOffMode) add(ListeningMode.OFF)
            }
            val baseMode = pendingMode ?: currentMode
            val currentIdx = cycleOrder.indexOf(baseMode)
            val nextIdx = if (currentIdx < 0) 0 else (currentIdx + 1) % cycleOrder.size
            return cycleOrder[nextIdx]
        }

        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, ApodsQsTileService::class.java)
                )
            }
        }
    }
}

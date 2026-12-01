package io.siggi.togethertunes.desktop.media

import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionPlan
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import java.awt.EventQueue
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon
import javax.imageio.ImageIO

/** What the tray menu shows for a plan (`mediasession.ts` rules, like the system media controls). */
data class TrayMenuState(
    /** "Play" or "Pause". */
    val playPauseLabel: String,
    /** What the play / pause item does; null: off (nothing is heard here). */
    val playPauseAction: SessionAction?,
    /** Next is offered (people who may skip). */
    val nextEnabled: Boolean,
    /** The icon's tooltip: the song, else the app's name. */
    val tooltip: String,
) {
    companion object {
        const val PLAY = "Play"
        const val PAUSE = "Pause"
        const val NEXT = "Next"
        const val APP = "TogetherTunes"

        fun of(plan: SessionPlan): TrayMenuState {
            val m = plan.metadata
            val playing = plan.playbackState == SessionPlaybackState.PLAYING
            val action = when {
                m == null -> null
                playing -> SessionAction.PAUSE.takeIf(plan::offers)
                else -> SessionAction.PLAY.takeIf(plan::offers)
            }
            val tooltip = when {
                m == null -> APP
                m.artist.isEmpty() -> m.title
                else -> "${m.title} – ${m.artist}"
            }
            return TrayMenuState(
                playPauseLabel = if (m != null && playing) PAUSE else PLAY,
                playPauseAction = action,
                nextEnabled = m != null && plan.offers(SessionAction.NEXT),
                tooltip = tooltip,
            )
        }
    }
}

/**
 * The tray icon (Windows, Linux) with Play / Pause and Next, on the same plans as the system media controls: Play /
 * Pause is the listener's own mute and Next skips for people who may skip; both are off while nothing is heard here.
 * [onAction] is called on the AWT event thread.
 */
class TrayMediaControls private constructor(
    private val tray: SystemTray,
    private val icon: TrayIcon,
    private val playPause: MenuItem,
    private val next: MenuItem,
) : AutoCloseable {
    @Volatile private var state = TrayMenuState.of(SessionPlan.EMPTY)

    /** Shows [plan] in the menu (any thread). */
    fun show(plan: SessionPlan) {
        val s = TrayMenuState.of(plan)
        state = s
        EventQueue.invokeLater {
            playPause.label = s.playPauseLabel
            playPause.isEnabled = s.playPauseAction != null
            next.isEnabled = s.nextEnabled
            icon.toolTip = s.tooltip
        }
    }

    override fun close() {
        EventQueue.invokeLater { tray.remove(icon) }
    }

    companion object {
        /** Adds the tray icon; null where the desktop has no tray. */
        fun start(onAction: (SessionAction) -> Unit): TrayMediaControls? {
            if (!SystemTray.isSupported()) return null
            return try {
                val image = TrayMediaControls::class.java.getResourceAsStream("tray-icon.png")?.use(ImageIO::read) ?: return null // not-ui
                val tray = SystemTray.getSystemTray()
                val playPause = MenuItem(TrayMenuState.PLAY).apply { isEnabled = false }
                val next = MenuItem(TrayMenuState.NEXT).apply { isEnabled = false }
                val menu = PopupMenu().apply {
                    add(playPause)
                    add(next)
                }
                val icon = TrayIcon(image, TrayMenuState.APP, menu).apply { isImageAutoSize = true }
                val controls = TrayMediaControls(tray, icon, playPause, next)
                playPause.addActionListener { controls.state.playPauseAction?.let(onAction) }
                next.addActionListener { if (controls.state.nextEnabled) onAction(SessionAction.NEXT) }
                tray.add(icon)
                controls
            } catch (e: Exception) {
                System.err.println("Tray: not shown: ${e.message}") // not-ui
                null
            }
        }
    }
}

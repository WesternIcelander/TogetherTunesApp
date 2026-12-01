@file:Suppress("FunctionName") // D-Bus member names are the method names

package io.siggi.togethertunes.desktop.media

import io.siggi.togethertunes.shared.viewmodel.MediaSessionTarget
import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionMetadata
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.shared.viewmodel.SessionPosition
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant

/** `org.mpris.MediaPlayer2` (the root interface). */
@DBusInterfaceName("org.mpris.MediaPlayer2")
interface MediaPlayer2 : DBusInterface {
    fun Raise()

    fun Quit()
}

/** `org.mpris.MediaPlayer2.Player`. */
@DBusInterfaceName("org.mpris.MediaPlayer2.Player")
interface MediaPlayer2Player : DBusInterface {
    fun Next()

    fun Previous()

    fun Pause()

    fun PlayPause()

    fun Stop()

    fun Play()

    fun Seek(offset: Long)

    fun SetPosition(trackId: DBusPath, position: Long)

    fun OpenUri(uri: String)

    /** The position jumped (a seek, a pause, a mute): clients read `Position` again from [position] (µs). */
    class Seeked(path: String, val position: Long) : DBusSignal(path, position)
}

/**
 * The Linux media controls: an MPRIS player on the session bus (`org.mpris.MediaPlayer2.togethertunes`), which the
 * desktop's media keys, panel widgets and lock screen use. It shows what [MprisModel] makes of the plans
 * (`mediasession.ts` rules) and passes the buttons to [onAction]: Play / Pause (the listener's mute) and Next, each
 * only while the plan offers it; Previous, Seek, SetPosition, OpenUri, Stop, Raise and Quit do nothing.
 *
 * [onAction] is called on a D-Bus thread.
 */
class MprisMediaControls private constructor(
    private val connection: DBusConnection,
    private val model: MprisModel,
    private val onAction: (SessionAction) -> Unit,
) : MediaSessionTarget, AutoCloseable {
    private val service = Service()

    /** The bus name it owns. */
    var busName: String = BUS_NAME
        private set

    override fun showMetadata(metadata: SessionMetadata?) = changed(model.setMetadata(metadata))

    override fun showPlaybackState(state: SessionPlaybackState) = changed(model.setPlaybackState(state))

    override fun showActions(actions: List<SessionAction>) = changed(model.setActions(actions))

    override fun showPosition(position: SessionPosition?) {
        val c = model.setPosition(position)
        changed(c.changed)
        if (c.seeked) send { MediaPlayer2Player.Seeked(OBJECT_PATH, model.positionUs()) }
    }

    private fun changed(names: Set<String>) {
        if (names.isEmpty()) return
        val props = model.changedProperties(names)
        if (props.isEmpty()) return
        send { Properties.PropertiesChanged(OBJECT_PATH, PLAYER, props, emptyList()) }
    }

    private fun send(signal: () -> DBusSignal) {
        try {
            connection.sendMessage(signal())
        } catch (e: Exception) {
            System.err.println("MPRIS: signal not sent: ${e.message}") // not-ui
        }
    }

    override fun close() {
        try {
            connection.unExportObject(OBJECT_PATH)
            connection.releaseBusName(busName)
        } catch (_: Exception) {
        }
        connection.disconnect()
    }

    /** The exported object at `/org/mpris/MediaPlayer2`: both MPRIS interfaces and their properties. */
    private inner class Service : MediaPlayer2, MediaPlayer2Player, Properties {
        override fun getObjectPath(): String = OBJECT_PATH

        override fun Raise() = Unit

        override fun Quit() = Unit

        override fun Next() = act(SessionAction.NEXT)

        override fun Previous() = Unit

        override fun Pause() = act(SessionAction.PAUSE)

        override fun Play() = act(SessionAction.PLAY)

        override fun PlayPause() = act(if (model.playbackStatus() == "Playing") SessionAction.PAUSE else SessionAction.PLAY) // not-ui

        override fun Stop() = Unit

        override fun Seek(offset: Long) = Unit

        override fun SetPosition(trackId: DBusPath, position: Long) = Unit

        override fun OpenUri(uri: String) = Unit

        private fun act(action: SessionAction) {
            if (model.offers(action)) onAction(action)
        }

        @Suppress("UNCHECKED_CAST")
        override fun <A : Any?> Get(interfaceName: String, propertyName: String): A {
            val all = GetAll(interfaceName)
            return (all[propertyName] ?: throw DBusExecutionException("No such property: $interfaceName.$propertyName")) as A // not-ui
        }

        override fun <A : Any?> Set(interfaceName: String, propertyName: String, value: A) {
            // Volume, Rate and the rest are read-only here (MPRIS clients may try; nothing changes).
        }

        override fun GetAll(interfaceName: String): Map<String, Variant<*>> = when (interfaceName) {
            ROOT -> MprisModel.rootProperties()
            PLAYER -> model.playerProperties()
            else -> emptyMap()
        }
    }

    companion object {
        const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
        const val ROOT = "org.mpris.MediaPlayer2"
        const val PLAYER = "org.mpris.MediaPlayer2.Player"
        const val BUS_NAME = "org.mpris.MediaPlayer2.togethertunes"

        /**
         * Connects to the session bus ([address], else `DBUS_SESSION_BUS_ADDRESS`) and starts the player; null when
         * there's no session bus (a desktop without one simply has no media controls). A second app instance takes
         * `….togethertunes.instance<pid>`, as MPRIS suggests.
         */
        fun start(onAction: (SessionAction) -> Unit, address: String? = null): MprisMediaControls? {
            val addr = address ?: System.getenv("DBUS_SESSION_BUS_ADDRESS")
            if (addr.isNullOrEmpty()) return null
            val connection = try {
                DBusConnectionBuilder.forAddress(addr).withShared(false).build()
            } catch (e: Exception) {
                System.err.println("MPRIS: no session bus: ${e.message}") // not-ui
                return null
            }
            return try {
                val controls = MprisMediaControls(connection, MprisModel(), onAction)
                connection.exportObject(OBJECT_PATH, controls.service)
                try {
                    connection.requestBusName(BUS_NAME)
                } catch (_: Exception) {
                    controls.busName = "$BUS_NAME.instance${ProcessHandle.current().pid()}" // not-ui
                    connection.requestBusName(controls.busName)
                }
                controls
            } catch (e: Exception) {
                System.err.println("MPRIS: not started: ${e.message}") // not-ui
                connection.disconnect()
                null
            }
        }
    }
}

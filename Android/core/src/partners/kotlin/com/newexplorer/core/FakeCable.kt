package com.newexplorer.core

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * A USB cable to Companion (`--cable-loopback`). As with Android's own accessory file, one read gives one packet and drops what
 * doesn't fit, one write is one packet, and both fail once the cable is pulled out.
 */
class FakeCable(val port: Int = ServerSocket(0).use { it.localPort }, private val app: (InputStream, OutputStream) -> Unit) : Closeable {
    private var door: ServerSocket? = null
    @Volatile private var plugged: Socket? = null
    /** Packets both ways, to see that something really used the cable. */
    @Volatile var bytes = 0L
        private set
    /** Someone trips over it once this much went through. */
    @Volatile var pullAt = Long.MAX_VALUE
    private var reading: Input? = null
    private var writing: Output? = null

    /** Nothing comes from the PC while this is on. */
    @Volatile var stuck = false

    private fun count(more: Int) {
        bytes += more
        if (bytes >= pullAt) {
            pullAt = Long.MAX_VALUE
            pullOut()
        }
    }

    /** The app was ended and started again, and the cable stayed in. */
    fun appAgain() {
        reading = Input(reading!!.data)
        app(reading!!, writing!!)
    }

    fun plugIn() {
        val now = ServerSocket(port, 1, InetAddress.getLoopbackAddress()).also { door = it }
        Thread {
            // The PC's program comes back to the same cable after it was started again.
            while (true) {
                val socket = runCatching { now.accept() }.getOrNull() ?: break
                plugged = socket
                writing = Output(socket)
                reading = Input(DataInputStream(socket.getInputStream().buffered(1 shl 16)))
                app(reading!!, writing!!)
            }
        }.apply { isDaemon = true }.start()
    }

    fun pullOut() {
        door?.close()
        plugged?.close()
    }

    override fun close() = pullOut()

    private inner class Input(val data: DataInputStream) : InputStream() {
        override fun read() = throw IOException("Only packets")
        override fun read(into: ByteArray, at: Int, length: Int): Int {
            // An app that was ended takes nothing more.
            while (reading === this && (stuck || data.available() == 0) && plugged?.isClosed == false) Thread.sleep(1)
            if (reading !== this) throw IOException("Ended")
            val packet = ByteArray(data.readUnsignedShort()).also { data.readFully(it) }
            check(packet.size % 64 != 0) { "A packet that some phones take for an unfinished one" }
            count(packet.size)
            return minOf(length, packet.size).also { packet.copyInto(into, at, 0, it) }
        }
    }

    private inner class Output(socket: Socket) : OutputStream() {
        private val out = socket.getOutputStream()
        override fun write(b: Int) = throw IOException("Only packets")
        override fun write(from: ByteArray, at: Int, length: Int) {
            check(length in 1..16384 && length % 64 != 0) { "A packet that some phones take for an unfinished one" }
            count(length)
            out.write(byteArrayOf((length shr 8).toByte(), length.toByte()) + from.copyOfRange(at, at + length))
        }
    }
}

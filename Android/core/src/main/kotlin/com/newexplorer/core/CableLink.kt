package com.newexplorer.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/**
 * Many connections to one PC over a USB cable. Android's accessory mode gives the app one stream in and one out, where each
 * read and each write is one packet. The other side is `Companion/src/cable.rs`, which describes the frames.
 *
 * Each connection ends at the PC's own HTTPS server. So the saved certificate, the pairing and the grant decide what
 * goes through, as over Wi-Fi. What the PC says about itself here only picks the route: a wrong one fails at the certificate.
 *
 * @param told when the PC is there, when it stopped answering, and at the end. On a thread of the link.
 */
class CableLink(
    private val input: InputStream,
    private val output: OutputStream,
    private val phone: String,
    private val phoneName: String,
    private val told: (CableLink) -> Unit,
) : Closeable {
    private class Line(val near: Socket) {
        val gate = Object()
        val queue = ArrayDeque<ByteArray>()
        var queued = 0
        var ended = false
        var room = WINDOW
        var over = false

        fun stop() {
            synchronized(gate) {
                over = true
                gate.notifyAll()
            }
            runCatching { near.close() }
        }
    }

    private val lines = HashMap<Int, Line>()
    private var last = 0
    private val out = Object()
    @Volatile private var session = 0
    /** Goes up with everything that comes from the PC. */
    @Volatile private var heard = 0L
    @Volatile private var over = false

    /** The PC at the other end while it answers: the fingerprint of its certificate, as it says it. */
    @Volatile var pc: String? = null
        private set
    @Volatile var pcName = ""
        private set
    val ended get() = over
    /** What the PC is told about this phone's files: "on", "off", "unpaired" or "refused". Its window says what to do. */
    @Volatile private var share = ""

    fun start() = apply {
        thread("cable-in") { read() }
        thread("cable-watch") {
            var silent = 0
            while (!over) {
                val before = heard
                Thread.sleep(1000)
                // The PC asks every five seconds. A PC program that ended says nothing, and the cable can't tell. Counted in
                // rounds and not by the clock, because Android may stop the whole app for a while.
                silent = if (heard == before) silent + 1 else 0
                if (pc != null && silent > SILENCE) {
                    lost()
                    told(this)
                }
            }
        }
    }

    private fun lost() {
        pc = null
        session = 0
        drop()
    }

    private fun drop() = synchronized(lines) { lines.values.toList().also { lines.clear() } }.forEach { it.stop() }

    override fun close() {
        if (synchronized(out) { over.also { over = true } }) return
        lost()
        runCatching { input.close() }
        runCatching { output.close() }
        told(this)
    }

    // MARK: Frames

    private fun send(kind: Int, line: Int = 0, data: ByteArray = NOTHING, length: Int = data.size, session: Int = this.session) {
        val size = HEAD + length
        // USB's own packets are 64, 512 or 1024 bytes. A multiple of them could be taken for an unfinished one.
        val packet = ByteArray(if (size % 64 == 0) size + 1 else size)
        packet[0] = kind.toByte()
        packet[2] = (session shr 8).toByte()
        packet[3] = session.toByte()
        for (i in 0..3) packet[4 + i] = (line shr (24 - 8 * i)).toByte()
        packet[8] = (length shr 8).toByte()
        packet[9] = length.toByte()
        data.copyInto(packet, HEAD, 0, length)
        synchronized(out) {
            if (over) throw IOException("The cable is gone")
            output.write(packet)
            output.flush()
        }
    }

    private fun read() {
        val packet = ByteArray(16 * 1024)
        var nothing = 0
        try {
            while (!over) {
                val n = input.read(packet)
                if (n < 0) break
                if (n == 0) {
                    if (++nothing > 1000) break
                    Thread.sleep(5)
                    continue
                }
                nothing = 0
                if (!take(packet, n)) break
            }
        } catch (_: IOException) {
            // Pulled out.
        } finally {
            close()
        }
    }

    private fun take(packet: ByteArray, n: Int): Boolean {
        fun byte(at: Int) = packet[at].toInt() and 255
        if (n < HEAD) return false
        val length = (byte(8) shl 8) or byte(9)
        if (n != HEAD + length && n != HEAD + length + 1) return false
        val kind = byte(0)
        val from = (byte(2) shl 8) or byte(3)
        val id = (4..7).fold(0) { all, at -> (all shl 8) or byte(at) }
        val data = packet.copyOfRange(HEAD, HEAD + length)
        if (kind == HELLO) return hello(from, data)
        // This app began while the PC was in the middle of something with the one before, or it had given the PC up.
        if (session == 0) {
            send(AGAIN, session = from)
            return true
        }
        if (from != session) return true
        heard++
        val line = synchronized(lines) { lines[id] }
        when (kind) {
            DATA -> line?.apply {
                synchronized(gate) {
                    if (ended || queued + data.size > WINDOW) return false
                    queued += data.size
                    queue.addLast(data)
                    gate.notifyAll()
                }
            }
            END -> line?.apply {
                synchronized(gate) {
                    ended = true
                    gate.notifyAll()
                }
            }
            RESET -> line?.stop()
            TAKEN -> line?.apply {
                if (data.size != 4) return false
                synchronized(gate) {
                    room = minOf(WINDOW.toLong(), room + (data.fold(0L) { all, b -> (all shl 8) or (b.toLong() and 255) })).toInt()
                    gate.notifyAll()
                }
            }
            ASK -> send(ANSWER)
            else -> return false
        }
        return true
    }

    private fun hello(from: Int, data: ByteArray): Boolean {
        val said = runCatching { Json.obj(String(data)) }.getOrNull() ?: return false
        val pin = Fingerprint.plain(said["pin"].toString())
        if (said["nx"] != 1L || pin.length != 64 || from == 0) return false
        val new = from != session || pc == null
        if (new) drop()
        session = from
        heard++
        greet()
        pcName = said["pc"].toString().take(64)
        pc = pin
        if (new) told(this)
        return true
    }

    private fun greet() = send(HELLO, data = Json.write(mapOf("nx" to 1, "phone" to phone, "name" to phoneName, "share" to share)).toByteArray())

    /** Says it again when it changed. A Companion that doesn't know the word leaves it out. Not on the main thread. */
    fun shares(now: String) {
        if (share == now) return
        share = now
        if (pc != null) runCatching { greet() }
    }

    // MARK: Connections

    /**
     * Lets [connect] connect a socket to this end. The other side of it goes over the cable. It is a real socket of the
     * phone, because TLS on older Android works with nothing else. The door is open for this one connection only.
     */
    internal fun join(connect: (SocketAddress) -> Unit, port: () -> Int) {
        ServerSocket(0, 1, LOOPBACK).use { door ->
            door.soTimeout = 3000
            connect(door.localSocketAddress)
            while (true) {
                val near = door.accept()
                if (near.port == port()) return open(near)
                near.close()
            }
        }
    }

    private fun open(near: Socket) {
        near.tcpNoDelay = true
        val line = Line(near)
        val id = synchronized(lines) {
            if (pc == null) {
                near.close()
                throw IOException("The cable is gone")
            }
            // Never one that was used before in this session: something of it may still be on its way.
            last += 1
            last.also { lines[it] = line }
        }
        try {
            send(OPEN, id)
        } catch (e: IOException) {
            synchronized(lines) { lines -= id }
            line.stop()
            throw e
        }
        thread("cable-up") { up(id, line) }
        thread("cable-down") { down(id, line) }
    }

    /** From the app to the PC. */
    private fun up(id: Int, line: Line) {
        val chunk = ByteArray(MOST)
        try {
            val from = line.near.getInputStream()
            while (true) {
                val room = synchronized(line.gate) {
                    while (line.room == 0 && !line.over) line.gate.wait()
                    if (line.over) return
                    minOf(line.room, MOST)
                }
                val n = from.read(chunk, 0, room)
                if (n < 0) return send(END, id)
                synchronized(line.gate) { line.room -= n }
                send(DATA, id, chunk, n)
            }
        } catch (_: IOException) {
            reset(id, line)
        } finally {
            half(id, line)
        }
    }

    /** From the PC to the app. */
    private fun down(id: Int, line: Line) {
        var taken = 0
        try {
            val to = line.near.getOutputStream()
            while (true) {
                val next = synchronized(line.gate) {
                    while (line.queue.isEmpty() && !line.ended && !line.over) line.gate.wait()
                    if (line.over) return
                    line.queue.removeFirstOrNull()?.also { line.queued -= it.size }
                } ?: return line.near.shutdownOutput()
                to.write(next)
                taken += next.size
                if (taken >= WINDOW / 4) {
                    send(TAKEN, id, ByteArray(4) { (taken shr (24 - 8 * it)).toByte() })
                    taken = 0
                }
            }
        } catch (_: IOException) {
            reset(id, line)
        } finally {
            half(id, line)
        }
    }

    private fun reset(id: Int, line: Line) {
        val known = synchronized(line.gate) { line.over }
        line.stop()
        if (!known && !over) runCatching { send(RESET, id) }
    }

    private val halves = HashSet<Int>()

    /** The second of the two threads of a connection clears it away. */
    private fun half(id: Int, line: Line) {
        val both = synchronized(lines) {
            if (halves.add(id)) return
            halves -= id
            lines.remove(id, line)
        }
        if (both) line.stop()
    }

    private companion object {
        const val HEAD = 10
        const val MOST = 16_383 - HEAD - 1
        const val WINDOW = 1 shl 20
        const val SILENCE = 15
        const val HELLO = 0
        const val OPEN = 1
        const val DATA = 2
        const val END = 3
        const val RESET = 4
        const val TAKEN = 5
        const val ASK = 6
        const val ANSWER = 7
        const val AGAIN = 8
        val NOTHING = ByteArray(0)
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        fun thread(name: String, body: () -> Unit) = Thread(body, name).apply {
            isDaemon = true
            start()
        }
    }
}

/** The way to a PC: over the cable while that PC is at the other end of it, and over the network otherwise. */
object Cable {
    private val changes = AtomicInteger()

    @Volatile private var link: CableLink? = null

    /** Goes up when a cable comes or goes, so nobody keeps an idle connection of the other way. */
    val turn: Int get() = changes.get()

    /**
     * A link has something new to say. One that ended leaves its place only if it still has it: the cable may have been
     * plugged in again before the end of the old one was noticed.
     */
    @Synchronized fun changed(link: CableLink) {
        if (!link.ended) this.link = link else if (this.link === link) this.link = null
        changes.incrementAndGet()
    }

    /** True while the PC with this certificate is on the cable. */
    fun reaches(fingerprint: String?) = linkTo(fingerprint) != null

    private fun linkTo(fingerprint: String?): CableLink? {
        val now = link ?: return null
        return now.takeIf { fingerprint != null && it.pc == Fingerprint.plain(fingerprint) }
    }

    /** A socket that isn't connected yet and picks its way when it connects. [fingerprint] is the PC it has to reach. */
    fun socket(fingerprint: String?): Socket = object : Socket() {
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val cable = linkTo(fingerprint) ?: return super.connect(endpoint, timeout)
            cable.join({ super.connect(it, timeout) }, { localPort })
        }

        override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)
    }

    internal fun sockets(fingerprint: String?): SocketFactory = object : SocketFactory() {
        override fun createSocket() = socket(fingerprint)
        override fun createSocket(host: String, port: Int) = createSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: InetAddress, port: Int) = createSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: String, port: Int, from: InetAddress, fromPort: Int) = createSocket(host, port)
        override fun createSocket(host: InetAddress, port: Int, from: InetAddress, fromPort: Int) = createSocket(host, port)
    }
}

package com.newexplorer.core

import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

/**
 * Lets a paired PC reach this phone. The phone calls the PC and leaves a few connections there, only to the certificate that
 * was saved for it. They go over the USB cable while that PC is on it ([Cable]), and over the network otherwise. When someone opens the phone on the PC, the PC uses one of them for one request. Nothing listens here.
 * The other side is `Companion/src/phone_tunnel.rs`, and the iPhone's own is `App/PhoneWiFiLink.swift`.
 *
 * @param secret the grant of the pairing, or the PC's password for Companion before Build 76
 * @param key sent along for such an older Companion, which learns it only this way
 * @param working told when the PC begins to use this phone and when it is done. It has to return at once.
 * @param told gets each new [State], on a thread of the link
 */
class PhoneLink(
    address: String,
    private val fingerprint: String,
    private val secret: String,
    private val key: String?,
    private val phone: String,
    private val phoneName: String,
    private val version: String,
    private val server: PhoneServer,
    private val lanes: Int = 6,
    private val working: (Boolean) -> Unit = {},
    private val told: (State) -> Unit,
) : Closeable {
    sealed class State {
        object Connecting : State()
        /** The PC can open this phone now. */
        object Ready : State()
        /** It keeps trying. [why] is for the person. */
        class Waiting(val why: String) : State()
        /** The PC no longer takes this phone: disconnected or removed there. The link is over. */
        object Refused : State()
        object Closed : State()
    }

    private val uri = URI(address)
    private val host = uri.host.removeSurrounding("[", "]")
    private val port = if (uri.port > 0) uri.port else 443
    private val threads = Executors.newCachedThreadPool { Thread(it, "pc-link").apply { isDaemon = true } }
    private val sockets = HashSet<Socket>()
    private val gate = Object()
    /** The connections that wait at the PC and carry nothing. */
    private val idle = HashSet<Socket>()
    private var waiting = 0
    private var serving = 0
    private var failures = 0
    /** Goes up on [retry], so a lane that waits for its next try starts at once. */
    private var round = 0
    private var over = false
    /** Goes up with each connection that the PC took. */
    private var opened = 0
    private var lastOpen = 0L
    private var lastUse = 0L

    @Volatile var state: State = State.Connecting
        private set

    init {
        require(uri.scheme.equals("https", true) && Fingerprint.plain(fingerprint).length == 64) { "Only a pinned PC" }
    }

    fun start() = apply { repeat(lanes) { lane -> threads.execute { lane(lane) } } }

    /** The network came back or the app is on the screen again: every waiting lane tries now. */
    fun retry() = synchronized(gate) {
        failures = 0
        round++
        gate.notifyAll()
    }

    /** A cable came or went: the waiting connections are made again on the new way. A copy that runs stays on its own. */
    fun move() {
        val old = synchronized(gate) { idle.toList() }
        retry()
        old.forEach { runCatching { it.close() } }
    }

    /** Ends the connections and every copy on them. */
    override fun close() = end(State.Closed)

    private fun end(last: State) {
        val open = synchronized(gate) {
            if (over) return
            over = true
            gate.notifyAll()
            sockets.toList().also { sockets.clear() }
        }
        server.close()
        open.forEach { runCatching { it.close() } }
        threads.shutdown()
        synchronized(gate) { state = last }
        told(last)
    }

    private fun tell(next: State) {
        synchronized(gate) {
            if (state === next || over) return
            state = next
        }
        told(next)
    }

    /**
     * The first two lanes always keep a connection at the PC. The others join when the PC begins to use the phone, for a page
     * of small pictures. While the PC is away only the first one keeps calling, so an idle phone does next to nothing.
     */
    private fun lane(number: Int) {
        while (synchronized(gate) { !over }) {
            if (number >= STANDING) rest(Long.MAX_VALUE) { inUse() }
            val before = synchronized(gate) { round }
            val problem = try {
                once()
                continue
            } catch (_: Refused) {
                return end(State.Refused)
            } catch (e: Exception) {
                e
            }
            val wait = synchronized(gate) {
                if (over) return
                if (number == 0) failures++
                if (problem is Slow) 60_000L else minOf(60_000L, 1500L shl minOf(failures, 6))
            }
            val why = when (problem) {
                is ExplorerError -> problem.message!!
                // The cable itself works, so Wi-Fi isn't what is missing. The kind of the problem is for whoever looks into it.
                else -> if (Cable.reaches(fingerprint)) "The PC is on the USB cable but didn’t take the connection (${problem.javaClass.simpleName}). It’s tried again." else "The PC can’t be reached. It has to be on, on the same Wi-Fi, with “Share over Wi-Fi” on in NewExplorer Companion."
            }
            // It ended because the way changed, so the new one is tried at once.
            if (synchronized(gate) { round != before }) continue
            lost(State.Waiting(why))
            val calls = synchronized(gate) { opened }
            rest(if (number == 0) wait else Long.MAX_VALUE) { opened != calls }
        }
    }

    private fun inUse() = serving > 0 || lastUse != 0L && System.nanoTime() - lastUse < TimeUnit.SECONDS.toNanos(60)

    /** Waits for [time] milliseconds, until [enough], or until [retry] or the end. */
    private fun rest(time: Long, enough: () -> Boolean = { false }) = synchronized(gate) {
        val before = round
        val start = System.nanoTime()
        while (!over && round == before && !enough()) {
            val left = time - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            if (left <= 0) break
            gate.wait(left)
        }
    }

    /** The PC closes connections it didn't need after 50 seconds, so a short gap isn't worth a word. */
    private fun lost(next: State) {
        val quiet = synchronized(gate) { waiting + serving > 0 || System.nanoTime() - lastOpen < TimeUnit.SECONDS.toNanos(5) && state is State.Ready }
        if (!quiet) tell(next)
    }

    private class Refused : Exception()
    private class Slow(message: String) : ExplorerError(message)

    /** One connection: opened, left at the PC, and given to a request when the PC wants one. */
    private fun once() {
        val tls = PinnedTls(host, fingerprint)
        val plain = Cable.socket(fingerprint)
        var socket: Socket = plain
        var handed = false
        keep(plain)
        try {
            plain.tcpNoDelay = true
            plain.connect(InetSocketAddress(host, port), 8000)
            plain.soTimeout = 12_000
            socket = tls.socketFactory.createSocket(plain, host, port, true)
            keep(socket)
            try {
                (socket as SSLSocket).startHandshake()
            } catch (e: IOException) {
                if (tls.refused != null) throw Slow("The PC shows another certificate than the one that was saved, so nothing was sent.")
                throw e
            }
            socket.getOutputStream().apply {
                write(hello().toByteArray(Charsets.ISO_8859_1))
                flush()
            }
            val input = socket.getInputStream()
            head(input)
            synchronized(gate) {
                failures = 0
                opened++
                waiting++
                idle += plain
                gate.notifyAll()
            }
            tell(State.Ready)
            val go = try {
                // Longer than the PC keeps one, so only a connection that died without a word runs into this.
                socket.soTimeout = 75_000
                input.read()
            } catch (_: SocketTimeoutException) {
                -1
            } finally {
                synchronized(gate) {
                    waiting--
                    idle -= plain
                    lastOpen = System.nanoTime()
                }
            }
            if (go != 'G'.code) return rest(200)
            socket.soTimeout = 120_000
            val used = socket
            if (!use(1)) return
            handed = true
            // This lane goes on with a new connection, so the PC always finds one.
            val answer = Runnable {
                try {
                    used.getOutputStream().apply {
                        write('K'.code)
                        flush()
                    }
                    server.serve(used.getInputStream(), used.getOutputStream())
                } catch (_: Throwable) {
                    // The PC went away or stopped it. What was half-copied is already gone. Anything else ends this one
                    // request too, and never the app.
                } finally {
                    drop(used, plain)
                    use(-1)
                }
            }
            try {
                threads.execute(answer)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                drop(used, plain)
                use(-1)
            }
        } finally {
            if (!handed) drop(socket, plain)
        }
    }

    /** Counts the requests being answered. False when the link is over. */
    private fun use(change: Int): Boolean = synchronized(gate) {
        if (over && change > 0) return false
        val before = serving
        serving += change
        lastOpen = System.nanoTime()
        lastUse = lastOpen
        gate.notifyAll()
        // Told in here, so "done" can't overtake "begins".
        if (before == 0 || serving == 0) working(change > 0)
        true
    }

    private fun keep(socket: Socket) = synchronized(gate) {
        if (over) {
            socket.close()
            throw IOException("Closed")
        }
        sockets += socket
    }

    private fun drop(vararg some: Socket) {
        synchronized(gate) { sockets -= some.toSet() }
        some.forEach { runCatching { it.close() } }
    }

    private fun hello(): String {
        fun plain(text: String) = java.net.URLEncoder.encode(text, "UTF-8").replace("+", "%20")
        val name = if (':' in host) "[$host]" else host
        return "POST /_nx/v1/phone-tunnel HTTP/1.1\r\nHost: $name:$port\r\nAuthorization: Bearer $secret\r\n" +
            "X-NX-Phone-Id: ${plain(phone)}\r\nX-NX-Phone-Name: ${plain(phoneName)}\r\nX-NX-Phone-Version: ${plain(version)}\r\n" +
            (if (key == null) "" else "X-NX-Phone-Key: $key\r\n") + "Content-Length: 0\r\n\r\n"
    }

    /** The PC's answer. Byte by byte, since what follows it is the PC's word to begin. */
    private fun head(input: java.io.InputStream) {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0 || text.length > 8192) throw IOException("No answer")
            text.append(next.toChar())
        }
        when (text.split(' ').getOrNull(1)?.toIntOrNull()) {
            200 -> return
            401, 403 -> throw Refused()
            else -> throw Slow("NewExplorer Companion on the PC doesn’t know how to open a phone over Wi-Fi. Update it.")
        }
    }

    private companion object {
        /** Connections that wait at the PC even when nobody uses the phone there. */
        const val STANDING = 2
    }
}

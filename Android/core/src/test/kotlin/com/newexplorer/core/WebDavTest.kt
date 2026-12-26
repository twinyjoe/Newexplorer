package com.newexplorer.core

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URLDecoder

/** A small WebDAV server over a real folder. */
private class Dav(private val folder: File) : Dispatcher() {
    private fun file(path: String) = File(folder, URLDecoder.decode(path.replace("+", "%2B"), "UTF-8").removePrefix("/dav").trimStart('/'))

    private fun row(file: File): String {
        val path = "/dav/" + file.relativeTo(folder).invariantSeparatorsPath.split('/').filter { it.isNotEmpty() && it != "." }
            .joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val kind = if (file.isDirectory) "<d:collection/>" else ""
        val date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.Instant.ofEpochMilli(file.lastModified()).atZone(java.time.ZoneOffset.UTC))
        return "<d:response><d:href>$path</d:href><d:propstat><d:prop><d:resourcetype>$kind</d:resourcetype>" +
            "<d:getcontentlength>${file.length()}</d:getcontentlength><d:getlastmodified>$date</d:getlastmodified></d:prop></d:propstat></d:response>"
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val code = MockResponse()
        if (request.getHeader("Authorization") != "Basic YW1pbmU6cGFzcw==") return code.setResponseCode(401)
        val file = file(request.path!!.substringBefore('?'))
        return when (request.method) {
            "PROPFIND" -> if (!file.exists()) code.setResponseCode(404) else {
                val rows = listOf(file) + if (request.getHeader("Depth") == "1") file.listFiles().orEmpty().toList() else emptyList()
                code.setResponseCode(207).setBody("<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\">${rows.joinToString("") { row(it) }}</d:multistatus>")
            }
            "GET" -> {
                val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                if (!file.isFile) code.setResponseCode(404)
                else code.setResponseCode(if (from == null) 200 else 206).setBody(okio.Buffer().write(file.readBytes().drop(from ?: 0).toByteArray()))
            }
            "PUT" -> if (file.exists() && request.getHeader("If-None-Match") == "*") code.setResponseCode(412) else {
                file.writeBytes(request.body.readByteArray())
                code.setResponseCode(201)
            }
            "MKCOL" -> code.setResponseCode(if (file.mkdir()) 201 else 405)
            "DELETE" -> code.setResponseCode(if (file.deleteRecursively()) 204 else 500)
            "MOVE" -> {
                val target = file(java.net.URI(request.getHeader("Destination")!!).rawPath)
                if (target.exists() && request.getHeader("Overwrite") == "F") code.setResponseCode(412)
                else code.setResponseCode(if (file.renameTo(target)) 201 else 409)
            }
            else -> code.setResponseCode(405)
        }
    }
}

class WebDavTest {
    @get:Rule val temporary = TemporaryFolder()
    private val server = MockWebServer()
    private val login = DavLogin.Password("amine", "pass")

    @After fun stop() = server.shutdown()

    @Test fun files() {
        val folder = temporary.newFolder("server")
        server.dispatcher = Dav(folder)
        WebDavBackend(server.url("/dav").toString(), login).use {
            checkServer(it, folder, temporary.local("phone"), Journal(File(temporary.root, "journal")))
        }
        WebDavBackend(server.url("/dav").toString(), DavLogin.None).use {
            assertThrows(SignInFailed::class.java) { it.list("/") }
        }
    }

    private fun listing(body: String): List<Entry> {
        server.enqueue(MockResponse().setResponseCode(207).setBody(body))
        return WebDavBackend(server.url("/a b/").toString(), DavLogin.None).use { it.list("/x") }
    }

    @Test fun readsOnlyWhatWasAskedFor() {
        fun row(href: String) = "<response><href>$href</href><propstat><prop><resourcetype/></prop></propstat></response>"
        val rows = listing(
            "<multistatus xmlns=\"DAV:\">" + listOf(
                "/a%20b/x/", "/a%20b/x/1%252F.txt", "${server.url("/")}a%20b/x/full", "/a%20b/x/%2e%2e/up", "/other/x/no", "/a%20b/x/deep/no", "/a%20b/x/a%2Fb",
            ).joinToString("") { row(it) } + "</multistatus>",
        )
        assertEquals(listOf("1%2F.txt", "full"), rows.map { it.name })
        assertThrows(ExplorerError::class.java) { listing("<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><multistatus xmlns=\"DAV:\"/>") }
        assertThrows(ExplorerError::class.java) { listing("<multistatus") }
    }

    @Test fun aRedirectNeverGetsThePassword() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/elsewhere")))
        WebDavBackend(server.url("/").toString(), login).use { assertThrows(ExplorerError::class.java) { it.list("/") } }
        assertEquals(1, server.requestCount)
    }

    @Test fun aFileThatEndsTooEarlyIsNoticed() {
        server.enqueue(MockResponse().setBody("0123456789").setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        WebDavBackend(server.url("/").toString(), login).use { dav ->
            assertTrue(runCatching { dav.get("/x") }.isFailure)
        }
    }

    @Test fun readsAddresses() {
        assertEquals("https://nas:5006/home/", WebDavBackend.parse(" nas:5006/home?x#y").toString())
        assertThrows(ExplorerError::class.java) { WebDavBackend.parse("ftp://nas") }
        assertThrows(ExplorerError::class.java) { WebDavBackend.parse("") }
        assertEquals(1_700_000_000_000, DavXml.date("Tue, 14 Nov 2023 22:13:20 GMT"))
        assertNull(DavXml.date("yesterday"))
    }
}

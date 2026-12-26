package com.newexplorer.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.newexplorer.core.Backend
import com.newexplorer.core.CompanionBackend
import com.newexplorer.core.DavLogin
import com.newexplorer.core.Journal
import com.newexplorer.core.Json
import com.newexplorer.core.Pairing
import com.newexplorer.core.SftpBackend
import com.newexplorer.core.SftpLogin
import com.newexplorer.core.SmbBackend
import com.newexplorer.core.SmbLogin
import com.newexplorer.core.WebDavBackend
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A saved PC or server.
 * @param address the host, or the whole address for WebDAV and Companion
 * @param trust the certificate or host key that the person accepted
 * @param opens the PC may open this phone's files and photos. See [PcAccess].
 */
data class Server(
    val kind: Kind,
    val name: String,
    val address: String,
    val port: Int = 0,
    val share: String = "",
    val user: String = "",
    val secret: String = "",
    val key: String? = null,
    val trust: String? = null,
    val pairing: Pairing? = null,
    val opens: Boolean = false,
    val id: String = Journal.newId(),
) {
    enum class Kind(val title: String, val icon: Int) {
        COMPANION("NewExplorer Companion", R.drawable.ic_pc),
        SMB("Network share (SMB)", R.drawable.ic_server),
        SFTP("SFTP / SSH", R.drawable.ic_server),
        WEBDAV("WebDAV server", R.drawable.ic_globe),
    }

    val title: String get() = name.ifBlank { address } + if (share.isEmpty()) "" else "/$share"

    /** Companion before Build 76 gave this phone no grant, so the PC's own password is kept. */
    val hasGrant: Boolean get() = pairing != null && secret.length == 64

    fun backend(): Backend = when (kind) {
        Kind.SMB -> SmbBackend(SmbLogin(address, user, secret, port = if (port == 0) 445 else port), share, name)
        Kind.SFTP -> SftpBackend(SftpLogin(address, user, secret, key, if (port == 0) 22 else port), trust, share.ifEmpty { "/" }, name)
        Kind.WEBDAV -> WebDavBackend(address, if (user.isEmpty()) DavLogin.None else DavLogin.Password(user, secret), trust, name)
        Kind.COMPANION -> CompanionBackend(address, DavLogin.Token(secret), trust, name)
    }

    // The secrets are only ever written through a lock. See [Servers].
    override fun toString() = "$kind $title"

    fun toMap() = mapOf(
        "kind" to kind.name, "name" to name, "address" to address, "port" to port, "share" to share, "user" to user, "secret" to secret,
        "key" to key, "trust" to trust, "pairing" to pairing?.id, "pairingKey" to pairing?.key, "opens" to opens, "id" to id,
    )

    companion object {
        fun of(map: Map<*, *>): Server? {
            fun text(key: String) = map[key] as? String
            val pairing = text("pairing")?.let { id -> text("pairingKey")?.let { Pairing(id, it) } }
            return Server(
                Kind.values().firstOrNull { it.name == text("kind") } ?: return null, text("name").orEmpty(), text("address") ?: return null,
                (map["port"] as? Number)?.toInt() ?: 0, text("share").orEmpty(), text("user").orEmpty(), text("secret").orEmpty(),
                text("key"), text("trust"), pairing, map["opens"] == true, text("id") ?: return null,
            )
        }
    }
}

/** The saved servers with their passwords, locked with a key that stays in the phone's Android Keystore. */
class Servers(context: Context, private val lock: Lock) {
    interface Lock {
        fun close(plain: ByteArray): ByteArray
        fun open(locked: ByteArray): ByteArray
    }

    private val store = context.getSharedPreferences("servers", Context.MODE_PRIVATE)
    private var saved: List<Server>? = null

    val all: List<Server>
        @Synchronized get() = saved ?: read().also { saved = it }

    private fun read(): List<Server> {
        val text = store.getString("list", null) ?: return emptyList()
        // After a restore on another phone the key is gone. Then the list starts empty.
        return runCatching {
            val rows = Json.parse(String(lock.open(Base64.decode(text, Base64.NO_WRAP)))) as List<*>
            rows.mapNotNull { row -> (row as? Map<*, *>)?.let { Server.of(it) } }
        }.getOrDefault(emptyList())
    }

    /** Adds a server, or replaces the one with its id. */
    @Synchronized fun save(server: Server) = write(all.filter { it.id != server.id } + server)

    @Synchronized fun forget(server: Server) = write(all.filter { it.id != server.id })

    private fun write(list: List<Server>) {
        val text = Base64.encodeToString(lock.close(Json.write(list.map { it.toMap() }).toByteArray()), Base64.NO_WRAP)
        store.edit().putString("list", text).apply()
        saved = list
    }

    object KeystoreLock : Lock {
        private const val NAME = "servers"

        private fun key(): SecretKey {
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (keys.getKey(NAME, null) as? SecretKey)?.let { return it }
            val rules = KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build()
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(rules) }.generateKey()
        }

        override fun close(plain: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
            return cipher.iv + cipher.doFinal(plain)
        }

        override fun open(locked: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, locked, 0, 12)) }
            return cipher.doFinal(locked, 12, locked.size - 12)
        }
    }
}

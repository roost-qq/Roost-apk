package io.github.roostqq.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object CipherBox {
    private const val FORMAT: Byte = 1
    fun seal(key: SecretKey, name: String, bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        require(cipher.iv.size == 12)
        cipher.updateAAD(("roost.v1." + name).toByteArray())
        return byteArrayOf(FORMAT) + cipher.iv + cipher.doFinal(bytes)
    }

    fun open(key: SecretKey, name: String, bytes: ByteArray): ByteArray {
        require(bytes.size >= 29 && bytes[0] == FORMAT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 1, 12))
        cipher.updateAAD(("roost.v1." + name).toByteArray())
        return cipher.doFinal(bytes, 13, bytes.size - 13)
    }
}

// AtomicFile may log a failed rename without throwing. Verify each write, even
// journal copies, before relying on it. Sync the parent directory between phases
// so a power loss cannot leave a durable marker without its corresponding files.
internal class RestoreJournal(
    private val read: (String) -> JSONObject?,
    private val write: (String, JSONObject?) -> Unit,
    private val syncDirectory: () -> Unit,
) {
    private val slots = listOf("settings", "ledger", "plugins", "computer")

    // Object member order and the Int/Long distinction need not survive JSON parsing.
    private fun same(expected: Any?, actual: Any?): Boolean = when (expected) {
        is JSONObject -> actual is JSONObject && expected.length() == actual.length() &&
            expected.keys().asSequence().all { key -> actual.has(key) && same(expected.get(key), actual.get(key)) }
        is JSONArray -> actual is JSONArray && expected.length() == actual.length() &&
            (0 until expected.length()).all { same(expected.get(it), actual.get(it)) }
        is Number -> actual is Number && expected.toString() == actual.toString()
        else -> expected == actual
    }

    private fun replace(name: String, data: JSONObject?) {
        write(name, data)
        check(same(data, read(name)))
    }

    private fun discardCopies() {
        for (name in slots) write("before-$name", null)
    }

    fun clear() {
        replace("restore", null)
        syncDirectory()
        discardCopies()
    }

    fun recover() {
        val marker = read("restore") ?: return discardCopies()
        for (name in slots) {
            val original = if (marker.getBoolean(name)) checkNotNull(read("before-$name")) else null
            replace(name, original)
        }
        syncDirectory()
        clear()
    }

    fun restore(snapshot: LocalSnapshot) {
        recover()
        val marker = JSONObject()
        for (name in slots) {
            val previous = read(name)
            if (previous != null) replace("before-$name", previous)
            marker.put(name, previous != null)
        }
        syncDirectory()
        replace("restore", marker)
        syncDirectory()
        try {
            replace("settings", snapshot.config.encode())
            replace("ledger", snapshot.book.encode())
            replace("plugins", snapshot.plugins.encode())
            replace("computer", snapshot.link?.encode())
            val verified = LocalSnapshot(Config.decode(checkNotNull(read("settings"))),
                Book.decode(checkNotNull(read("ledger"))), PluginState.decode(checkNotNull(read("plugins"))),
                read("computer")?.let(SyncBook::read))
            check(verified == snapshot)
            syncDirectory()
            clear()
        } catch (error: Exception) {
            recover()
            throw error
        }
    }
}

/** A key generated inside Android Keystore. Atomic files are private and excluded from backup. */
internal class Vault(context: Context) : BookStorage, PluginStorage, SyncStorage {
    private val root = context.noBackupFilesDir
    private val alias = "roost.local.v1"
    private val keystore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
    private var cached: SecretKey? = null

    private fun key(create: Boolean): SecretKey {
        cached?.let { return it }
        val existing = keystore.getKey(alias, null) as? SecretKey
        if (existing != null) { cached = existing; return existing }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        return generator.generateKey().also { cached = it }
    }

    private fun file(name: String) = AtomicFile(File(root, name + ".enc"))

    @Synchronized
    private fun get(name: String): JSONObject? {
        val slot = file(name)
        val encrypted = try {
            slot.openRead().use { input ->
                check(input.channel.size() in 29..4_000_000)
                input.readBytes()
            }
        } catch (e: java.io.FileNotFoundException) {
            if (slot.baseFile.exists()) throw e
            return null
        }
        val plain = CipherBox.open(key(false), name, encrypted)
        return try { JSONObject(plain.toString(Charsets.UTF_8)) } finally { plain.fill(0) }
    }

    @Synchronized
    private fun set(name: String, obj: JSONObject) {
        val slot = file(name)
        val plain = obj.toString().toByteArray()
        val encrypted = try {
            require(plain.size <= 4_000_000 - 29)
            CipherBox.seal(key(true), name, plain)
        } finally { plain.fill(0) }
        val out = slot.startWrite()
        try {
            out.write(encrypted)
            out.fd.sync()
            slot.finishWrite(out)
        } catch (e: Exception) {
            slot.failWrite(out)
            throw e
        }
    }

    private var active: Config? = null
    private val journal = RestoreJournal(::get, { name, data ->
        if (data == null) file(name).delete() else set(name, data)
    }) {
        val directory = Os.open(root.absolutePath, OsConstants.O_RDONLY, 0)
        try { Os.fsync(directory) } finally { Os.close(directory) }
    }

    @Synchronized
    fun config(): Config? {
        journal.recover()
        return get("settings")?.let(Config::decode).also { active = it }
    }

    @Synchronized
    fun restore(snapshot: LocalSnapshot) {
        journal.restore(snapshot)
        active = snapshot.config
    }

    @Synchronized
    fun save(config: Config) {
        set("settings", config.encode())
        active = config
    }

    @Synchronized
    fun flushChecks(checks: WizardChecks) {
        val current = active ?: return
        // A later save, persona sync or reset may have overtaken this callback.
        if (current.checks === checks) set("settings", current.encode())
    }
    override fun read() = get("ledger")?.let(Book::decode)
    override fun write(book: Book) = set("ledger", book.encode())
    override fun readPlugins() = get("plugins")?.let(PluginState::decode)
    override fun writePlugins(state: PluginState) = set("plugins", state.encode())
    override fun readLink() = get("computer")?.let(SyncBook::read)
    @Synchronized
    override fun writeLink(value: SyncBook?) {
        if (value != null) set("computer", value.encode()) else {
            val target = file("computer")
            target.delete()
            check(!target.baseFile.exists())
        }
    }

    @Synchronized
    fun delete() {
        active = null
        journal.clear()
        file("settings").delete()
        file("ledger").delete()
        file("plugins").delete()
        file("computer").delete()
        if (keystore.containsAlias(alias)) keystore.deleteEntry(alias)
        cached = null
    }
}

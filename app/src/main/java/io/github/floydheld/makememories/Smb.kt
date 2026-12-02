package io.github.floydheld.makememories

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msdtyp.FileTime
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.protocol.commons.socket.ProxySocketFactory
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import java.io.IOException
import java.io.InputStream
import java.util.EnumSet
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import com.hierynomus.smbj.share.File as SmbFile

// SMB2/3 access. Paths look like smb://host/share/folder/file.jpg; the login comes from the SMB shares in settings.
// Everything here blocks on the network, so call it off the main thread.
object Smb {
    lateinit var context: Context
    private val config = SmbConfig.builder()
        // a dead connection is noticed after this long, then on() connects anew
        .withTimeout(15, TimeUnit.SECONDS)
        .withSoTimeout(15, TimeUnit.SECONDS)
        // connecting gives up after 8 s (smbj's default is 5), then tries again (see connect)
        .withSocketFactory(ProxySocketFactory(8000))
        // Android's own crypto lacks MD4, which NTLM logins need
        .withSecurityProvider(BCSecurityProvider())
        .build()
    // keeps one connection per server and hands it out again (also for several shares on one server)
    private val client = SMBClient(config)
    private val shares = HashMap<String, DiskShare>()

    class Entry(val path: String, val isDir: Boolean, val size: Long)

    // host, share, path inside the share with backslashes
    private fun split(p: String): Triple<String, String, String> {
        val parts = p.removePrefix("smb://").split('/', limit = 3)
        return Triple(parts[0], parts.getOrElse(1) { "" }, parts.getOrElse(2) { "" }.trim('/').replace('/', '\\'))
    }

    @Synchronized
    private fun share(host: String, name: String): DiskShare {
        val key = "$host/$name"
        shares[key]?.takeIf { it.isConnected && it.treeConnect.session.connection.isConnected }?.let { return it }
        val server = Prefs(context).servers.firstOrNull { it.host == host && it.share == name } ?: error("no login for $key in settings")
        val password = Secret.decrypt(server.password) ?: error("the password for $key needs to be entered again in settings")
        Progress.say("Connecting to $key")
        val session = client.connect(host).authenticate(AuthenticationContext(server.user, password.toCharArray(), null))
        return (session.connectShare(name) as DiskShare).also { shares[key] = it }
    }

    // Drops all kept connections (see App); the next call connects anew. Blocks briefly, so not on the main thread.
    @Synchronized
    fun reset() {
        shares.values.forEach { runCatching { it.treeConnect.session.connection.close(true) } }
        shares.clear()
    }

    // A connection kept from before the Wi-Fi changed, the phone slept or the server restarted can still look connected and fail on use, and
    // one dropped by reset (coming back to the app) while a folder was being read fails as closed: then it is dropped and the call tried once
    // more on a fresh one. Not for writes from a stream, which can't be read twice.
    private fun <T> on(p: String, retry: Boolean = true, block: (DiskShare, String) -> T): T {
        val (host, name, path) = split(p)
        val used = connect(host, name)
        try {
            return block(used, path)
        } catch (e: Exception) {
            if (!retry || !broken(e)) throw e
            Progress.say("The connection to $host/$name was lost, connecting again")
            // only the one that failed: another call may have connected anew already
            synchronized(this) { if (shares["$host/$name"] === used) shares.remove("$host/$name")?.let { runCatching { it.treeConnect.session.connection.close(true) } } }
            return block(connect(host, name), path)
        }
    }

    // The share, connecting when needed, with two more tries 2 s apart: a VPN like Tailscale may need a moment after the phone slept
    private fun connect(host: String, name: String): DiskShare {
        var tries = 0
        while (true) {
            try {
                return share(host, name)
            } catch (e: Exception) {
                if (++tries == 3 || !broken(e)) throw e
                Progress.say("Can't reach $host yet, trying again")
                Thread.sleep(2000)
            }
        }
    }

    private fun broken(e: Throwable) = generateSequence(e) { it.cause }.any { it is TransportException || it is IOException || (it is SMBApiException && it.status in BROKEN) || (it is SMBRuntimeException && it.message.orEmpty().contains("closed")) }

    private val BROKEN = setOf(NtStatus.STATUS_NETWORK_NAME_DELETED, NtStatus.STATUS_USER_SESSION_DELETED, NtStatus.STATUS_NETWORK_SESSION_EXPIRED, NtStatus.STATUS_CONNECTION_DISCONNECTED)

    // Tries the login on a connection of its own: null when it works, else what went wrong. Not the kept one to that server, which may be
    // stale, and which closing would cut off from the shares using it.
    fun test(host: String, share: String, user: String, password: String): Throwable? = runCatching {
        SMBClient(config).use { it.connect(host).use { c -> c.authenticate(AuthenticationContext(user, password.toCharArray(), null)).connectShare(share).close() } }
    }.exceptionOrNull()

    // with a pattern like "IMG_1234.*" only the matching entries, picked out by the server
    fun list(dir: String, pattern: String? = null): List<Entry> = on(dir) { s, d ->
        s.list(d, pattern).filter { it.fileName != "." && it.fileName != ".." }.map {
            Entry("${dir.trimEnd('/')}/${it.fileName}", it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L, it.endOfFile)
        }
    }

    fun exists(p: String) = on(p) { s, f -> f.isEmpty() || s.fileExists(f) || s.folderExists(f) }

    fun openRead(p: String): SmbFile = on(p) { s, f -> s.openFile(f, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null) }

    // for small changes in place, e.g. a video's rotation
    fun openReadWrite(p: String): SmbFile = on(p) { s, f -> s.openFile(f, EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null) }

    fun setModified(p: String, millis: Long) = on(p) { s, f ->
        val b = s.getFileInformation(f).basicInformation
        s.setFileInformation(f, FileBasicInformation(b.creationTime, b.lastAccessTime, FileTime.ofEpochMillis(millis), FileTime.ofEpochMillis(millis), b.fileAttributes))
    }

    fun readBytes(p: String) = openRead(p).use { it.inputStream.readBytes() }

    // only the first bytes, e.g. for the EXIF block with its small preview
    fun readStart(p: String, max: Int): ByteArray = openRead(p).use { f ->
        val buf = ByteArray(max)
        var n = 0
        while (n < max) {
            val r = f.read(buf, n.toLong(), n, max - n)
            if (r <= 0) break
            n += r
        }
        buf.copyOf(n)
    }

    // only a new file, never over one that is there; created hears when it was made, before its contents are written
    fun write(p: String, input: InputStream, created: () -> Unit = {}) = on(p, retry = false) { s, f ->
        s.openFile(f, EnumSet.of(AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_CREATE, null).also { created() }.use { out -> out.outputStream.use { input.copyTo(it) } }
    }

    fun size(p: String) = on(p) { s, f -> s.getFileInformation(f).standardInformation.endOfFile }

    // modified and created, in epoch milliseconds
    fun times(p: String): Pair<Long, Long> = on(p) { s, f ->
        s.getFileInformation(f).basicInformation.let { it.lastWriteTime.toEpochMillis() to it.creationTime.toEpochMillis() }
    }

    fun mkdirs(dir: String) = on(dir) { s, d ->
        // usually it is there already: one question instead of one per level
        if (d.isEmpty() || s.folderExists(d)) return@on
        var cur = ""
        for (part in d.split('\\').filter { it.isNotEmpty() }) {
            cur = if (cur.isEmpty()) part else "$cur\\$part"
            if (!s.folderExists(cur)) s.mkdir(cur)
        }
    }

    fun delete(p: String) = on(p) { s, f -> s.rm(f) }

    fun deleteDir(p: String) = on(p) { s, f -> s.rmdir(f, true) }

    fun sameShare(a: String, b: String) = split(a).let { x -> split(b).let { y -> x.first == y.first && x.second == y.second } }

    // Server-side rename or move within one share: nothing is downloaded. replace: over a file that is there, in one step
    fun rename(from: String, to: String, replace: Boolean = false) {
        val target = split(to).third
        on(from) { s, f ->
            val access = EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ)
            val entry = if (s.folderExists(f)) s.openDirectory(f, access, null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            else s.openFile(f, access, null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            entry.use { it.rename(target, replace) }
        }
    }
}

// Lets MediaMetadataRetriever read a video on a share in small pieces
class SmbMediaSource(path: String) : MediaDataSource() {
    private val file = Smb.openRead(path)
    private val size = file.fileInformation.standardInformation.endOfFile

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= size) return -1
        val n = file.read(buffer, position, offset, length)
        return if (n <= 0) -1 else n
    }

    override fun getSize() = size

    override fun close() = file.close()
}

// Lets the video player stream from a share, reading only what it plays or seeks to. The player asks for small pieces; each would be a trip to
// the server and back, which over a slow or distant connection (a VPN) leaves it waiting most of the time. So a thread of its own reads ahead
// in big chunks, up to AHEAD of them, while the player takes what is there.
@OptIn(UnstableApi::class)
class SmbDataSource : BaseDataSource(true) {
    private var file: SmbFile? = null
    private var uri: Uri? = null
    private var left = 0L
    private var reader: Thread? = null
    // the chunks read, in order; an empty one at the end of the file, an error as it happened
    private var chunks = LinkedBlockingQueue<Result<ByteArray>>(AHEAD)
    private var chunk = ByteArray(0)
    private var at = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val f = Smb.openRead(dataSpec.uri.toString())
        file = f
        uri = dataSpec.uri
        left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else f.fileInformation.standardInformation.endOfFile - dataSpec.position
        val queue = LinkedBlockingQueue<Result<ByteArray>>(AHEAD)
        chunks = queue
        chunk = ByteArray(0)
        at = 0
        val end = dataSpec.position + left
        reader = Thread {
            var pos = dataSpec.position
            try {
                while (pos < end) {
                    val got = runCatching {
                        val b = ByteArray(minOf(CHUNK.toLong(), end - pos).toInt())
                        var n = 0
                        while (n < b.size) {
                            val r = f.read(b, pos + n, n, b.size - n)
                            if (r <= 0) break
                            n += r
                        }
                        if (n == b.size) b else b.copyOf(n)
                    }
                    queue.put(got)
                    val size = got.getOrNull()?.size ?: return@Thread
                    if (size == 0) return@Thread
                    pos += size
                }
                queue.put(Result.success(ByteArray(0)))
            } catch (_: InterruptedException) {
                // closed
            }
        }.apply {
            name = "SMB read-ahead"
            isDaemon = true
            start()
        }
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left <= 0) return C.RESULT_END_OF_INPUT
        if (at >= chunk.size) {
            chunk = chunks.take().getOrElse { throw IOException(it) }
            at = 0
            if (chunk.isEmpty()) return C.RESULT_END_OF_INPUT
        }
        val n = minOf(length.toLong(), left, (chunk.size - at).toLong()).toInt()
        System.arraycopy(chunk, at, buffer, offset, n)
        at += n
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri() = uri

    override fun close() {
        reader?.interrupt()
        reader = null
        runCatching { file?.close() }
        file = null
        chunks.clear()
        if (uri != null) transferEnded()
        uri = null
    }

    companion object {
        // 1 MB a read, up to 16 MB ahead
        private const val CHUNK = 1 shl 20
        private const val AHEAD = 16
    }
}

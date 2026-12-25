package team.elrant.bubbles.secrets

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout.PathElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.charset.StandardCharsets

/** [CredentialApi] on the `Cred*W` functions of `Advapi32.dll`, for 64-bit Windows. */
internal class Advapi32Credentials private constructor(library: SymbolLookup) : CredentialApi {
    private val lastError = Linker.Option.captureCallState("GetLastError")
    private val credRead = library.function(
        "CredReadW",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS),
        lastError,
    )
    private val credWrite = library.function(
        "CredWriteW",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
        lastError,
    )
    private val credDelete = library.function(
        "CredDeleteW",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        lastError,
    )
    private val credFree = library.function("CredFree", FunctionDescriptor.ofVoid(ADDRESS))

    override fun read(target: String): ByteArray = Arena.ofConfined().use { arena ->
        val state = arena.allocate(Linker.Option.captureStateLayout())
        val result = arena.allocate(ADDRESS)
        val ok = credRead.invoke(state, arena.wide(target), TYPE_GENERIC, 0, result) as Int
        check(ok, state)
        val credential = result.get(ADDRESS, 0).reinterpret(STRUCT_BYTES)
        try {
            val size = credential.get(JAVA_INT, BLOB_SIZE_OFFSET)
            val blob = credential.get(ADDRESS, BLOB_OFFSET)
            blob.readBytes(size).also { blob.wipe(size) }
        } finally {
            credFree.invoke(credential)
        }
    }

    override fun write(target: String, user: String, comment: String, secret: ByteArray) {
        Arena.ofConfined().use { arena ->
            val state = arena.allocate(Linker.Option.captureStateLayout())
            val blob = arena.copyOf(secret)
            // A CREDENTIALW; the arena zeroes it, so the fields not set here are empty.
            val credential = arena.allocate(STRUCT_BYTES, ADDRESS.byteAlignment())
            credential.set(JAVA_INT, TYPE_OFFSET, TYPE_GENERIC)
            credential.set(ADDRESS, TARGET_OFFSET, arena.wide(target))
            credential.set(ADDRESS, COMMENT_OFFSET, arena.wide(comment))
            credential.set(JAVA_INT, BLOB_SIZE_OFFSET, secret.size)
            credential.set(ADDRESS, BLOB_OFFSET, blob)
            credential.set(JAVA_INT, PERSIST_OFFSET, PERSIST_LOCAL_MACHINE)
            credential.set(ADDRESS, USER_OFFSET, arena.wide(user))
            try {
                check(credWrite.invoke(state, credential, 0) as Int, state)
            } finally {
                blob.fill(0)
            }
        }
    }

    override fun delete(target: String) {
        Arena.ofConfined().use { arena ->
            val state = arena.allocate(Linker.Option.captureStateLayout())
            check(credDelete.invoke(state, arena.wide(target), TYPE_GENERIC, 0) as Int, state)
        }
    }

    /** Throws the thread's last error, captured in [state], if the call's result [ok] is `FALSE`. */
    private fun check(ok: Int, state: MemorySegment) {
        if (ok != 0) return
        val offset = Linker.Option.captureStateLayout()
            .byteOffset(PathElement.groupElement("GetLastError"))
        throw NativeCallException(state.get(JAVA_INT, offset))
    }

    private fun Arena.wide(text: String): MemorySegment = allocateFrom(text, StandardCharsets.UTF_16LE)

    companion object {
        private const val TYPE_GENERIC = 1
        private const val PERSIST_LOCAL_MACHINE = 2

        // Field offsets and size of CREDENTIALW with 64-bit pointers.
        private const val TYPE_OFFSET = 4L
        private const val TARGET_OFFSET = 8L
        private const val COMMENT_OFFSET = 16L
        private const val BLOB_SIZE_OFFSET = 32L
        private const val BLOB_OFFSET = 40L
        private const val PERSIST_OFFSET = 48L
        private const val USER_OFFSET = 72L
        private const val STRUCT_BYTES = 80L

        private val instance by lazy { Advapi32Credentials(systemLibrary("Advapi32.dll")) }

        /** The one instance; throws [KeyringException] if the library can't be loaded. */
        fun load(): CredentialApi = instance
    }
}

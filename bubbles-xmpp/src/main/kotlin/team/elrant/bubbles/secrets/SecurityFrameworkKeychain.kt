package team.elrant.bubbles.secrets

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT

/**
 * [KeychainApi] on the `SecKeychain*` functions of the Security framework. Apple marks them deprecated in favour of
 * `SecItem*`, which needs Core Foundation dictionaries for every call; these take plain buffers and still work.
 */
internal class SecurityFrameworkKeychain private constructor(security: SymbolLookup, coreFoundation: SymbolLookup) :
    KeychainApi {
    private val addPassword = security.function(
        "SecKeychainAddGenericPassword",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS),
    )
    private val findPassword = security.function(
        "SecKeychainFindGenericPassword",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS),
    )
    private val modifyItem = security.function(
        "SecKeychainItemModifyAttributesAndData",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS),
    )
    private val deleteItem = security.function("SecKeychainItemDelete", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    private val freeContent = security.function(
        "SecKeychainItemFreeContent",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
    )
    private val release = coreFoundation.function("CFRelease", FunctionDescriptor.ofVoid(ADDRESS))

    override fun find(service: String, account: String): ByteArray = Arena.ofConfined().use { arena ->
        val length = arena.allocate(JAVA_INT)
        val data = arena.allocate(ADDRESS)
        search(arena, service, account, length, data, MemorySegment.NULL)
        val password = data.get(ADDRESS, 0)
        val size = length.get(JAVA_INT, 0)
        try {
            password.readBytes(size)
        } finally {
            password.wipe(size)
            check(freeContent.invoke(MemorySegment.NULL, password) as Int)
        }
    }

    override fun add(service: String, account: String, label: String, secret: ByteArray) {
        Arena.ofConfined().use { arena ->
            val serviceBytes = service.encodeToByteArray()
            val accountBytes = account.encodeToByteArray()
            val data = arena.copyOf(secret)
            val item = arena.allocate(ADDRESS)
            try {
                val status = addPassword.invoke(
                    MemorySegment.NULL,
                    serviceBytes.size,
                    arena.copyOf(serviceBytes),
                    accountBytes.size,
                    arena.copyOf(accountBytes),
                    secret.size,
                    data,
                    item,
                ) as Int
                check(status)
            } finally {
                data.fill(0)
            }
            val added = item.get(ADDRESS, 0)
            try {
                modify(arena, added, label, null)
            } finally {
                release.invoke(added)
            }
        }
    }

    override fun update(service: String, account: String, label: String, secret: ByteArray) {
        withItem(service, account) { arena, item -> modify(arena, item, label, secret) }
    }

    override fun delete(service: String, account: String) {
        withItem(service, account) { _, item -> check(deleteItem.invoke(item) as Int) }
    }

    /** Runs [block] on the item for [service] and [account], then releases it. */
    private fun withItem(service: String, account: String, block: (Arena, MemorySegment) -> Unit) {
        Arena.ofConfined().use { arena ->
            val found = arena.allocate(ADDRESS)
            search(arena, service, account, MemorySegment.NULL, MemorySegment.NULL, found)
            val item = found.get(ADDRESS, 0)
            try {
                block(arena, item)
            } finally {
                release.invoke(item)
            }
        }
    }

    /** Looks the item up; each of [length], [data] and [item] is where to put that result, or `NULL`. */
    private fun search(
        arena: Arena,
        service: String,
        account: String,
        length: MemorySegment,
        data: MemorySegment,
        item: MemorySegment,
    ) {
        val serviceBytes = service.encodeToByteArray()
        val accountBytes = account.encodeToByteArray()
        val status = findPassword.invoke(
            MemorySegment.NULL,
            serviceBytes.size,
            arena.copyOf(serviceBytes),
            accountBytes.size,
            arena.copyOf(accountBytes),
            length,
            data,
            item,
        ) as Int
        check(status)
    }

    /** Sets the label of [item], and its password if [secret] is given. */
    private fun modify(arena: Arena, item: MemorySegment, label: String, secret: ByteArray?) {
        val name = label.encodeToByteArray()
        // A SecKeychainAttribute {tag, length, data} and the SecKeychainAttributeList {count, attr} holding it.
        val attribute = arena.allocate(STRUCT_BYTES, ADDRESS.byteAlignment())
        attribute.set(JAVA_INT, 0, LABEL_TAG)
        attribute.set(JAVA_INT, LENGTH_OFFSET, name.size)
        attribute.set(ADDRESS, POINTER_OFFSET, arena.copyOf(name))
        val list = arena.allocate(STRUCT_BYTES, ADDRESS.byteAlignment())
        list.set(JAVA_INT, 0, 1)
        list.set(ADDRESS, POINTER_OFFSET, attribute)
        val data = secret?.let(arena::copyOf) ?: MemorySegment.NULL
        try {
            check(modifyItem.invoke(item, list, secret?.size ?: 0, data) as Int)
        } finally {
            secret?.let { data.fill(0) }
        }
    }

    private fun check(status: Int) {
        if (status != 0) throw NativeCallException(status)
    }

    companion object {
        /** `kSecLabelItemAttr`, the four characters `labl`. */
        private const val LABEL_TAG = 0x6C61626C
        private const val LENGTH_OFFSET = 4L
        private const val POINTER_OFFSET = 8L
        private const val STRUCT_BYTES = 16L

        private val instance by lazy {
            SecurityFrameworkKeychain(
                systemLibrary("/System/Library/Frameworks/Security.framework/Security"),
                systemLibrary("/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation"),
            )
        }

        /** The one instance; throws [KeyringException] if the frameworks can't be loaded. */
        fun load(): KeychainApi = instance
    }
}

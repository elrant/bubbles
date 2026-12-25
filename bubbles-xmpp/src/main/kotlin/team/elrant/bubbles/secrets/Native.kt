package team.elrant.bubbles.secrets

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

/** A handle on the function [name] of this library. Throws [KeyringException] if it isn't there. */
internal fun SymbolLookup.function(
    name: String,
    descriptor: FunctionDescriptor,
    vararg options: Linker.Option,
): MethodHandle {
    val address = find(name).orElseThrow {
        KeyringException("The system has no $name", failure = SecretFailure.Unavailable)
    }
    return Linker.nativeLinker().downcallHandle(address, descriptor, *options)
}

/** The system library at [path], loaded for the life of the process. Throws [KeyringException] if it can't be. */
internal fun systemLibrary(path: String): SymbolLookup = try {
    SymbolLookup.libraryLookup(path, Arena.global())
} catch (e: IllegalArgumentException) {
    throw KeyringException("Could not load $path: ${e.message}", e, SecretFailure.Unavailable)
}

/** A copy of [bytes] in native memory. */
internal fun Arena.copyOf(bytes: ByteArray): MemorySegment =
    allocate(bytes.size.toLong()).apply { copyFrom(MemorySegment.ofArray(bytes)) }

/** The [length] bytes of native memory that start at this address. */
internal fun MemorySegment.readBytes(length: Int): ByteArray =
    if (length == 0) ByteArray(0) else reinterpret(length.toLong()).toArray(ValueLayout.JAVA_BYTE)

/** Overwrites the [length] bytes of native memory that start at this address with zeros. */
internal fun MemorySegment.wipe(length: Int) {
    if (length > 0) reinterpret(length.toLong()).fill(0)
}

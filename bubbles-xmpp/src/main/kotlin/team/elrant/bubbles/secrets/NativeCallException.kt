package team.elrant.bubbles.secrets

/** A system call of a secret store returned the error [code]. */
internal class NativeCallException(val code: Int) : RuntimeException("native error $code")

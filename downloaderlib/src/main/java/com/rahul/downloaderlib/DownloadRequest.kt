package com.rahul.downloaderlib

/** Not a data class on purpose: adding a property must not break binary compatibility. */
public class DownloadRequest private constructor(builder: Builder) {
    public val url: String = builder.url
    public val destination: Destination = builder.destination
    public val headers: Map<String, String> = builder.headers.toMap()
    public val priority: Priority = builder.priority
    public val networkPolicy: NetworkPolicy = builder.networkPolicy
    public val checksum: Checksum? = builder.checksum
    public val tag: String? = builder.tag
    public val dedupeKey: String? = builder.dedupeKey
    public val visibility: Visibility = builder.visibility

    public class Builder(internal val url: String, internal val destination: Destination) {
        internal val headers = mutableMapOf<String, String>()
        internal var priority = Priority.NORMAL
        internal var networkPolicy = NetworkPolicy.ANY
        internal var checksum: Checksum? = null
        internal var tag: String? = null
        internal var dedupeKey: String? = null
        internal var visibility = Visibility.USER_VISIBLE

        public fun header(name: String, value: String): Builder = apply { headers[name] = value }
        public fun priority(p: Priority): Builder = apply { priority = p }
        public fun networkPolicy(p: NetworkPolicy): Builder = apply { networkPolicy = p }
        public fun checksum(c: Checksum): Builder = apply { checksum = c }
        public fun tag(t: String): Builder = apply { tag = t }
        public fun dedupeKey(k: String): Builder = apply { dedupeKey = k }
        public fun visibility(v: Visibility): Builder = apply { visibility = v }
        public fun build(): DownloadRequest = DownloadRequest(this)
    }
}

public enum class Priority(internal val value: Int) { LOW(0), NORMAL(1), HIGH(2) }

/** Ordered by strictness; the engine runs a row only when `code <= network.maxPolicyAllowed`. */
public enum class NetworkPolicy(internal val code: Int) { ANY(0), NOT_ROAMING(1), UNMETERED(2) }

public enum class Visibility(internal val code: Int) { USER_VISIBLE(0), BACKGROUND(1) }

public enum class PauseReason(internal val code: Int) { USER(0), INSUFFICIENT_STORAGE(1) }

public class Checksum(public val algorithm: Algorithm, public val value: String) {
    public enum class Algorithm(internal val jcaName: String) { SHA_256("SHA-256"), SHA_1("SHA-1"), MD5("MD5") }

    public companion object {
        public fun sha256(hex: String): Checksum = Checksum(Algorithm.SHA_256, hex)
    }
}

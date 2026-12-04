package io.stari.monitor.next.root

object CallerPolicy {
    private const val PER_USER_RANGE = 100_000

    @JvmStatic
    fun isSystemUi(caller: Int, systemUi: Int): Boolean =
        caller > 0 && systemUi > 0 && appId(caller) == appId(systemUi)

    @JvmStatic
    fun allowed(caller: Int, owner: Int, systemUi: Int): Boolean =
        owner >= 0 && (allowedDiagnostics(caller, owner) || isSystemUi(caller, systemUi))

    @JvmStatic
    fun allowedDiagnostics(caller: Int, owner: Int): Boolean =
        caller >= 0 && owner >= 0 && (caller == 0 || appId(caller) == appId(owner))

    fun userId(uid: Int): Int = uid / PER_USER_RANGE

    private fun appId(uid: Int): Int = uid % PER_USER_RANGE
}

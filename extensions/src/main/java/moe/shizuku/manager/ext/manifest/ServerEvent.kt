package moe.shizuku.manager.ext.manifest

/** What happened to the Shizuku server, which [wire] names in Lua. */
enum class ServerEvent(val wire: String) {
    STARTING("starting"),
    STARTED("started"),
    START_FAILED("start_failed"),
    STOPPING("stopping"),
    STOPPED("stopped"),
    CRASHED("crashed");

    companion object {
        fun of(wire: String): ServerEvent? = entries.firstOrNull { it.wire == wire }
    }
}

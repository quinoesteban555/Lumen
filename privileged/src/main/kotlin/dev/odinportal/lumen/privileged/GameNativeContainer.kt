package dev.odinportal.lumen.privileged

/**
 * Which game GameNative has open, read as root through PServer: GameNative points `imagefs/home/xuser` at the running
 * game's container (`xuser-STEAM_1145360` with Hades open, device 2026-12-10). Its task alone doesn't say which game it
 * holds, so Play on another GameNative game brought the open one back. A fixed command (nothing from Lumen is embedded);
 * the reply is checked to be a container name.
 */
internal object GameNativeContainer {
    const val COMMAND = "readlink /data/data/app.gamenative/files/imagefs/home/xuser"

    private val containerPattern = Regex("""(?:^|/)xuser-([A-Z]{2,10}_[0-9]{1,12})$""")

    /** The container in [reply] (`STEAM_1145360`), or null when there is none or the reply is anything else. */
    fun parse(reply: String?): String? = reply?.trim()?.let { containerPattern.find(it) }?.groupValues?.get(1)
}

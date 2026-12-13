package dev.odinportal.lumen.privileged

/**
 * A running app's task id read as root through PServer (`am stack list`), so Resume can move a GameNative game's task to
 * the front instead of sending it a new launch: GameNative restarts its launch ("Launching game...") over the running
 * game on one (2026-12-10, with PServer the backend Lumen asked for the task and got none). The strictly validated
 * package name is embedded in this read only; the reply is checked to be an integer.
 */
internal object AppTaskLookup {
    private val taskIdPattern = Regex("[0-9]{1,10}")

    /** The first task whose base activity is [packageName]'s, as one line holding its id; empty when there is none. */
    fun command(packageName: String): String {
        require(AppFreezePolicy.isValidPackageName(packageName)) { "invalid package name" }
        return "am stack list | grep -m1 -F ': $packageName/' | sed -n 's/^ *taskId=\\([0-9]*\\):.*/\\1/p'"
    }

    /** The task id in [reply], or null when there was none or it isn't a plain integer. */
    fun parse(reply: String?): Int? = reply?.trim()?.takeIf(taskIdPattern::matches)?.toIntOrNull()
}

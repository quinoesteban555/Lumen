package dev.odinportal.lumen.privileged

/**
 * Freezing a game's whole process subtree through the kernel cgroup-v2 freezer, the only way to stop a GameNative game's
 * native children (Wine/Box64) that `am freeze` (ADR-0019, one Android process) misses. Root only: the node
 * `/sys/fs/cgroup/uid_<n>/cgroup.freeze` is owned by `system:system`, so it runs through PServer; verified on the device
 * (2026-12-08): the whole GameNative subtree stops (CPU to 0) and resumes with no data loss.
 *
 * Two steps, so no text derived from a package name ever reaches the write:
 *  1. [resolveCommand] reads the app's uid, the owner of its data directory (the strictly validated package name is
 *     embedded here only, in a read); the reply is checked against [isValidUid] (integers only, an app's uid).
 *  2. [freezeCommand] writes 0/1 to the app's uid node `/uid_<n>/cgroup.freeze` — its text is built from that integer,
 *     never a name. The uid node holds every process of the app (cgroup-v2 freezes descendants), so an app that runs its
 *     game in a second process (Peanuts' `:game`, verified on the device 2026-12-08) is stopped whole, not just its main one.
 *
 * The uid, not the main process's pid, finds the node: Android kills a frozen app's idle main process (Peanuts', "excessive
 * binder traffic during cached", 2026-12-10) while its `:game` process lives on, and a lookup by that pid then found no
 * node, so the game was never thawed and every new process of the app was born frozen (Play timed out).
 *
 * PServer captures only the first line of a command's output, so every command ends in a single-line result.
 */
internal object AppCgroupFreeze {
    private const val ROOT = "/sys/fs/cgroup"
    private val uidPattern = Regex("[0-9]{5}")

    /** Android's app uids (Process.FIRST_APPLICATION_UID..LAST_APPLICATION_UID): nothing else is ever frozen. */
    private val appUids = 10_000..19_999

    /** Step 1: the app's uid. One line of output (empty when the package isn't installed). */
    fun resolveCommand(packageName: String): String {
        require(AppFreezePolicy.isValidPackageName(packageName)) { "invalid package name" }
        return "stat -c %u /data/data/$packageName"
    }

    /** Whether a resolved uid is an app's uid (integers only); only then may its node be written. */
    fun isValidUid(uid: String): Boolean = uidPattern.matches(uid) && uid.toInt() in appUids

    /**
     * Step 2: freeze (1) or thaw (0) every process of the app (its uid node); echoes the node's value back (one line), or
     * nothing when no process of the app is running. A node with no process is never frozen (the app's next start would
     * be born frozen), and is always thawed.
     */
    fun freezeCommand(uid: String, freeze: Boolean): String {
        require(isValidUid(uid)) { "invalid uid" }
        val node = "$ROOT/uid_$uid"
        val running = "grep -q 'populated 1' $node/cgroup.events 2>/dev/null"
        return if (freeze) {
            "$running && { echo 1 > $node/cgroup.freeze; cat $node/cgroup.freeze; }"
        } else {
            "[ -f $node/cgroup.freeze ] && echo 0 > $node/cgroup.freeze; $running && cat $node/cgroup.freeze"
        }
    }

    /** The reply to [freezeCommand]: no process of the app was running. */
    fun notRunning(reply: String?): Boolean = reply.isNullOrBlank()

    /** The reply to [freezeCommand]: true when the node now reads the value asked for. */
    fun tookEffect(reply: String?, freeze: Boolean): Boolean = reply?.trim() == if (freeze) "1" else "0"
}

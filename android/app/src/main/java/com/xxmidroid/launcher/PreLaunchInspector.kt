package com.xxmidroid.launcher

enum class LaunchCheckStatus {
    READY,
    WARN,
    BLOCK,
}

enum class LaunchIssueKind {
    HALF_WIPED,
    GAME_UPDATED,
    SHIZUKU_DISCONNECTED,
    SLOT_CONFLICT,
    MOD_WARNINGS,
}

data class SlotConflictGroup(
    val slotTag: String,
    val modIds: List<String>,
    val modNames: List<String>,
)

data class LaunchCheckReport(
    val status: LaunchCheckStatus,
    val primaryIssue: LaunchIssueKind? = null,
    val title: String = "",
    val message: String = "",
    val guardState: StockState? = null,
    val conflicts: List<SlotConflictGroup> = emptyList(),
    val totalModWarnings: Int = 0,
    val warningModNames: List<String> = emptyList(),
)

object PreLaunchInspector {
    fun inspect(
        mods: List<ImportedMod>,
        guardStatus: StockGuardStatus?,
        isZygiskReady: Boolean,
        shizukuReady: Boolean,
        isGameInstalled: Boolean,
    ): LaunchCheckReport {
        val enabledMods = mods.filter { it.enabled }
        val warningMods = enabledMods.filter { it.warningCount > 0 }
        val totalWarnings = warningMods.sumOf { it.warningCount }
        val warningNames = warningMods.map { it.displayName }

        // 1. Check game file integrity (HALF_WIPED / GAME_UPDATED) when game is installed
        if (isGameInstalled && guardStatus != null) {
            when (guardStatus.state) {
                StockState.HALF_WIPED -> {
                    return LaunchCheckReport(
                        status = LaunchCheckStatus.BLOCK,
                        primaryIssue = LaunchIssueKind.HALF_WIPED,
                        title = "Game Files Need Repair",
                        message = "A recent game update or partial patch left modified files behind. Restore your original files before launching.",
                        guardState = StockState.HALF_WIPED,
                        totalModWarnings = totalWarnings,
                        warningModNames = warningNames,
                    )
                }

                StockState.GAME_UPDATED -> {
                    return LaunchCheckReport(
                        status = LaunchCheckStatus.BLOCK,
                        primaryIssue = LaunchIssueKind.GAME_UPDATED,
                        title = "New Game Update Detected",
                        message = "The game was updated. Refresh your clean backup so mods stay compatible and safe.",
                        guardState = StockState.GAME_UPDATED,
                        totalModWarnings = totalWarnings,
                        warningModNames = warningNames,
                    )
                }

                else -> Unit
            }
        }

        // 2. Check Shizuku connection in Standard Mode (non-Zygisk) when game is installed
        if (isGameInstalled && !isZygiskReady && !shizukuReady) {
            return LaunchCheckReport(
                status = LaunchCheckStatus.BLOCK,
                primaryIssue = LaunchIssueKind.SHIZUKU_DISCONNECTED,
                title = "Shizuku Not Connected",
                message = "Connect Shizuku to launch with mods, or launch the stock game without mods.",
                guardState = guardStatus?.state,
                totalModWarnings = totalWarnings,
                warningModNames = warningNames,
            )
        }

        // 3. Check slot/tag overlaps between 2+ enabled mods
        val tagToMods = linkedMapOf<String, MutableList<ImportedMod>>()
        enabledMods.forEach { mod ->
            mod.targetBundleTags.forEach { rawTag ->
                val key = rawTag.trim().lowercase()
                if (key.isNotEmpty()) {
                    tagToMods.getOrPut(key) { mutableListOf() }.add(mod)
                }
            }
        }
        val conflicts = tagToMods
            .filter { (_, list) -> list.size >= 2 }
            .map { (tag, list) ->
                val distinctMods = list.distinctBy { it.modId }
                SlotConflictGroup(
                    slotTag = tag,
                    modIds = distinctMods.map { it.modId },
                    modNames = distinctMods.map { it.displayName },
                )
            }
            .filter { it.modIds.size >= 2 }

        if (conflicts.isNotEmpty()) {
            val allNames = conflicts.flatMap { it.modNames }.distinct()
            return LaunchCheckReport(
                status = LaunchCheckStatus.WARN,
                primaryIssue = LaunchIssueKind.SLOT_CONFLICT,
                title = "Overlapping Mods Enabled",
                message = "${allNames.joinToString(", ")} edit the same character slot. Keep only the first mod or launch anyway.",
                guardState = guardStatus?.state,
                conflicts = conflicts,
                totalModWarnings = totalWarnings,
                warningModNames = warningNames,
            )
        }

        // 4. Non-blocking active mod warnings
        if (totalWarnings > 0) {
            return LaunchCheckReport(
                status = LaunchCheckStatus.WARN,
                primaryIssue = LaunchIssueKind.MOD_WARNINGS,
                title = "Mods Ready With Minor Warnings",
                message = "$totalWarnings warning(s) across ${warningNames.joinToString(", ")}.",
                guardState = guardStatus?.state,
                totalModWarnings = totalWarnings,
                warningModNames = warningNames,
            )
        }

        return LaunchCheckReport(
            status = LaunchCheckStatus.READY,
            guardState = guardStatus?.state,
        )
    }
}

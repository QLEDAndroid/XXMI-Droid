# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - Phase 1 + 2A + 2B hardware verification on Xiaomi Pad 6 (`pipa`, Android 14, Adreno 650) PASSED (`hooks_ok=true`, `gipa_hits=10`, `gdpa_hits=9`, `bundles=1`, `assets=43`, `rules=27`, `vars=2`, live `$var` sliders + `@xxmi_droid_ipc` PASS).
  - Phase 2C (`dev-0.3.0` / `dev-0.3.1`):
    - Vendored Apache-2.0 `ALEX5402/NewBlackbox` (`:Bcore`, `:black-reflection`, `:compiler`, `android/NEWBLACKBOX_LICENSE`), restricted to `arm64-v8a` with `-Wl,-z,max-page-size=16384`.
    - Added `XxmiApplication` (`AndroidManifest.xml`) initializing `BlackBoxCore` and injecting `XxmiNativeBridge.nativeInitRuntime(manifestPath)` inside `beforeCreateApplication(...)` before game `Application.onCreate()`.
    - Wired `▶ Play` to clone/install (`installPackageAsUser`) and launch (`launchApk`) installed target games in userspace container user 0, plus a compact `Probe` button for `GameContainerActivity`.
    - Added `XXMI_VK` `ANDROID_LOG_INFO` milestones (first `gdpa` per `VkDevice` + 1st/100th/1000th `vkCmdDrawIndexed` / `vkCmdDispatch`) and extended CI `build-apk` to verify 16 KB ELF `LOAD` alignment for all `lib/arm64-v8a/*.so` inside `app-debug.apk`.
    - `dev-0.3.1` (`versionCode=6`, `0.3.1-dev`): Removed `android:process=":ui"` from `MainActivity` so it runs in `com.xxmidroid.launcher` (`ProcessType.Main`), guarded `XxmiApplication` (`attachBaseContext` & `onCreate`) to skip `BlackBoxCore` in `:game`, and disabled `DaemonService` (`isEnableDaemonService() = false`) for Android 14 FGS compatibility.
    - `dev-0.3.2` (`versionCode=7`, `0.3.2-dev`): Fixed `BPackageManager.isServiceHealthy()` to lazily resolve `getService()` before `shouldUseFallbackMode()`, made `isInstalledFallback()` always return `false`, and hardened `MainActivity.kt` `▶ Play` to call `forceReinitialize()`, check both `isInstalled` and `getInstalledApplications(0, 0)`, and log `InstallResult` before `launchApk`.
    - `dev-0.4.0` (`versionCode=8`, `0.4.0-dev`): Fixed `ReportExporter` IPC socket collision (`startIpc=false`) and added cross-UID `launcher_uid` `SO_PEERCRED` support; added Zygisk API v4 module (`xxmi-droid-zygisk.zip` bundled in assets + release) and silent `RuntimeEnvironment` root/Zygisk auto-staging; added unrooted `:Bcore` auto-GMS (`installGms(0)`); and implemented crash-safe Shizuku `GameDataVault` + `GameSessionGuardService` + `VaultRecoveryReceiver` zero-bloat data bridge.
    - `dev-0.4.1` (`versionCode=9`, `0.4.1-dev`): Fixed `GameSessionGuardService` premature revert race (start only after `launchApk` returns `true`, revert immediately on failure, 30s startup wait + 2x1.5s exit confirm); made `GameDataVault.statDir()` & `runShizukuShell()` toybox/HyperOS-safe (`du -sk` without `awk` + daemon pipe drain); and fixed Android 14 SELinux `EACCES` in Zygisk staging (`/data/user/0/<pkg>/cache/xxmi` with `chown` + `chcon --reference` + `trigger.json`).
- **Next Milestone (Phase 3)**:
  1. Test `dev-0.4.1` (`versionCode=9`, `0.4.1-dev`) on Xiaomi Pad 6 (unrooted Shizuku data bridge + auto-GMS, and/or rooted Zygisk) and verify `XXMI_APP` + `XXMI_VK` logs in `logcat` / `xxmi_report.txt`.
  2. Implement live Vulkan buffer/image descriptor replacement inside `vkCmdDrawIndexed` / `vkCmdDispatch`.

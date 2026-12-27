# 这个改版做了什么

一句话：**把 Lite 版的界面搬进标准版的壳子里**。给内存小、CPU 弱的老电视用 —— 界面像 Lite 一样轻，主页键仍然由标准版的桌面守护接管，再补上一个手动/自动的内存清理。

上游 Aerial 是两个独立模块：

| | 标准版 `app/` | Lite `lite/` |
| --- | --- | --- |
| 界面 | Jetpack Compose | 纯 View |
| 桌面守护（HOME 键 / 开机 / 复活） | 有 | 没有 |
| 体积 | 约 6 MB | 约 3 MB |
| minSdk | 21 | 14 |

老电视上标准版偏卡，Lite 轻但没有守护。官方 `docs/LITE.md` 也写明 Lite 不含守护。这个改版把两者接起来：**底盘用标准版，界面换 Lite**。

## 做法

1. **Lite 的界面源码并入 `app` 模块**
   `lite/` 里 32 个界面源文件 + 16 个 shared 源文件复制到 `app/src/main/java/app/orchard/tv/lite/`，包名改为 `app.orchard.tv.lite`，每个文件补上 `import app.orchard.tv.R`（资源合并到同一个 `R`）。`lite/` 模块本身保留，不再参与本改版的 `app` 构建。

2. **新的 `MainActivity`**
   由 Lite 的 `HomeActivity.kt` 改写：包名 `app.orchard.tv`，类名 `MainActivity`（守护按 `.MainActivity` 认自家窗口）。守护需要的接口全部按原语义补齐：

   - `bringBackIntent()`、`EXTRA_WOKE`、`EXTRA_REOPEN_BOOT`、`isSystemHome()`、`dreamShowedAfter()`
   - `onResume` → `GuardSetup.setHomeInFront(this, true)` + `HomeGuardService.onAerialResumed()`
   - `onPause` → `HomeGuardService.onAerialPaused()`，把 `leftForAnApp` 上报给守护
   - `onDestroy` → `HomeGuardService.onAerialHomeRemoved()`
   - 启动 App 时对原桌面走 `allowStockLauncher`
   - `onCreate` 里 `GuardSetup.ensureEnabled(this)`，并把 `rebindIfStalled` 排到 5 秒后再试一次

3. **修掉一个会让守护永久失效的坑**
   Lite 原代码从不重置 `openedAppSinceHome`：从桌面开过一次 App 之后，之后每次 `onPause` 都会上报“离开去用别的应用了”，守护再也不把主页拉回来。这里补了 `openedAppAt` 时间戳，`onResume` 时若距离开不超过 1 秒就清掉这个标志；`onNewIntent` 里走 Home 键分支（包括从最近任务返回的那条早退分支）也一并重置。

4. **去掉了 `MainActivity` 的 `directBootAware`**
   Lite 界面的设置存在凭据保护存储里，解锁前起不来。首页本来由 `BOOT_COMPLETED` 拉起，电视没有密码锁屏时没有可感知的差别。

5. **补 `assets/inter.ttf`**
   Lite 的 `Ui.kt` 从 `assets` 读字体，标准版只有 `res/font/inter.ttf`。

6. **内存清理**（`system/MemoryCleaner.kt`，本项目自己写的实现）
   - 控制中心：音量、亮度下面一行「清理内存 · 可用 xxxx MB」，点一下清一次，Toast 报「已请求清理 N 个应用，可用内存变化 ±xx MB」。
   - 设置 → 系统：立即清理 + 空闲清理开关（默认开，空闲 2 分钟清一次）。
   - 只调用 `ActivityManager.killBackgroundProcesses`（需要 `KILL_BACKGROUND_PROCESSES`，普通权限）：系统自己决定谁可回收，不 force-stop、不删文件。
   - 保护名单：本应用、当前默认桌面、输入法、已启用的无障碍服务（守护自己就在里面）、通知监听服务、系统应用、前台进程。
   - Android 7 起 `runningAppProcesses` 往往只返回自己：手动清理时改用已安装应用列表兜底；自动清理不加兜底，只管它看得见的进程。
   - Android 14 起系统不再接受这类请求，直接提示「不支持」。

## 相对官方两版的差异

保留（来自标准版）：主页键接管、开机自启、开机打开指定应用、权限与厂商适配、手机页（本改版用 Lite 的手机页）、屏保服务。

失去（Lite 界面里没有入口）：标准版的 Compose 设置页、应用内更新/下载新版本、标准版手机页的界面皮肤。升级需要手动装新 APK。

## 构建

```bash
# JDK 17、Android SDK（compileSdk 36、build-tools 35/36）
gradle :app:assembleStandardRelease
```

不签名的产物在 `app/build/outputs/apk/standard/release/`。

发布签名不在仓库里（上游以 `local/signing.properties` + `local/*.jks` 的方式配置，这两个路径都在 `.gitignore` 里）。用别人的签名编译时，注意产物与官方包、与本仓库 Releases 的包**都不能互相覆盖安装**，必须先卸载。

## 已知限制

- 只在维护者的一台电视上做过初步验证；不同固件拦主页键、强停后台、屏蔽无障碍的表现差异很大，具体看上游 `docs/` 里各品牌的记录。
- 与官方 Lite、官方标准版都不同签名，不能覆盖安装；装之前要卸载对方（会丢设置）。
- 低配机型上，Lite 界面 + 标准版守护的常驻开销仍在：守护是一个无障碍服务，屏保、天气、壁纸各自有网络请求。
- 「可用内存」是系统对整机的估算，别的应用进出也会算进去。

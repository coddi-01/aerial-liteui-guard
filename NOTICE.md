# 来源、许可与第三方说明

## 这是什么

`aerial-liteui-guard` 是 [Aerial](https://github.com/pengchujin/aerial-tv)（`pengchujin/aerial-tv`，MIT）的**非官方改版**，不是官方发行，也不代表原作者。

- 上游代码、界面设计、品牌与文档：© 2026 pengchujin，MIT 许可，全文见 [LICENSE](LICENSE)。
- 本次改版的改动（Lite 界面并入 `app` 模块、新的 `MainActivity`、`system/MemoryCleaner.kt` 与相关设置面板）：© 2026 本仓库维护者，同样以 MIT 许可提供。

MIT 允许修改与再分发，前提是保留原版权声明与许可声明 —— 这两样都在本仓库里，未做删改。

## 名称与标识

`Aerial` 名称、官方图标与官网 `aerial.qust.me` 归原作者。本仓库只以“基于 Aerial 的改版”这一事实性方式提及上游，**不主张**其品牌，也不通过官方更新渠道发布；本项目的安装包来自本仓库的 Releases，签名由本仓库维护者生成，与官方包不同（不能互相覆盖安装）。

## 关于内存清理功能

控制中心里的「清理内存」与设置里的「空闲清理」是**本项目自己实现的**：`app/src/main/java/app/orchard/tv/system/MemoryCleaner.kt`，只调用公开 API（`ActivityManager.killBackgroundProcesses`）并自行决定保护名单。

这个功能点子的来源是 [HaloTV](https://github.com/Null9797/halo-tv)（Aerial 社区的另一个改版）的实现，特此致谢。**本仓库不包含 HaloTV 的任何代码**：HaloTV 使用自己的《个人使用与非商业许可协议》，其受限内容需书面授权才能随修改版对外提供；为避免许可争议，这里的实现是独立编写的，没有复制其源码文件。

## 字体

`app/src/main/res/font/inter.ttf`、`app/src/main/assets/inter.ttf` 为 Inter，SIL Open Font License 1.1，全文见 [FONT-LICENSE-OFL.txt](FONT-LICENSE-OFL.txt)。

## 其他

- 壁纸、航拍屏保素材、天气与城市数据来自上游仓库，按其原许可处理。
- `site/`、`tools/`、`wrangler.jsonc` 是上游官网与发布脚本，本改版未使用，保留只为与上游保持一致。
- 第三方依赖（AndroidX、Compose、media3、nanohttpd、zxing 等）各按自身许可，见源码 `NOTICE.md` 与安装包 `assets/licenses/`。

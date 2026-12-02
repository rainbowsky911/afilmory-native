# afilmory-native

帧忆相册的**原生 Android TV / 手机 app**——Kotlin + RecyclerView + Coil + Media3，
直接消费 [afilmory-web](https://github.com/rainbowsky911/afilmory-web) 同一套 R2/B2 公开 JSON 数据源，
**无 WebView、无应用后端**。与 WebView 壳（afilmory-tv，包名 `xyz.dawei666.photo`）可共存安装。

## 为什么做原生（对照 WebView 壳）

| 维度 | WebView 壳 | 本项目 |
| --- | --- | --- |
| 内存 | 同屏实测 **347MB** PSS（2026-12-02，JS 引擎 + DOM + 渲染器） | 同屏实测 **90MB** PSS（约 1/4）：Coil 按视图尺寸解码 + 48MB 内存缓存硬上限 + RecyclerView 回收离屏位图，缩略图 RGB565 再省一半 |
| 遥控器焦点 | web 通用焦点，走位不可控 | 原生焦点框架：聚焦放大 + 金色描边，D-pad 导航可预测 |
| 视频 | onShowCustomView hack 全屏 | Media3 ExoPlayer 平台硬解，电视级控制条 |
| 更新 | 网站 push 即生效 | 改 app 需重新打包（数据仍走 R2 JSON，改数据不用重打包） |

图片分级与 web TV 模式**完全一致**：网格 thumbnail、灯箱 preview，原图 5-20MB 不进展示链路。

## 架构

```
MainActivity（顶栏 照片/视频 切换 + 文件夹 chip 栏 + 缩略图网格）
  ├─ LightboxActivity（ViewPager2 + Coil preview，左右导航，确认键显隐信息栏）
  └─ VideoActivity（Media3 PlayerView，B2 直链硬解）

数据层（全部公开 CDN JSON，无鉴权，与 web 浏览器直连同口径）：
  Config.kt   CDN 域名/URL 构造（移植 web src/config.ts，改桶换域名只动这一处）
  Api.kt      OkHttp + org.json 解析 manifest/index/folders/videos
  Repo.kt     内存枢纽 + SWR 磁盘缓存（30 分钟 TTL，同 web localStorage 语义）
  Tags.kt     文件夹图标/虚拟日期兜底表（权威来源 R2 folders.json 运行时覆盖）
```

加载编排移植 web：磁盘快照秒开 → photo-index 轻量首屏 → folders.json 元数据 → 全量 manifest 并发拉取接管。
排序/过滤口径逐条对齐 web api.ts：lastModified 倒序、hidden 不进信息流、tag 栏虚拟日期倒序在前。

## 构建（本地命令行，无需打开 Android Studio）

前置：JDK 17 + Android SDK（platform 34 / build-tools 34）+ Gradle 8.7（与壳 CI 同配方）。

```sh
export JAVA_HOME=~/Library/Java/JavaVirtualMachines/openjdk-17.0.2/Contents/Home
~/software/gradle-8.7/bin/gradle assembleDebug --no-daemon
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

纯 Kotlin/Java，**无任何 native .so** → 不限 ABI，32 位电视（小米 MiTV-ASTR0 只有 armeabi-v7a）可装。

## 安装（电视走局域网 ADB，见 xiaomi-tv-adb skill）

```sh
adb connect 192.168.101.112:5555
adb -s 192.168.101.112:5555 install -r -g app/build/outputs/apk/debug/app-debug.apk
adb -s 192.168.101.112:5555 shell monkey -p xyz.dawei666.album -c android.intent.category.LAUNCHER 1
```

## 真机验证（2026-12-02）

- **电视**（MiTV-ASTR0 / HyperOS Android 14 / 纯 32 位）：安装无 ABI 报错；1080p@320dpi → 4 列网格；
  文件夹栏、金色焦点框、沉浸全屏正常；遥控器左移+确认进灯箱；STR 待机唤醒后进程未被杀（pid 不变）
- **手机形态**（模拟器 aowu34/arm64）：2 列自适应网格、点按进灯箱、信息栏（文件夹/虚拟日期/序号）正常
- 内存同屏对照：原生 **90MB** PSS vs 壳 **347MB** PSS（`dumpsys meminfo`，同日同机同数据源）

## v1 范围（电视画廊核心）

已实现：照片/视频网格、文件夹筛选、灯箱左右导航、视频硬解播放、D-pad 焦点、
TV 顶栏 30 秒 idle 隐藏、SWR 缓存秒开、加载/错误/重试态。

未移植（web 专属或电视用不上，需要时再加）：旅行地图、背景音乐、诗词叠字、
留言板、上传/管理页、瀑布流布局（原生用 4:3 等高网格，电视画廊惯例）。
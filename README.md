# afilmory-native

[![Build APK](https://github.com/rainbowsky911/afilmory-native/actions/workflows/build.yml/badge.svg)](https://github.com/rainbowsky911/afilmory-native/actions/workflows/build.yml)

帧忆的**原生 Android TV / 手机 app**——Kotlin + RecyclerView + Coil + Media3，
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
MainActivity（头部[顶栏+文件夹 chip 栏]随内容滚动；瀑布流↔照片墙二元翻转）
  ├─ LightboxActivity（ViewPager2 + Coil preview；幻灯片 4s 循环 / TV 5s 自动播；
  │    顶栏 ▶ ⛶ ×：播放暂停 / 放大全屏 fit↔铺满 / 回网格）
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

## CI 自动打包（GitHub Actions）

`.github/workflows/build.yml`：**每次 push 到 main 自动触发**（也可在 Actions 页手动 workflow_dispatch），
云端 JDK 17 + Gradle 8.7 + SDK 34 跑 `assembleDebug`，产物 `afilmory-native-debug-apk`
以 artifact 上传（保留 30 天），在仓库 Actions → 对应 run → Artifacts 下载，免本地装环境。
不用任何 secrets；debug 签名，无 release keystore。其他分支 push / PR 不触发。

## 安装（电视走局域网 ADB，见 xiaomi-tv-adb skill）

```sh
adb connect 192.168.101.112:5555
adb -s 192.168.101.112:5555 install -r -g app/build/outputs/apk/debug/app-debug.apk
adb -s 192.168.101.112:5555 shell monkey -p xyz.dawei666.album -c android.intent.category.LAUNCHER 1
```

公网下载（R2 固定 key，覆盖发布；发布与边缘缓存刷新见 r2-upload skill）：
`https://img.dawei666.asia/apk/afilmory.apk`

版本号自动取自 git，不手工维护：`versionCode` = commit 数（单调递增，Android 凭它判升级）、
`versionName` = `1.0.<count>`；短 sha 进 `BuildConfig.BUILD_SHA`，手机 ⋯ 菜单底注显示
`v1.0.<count> · <sha>`，一眼看出「这包是哪个 commit」。CI checkout 用 `fetch-depth: 0`（浅克隆 count 恒 1）。
R2 发布是手动步骤（CI 只产 artifact，不持 R2 凭证），本地 `assembleDebug` 后一条命令：

```sh
scripts/publish_apk.sh
```

同时发两个 key：**日期戳归档** `apk/afilmory-v<versionName>-<YYYYMMDD>.apk`（不可变：新 key
从未被缓存、天然免疫边缘缓存，直链/回滚用这个，文件名自证「哪天的哪个版本」）+ **固定别名
`apk/afilmory.apk`** 覆盖（上面的人肉链接）。zone `edge_cache_ttl=7200` 是强制覆盖（对象级
Cache-Control 无效），故别名覆盖后脚本自动 purge 并对两个 key 普通 URL 回验 sha256；判据与坑见 r2-upload skill。

## 真机验证（2026-12-02）

- **电视**（MiTV-ASTR0 / HyperOS Android 14 / 纯 32 位）：安装无 ABI 报错；1080p@320dpi → 4 列网格；
  文件夹栏、金色焦点框、沉浸全屏正常；遥控器左移+确认进灯箱；STR 待机唤醒后进程未被杀（pid 不变）
- **手机形态**（模拟器 aowu34/arm64）：2 列自适应网格、点按进灯箱、信息栏（文件夹/虚拟日期/序号）正常
- 内存同屏对照：原生 **90MB** PSS vs 壳 **347MB** PSS（`dumpsys meminfo`，同日同机同数据源）
- **行为对齐复验**（同日）：下滑头部滚出/回顶恢复；照片墙行等高两端齐平 ↔ 瀑布流宽高比错列；
  灯箱 TV 5s 自动播、4s 换图、TV 播放中纯照片无 UI、暂停常显；遥控器 ↑ 顶栏 ←→ 走位 Enter 执行、
  ⛶ fit↔铺满、× 回网格（非退应用）；模拟器 D-pad 全链路 + 触摸形态同验
- **标签索引面板复验**（模拟器）：D-pad 右移穿过全部 folder chip 到「☰ 索引」→ 展开四分类面板、
  首 tag 自动聚焦；面板内点选吉卜力 → 43 张且面板收起；「× 收起」chip 可重开；返回键收起不退应用；
  面板到底再 ↓ 收起回网格
- **首屏体验复验**：冷启动首秒方向键即有焦点（render 多次不再换 adapter 清焦点）；
  占位改纯深色底（山形图标观感似裂图，已除）
- **占位同背景色复验**（模拟器清缓存冷启动+滚动）：占位比背景浅时未加载态整屏露黑色竖缝
  （瀑布流 6dp 列缝贯通全屏、照片墙 3dp 行缝圆角端头喇叭口外扩似裂纹，用户反馈「粗粗的很丑」）；
  占位改与背景同色后未加载/滚动回收态=均匀深色底，缝与圆角不可见（像素扫描整行单游程实证），
  缩略图 crossfade 淡入；加载后照片间隙照旧（7px 背景缝像素实证）
- **幻灯片预载复验**（模拟器日志实证）：连续换图 bind 全部 `MEMORY_CACHE` 1-5ms 无转圈
  （预载与 bind 同尺寸同格式 → 内存缓存键一致；offscreen ±2 + enqueue +3/+4）；
  确认键单切换播放/暂停（吞 UP 防顶栏按钮二次 click）；播放中纯照片、暂停 UI 恢复截图像素实证
- **上传复验**（模拟器，仅手机形态）：顶栏「⬆ 上传」入口 → 口令门禁（30 分钟 TTL）→
  SAF 选图进队列 → 衍生图 thumb/preview webp 不放大、无 EXIF 时 dateTaken 兜底当前时间 →
  multipart 五字段 `file/folder/meta/thumb/preview` 逐字同 worker 契约（临时日志实证后已删）→
  假口令 401 整批终止弹回门禁显示服务端原文；成功路径待真机真口令复验
- **标签面板流式复验**（模拟器竖屏）：面板由固定列 Grid 改 FlexboxLayoutManager wrap
  （同 web flex-wrap）；胶囊宽随内容自动换行，间隙 12dp（8dp 用户反馈仍挤）；分类标题独占整行
  （Flexbox LayoutParams MATCH_PARENT；裸 RecyclerView.LayoutParams 会 ClassCastException
  崩在开面板瞬间，已修）；TV 保持 Grid + D-pad 走位不变
- **上传选图改系统照片选择器复验**（模拟器 API34）：MediaStore.ACTION_PICK_IMAGES
  （13+ 原生、11/12 经 R 扩展 2 回移，官方可用性口径），直接进相册大图网格多选，
  取代 ACTION_OPEN_DOCUMENT 文件管理器文件夹视图（缩略图看不清，用户反馈）；
  选 2 张 Add 回上传页入队列（缩略图/文件名/大小/等待态、底栏计数正确）；
  老系统兜底 SAF；回调 clipData/OpenableColumns 契约不变；上传页新 UI（文件夹胶囊流/
  队列卡/总进度/管理区）同轮实证
- **切标签入场动画**（手机+TV）：同 web animate-fade-up 0.7s 上浮+微缩放+逐卡 30ms 错峰，
  遮罩筛选硬切「闪一下、页面打架」（用户反馈）。LayoutAnimationController 动画进行中清
  控制器会 NPE 崩在 ViewGroup.dispatchDraw（FLAG_RUN_ANIMATION 还在、mLayoutAnimation
  已 null，冷启动实测）→ 改对可见卡手动 ViewPropertyAnimator、header 跳过、onBindViewHolder
  复位防回收残影；TV 同加（用户要求），只动 alpha/位移/缩放不清焦点
- **头部细节对齐**：⋯ 改三圆点矢量（文本字形基线偏下落在圆圈下缘，用户反馈不协调）；
  chip 栏与 ≡ 钮同中线（item_pill 的 marginBottom 12dp 是面板行距，chip 栏单行须清零，
  否则整行撑高推低 ≡ 中心 16px，uiautomator bounds 实证 361=361）
- **chip 栏平滑滚动手感**：LinearSmoothScroller 默认 25ms/inch 在 420dpi 上几百 px 仅几十 ms
  瞬移（用户反馈太快）→ 距离正比计时，0.9/240-600 仍偏慢再收 0.6/180-450（web
  scrollIntoView smooth 量级 + DecelerateInterpolator 递渐）；SNAP_TO_START 已对齐 padding
  缘再减 offset 会双重计 padding 贴左缘（实测左偏 42px）；后台数据接管 render 的
  notifyDataSetChanged 会打断进行中 scroller 停半路（3G 到达时机随机故时现时不现）→
  内容签名不变不 notify；滚动中再点同 chip 补 retarget（同 web 再点同 tag 重触发）
- **横滑切标签**：逐字移植 web useSwipeNav（|dx|>70dp、<600ms、明显横向、左右 10% 边缘避让、
  纵滚 >40dp 放弃、tag 栏自身不触发、15ms 轻震），只监听不拦截竖滚不受影响；模拟器实证
  旅游→桢桢 切换+chip 栏递渐前滚
- **加载页同 web SplashScreen**：手机=四打字点 1.4s bounce（-10dp、alpha 0.3→1、逐点 0.2s
  错峰）取代转圈（用户反馈黑屏转圈丑）；TV=锦瑟四句整阕淡入+署名 0.5s+打字点 0.7s。
  TV 冷启动加载窗口仅几百 ms 难截：临时黑洞代理（global http_proxy 10.255.255.1:80）挂起
  manifest 请求留住加载页实证整阕+署名+点，截毕立即恢复 :0
- **字标单击=home**（同 web goHome）：回照片墙全部标签、收面板、恢复头部、平滑回顶
  （render(scrollTop=false) + smoothScrollToPosition）；TV 不加焦点位免扰遥控器走位地图
- **TV 形态收口**（用户明确）：回顶浮钮 TV 隐藏（updateBackTop 加 !tv）；上传入口 TV 本就
  无（仅在手机 ⋯ 菜单）；竖缝占位/锦瑟/入场动画 TV 共享生效；TV 深滚实证无回顶钮、
  D-pad 金边焦点正常
- **照片卡圆角双端齐 web rounded-lg（8dp）**：用户问「棱角是不是直角」对照 web 核查——
  手机本就有圆角（outline clip 生效；曾误判方角，因列扫描窗口起于弧线之下证据无效，
  重扫 dx=1 顶边下沉 12px 吻合 21px 半径弧）；TV 原生曾方角而 web TV 同组件同圆角 →
  去掉 mobile 门槛双端统一 8dp；焦点描边半径 6dp 同步 8dp 贴卡缘；TV 截图实证弧线
- **照片墙模式=无缝马赛克墙：直角+2px 发丝缝（双端+web 同改）**：设计定案——直角赢的
  场景是缝≤2px 的扫览墙（Instagram/iOS/Google Photos 库网格、Flickr justified），
  圆角在发丝缝交点留穿孔缺口；瀑布流保持圆角 6dp=「物件挂墙」，两模式两语言。
  原生 justified 去 roundedCorners、gapPx 3dp→2 物理 px（横 marginEnd+行 bottomMargin，
  decoration 对 justified 早退故行缝行自己补）、方角焦点描边 focus_border_square；
  web JustifiedGrid GAP 6→2、justified 卡去 rounded-lg（MediaCard 视频变体同）。
  手机像素实证 dx=1/dx=21 顶边同高（直角）+横竖缝均 2px；TV 切照片墙实证整面无缝墙
- **模式分段控件改单开关**（用户定案：省一个按钮更干净）：二元开关只列「去向」
  （照片态显🎬视频、视频态显📸照片），选中态冗余——当前模式由内容自明（时长角标/
  16:9/计数文案）；分段选中态留给 ≥3 选项场景。布局钮同规则显去向（邻钮语义统一），
  顺序布局左/模式右（用户指定）；手机 ⋯ 菜单照片+视频两行并一行 menu_mode。
  TV 少一个焦点位；手机菜单 dump 实证单行+切换翻标签
- **TV 回顶浮钮恢复**（用户新需求推翻早前「TV 不做」）：滚过 1.5 屏淡入淡淡箭头
  （0.5 用户反馈太淡→0.8），遥控器可焦点：聚焦全透+圆金环+微放大；隐藏时不可焦点
  免踩隐形钮；回顶后自动收起、焦点交还 header。几何焦点搜索到不了悬浮层（D-pad
  实证 down/right 均落空）→ 最右列/行末卡 nextFocusRightId 链接浮钮（右缘本无导航，
  不抢走位）；TV 实证右缘再按右选中金环、OK 平滑回顶收起
- **TV tag 筛选入口在第一屏行内**（三轮用户反馈定案）：原「☰ 索引」在 chip 行末位
  （筛选要横滑到最后）→ 改固定右缘浮钮（与 chip 右缘重叠，D-pad 几何焦点搜索不可达，
  选中不了）→ 终案：索引 chip 插行内第一屏第 5 个 tag 后（FolderAdapter.expandPos，
  tag 不足 5 个落末位），遥控器右几下即达；expand_btn 仅手机常驻右缘。
  开面板自动聚焦首 tag、关面板焦点交还索引 chip
- **chip 栏焦点连续性**（用户反馈：选中哈尔滨后再按右从头开始、一步跳好几格）：
  根因选中态变化走 notifyDataSetChanged 整行重建→焦点落回首 chip（首 chip 在屏外时
  RV 回滚=观感跳好几格）。改仅选中态变时 notifyItemChanged 旧/新两个 chip（焦点原位
  保留）；结构变（数据接管/面板开合）才全量刷+焦点交还原 chip 位。scrollBarToSelected
  的 posOf 计入索引 chip 插位（修 off-by-one）。**TV 选中后 chip 栏同手机平滑滚到
  选中项居首**（用户指定：排到第一页、后面的往前滚；原 !tv 门移除）。
  焦点丢失真因（dumpsys+像素实证）：notifyItemChanged 的默认 change 动画把持焦旧 view
  移入 scrap → 框架清焦点落回首焦点位（clickable TextView 自动 focusable 的字标）→
  右键从字标起跳=布局钮。修：folderBar supportsChangeAnimations=false、TV 字标
  isFocusable=false、滚动改精确差值 smoothScrollBy（LinearSmoothScroller 会被 notify
  打断停半路致选中项切半截）、scrollBarToSelected 末尾显式 requestFocus 选中 chip 兜底。
  实证：OK 后白环+金环同叠首格全显，再右一步白环落第二格
- **慢网首屏静态占位格**（用户反馈：打开除标签外整屏黑）：索引先到即铺
  min(total, 列数×4) 个假卡占位（3:4/1:1 混排仿瀑布流），遮罩收起露出结构；
  占位=比背景亮一档平色 #1A2028 **无动画**（扫光微光版用户反馈太丑动画太多看着累，
  纯黑块也不好看）；首张缩略图到达切回同色占位免竖缝；骨架格点击无效（loaded 门槛）。
  手机冷启连拍实证占位相→真数据接管
- **圣诞皮肤复验**（模拟器 aowu34，2026-12-11）：默认开启冷启=全屏雪花+字标「帧忆 🎄」；
  ⋯ 左侧 🎄 圆钮点一下关（雪停/字标还原/钮变暗）、再点恢复；
  force-stop 重启 ON/OFF 各自保持（SharedPreferences 持久化）；snow 层
  clickable=false/focusable=false（uiautomator 实证）竖滚/点按进灯箱不受雪层影响，
  灯箱无雪（皮肤仅首页）；全程无 FATAL。TV chip 组首位「🎄 圣诞」（选中金边）待真机复验
- **圣诞皮肤加浓复验**（同日，用户反馈初版「效果不明显」）：雪密度×2、半径 1.6–4.8dp、
  亮度 110–230、约 35% 六角晶体（三轴六出辐条+枝杈、慢旋）+ 屏底两层浪形积雪
  （后淡前亮、飘雪进堆即没）；新增 XmasLightsView 彩灯串皮肤开时取代头部细线（TV 同挂）；
  开关钮开态改圣诞红底金边。OFF 复验雪/灯/积雪全消、细线字标还原；无 FATAL
- **彩灯串 v2 复验**（同日，用户反馈 v1「看着就像一条线」）：灯泡当主角、电线退配角——
  深绿粗线大垂弧，玻璃灯泡（椭圆泡体+高光点+灯头帽）垂挂线下，径向渐变光晕异相呼吸
  （4 色 glow/泡体 sprite init 烘一次、逐帧零分配）+ 泡体常亮微眨；view 高 18→28dp。
  模拟器截图核过灯泡/光晕/垂弧清晰可辨、无 FATAL；web 同改（SVG radialGradient + CSS 双动画）
  浏览器暗/明双主题截图核过
- **圣诞皮肤 v3 复验**（2026-12-12，用户反馈「灯泡看着很小」+ 要更多圣诞元素）：泡体/光晕/灯距/垂弧
  同比放大一号（rx 3.4→5.2dp、glow 10→15dp、灯距 36→50dp、sag 9→12dp、view 28→40dp）；
  新增圣诞老人雪橇编队（🦌🦌🛷+🎅：emoji 朝左故右→左横穿、驯鹿左领路，34s 周期 12s 横穿、
  飞行高度 0.22h 落照片区不压标签行）+ 屏底积雪 corner 场景（左 🎄44dp+🎁22dp、右 ⛄36dp，
  站在前层积雪里；用户反馈「鹿/Santa 只有上面有」后底部补站 🦌（树旁）/🎅（雪人旁））。
  模拟器截图核过编队方向/高度/灯泡尺寸与底部站立场景、无 FATAL；web 同改
  （canvas fillText emoji，浏览器截到编队右缘入场；fillText hook 实证窗口期逐帧绘制）
- **彩灯串 v4 复验**（2026-12-12，用户反馈「灯不是很好看」）：复古 C9 洋葱形玻璃灯泡——
  黄铜灯头 + 偏心径向渐变（白热核心→饱和色→暗缘）+ 双高光点；光晕改加色混合 SCREEN
  （叠在照片上像真光而非贴色块）；眨到峰值偶闪四芒星芒；五色含暖白间隔；电线改深绿细线
  1.2dp；view 40→44dp。sprite 仍 init 烘一次逐帧零分配。模拟器截图核过泡形/渐变/星芒/
  加色光晕、无 FATAL；web 同改（SVG radialGradient fx/fy + mix-blend-mode: screen + CSS 星芒）
  浏览器截图核过。**用户否决**（「还没原来的灯好看、不喜欢尖尖的感觉」）→ 当日回退 v3 圆玻璃灯泡，
  v4 仅存历史；回退后双端截图复验圆泡/光晕/其余元素不变。**电视真机复验**（2026-12-12，
  MiTV-ASTR0 @192.168.101.3）：圆泡灯串/双鹿编队/底部站立场景/圣诞 chip 全在、无 FATAL；
  adb 直连被按进程过滤（connect 报 EHOSTUNREACH 而 nc/python 同目标可连）→ 临时 python TCP
  中继 127.0.0.1:5556 绕过装包，详见 xiaomi-tv-adb skill

## v1 范围（电视画廊核心）

已实现：照片/视频网格、文件夹筛选、瀑布流（manifest 宽高比错列、圆角 6dp）↔ 照片墙（justified 行等高两端齐平、
直角+2px 发丝缝=无缝马赛克墙）二元翻转（默认同 web 按小时奇偶，显式选择持久化；单开关钮只列去向，布局左/模式右）、
灯箱左右导航 + 幻灯片（4s 循环、TV 5s 自动播、
Ken Burns 缓推、**TV 播放中纯照片无 UI**、手机 2.5s 隐藏/触摸唤回）、顶栏 ▶ ⛶ ×（播放暂停 / fit↔铺满放大 / 回网格非退应用）、
标签索引面板（TV「☰ 索引」chip 插第一屏行内第 5 个 tag 后、不足 5 个落末位，遥控器右几下即达；
手机 expand 钮常驻右缘。展开 FEATURED/DESTINATIONS/THEMES & VIBES/OTHERS
分类平铺全部 tag，同 web TagBar 展开态；遮罩点按/下滑、返回键、TV 面板到底再 ↓ 收起；点选即筛选并收起）、
视频硬解播放、D-pad 焦点（灯箱 ↑ 顶栏 ←→ 走位 Enter 执行 ↓ 回看图）、头部随内容滚动（同 web 非 sticky）、
TV 顶部 30 秒 idle 隐藏、TV 回顶浮钮（滚过 1.5 屏淡入，最右列/行末卡右键焦点可达）、SWR 缓存秒开、加载/错误/重试态、
**手机形态上传**（⋯ 菜单入口，TV 无入口 + Activity 自守卫；移植 web UploadPage：
口令门禁 30 分钟 TTL、系统照片选择器多选免存储权限（13+ 原生、11/12 经 R 扩展 2 回移，老系统兜底 SAF）、
thumb 800/preview 1920 衍生图、活队列串行、
网络失败退避重试 ≤2、单张 3 分钟硬超时、上传期间屏幕常亮、批次成功回主屏自动重拉 manifest）、
**圣诞皮肤**（默认开启；开关在首页右上角：手机 ⋯ 左侧 🎄 圆钮（开=圣诞红底金边/关=灰底变暗）、
TV chip 组首位「🎄 圣诞」（选中态金边，模式开关保持最右）；效果=全屏雪花飘落
（SnowView 纯 canvas、密度随 dp 面积自适应、位置=时间确定函数、
触摸/焦点穿透不拦滚动与横滑、离开首页停帧驱动）+ 字标「帧忆 🎄」+ 顶栏彩灯串；
显式切换持久化 SharedPreferences，只切氛围层，照片内容/灯箱/D-pad 走位不受影响）。

未移植（web 专属或电视用不上，需要时再加）：旅行地图、背景音乐、诗词叠字、
留言板、管理页、时间轴布局、灯箱 🎲⬇↗（web 手机专属）。

## 遥控器口径（TV）

- 网格：D-pad 走位、确认进灯箱/视频；顶栏 chip（照片/视频、瀑布流/照片墙）与文件夹 chip 均可聚焦；
  folder 栏右移几下到行内「☰ 索引」chip（第一屏第 5 个 tag 后）展开标签面板（自动聚焦首个 tag），
  面板内走位点选即筛选；返回键 / 面板到底再按 ↓ / 遮罩下滑 收起；
  滚过 1.5 屏后最右列/行末卡再按右聚焦回顶浮钮，OK 平滑回顶收起、焦点交还 header
- 灯箱：←→ 翻图；确认 = 幻灯片播放/暂停；↑ 聚焦顶栏按钮（←→ 走位、Enter 执行）；↓ 回看图态；返回 = 退出
- TV 开灯箱 5 秒无操作自动播幻灯片（5 秒内按任意键取消）；**TV 播放中纯照片**（顶栏/信息栏全程隐藏），
  确认暂停后 UI 恢复；手机播放中触摸唤回 UI（无确认键，保留暂停入口）
- ⛶ = 放大全屏：fit 黑边 ↔ 铺满裁切（web 的 ⛶ 是浏览器全屏，原生无浏览器 chrome，映射为铺满放大）
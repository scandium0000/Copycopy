<p align="center">
  <img src="docs/icon.png" width="120" height="120" alt="CopyCopy Icon" />
</p><h1 align="center">CopyCopy</h1><p align="center">
  一款轻量、纯净无广告的 Android 原生漫画 & 轻小说阅读器（基于 Kotlin + Jetpack Compose + Material 3）
</p><p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.0" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose%20M3-4285F4?logo=jetpackcompose&logoColor=white" alt="Compose M3" />
  <img src="https://img.shields.io/badge/Version-v1.0.0-blue" alt="v1.0.0" />
  <img src="https://img.shields.io/badge/License-MIT-green" alt="MIT License" />
</p>---

核心特性

- 纯净无广告：彻底去除开屏广告、信息流广告与冗余弹窗，采用「首页 / 分类 / 排行 / 书架 / 我的」经典五栏结构与 Material 3 动态取色、深色模式。
- 漫画 + 轻小说双支持：顶部一键切换漫画与轻小说；首页支持横屏人物轮播、板块折叠收起与「更多」无限分页浏览。
- 双通道高速网络架构：
  - 漫画直连 6 节点高速镜像通道，详情、目录及高清 WebP 分页直出 JSON；轻小说与官方接口对接最新主站节点，并支持自动故障切换与熔断冷却。
  - 内置网络工具箱：自定义 API / 网页域名、大陆 / 海外 CDN 线路切换、HTTP / SOCKS5 代理、IPv4 优先与可选 DoH、一键节点测速及无广告 WebView 兜底。
- 漫画全能阅读器：支持条漫竖滑（下滑自动无缝衔接下一话）、左到右翻页、日漫右到左翻页、双指与双击缩放、N+3 图片预加载、音量键翻页、站内选话目录与状态角标。
- 轻小说深度阅读器：支持上下滚动、左右平移、覆盖翻页；自动记忆与恢复阅读位置；分页适配系统安全区域与字体缩放；支持插图内联渲染、全屏缩放预览、5 套护眼主题、字号 / 行距 / 边距调节、自定义 ".ttf" 字体导入及卷内小节目录。
- 简繁自动转换：纯 Kotlin 词组优先繁转简引擎，支持书名、简介、目录与轻小说正文实时转换为简体中文。
- 本地书架、追更、离线与同步：
  - 免登录即可本地收藏与记录进度，也支持可选登录拷贝账号，一键导入官方收藏夹。
  - 支持书架下拉限流追更检查（红点提醒）、WorkManager 后台批量离线下载（断网可读），以及本地 JSON 备份与 WebDAV（坚果云 / Alist / Nextcloud）云端智能合并。

---

更新日志

2026-12-04 · 阅读体验优化与问题修复

轻小说阅读器

BUG-002：修复 SCROLL 阅读位置恢复问题

- 新增阅读锚点与滚动偏移记录，持久化当前章节的阅读位置。
- 重新进入章节时，自动恢复到上次阅读位置。
- 新增 Room 数据库 1 → 2 版本迁移，保留已有阅读历史，避免数据库结构更新导致原有记录丢失。

BUG-001：修复 SLIDE 分页文字截断问题

- 优化分页算法，根据实际可用页面高度计算每页内容。
- 将系统状态栏与导航栏占用空间纳入分页计算。
- 根据系统字体缩放比例调整分页参数。
- 使用更保守的字符宽度估算，降低不同屏幕尺寸、字号和行距设置下的文字溢出风险。

测试与验证

- 补充阅读位置锚点及分页算法相关单元测试。
- GitHub Actions 自动化验证通过：
  - "testDebugUnitTest"
  - "lintDebug"
  - "assembleDebug"
- SCROLL 阅读位置恢复与 SLIDE 分页显示均已完成真实 Android 设备功能测试。

«本次更新属于 Fork 开发分支的迭代记录，不代表正式发布了新的应用版本。»

---

技术栈与架构

- 语言与 UI：Kotlin 2.0、Jetpack Compose、Material 3、Navigation Compose（类型安全路由）。
- 架构模式：Clean Architecture + MVI / UDF + "ContentSource" 多源抽象接口。
- 核心组件：Hilt、OkHttp 4（共享高并发连接池与磁盘缓存）、Coil 3、Room、DataStore、WorkManager、Kotlinx Serialization。

app/src/main/java/com/purecopy/reader/
├── core/       # 网络工具箱 / Room 数据库 / DataStore / 繁转简引擎 / WebDAV 备份 / 主题组件
├── domain/     # 领域模型 & ContentSource 多源抽象接口
├── source/     # CopyManga 双通道协议实现与轻小说文本/插图解析器
├── data/       # 书架、历史、追更与离线优先加载仓库
└── feature/    # 首页 / 分类 / 排行 / 书架 / 搜索 / 详情 / 漫画阅读器 / 轻小说阅读器 / 下载 / 个人中心

---

本地构建指南

环境要求

- JDK 17
- Android SDK（"compileSdk = 35"，"minSdk = 26"）

构建命令

# 运行单元测试
./gradlew testDebugUnitTest

# 构建 Debug APK
./gradlew assembleDebug

编译产物位于：

"app/build/outputs/apk/debug/app-debug.apk"

---

免责声明

本项目仅供个人技术学习与交流使用，与任何第三方漫画 / 小说平台无官方关联。所有内容均来源于公开网络接口，软件本身不存储、不分发任何版权内容。请支持正版作品，下载后请在 24 小时内删除测试文件。
<div align="center">

# 拾光机 · Rewind

**把过去的时光，还给未来的自己**

[English](README.en.md) · **简体中文**

![Release](https://img.shields.io/badge/release-1.1.0-2ea043?style=flat-square&logo=github&logoColor=white)
![Platform](https://img.shields.io/badge/Android-8.0%2B%20%28API%2026%29-3ddc84?style=flat-square&logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-555?style=flat-square&logo=android&logoColor=white)
![Offline by default](https://img.shields.io/badge/offline%20by%20default-e8a33d?style=flat-square&logo=shield&logoColor=white)
![License](https://img.shields.io/badge/license-AGPL--3.0-1f6feb?style=flat-square&logo=gnu&logoColor=white)

<img src="docs/screenshots/timeline.png" alt="时光轴" height="360">
&nbsp;&nbsp;
<img src="docs/screenshots/notifications.png" alt="通知笺" height="360">
&nbsp;&nbsp;
<img src="docs/screenshots/snippets.png" alt="摘要集" height="360">

</div>

---

## 这是什么

拾光机（Rewind）是一台装进口袋的时光机：它借无障碍服务在后台安静记下你敲过的字、复制过的内容、收到的通知等内容，需要时按时间、按应用或关键词就能翻回来，重新复制、再次使用，或者变成一段可引用的摘要。

默认不联网、不注册、不上传，不含任何统计或广告 SDK；只有你主动开启 SyncClipboard 后才会访问自己填写的服务器。装完即用，卸载即清空。

## 功能

<table>
<tr>
<td width="50%" valign="top">

### ⏱ 时光轴

- 逐帧记录输入变化，**误删的文档也能一字一句翻回来**
- 按应用 / 时间范围 / 标签筛选，全文搜索
- 点击任意记录进入**逐帧回放**，拖动进度条看它是怎么长出来的
- 星标收藏、批量转摘要、批量删除
- 长按多选、左滑出操作菜单

</td>
<td width="50%" valign="top">

### 🔔 通知笺

- 自动归档通知标题与正文，验证码、转账、工作消息不再过期消失
- 按「社交通讯 / 工作 / 金融 / 系统 / 验证码」分类，按应用与时间筛选
- 一键**恢复到通知栏**，或跳回来源应用处理
- 可为单个应用开启通知屏蔽

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 📋 剪切板

- 自动采集复制过的文字，按时间倒序保存
- 手动新增、点内容编辑、复制、收藏、分组、删除
- 列表 / 网格两种视图与分组筛选，长按多选批量整理
- 可选的 SyncClipboard 同步：文字、图片、文件与分组，连接你自己的服务器

</td>
<td width="50%" valign="top">

### 📚 摘要集

- 随手存下常用文字，分组管理、拖动排序
- 多选批量移动 / 删除，一键清空
- 与时光轴互通：把一段输入记录直接收成片段

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 🗂 应用管理

- 按应用看记录量与分布
- **采集白名单**：只记录你选中的应用
- 忽略名单与通知黑名单，一键开关

</td>
<td width="50%" valign="top">

### 📊 洞察

- 基于真实记录的活跃度热力图，点格子看当天详情
- 累计字符、应用分布、活跃天数
- 全部统计在本机算完，不出设备

</td>
</tr>
<tr>
<td colspan="2" valign="top">

### ⚙️ 设置与关于

- 主题、配色风格、界面密度、正文字号、减少动效
- 应用锁 PIN（6–8 位）+ 生物识别兜底
- **加密备份与恢复**：PBKDF2 12 万次派生 + AES-256-GCM
- 记录保留时长与数量上限、权限直达、详细日志导出
- 常驻通知栏、Shizuku 授权、检查更新

</td>
</tr>
</table>

## 界面预览

|                 时光轴                |                   通知笺                   |                 摘要集                |
| :--------------------------------: | :-------------------------------------: | :--------------------------------: |
| ![](docs/screenshots/timeline.png) | ![](docs/screenshots/notifications.png) | ![](docs/screenshots/snippets.png) |

## 安装

下载 [Releases](https://github.com/Snowix/Rewind/releases) 里的安装包直接安装。

| 项目 | 要求 |
| --- | --- |
| 系统 | Android 8.0（API 26）及以上 |
| 架构 | arm64-v8a |
| 权限 | 首次启动会引导开启「无障碍服务」与「通知使用权」，其余可选 |

首次使用建议：开启无障碍 → 允许通知读取 → 在最近任务里锁定本应用、加入电池优化白名单，避免后台采集被系统或清理软件杀掉。

## 隐私

- **一切只在本机**：SQLite 数据库与应用私有目录，没有服务器，没有账号，没有埋点。
- **备份由你掌握**：导出与自动备份使用应用锁 PIN 派生密钥加密，文件写到哪里、要不要转走由你决定。
- **PIN 无法找回**：密钥只由你的 PIN 派生，遗失后加密备份不可解密。
- **可随时停止**：关闭无障碍或通知权限，对应采集立即停止；「清除全部记录」立刻从本机删除；卸载即清空。

## 构建

纯 Android SDK 工具链，无 Gradle、无 AndroidX、无外网依赖。

```bash
cd android
bash build.sh            # 调试包 → dist/Rewind-dev-arm64-v8a.apk
bash build.sh release    # 正式包 → dist/Rewind-1.1.0_github_release-arm64-v8a.apk
```

依赖：Android SDK（build-tools 36、platform android-35）、NDK 27+、Python 3。
构建脚本会生成图标与网页资源、aapt2 编译链接、javac、d8、编译 `libtmdiff.so`、组装 APK 并完成 v1/v2/v3 签名与校验。

> 仓库不含签名密钥。构建 release 前先 `export REWIND_KS_PASS=<你的 keystore 口令>`；升级安装需使用与已发布版本相同的 keystore，请自行生成并妥善保管，必要时替换 `build.sh` 中的签名配置。

### 目录结构

```
web/                     网页层真源（可直接用浏览器打开预览）
android/
  AndroidManifest.xml    组件与权限声明
  build.sh               构建脚本
  java/app/rewind/tm/    原生实现（27 个类）
  jni/tm_diff.cpp        逐帧差异计算
  res/                   主题、图标、无障碍配置
  tools/                 图标生成、资源准备、APK 组装
  libs/                  第三方依赖（Shizuku API，Apache-2.0）
  assets/www/            构建时由 web/ 注入
docs/screenshots/        README 预览图
```

## 许可

本项目采用 GNU Affero General Public License v3.0（AGPLv3） 开源。

## 致谢

- **Type Machine** —— 拾光机的想法来源。
- **QuickClipboard** —— 「剪切板」页的交互设计参考，未使用其任何代码。

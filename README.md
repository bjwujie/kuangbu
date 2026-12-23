# 旷步 RunTrack

一款本地运行的 Android 跑步计步与轨迹记录 App，包名 `com.wujie.runtrack`。无需账号、无需服务端，数据全部留在手机本地。

## 功能

- 3-2-1 语音倒计时，开始后有充足时间收好手机
- GPS 轨迹与里程、实时步数、累计爬升、每公里配速
- 每公里播报、PB 播报、静止自动暂停、通知栏控制
- 起点与终点隐私模糊、历史按月归档、日期查找、左滑删除
- 分享海报、天气条、头像/昵称/地图底图自定义
- GitHub 检查更新

## 技术栈

Kotlin · Android SDK 35（minSdk 26）· 高德地图 3D · Gradle 8.7 + AGP 8.5.2

## 截图

<img src="screenshot/01-home.jpg" width="240">
<img src="screenshot/02-running.jpg" width="240">
<img src="screenshot/03-history.jpg" width="240">
<img src="screenshot/04-poster.jpg" width="240">
<img src="screenshot/05-me.jpg" width="240">

## 下载

[最新 APK](https://github.com/bjwujie/kuangbu-updates/releases/latest)

Release 使用 debug 签名，可直接覆盖安装旧版。

## 编译

需要 JDK 21 与 Gradle 8.7：

```bash
gradle assembleRelease --no-daemon
```

产物在 `app/build/outputs/apk/release/app-release.apk`。

> 本仓库暂未包含 `gradle-wrapper.jar` 与 `gradlew.bat`，因此需本机安装 Gradle 8.7；补全 wrapper 后可直接双击 `gradlew.bat` 编译。

## 隐私

不上传任何账号信息或运动数据；地图与天气请求仅用于底图与展示。GPS 仅在前台服务运行时采集。

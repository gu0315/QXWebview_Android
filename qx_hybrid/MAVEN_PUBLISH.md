# QX Hybrid Android Maven 发布

## 方案:GitHub 文件式 Maven 仓库

SDK 的 Maven 产物托管在独立的 GitHub 仓库,使用方直接用 raw 地址当 Maven 源,不需要 Maven 私服,也不需要任何 token。

```text
仓库:  https://github.com/gu0315/qx-hybrid-maven
raw：  https://raw.githubusercontent.com/gu0315/qx-hybrid-maven/main
本机克隆: ~/qx-hybrid-maven
```

发布坐标:

```gradle
com.energy.sdk:qx-hybrid:<版本号>
```

版本号通过 Gradle 参数 `-PQX_HYBRID_VERSION` 传入,`qx_hybrid/build.gradle` 里的默认值只是兜底。

## 发布新版本

本机克隆里有一键脚本 `~/qx-hybrid-maven/publish.sh`,流程是「构建 → 发布到本地仓库目录 → git 提交 → push 到 GitHub」:

```bash
cd ~/qx-hybrid-maven && ./publish.sh 0.1.11
```

脚本会拦截已发布过的版本号,确认要覆盖时加 `-f`:

```bash
cd ~/qx-hybrid-maven && ./publish.sh 0.1.9 -f
```

不用脚本时,等价的手动流程是:

```bash
cd /Users/guqianxiang/Desktop/chery/App/chery_android && ./gradlew :qx_hybrid:publishReleasePublicationToRemoteMavenRepository -PMAVEN_REPOSITORY_URL="file://$HOME/qx-hybrid-maven" -PQX_HYBRID_VERSION=0.1.11
```

```bash
cd ~/qx-hybrid-maven && git add com/ && git commit -m "release qx-hybrid 0.1.11" && git push origin main
```

一次发多个版本时,**最后发最高的那个版本**,否则 `maven-metadata.xml` 的 `<latest>` / `<release>` 会被写成低版本。

## 覆盖已发布的版本

文件式仓库直接覆盖 `com/energy/sdk/qx-hybrid/<版本号>/` 下的 aar、sources.jar、module 和各自的校验和文件即可,pom 一般不变。

但使用方的 Gradle 缓存不会自动失效,**必须同时通知对方刷新**:

```bash
./gradlew --refresh-dependencies :app:assembleDebug
```

或者直接删缓存目录:

```bash
rm -rf ~/.gradle/caches/modules-2/files-2.1/com.energy.sdk
```

## 宿主工程接入

在使用方工程的 `settings.gradle`:

```gradle
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // ① 本 SDK 仓库
        maven { url 'https://raw.githubusercontent.com/gu0315/qx-hybrid-maven/main' }

        // ② 传递依赖来源，必须有
        google()
        mavenCentral()
        maven { url 'https://jitpack.io' }   // Android-BLE(com.github.aicareles)在这里
        // 国内网络可加阿里云镜像加速：
        // maven { url 'https://maven.aliyun.com/repository/public' }
    }
}
```

在 app 模块的 `build.gradle`:

```gradle
implementation 'com.energy.sdk:qx-hybrid:0.2.2'
```

0.1.19 起，`com.jd.hybrid.QXWebViewActivity` 默认设为竖屏。宿主其他 Activity 的方向不变，H5 无需调用新协议。固定依赖 0.1.18 或更早版本的应用保持原有行为。使用动态版本的应用可能在重新构建时自动升级。

如果宿主在自己的清单中为同一 Activity 声明了其他方向，升级时需处理清单合并冲突。需要保留该方向的宿主可以在这项 Activity 声明上使用 `tools:replace="android:screenOrientation"`，并在清单根节点声明 `xmlns:tools="http://schemas.android.com/tools"`。

以下传递依赖会自动带入,不用手写:`androidx.appcompat`、`com.google.android.material`、
`androidx.core:core-ktx`、`androidx.webkit:webkit`、`androidx.exifinterface`、
`com.google.zxing:core`、`com.journeyapps:zxing-android-embedded`、
`com.github.aicareles:Android-BLE`、`com.google.code.gson:gson`、`kotlin-stdlib`。

## 0.2.2 更新

`getSDKInfo` 返回 `apiLevel = 5`。新增 `QXContainerPlugin.getContainerInfo`、原生导航栏右侧按钮和首屏恢复提示。父页在 `openWebView` 传 `showReloadButton: false` 可关闭子容器的恢复提示。默认开启，用户点「重新打开」时发起新的 GET。接入示例见[三端协议](../QX_Hybrid_API_Level_2.md)。

0.2.2 于 2026-12-26 以同一版本号重新发布，修复恢复提示误报、遮挡页面底部按钮和加载层不撤下的问题，网页进程退出后改为自动重新打开。之前取过 0.2.2 的工程请执行 `./gradlew --refresh-dependencies`，否则仍会使用旧包。需要旧包时，可将仓库地址末尾的 `main` 替换成 `f3f52269d2bb20a42f3c898f54fb5327035f36a6`。

对应 tag `0.2.2`，AAR 的 SHA-256 为 `e8bccfc61f4808931b32364ebe3dd3571d426f825f9260da2a929cdbf91bc80c`。

## 0.2.1 更新

`getSDKInfo` 返回 `apiLevel = 4`。`QXContainerPlugin` 新增 `setNavigationBar` 和 `replaceWebView`，`openWebView` 新增可选参数 `navigationBar`。可以设置标题、返回按钮的图标（内置、base64、图片地址）、文字和颜色，以及状态栏颜色。`backAction` 为 `custom` 时由 H5 决定是否返回。不传新参数的页面行为不变，新增能力不需要宿主申请权限。

对应 tag `0.2.1`，AAR 的 SHA-256 为 `ba6a4276969e1d839cac1ffa4bbb0e861ad6c0e0f797c066a934914e0203bd44`。

## 0.2.0 更新

`getSDKInfo` 返回 `apiLevel = 3`。`QXSystemPlugin` 新增亮度、震动、分享图片和选联系人，新增 `QXContainerPlugin`，提供返回历史、状态栏文字颜色、收起键盘和键盘高度监听。原有协议的返回结构不变，新增协议不需要宿主申请权限。

对应 tag `0.2.0`，AAR 的 SHA-256 为 `7cba0d81f4b44dcb0f1a68060a541227aa8b9f34b84ca2da5a9acde1b5eb75e9`。

## 0.1.20 更新

`getSDKInfo` 返回 `apiLevel = 2`，新增网络、蓝牙开关、权限、前后台和系统交互能力，保留原有蓝牙接口，并修复蓝牙偶发误报“连接失败: 2030”。前后台监听会自动引入 `androidx.lifecycle:lifecycle-process:2.6.2`。

对应 tag `0.1.20`，AAR 的 SHA-256 为 `675c45c49acc69b3db287233fda84bab446c93fafa580a21800ec976e45f2e09`。

0.1.19 曾多次同版本覆盖，本机缓存里可能是旧包（`apiLevel = 1`），也可能是新包（`apiLevel = 2`），建议直接升级到 0.1.20。需要复现最后一次覆盖前的 0.1.19 时，可将仓库地址末尾的 `main` 替换成 `74978b9aa06d32241fe310d7d9c0cb20890e3d9b`。

## 本地验证

示例默认使用已发布的 Maven 包。要联调本地 SDK 源码，可在构建时替换依赖。

```bash
./gradlew -I gradle/local-sdk.init.gradle :app:assembleDebug
```

本机默认 Java 不是 17 时,先指定 Java 17:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
```

验证 AAR 构建:

```bash
./gradlew :qx_hybrid:assembleRelease
```

验证 Maven 发布产物(落到 `~/.m2/repository/com/energy/sdk/qx-hybrid/<版本号>/`):

```bash
./gradlew :qx_hybrid:publishReleasePublicationToMavenLocal -PQX_HYBRID_VERSION=0.1.11
```

## 附:公司 GitLab 方案(当前未启用)

仓库里还留着 `.gitlab-ci.yml` 和根目录的 `publish-to-gitlab.sh`,是早期发到公司 GitLab Package Registry
(`https://paas-gitlab.mychery.com`,project id `11853`)的方案。

**注意:本工程的 `origin` 是 GitHub(`gu0315/QXWebview_Android`),没有配 gitlab remote,
所以打 tag 推 origin 不会触发 `.gitlab-ci.yml` 的发布任务。** 要走 GitLab 只能在公司环境手动执行:

```bash
export GITLAB_MAVEN_USER='<deploy-token 用户名>' && export GITLAB_MAVEN_TOKEN='<deploy-token>'
```

```bash
cd /Users/guqianxiang/Desktop/chery/App/chery_android && ./publish-to-gitlab.sh 0.1.11
```

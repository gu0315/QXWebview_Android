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
implementation 'com.energy.sdk:qx-hybrid:0.1.19'
```

0.1.19 将 `com.jd.hybrid.QXWebViewActivity` 默认设为竖屏。宿主其他 Activity 的方向不变，H5 无需调用新协议。固定依赖 0.1.18 或更早版本的应用保持原有行为。使用动态版本的应用可能在重新构建时自动升级。

如果宿主在自己的清单中为同一 Activity 声明了其他方向，升级时需处理清单合并冲突。需要保留该方向的宿主可以在这项 Activity 声明上使用 `tools:replace="android:screenOrientation"`，并在清单根节点声明 `xmlns:tools="http://schemas.android.com/tools"`。

以下传递依赖会自动带入,不用手写:`androidx.appcompat`、`com.google.android.material`、
`androidx.core:core-ktx`、`androidx.webkit:webkit`、`androidx.exifinterface`、
`com.google.zxing:core`、`com.journeyapps:zxing-android-embedded`、
`com.github.aicareles:Android-BLE`、`com.google.code.gson:gson`、`kotlin-stdlib`。

## 0.1.19 同版本更新

本次发布的 `getSDKInfo` 返回 `apiLevel = 2`，新增网络、蓝牙开关、权限、前后台和系统交互能力，保留原有蓝牙接口。前后台监听会自动引入 `androidx.lifecycle:lifecycle-process:2.6.2`。

示例在 `settings.gradle` 中固定到 [Maven 发布提交 535d3c6](https://github.com/gu0315/qx-hybrid-maven/commit/535d3c688ecfe0363690621538c2b5f959e5113b)，仅用于解析 `com.energy.sdk:qx-hybrid`。下一次更新时需要同时调整该提交和依赖版本。使用 `main` 地址的宿主需按上文刷新依赖。

本次 AAR 的 SHA-256 为 `cee917ea9431fd415dd5c65302384bb1871efb74b597d42cf14c15aba45c076f`。需要复现覆盖前的包时，可将仓库地址末尾的 `main` 替换成 `74978b9aa06d32241fe310d7d9c0cb20890e3d9b`。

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

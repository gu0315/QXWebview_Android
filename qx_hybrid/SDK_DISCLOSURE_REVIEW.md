# com.jd.plugins 排查结论与声明草案

排查日期：2026-10-30。范围：当前本地 Android 源码、充电地图 H5、家充 H5 和两个本地 AAR；未取得线上手机控车 APP 的 APK 和其共享清单维护源。

## 结论

`com.jd.plugins` 是 `qx_hybrid` 中的 Java/Kotlin 包名，不是一个独立引入、名称为 `com.jd.plugins` 的外部 SDK 依赖。包内 QX 系列业务插件在本项目中维护；例如 `QXWebViewHostDelegate.kt` 标有项目作者信息。底层 `com.jd.jdbridge`、`com.jd.hybrid.JDWebView` 保留了 JD.com 的 MIT 版权声明，不能将整个 SDK 描述为完全自主原创。

当前功能不能通过直接删除该包来保留：充电地图依赖定位、扫码、导航和宿主通信，家充还依赖 BLE。若要完整移除，需要先替换这些能力并迁移宿主接入接口。仅修改包名不会减少功能或数据处理，也不能代替实际声明。

建议保留现有功能，向手机控车 APP 提供“绿能充电 SDK（QX Hybrid）”的说明及包名映射，并据实际提供方、接收方补充声明；底层 JDHybrid 开源组件另说明来源。不得仅凭包名前缀认定数据共享给京东。

## 依赖证据

以下路径均相对于 App 工作区。

| 内容 | 代码位置 |
| --- | --- |
| APP 依赖本地 SDK 模块 | `chery_android/app/build.gradle:69` |
| SDK Maven 默认坐标为 `com.energy.sdk:qx-hybrid` | `chery_android/qx_hybrid/build.gradle:7`；发布版本可由参数覆盖，不能直接当作线上版本 |
| WebView 创建时注册插件 | `chery_android/qx_hybrid/src/main/java/com/jd/hybrid/QXWebViewActivity.kt:121` |
| 注册 Base、BLE、Host、Lifecycle | `chery_android/qx_hybrid/src/main/java/com/jd/plugins/QXBridgePluginRegister.kt:32` |
| 充电地图调用原生定位 | `fr-charge-h5/src/pages/index/components/MapContent.vue:292`、`fr-charge-h5/src/utils/nativeBridge.js:374` |
| 站点导航调用原生 openMap | `fr-charge-h5/src/pages/index/components/SiteItem.vue:27`、`fr-charge-h5/src/utils/nativeBridge.js:288` |
| 扫码调用原生 scanQRCode | `fr-charge-h5/src/utils/index.ts:349`、`fr-charge-h5/src/utils/nativeBridge.js:249` |
| 家充调用原生 BLE 插件 | `fr-home-charge-h5/src/utils/bluetooth/BridgeBLE.js:18` |
| 宿主通信接口作者说明 | `chery_android/qx_hybrid/src/main/java/com/jd/plugins/QXWebViewHostDelegate.kt:13` |
| 京东开源代码版权信息 | `chery_android/qx_hybrid/src/main/java/com/jd/hybrid/JDWebView.kt:1` 及 `com/jd/jdbridge` 多个源文件 |

开源项目参考：[JDHybrid 官方仓库](https://github.com/jd-opensource/JDHybrid)、[MIT 许可证](https://github.com/jd-opensource/JDHybrid/blob/main/LICENSE)。开源来源与个人信息接收方是不同信息，不能相互代替。

两个本地 AAR 均包含 `com/jd/plugins` 类，但产物不同：

| 文件 | 包内 class 数量 | SHA-256 |
| --- | --- | --- |
| `chery_android/app/libs/qx_hybrid-release.aar` | 16 | `6ebb00692e5633f1426254aebd0b8991be59c5457eacb686f449cd6e4d59455e` |
| `chery_android/qx_hybrid/build/outputs/aar/qx_hybrid-release.aar` | 48 | `0f2d910cad1cb00127bff7152347ac0cc4e43e979324a0f6d6be05673257d7a6` |

最终声明范围需对照线上实际 AAR/APK、宿主实现和 H5 版本。

## 数据处理依据

这里列出当前代码已实现的数据访问或传输，不表示全部能力在每次启动时都会执行，也不表示全部数据都会发送给外部主体。

| 场景 | 当前代码可见的数据 | 处理位置与依据 |
| --- | --- | --- |
| 充电地图业务登录 | 宿主提供的手机号 | `fr-charge-h5/src/utils/hostAuth.js`、`fr-charge-h5/src/api/login.ts`：手机号提交至业务接口 `/user/v1/fr/pub/login` |
| 家充业务登录 | 宿主提供的手机号 | `fr-home-charge-h5/src/api/login.ts`：手机号提交至 `api/freelander/user/v1/freelander/login` |
| 家充车辆关联 | 车辆 VIN、MAC | `fr-home-charge-h5/src/utils/hostAuth.js:221`、`fr-home-charge-h5/src/api/user.ts`：提交至车辆信息保存接口 |
| 获取宿主用户信息 | 用户 ID、手机号、用户名；家充还处理车辆列表 | `fr-home-charge-h5/src/utils/hostAuth.js:201` 起；实际字段取决于宿主返回，需对照正式宿主 |
| 定位 | 经纬度、精度等；可选地址解析 | `QXBasePlugin.kt:573`、`location/QXLocationManager.kt`：系统定位及按参数执行地址解析；地图 H5 传 `needAddress: false` |
| 设备适配 | 品牌、型号、系统和应用版本、屏幕尺寸、语言、时区等 | `QXBasePlugin.kt:339` 起；不应根据 H5 注释擅自增写 IMEI、IMSI、OAID 或 Android ID |
| 扫码 | 相机扫码得到的二维码内容 | `QXBasePlugin.scanQRCode`、`sacn/QRScannerActivity.kt`；不能直接等同于上传相机照片 |
| 家充蓝牙 | 设备名称、设备地址、RSSI、连接状态及 BLE 通信数据 | `QXBlePlugin.kt`、`BridgeBLE.js`；蓝牙设备地址与车辆列表中的 MAC 应分别核对 |
| 站点导航 | 目标站点坐标、名称 | `plugins/utils/OpenMapAppUtils.kt`：交给用户选择的地图应用或地图网页 |

本次静态阅读未发现上述桥接实现中固定向京东服务端上报业务数据的逻辑。这不是运行时网络验证结论，不能据此写“SDK 完全不联网”或“绝不对外传输”：H5 存在业务请求，原生代码还包含下载文件、外部地图链接、可选系统地址解析等能力。

## 共享清单填报草案

状态：待手机控车 APP 的清单维护位置、合同主体及正式发布版本确认后录入。此文档不是已发布的隐私声明。

| 字段 | 建议内容 |
| --- | --- |
| SDK 名称 | 绿能充电 SDK（QX Hybrid；名称由提供方确认） |
| 包名 / 检测标识 | `com.jd.plugins`；关联桥接代码 `com.jd.jdbridge`、`com.jd.hybrid` |
| 提供方 / 实际接收方 | 待核对合同及业务后台运营主体。充电 H5 的现有政策文本写有“安徽奇瑞绿能生态科技有限公司”，需确认是否适用于手机控车 APP 本次集成；不能直接填写京东 |
| 使用目的 | 提供充电地图查询、定位、扫码、站点导航和宿主登录衔接；正式集成含家充时，再包含充电桩蓝牙连接、控制及车辆关联 |
| 信息类型 | 按实际集成填写手机号、位置、设备及应用信息、扫码内容；含家充时补充 VIN、MAC、蓝牙设备信息与通信数据。用户 ID、用户名等以正式宿主实际返回及使用情况确认 |
| 处理方式 | SDK 在本地桥接宿主与充电 H5；手机号用于业务登录；家充将车辆信息提交业务后端；位置用于附近电站服务；BLE 用于桩端通信；站点导航按用户操作唤起地图服务。接收方需对应各条数据流填写 |
| 触发场景 | 进入相应充电业务、获取宿主登录状态、使用定位/扫码/导航/蓝牙功能时；具体登录调用时机以正式宿主和 H5 为准 |
| 系统权限 | 按实际功能填写位置、相机、蓝牙/附近设备。选图、拍照等可选能力是否对用户开放，需另核对，不能把权限名称当作个人信息字段 |
| 隐私政策链接 | 待提供方确认适用于此 SDK 的正式链接。代码中的 `https://static-protocol-file.cheryge.com/#/protocol?id=2` 仅为现有业务政策入口线索，尚未核验其内容适用性 |
| 开源来源说明 | 底层使用 JDHybrid 的 JDBridge/JDWebView 开源代码，保留 MIT 许可和版权信息；这不代表业务数据接收方为京东 |

可供沟通的说明：

> 检测包名 com.jd.plugins 属于绿能充电 SDK（QX Hybrid）中的原生业务插件包，承担充电地图定位、扫码、导航及宿主通信等能力；家充功能还使用蓝牙插件。当前无法直接移除并保留现有功能。底层桥接使用 JDHybrid 开源代码。请按正式集成版本及实际提供方、数据接收方补充 SDK 与个人信息共享说明，避免根据包名将业务数据接收方误写为京东。

## 待完成事项

- 取得手机控车 APP 的共享清单源文件或维护入口，再将上述草案映射到正式字段。
- 确认正式 SDK 提供方、各业务接口接收方、适用隐私政策链接及线上实际集成版本。
- 若正式集成只提供充电地图，声明其实际使用的数据；若同时集成家充，补充车辆及 BLE 数据流。
- 发布前对照正式 APK 及实际业务操作核验；当前仅完成静态源码和本地产物检查，未修改或删除功能代码，未更新线上清单。

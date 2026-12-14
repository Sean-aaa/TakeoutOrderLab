# 饭价簿 (TakeoutOrderLab)

饭价簿是一款面向美团外卖与淘宝闪购的本机 Android 外卖比价与记账应用（包名 `com.orderlab.takeout`），使用 Java、Gradle、Android 无障碍服务与本机 Google ML Kit 中文 OCR 开发。应用完全离线运行，不申请网络权限，所有订单识别、价格比对与缩略图缓存均在设备本地完成。

## 主要功能

- **历史订单（「省」）**：读取用户在美团和淘宝闪购的近期历史订单（记录商家、菜名、费用拆分及首张菜品图），自动核验叠加优惠并进入目标平台结算页读取实际总价，筛出更优惠的平台。
- **当前订单（「比」）**：用户停留在美团或淘宝闪购的结算页时，点击「比」即可识别当前门店、菜品与应付金额，检查当前页可用优惠及另一平台的结算价。
- **按店名搜索历史比价**：顶部搜索框支持按店名或菜名检索已保存的历史比价结果并自动去重。
- **一键「去下单」**：比价卡片展示更优惠平台后，点击右下角「去下单」可跳转至对应外卖应用并进入该门店下单流程；应用严格拦截支付类按钮，不会自动付款。

## 项目结构

```text
app/src/main/java/com/orderlab/takeout/
├── MainActivity.java            主界面（历史订单 / 当前订单切换、店名搜索、比价卡片与去下单）
├── LiveOrderImport.java         AccessibilityService 订单读取、优惠核验与结算页导航状态机
├── OrderPageRules.java          页面状态识别、导航节点匹配与支付按钮拦截规则
├── OrderWindowOcr.java          Android 14+ 窗口截图与本机 OCR 调用封装
├── ReceiptRows.java             基于文本坐标的菜名/价格/店名对齐与首张菜品图定位
├── DishImageStore.java          菜品缩略图裁剪与私有目录缓存
├── OrderAnalysis.java           多单合并去重、配送/打包费分离与单品实付均价统计
├── LiveOrderText.java           订单字段白名单提取及收货地址/手机号脱敏
├── PromoCodeCatalog.java        优惠口令目录与满减/叠加券面额解析
├── LivePriceQuoteParser.java    结算页实付总价解析与跨平台门店/菜品匹配
├── CheckoutOfferAnalyzer.java   结算页额外优惠审计（关注店铺券、会员卡净省额、待用红包）
├── PriceCompareEngine.java      跨平台实测比价排序、首图绑定与历史结果搜索
├── LocalOrderStore.java         应用私有目录 JSON 本地持久化
└── SimpleJson.java              轻量 JSON 读写工具

app/src/bundledOcr/java/com/orderlab/takeout/OfflineText.java   ML Kit 本机中文 OCR 封装
app/src/textOnly/java/com/orderlab/takeout/OfflineText.java     无 OCR 精简构建占位实现
app/src/test/java/com/orderlab/takeout/                         JUnit 4 单元测试
```

## 环境要求与构建

- Android Studio / JDK 17+
- Gradle Wrapper（已包含在仓库中）
- 运行设备：Android 11+（`minSdk = 30`）；使用本机窗口画面 OCR 需 Android 14（API 34）及以上

### 编译 Debug APK 并运行单元测试

```bash
# Windows
.\gradlew.bat --offline :app:assembleDebug :app:testDebugUnitTest

# macOS / Linux
./gradlew --offline :app:assembleDebug :app:testDebugUnitTest
```

构建完成后，APK 输出至 `app/build/outputs/apk/debug/app-debug.apk`。

### 真机使用说明

1. 安装 APK：`adb install -r app/build/outputs/apk/debug/app-debug.apk`
2. 在手机「系统设置 → 无障碍 → 已下载的应用」中开启「饭价簿 · 免截图导入」。
3. 打开饭价簿，在「历史订单」点击「省」，或停留在外卖结算页后切到「当前订单」点击「比」。
4. 调试日志查看：`adb logcat -s OrderLabLive:D`（仅输出阶段状态与字段计数）。

## 安全与隐私设计

- **离线运行**：`AndroidManifest.xml` 不声明 `INTERNET` 权限，所有识别与比价计算均在本地完成。
- **支付拦截**：`OrderPageRules.isForbiddenPaymentAction()` 在执行点击前过滤「立即支付、提交订单、确认支付、去付款、免密支付、开通会员」等按钮，仅停留在结算预览页。
- **数据脱敏**：收货地址、手机号与门牌信息在提取和写入本地缓存前均做脱敏过滤，不保存用户敏感信息。

## 第三方库说明

详见 [ATTRIBUTION.md](ATTRIBUTION.md)。

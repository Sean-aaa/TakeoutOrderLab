# 饭价簿 (TakeoutOrderLab)

饭价簿是一款面向美团外卖与淘宝闪购的本机 Android 外卖比价与记账应用（包名 `com.orderlab.takeout`），使用 Java、Gradle、Android 无障碍服务与本机 Google ML Kit 中文 OCR 开发。饭价簿本地完成订单识别、价格比对与缩略图缓存。实时核价依赖已安装、已登录且能联网的外卖平台。

## 主要功能

- **历史订单（「省」）**：读取用户在美团和淘宝闪购的近期历史订单（记录商家、菜名、费用拆分及首张菜品图），自动核验叠加优惠并进入目标平台结算页读取餐品合计，筛出更优惠的平台。
- **当前订单（「比」）**：用户停留在美团或淘宝闪购的结算页时，点击「比」即可识别当前门店、菜品与页面金额，检查当前页可用优惠及另一平台的结算价。
- **按店名搜索历史比价**：顶部搜索框支持按店名或菜名检索已保存的历史比价结果并自动去重。
- **一键「去下单」**：比价卡片展示更优惠平台后，点击右下角「去下单」可跳转至对应外卖应用并进入该门店下单流程；设计上仅辅助导航，请自行核对门店、规格、购卡选项和支付金额。

## 如何理解价格

每个平台核验一条口令（美团 11525、淘宝闪购 188906），只有适用的店铺才可能享受优惠。其他店铺券、红包、关注优惠与会员卡来自页面信息。

- 结算页同时出现餐品合计和含卡支付金额时，优先比较餐品合计。页面提示但尚未领取的优惠按条件估算，可能无法叠加。
- 例：淘宝同店餐品从 15.00 元降至 10.50 元，同平台差额为 4.50 元。若需另付 2.90 元购卡，支付页为 13.40 元，与美团 15.00 元相差 1.60 元。截图记录的是不同时间的报价，不能保证当前价格。
- 历史金额只作参考。下单前请检查规格、配送费、账号可用券与实际支付金额。遇到识别错误或页面变化，请停止自动化。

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

- Android Studio / JDK 17+，安装 Android SDK 37 和 Build Tools 36.0.0
- Gradle Wrapper（已包含在仓库中）
- 运行设备：Android 11+（`minSdk = 30`）；使用本机窗口画面 OCR 需 Android 14（API 34）及以上

### 编译 Debug APK 并运行单元测试

```bash
# Windows
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest

# macOS / Linux
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

首次构建需要下载依赖。依赖已缓存时可加 --offline。构建完成后，APK 输出至 `app/build/outputs/apk/debug/app-debug.apk`。

### 真机使用说明

1. 安装 APK：`adb install -r app/build/outputs/apk/debug/app-debug.apk`
2. 在手机「系统设置 → 无障碍 → 已下载的应用」中开启「饭价簿 · 免截图导入」。
3. 打开饭价簿，在「历史订单」点击「省」，或停留在外卖结算页后切到「当前订单」点击「比」。
4. 调试日志可能含店名等页面信息，分享日志、截图或视频前请检查并遮挡个人信息。

## 安全与隐私设计

- **权限**：合并清单时移除依赖引入的 `INTERNET` 和 `ACCESS_NETWORK_STATE`。可用 Android SDK 的 `aapt dump permissions app-debug.apk` 核对成品。
- **支付拦截**：`OrderPageRules.isForbiddenPaymentAction()` 在执行点击前过滤「立即支付、提交订单、确认支付、去付款、免密支付、开通会员」等按钮，仅停留在结算预览页。
- **数据脱敏**：收货地址、手机号与门牌信息在提取和写入本地缓存前均做脱敏过滤，仍需注意订单记录与缩略图的隐私。

## 验证范围

JUnit 测试涵盖订单解析、页面规则、比价、口令和文本定位等逻辑。测试通过不能证明第三方 App 当前页面的兼容性，真机需另测授权、停止、历史搜索及结算页导航。

## 第三方库说明

详见 [ATTRIBUTION.md](ATTRIBUTION.md)。

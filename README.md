# Lucien Finance

离线优先的个人财务管理应用，包含 CNY/USD/EUR 收支、汇率折算、储蓄目标、统计、JSON 备份恢复与 CSV 导出。Android APK 使用原生 WebView 容器承载本地页面。

## Android APK
GitHub Actions 工作流：`.github/workflows/build-android.yml`。每次修改 `app/**` 后自动构建；也可在 Actions 页面手动运行 **Build Lucien Finance APK**。构建产物为 `app-debug.apk`。

## 智能支出监控（Android APK）
- 仅处理微信（`com.tencent.mm`）和支付宝（`com.eg.android.AlipayGphone`）的可见通知。
- 在应用「设置 → 智能支出监控」点击开启通知访问权限，然后在 Android 系统设置中授权「Lucien Finance 支出监控」。
- 监听付款成功通知，尽可能提取金额、商户和日期，并在本机自动生成 CNY 支出记录；已加入去重和本地待处理队列。
- 通知访问属于 Android 系统级权限。服务只筛选上述两个支付应用，不保存完整通知正文，也不上传通知内容。
- 只能处理授权后实际送达的通知；无法读取历史账单、被关闭的通知、隐藏通知或支付应用未发出的通知。通知格式变化也可能导致漏识别或分类不准确，请定期核对账目。

## 数据与升级
账本保存在 WebView 的本地 `localStorage`（键：`lucien-finance-v1`），交易与目标结构保持兼容。安装新 APK 前，建议在「设置」中导出 JSON 备份。若 Android 提示软件包冲突，不要清除数据；先确认是否因 APK 签名不同。卸载旧 APK 会删除其本地账本，必须先导出 JSON，重新安装后再恢复。

## PWA
GitHub Pages 仍可提供网页版，但通知监听功能只在带原生桥接的 Android APK 中可用。

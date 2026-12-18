# Lucien Finance v1.0

中文个人财务管理 PWA。功能：CNY/USD/EUR收入支出记录、自定义储蓄目标与进度条、月度和累计统计、JSON备份恢复、CSV导出、离线缓存。

## 部署
GitHub Pages 选择 Deploy from a branch，Branch 选 main，Folder 选 /(root)，保存后等待发布。网址通常为 https://edheudgdsw232.github.io/lucien-finance/ 。

## Android安装
用Android Chrome打开HTTPS网址，浏览器菜单选择“安装应用”或“添加到主屏幕”。此版本为PWA，不是原生APK。若需要APK，下一步用Capacitor/Android Studio封装并构建。

## 隐私与备份
数据仅存储在本机浏览器 localStorage，不连接银行、不上传账目。清除应用数据或卸载前，请在“设置”中导出JSON备份。每周日21:00提醒由ChatGPT的周期提醒负责。

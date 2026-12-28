# 本地课表

本仓库的体验版只保留本机课表功能。未包含学校专用地址、站点登录和联网同步，也无需提供校园账号。原有课表与考试缓存可以继续查看。

进入课表页后可选择「让助手帮我导入」，确认要导入的本机 JSON 文件路径。工具 `timetable_import` 可读本机导出的 `courses.json` 或带 `rows` 数组的课程数据。只有解析成功且能确认日期后才替换上一份课表。提醒使用 Android 本地通知，导出日历使用 ICS。

课程查询、按周显示、考试缓存和导入解析的实现位于 [core/timetable](../app/src/main/java/io/github/lazy/dsh/core/timetable/)。这些功能不使用 DSH Link 的配对或窗口授权。

# 手机端源码

此目录是可单独在 Android Studio 中打开的手机端工程。人脸识别、加密本地库、待审核队列和界面代码位于 `app/src/main/java/dev/framebridge/phone`。配对、网络协议、消息结构和通用绘图位于 `app/src/main/java/dev/framebridge`。YuNet、SFace、第三方许可和随手机应用安装的眼镜端 APK 位于 `app/src/main/assets`。

请先阅读工作区中的《使用和维护指南.md》。此目录的单体调试构建默认使用 Android 调试签名。它不能覆盖正式交付手机 APK，卸载或清除应用数据会清空本地人脸库。

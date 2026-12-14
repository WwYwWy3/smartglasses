# RV101 眼镜端源码

此目录是可单独在 Android Studio 中打开的眼镜端工程。Camera2 采集、预览回传画面绘制和触控操作位于 `app/src/main/java/dev/framebridge/glasses`。配对、加密传输、消息解析和绘图公用代码位于 `app/src/main/java/dev/framebridge`。

工程支持 arm64-v8a 和 armeabi-v7a。安装、手机配对、热点连接及本地运行方法见工作区中的《使用和维护指南.md》。此目录的调试构建使用 Android 调试签名，不能覆盖正式交付的眼镜 APK。

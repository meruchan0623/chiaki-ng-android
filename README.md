# chiaki-ng-android

PlayStation Remote Play 的 Android 客户端，基于 [chiaki-ng](https://github.com/chiaki-ng/chiaki-ng) 从原仓库拆分并持续移植，作为独立项目维护。

## 目录结构

- `android/`：Android 工程（Gradle，Kotlin + Jetpack Compose）
- `lib/`、`cmake/`、`third-party/`、`CMakeLists.txt`：原生串流库（JNI 通过根 CMake 构建）
- 子模块：oboe、nanopb、jerasure、gf-complete、curl

## 构建

```bash
git clone --recurse-submodules https://github.com/meruchan0623/chiaki-ng-android.git
cd chiaki-ng-android/android
# 需要 Android SDK/NDK、JDK 17、protoc（路径见 app/build.gradle）和 python3 venv（android/.venv）
./gradlew assembleDebug
```

可选签名：在 `android/local.properties` 中设置 `chiakiKeystore`、`chiakiKeystorePW`、`chiakiKeyAlias`、`chiakiKeyPW`（该文件和 `*.jks` 已被忽略，不会入库）。

## 许可证

AGPL-3.0，见 `COPYING` 与 `LICENSES/`。

# 存影浏览器（Cunying）

存影是基于 [Super X](https://github.com/alexch33/super-video-downloader) 修改的 Android 浏览器。它使用系统 WebView 浏览网页，支持主页快捷收藏、常见文件与流媒体下载、下载管理和本地播放。

## 系统要求

- Android 12 及以上。
- 手机使用 ARM64 包，x86_64 模拟器使用 x86_64 包。
- 覆盖安装要求版本代码兼容且签名一致。不同电脑生成的调试包通常使用各自的调试签名。

## 从源码构建

安装 JDK 21、Android SDK Platform 37、NDK 29.0.14206865、Go 1.27.0 和 Rust 工具链。Gradle 使用仓库自带的 Wrapper，Rust 版本及 Android targets 见 [rust-toolchain.toml](rust_adblock/rust-toolchain.toml)。

克隆仓库后，先初始化原生网络组件的子模块。

```sh
git submodule update --init --recursive
```

Windows 第一次构建时，从项目根目录运行以下命令。下载构建依赖后，可以双击 [一键打包.bat](一键打包.bat) 离线生成 ARM64 和 x86_64 调试包。安装包及校验清单位于本机的 `安装包/` 目录。

```powershell
.\一键打包.bat --online
```

Linux 和 macOS 可使用 Gradle Wrapper 构建调试包。

```sh
./gradlew :app:assembleDebug -PABI_FILTERS=arm64-v8a
```

## 来源与许可证

存影包含对 [Super X 上游源码](https://github.com/alexch33/super-video-downloader/tree/cb08e74e) 的修改。当前存影源码版本为 `0.9.2.2-local.145`，更新日期为 2026-12-15。

项目源码采用 [GNU GPL v3](LICENSE)。第三方组件的许可证随其源码或 [应用内致谢资源](app/src/main/assets/licenses) 提供。

感谢 Super X 的维护者 [alexch33](https://github.com/alexch33)，以及上游致谢中列出的 [cuongpm](https://github.com/cuongpm)、[yausername](https://github.com/yausername) 和 [JunkFood02](https://github.com/JunkFood02)。上游项目受 [youtube-dl-android](https://github.com/cuongpm/youtube-dl-android) 启发。

@echo off
setlocal
chcp 65001 >nul
set "SVD_BUILD_SCRIPT=%~f0"
set "SVD_BUILD_MODE=%~1"
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -Command "$source = [IO.File]::ReadAllText($env:SVD_BUILD_SCRIPT, [Text.Encoding]::UTF8); & ([scriptblock]::Create(($source -split '(?m)^# POWERSHELL\r?$', 2)[1]))"
set "SVD_BUILD_EXIT=%ERRORLEVEL%"
if /i "%~1"=="--check" exit /b %SVD_BUILD_EXIT%
echo.
pause
exit /b %SVD_BUILD_EXIT%
# POWERSHELL
$ErrorActionPreference = 'Stop'
# Apply this to the shared console at every launch, regardless of shortcut defaults.
if (-not ('SuperXConsoleMode' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class SuperXConsoleMode {
    [DllImport("kernel32.dll")] static extern IntPtr GetStdHandle(int kind);
    [DllImport("kernel32.dll")] static extern bool GetConsoleMode(IntPtr handle, out uint mode);
    [DllImport("kernel32.dll")] static extern bool SetConsoleMode(IntPtr handle, uint mode);
    public static bool DisableQuickEdit() {
        IntPtr input = GetStdHandle(-10);
        uint mode;
        if (!GetConsoleMode(input, out mode)) return false;
        return SetConsoleMode(input, (mode | 0x0080u) & ~0x0040u);
    }
}
'@
}
[void][SuperXConsoleMode]::DisableQuickEdit()
$root = [IO.Path]::GetDirectoryName($env:SVD_BUILD_SCRIPT)
Set-Location -LiteralPath $root
$outputDir = Join-Path $root '安装包'
$logDir = Join-Path $root 'build\logs'
New-Item -ItemType Directory -Path $logDir -Force | Out-Null
$logPath = Join-Path $logDir ('package-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '.log')
$utf8 = New-Object System.Text.UTF8Encoding($false)

function Write-Status([string]$Message) {
    Write-Host $Message
    [IO.File]::AppendAllText($logPath, $Message + [Environment]::NewLine, $utf8)
}

function Invoke-BuildCommand([string]$File, [string[]]$Arguments) {
    Write-Status ('> ' + $File + ' ' + ($Arguments -join ' '))
    $savedPreference = $ErrorActionPreference
    try {
        # Native tools may write progress to stderr even when they succeed.
        $ErrorActionPreference = 'Continue'
        & $File @Arguments 2>&1 | ForEach-Object { Write-Status $_.ToString() }
        $nativeExit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $savedPreference
    }
    if ($nativeExit -ne 0) { throw "命令失败，退出码：$nativeExit" }
}

function Find-Executable([string]$Name, [string[]]$Candidates) {
    $command = Get-Command $Name -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($command) { return $command.Source }
    foreach ($candidate in $Candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate -PathType Leaf)) { return $candidate }
    }
    return $null
}

function Get-VersionedApkName([string]$Name, [string]$Version) {
    if ([string]::IsNullOrWhiteSpace($Version)) { throw '安装包版本号不能为空。' }
    $safeVersion = [regex]::Replace($Version, '[<>:"/\\|?*\x00-\x1F]', '-').Trim().TrimEnd([char[]]'. ')
    if (-not $safeVersion) { throw '安装包版本号无法用作文件名。' }
    return ('{0}-v{1}.apk' -f [IO.Path]::GetFileNameWithoutExtension($Name), $safeVersion)
}

function Get-SafePackagePath([string]$Directory, [string]$Name) {
    $directoryPath = [IO.Path]::GetFullPath($Directory).TrimEnd('\')
    $path = [IO.Path]::GetFullPath((Join-Path $directoryPath $Name))
    if ([IO.Path]::GetDirectoryName($path) -ne $directoryPath -or [IO.Path]::GetFileName($path) -ne $Name) {
        throw '安装包路径必须是安装包文件夹内的直接子文件。'
    }
    foreach ($item in @($directoryPath, $path)) {
        if ((Test-Path -LiteralPath $item) -and ((Get-Item -LiteralPath $item -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw '安装包目录及文件不能是符号链接或目录联接。'
        }
    }
    return $path
}

function Get-CachedGradle([string]$WrapperProperties, [string]$GradleUserHome) {
    $properties = [IO.File]::ReadAllText($WrapperProperties)
    $archive = [regex]::Match($properties, '(?m)^distributionUrl=[^\r\n]*/(gradle-[^/\s]+-(?:bin|all))\.zip[ \t]*\r?$').Groups[1].Value
    $distributionPath = [regex]::Match($properties, '(?m)^distributionPath=([^\r\n]+)').Groups[1].Value.Trim()
    if (-not $archive -or -not $distributionPath) { throw '无法从 Gradle Wrapper 配置识别离线发行包。' }
    $distributionCache = Join-Path (Join-Path $GradleUserHome $distributionPath) $archive
    $distribution = $archive -replace '-(?:bin|all)$', ''
    foreach ($candidate in Get-ChildItem -LiteralPath $distributionCache -Directory -ErrorAction SilentlyContinue) {
        $launcher = Join-Path $candidate.FullName "$distribution\bin\gradle.bat"
        if ((Test-Path -LiteralPath (Join-Path $candidate.FullName "$archive.zip.ok") -PathType Leaf) -and
            (Test-Path -LiteralPath $launcher -PathType Leaf)) { return $launcher }
    }
    throw "缺少 $archive 的完整本机缓存，请先运行 一键打包.bat --online。"
}

function Get-BuiltPackagePair([string]$ApkDirectory, [object[]]$Packages) {
    $metadataPath = Get-SafePackagePath $ApkDirectory 'output-metadata.json'
    $metadata = Get-Content -LiteralPath $metadataPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if (@($metadata.elements).Count -ne $Packages.Count) { throw 'Gradle 输出应当只包含两种指定架构的 APK。' }
    $version = $null
    $pair = foreach ($package in $Packages) {
        $outputs = @($metadata.elements | Where-Object {
            @($_.filters).Count -eq 1 -and $_.filters[0].filterType -eq 'ABI' -and $_.filters[0].value -eq $package.Abi
        })
        if ($outputs.Count -ne 1) { throw "无法在 Gradle 输出清单中确认 $($package.Label) APK。" }
        $output = $outputs[0]
        if (-not $output.versionName -or [long]$output.versionCode -le 0 -or $output.outputFile -notlike '*.apk') {
            throw "Gradle 输出清单中的 $($package.Label) APK 信息不完整。"
        }
        if ($version -and $version -ne $output.versionName) { throw '两种 APK 的版本不一致，未发布本次安装包。' }
        $version = $output.versionName
        $builtApk = Get-SafePackagePath $ApkDirectory $output.outputFile
        if (-not (Test-Path -LiteralPath $builtApk -PathType Leaf) -or (Get-Item -LiteralPath $builtApk).Length -eq 0) {
            throw "Gradle 已结束，但没有找到有效的 $($package.Label) APK，请检查日志。"
        }
        [pscustomobject]@{
            Name = $package.Name
            Staged = $builtApk
            Destination = ''
            Label = $package.Label
            VersionName = $version
            VersionCode = $output.versionCode
        }
    }
    return $pair
}

function Get-PackageRecords([string]$Directory) {
    $index = Get-SafePackagePath $Directory 'package-index.json'
    if (-not (Test-Path -LiteralPath $index)) { return @() }
    $data = Get-Content -LiteralPath $index -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($data.schema -ne 1 -or $null -eq $data.packages) { throw '安装包清单格式不正确，保留现有安装包，请核对 package-index.json。' }
    return @($data.packages)
}

function Save-PackageRecords([string]$Directory, [object[]]$Records) {
    $index = Get-SafePackagePath $Directory 'package-index.json'
    $temporary = Get-SafePackagePath $Directory ('index-' + [guid]::NewGuid().ToString('N') + '.tmp')
    try {
        $json = @{ schema = 1; packages = @($Records) } | ConvertTo-Json -Depth 6
        [IO.File]::WriteAllText($temporary, $json, (New-Object Text.UTF8Encoding($false)))
        if ([IO.File]::Exists($index)) {
            [IO.File]::Replace($temporary, $index, [NullString]::Value)
        } else {
            [IO.File]::Move($temporary, $index)
        }
    } finally {
        if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary -Force }
    }
}

function Test-PackageRecord([string]$Directory, $Record, [switch]$AllowMissing) {
    try {
        if (-not $Record.Version -or [long]$Record.VersionCode -le 0 -or @($Record.Files).Count -ne 2) { return $false }
        $names = @($Record.Files.Name)
        $validPair = $false
        foreach ($brand in @('Cunying', 'SuperX')) {
            $arm64 = Get-VersionedApkName "$brand-ARM64.apk" $Record.Version
            $x64 = Get-VersionedApkName "$brand-x86_64.apk" $Record.Version
            if ($arm64 -in $names -and $x64 -in $names) {
                $validPair = $true
                break
            }
        }
        if (-not $validPair) { return $false }
        foreach ($file in $Record.Files) {
            if ($file.Sha256 -notmatch '^[0-9a-fA-F]{64}$') { return $false }
            $path = Get-SafePackagePath $Directory $file.Name
            if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
                if ($AllowMissing -and -not (Test-Path -LiteralPath $path)) { continue }
                return $false
            }
            if ((Get-Item -LiteralPath $path).Length -le 0 -or (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $file.Sha256) { return $false }
        }
        return $true
    } catch { return $false }
}

function Remove-OldPackageArtifacts([string]$Directory, [object[]]$Records) {
    $ordered = @($Records | Sort-Object { [long]$_.VersionCode } -Descending)
    $retained = @($ordered | Select-Object -First 2)
    foreach ($record in @($ordered | Select-Object -Skip 2)) {
        # Only registered, unchanged files are ours to delete. Never recurse.
        if (-not (Test-PackageRecord $Directory $record -AllowMissing)) {
            Write-Status "保留未能核验的旧包：$($record.Version)"
            $retained += $record
            continue
        }
        try {
            foreach ($file in $record.Files) {
                $path = Get-SafePackagePath $Directory $file.Name
                if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Force -ErrorAction Stop }
            }
            Write-Status "已清理旧安装包：$($record.Version)"
        } catch {
            Write-Status "旧包暂未清理完，保留清单供下次打包重试：$($record.Version)"
            $retained += $record
        }
    }
    Save-PackageRecords $Directory $retained
}

function Publish-PackageArtifacts([string]$Directory, [string]$Version, [object[]]$Packages) {
    New-Item -ItemType Directory -Path $Directory -Force | Out-Null
    $records = @(Get-PackageRecords $Directory)
    if ($Packages.Count -ne 2) { throw '需要两种完整安装包，未发布或清理旧包。' }
    $files = @()
    foreach ($package in $Packages) {
        $name = Get-VersionedApkName $package.Name $Version
        $destination = Get-SafePackagePath $Directory $name
        $source = Get-Item -LiteralPath $package.Staged -ErrorAction Stop
        if ($source.Length -le 0 -or $source.PSIsContainer) { throw '暂存安装包无效，未清理旧包。' }
        $files += [pscustomobject]@{ Name = $name; Sha256 = (Get-FileHash -LiteralPath $source.FullName -Algorithm SHA256).Hash }
        $package.Destination = $destination
    }
    $record = [pscustomobject]@{ Version = $Version; VersionCode = ($Packages | Measure-Object VersionCode -Maximum).Maximum; Files = $files }
    if (@($files.Name | Select-Object -Unique).Count -ne 2 -or
        @($Packages | Where-Object { $_.Name -notin @('Cunying-ARM64.apk', 'Cunying-x86_64.apk') -or [long]$_.VersionCode -le 0 }).Count -ne 0) {
        throw '安装包架构或版本代码无效，未发布或清理旧包。'
    }
    foreach ($previous in @($records | Where-Object { $_.Version -eq $Version })) {
        if (@($previous.Files | Where-Object { $_.Name -notin $files.Name }).Count -ne 0) {
            throw '同一版本已用旧名称登记，请使用新的版本号。'
        }
    }
    $previousVersions = @($records | Where-Object { $_.Version -ne $Version })
    if (@($previousVersions | Where-Object { [long]$_.VersionCode -ge $record.VersionCode }).Count -ge 2) {
        throw '本次版本代码未进入可保留的最近两个版本，未发布。'
    }
    # Verify both copies before replacing either final file. Keep backups until the index is committed.
    $copies = @()
    try {
        for ($i = 0; $i -lt $Packages.Count; $i++) {
            $temporary = Get-SafePackagePath $Directory ('pending-' + [guid]::NewGuid().ToString('N') + '.tmp')
            $backup = Get-SafePackagePath $Directory ('backup-' + [guid]::NewGuid().ToString('N') + '.tmp')
            $copies += [pscustomobject]@{
                Temporary = $temporary
                Destination = $Packages[$i].Destination
                Backup = $backup
                Published = $false
            }
            Copy-Item -LiteralPath $Packages[$i].Staged -Destination $temporary -Force
            if ((Get-FileHash -LiteralPath $temporary -Algorithm SHA256).Hash -ne $files[$i].Sha256) { throw '安装包暂存复制校验失败。' }
        }
        foreach ($copy in $copies) {
            if ([IO.File]::Exists($copy.Destination)) {
                [IO.File]::Replace($copy.Temporary, $copy.Destination, $copy.Backup)
            } else {
                [IO.File]::Move($copy.Temporary, $copy.Destination)
            }
            $copy.Published = $true
        }
        if (-not (Test-PackageRecord $Directory $record)) { throw '安装包发布校验失败。' }
        $records = $previousVersions + $record
        Save-PackageRecords $Directory $records
    } catch {
        foreach ($copy in $copies) {
            try {
                if ([IO.File]::Exists($copy.Backup)) {
                    if ([IO.File]::Exists($copy.Destination)) {
                        [IO.File]::Replace($copy.Backup, $copy.Destination, [NullString]::Value)
                    } else {
                        [IO.File]::Move($copy.Backup, $copy.Destination)
                    }
                } elseif ($copy.Published) {
                    [IO.File]::Delete($copy.Destination)
                }
            } catch {
                Write-Status "无法恢复发布前的文件：$($copy.Destination)。如有备份，保留在 $($copy.Backup)"
            }
        }
        throw
    } finally {
        foreach ($copy in $copies) {
            if (Test-Path -LiteralPath $copy.Temporary) { Remove-Item -LiteralPath $copy.Temporary -Force -ErrorAction SilentlyContinue }
        }
    }
    foreach ($copy in $copies) {
        if (Test-Path -LiteralPath $copy.Backup) { Remove-Item -LiteralPath $copy.Backup -Force -ErrorAction SilentlyContinue }
    }
    if ($records.Count -gt 2) {
        try { Remove-OldPackageArtifacts $Directory $records }
        catch { Write-Status "安装包已发布，旧包清理未完成：$($_.Exception.Message)" }
    }
}

function Set-ProjectGitTrust {
    # Process-only config is inherited by submodule, Gradle and Go child processes.
    # Preserve any caller-supplied entries; never change global Git configuration.
    $configCount = 0
    if ($env:GIT_CONFIG_COUNT) {
        if (-not [int]::TryParse($env:GIT_CONFIG_COUNT, [ref]$configCount) -or $configCount -lt 0) {
            throw 'GIT_CONFIG_COUNT 格式不正确，请在新终端中重试。'
        }
    }
    foreach ($directory in @($root, (Join-Path $root 'v2ray-src'))) {
        $gitPath = [IO.Path]::GetFullPath($directory).Replace('\', '/')
        [Environment]::SetEnvironmentVariable("GIT_CONFIG_KEY_$configCount", 'safe.directory', 'Process')
        [Environment]::SetEnvironmentVariable("GIT_CONFIG_VALUE_$configCount", $gitPath, 'Process')
        $configCount++
    }
    $env:GIT_CONFIG_COUNT = [string]$configCount
}

$buildLock = $null
try {
    $mode = [string]$env:SVD_BUILD_MODE
    if ($mode -notin @('', '--check', '--online')) {
        throw '请双击脚本进行离线打包，或使用 --online 联网打包、--check 检查环境。'
    }
    $online = $mode -eq '--online'
    Write-Status '=== 存影浏览器一键打包 ==='
    Write-Status "项目：$root"
    Write-Status "日志：$logPath"
    Write-Status '一次生成两种 Debug APK，自动使用调试签名：'
    Write-Status '  Cunying-ARM64-v<版本号>.apk：小米等 ARM64 安卓手机'
    Write-Status '  Cunying-x86_64-v<版本号>.apk：电脑上的 x86_64 安卓模拟器'
    Write-Status "安装包保存到：$outputDir"
    Write-Status '保留最近两个版本，每版两种 APK；同版本覆盖。两种包成功并校验后才清理更旧版本。'
    if ($online) { Write-Status '模式：联网。用此模式准备或补齐本机缓存。' }
    else { Write-Status '模式：离线。首次构建或缺少依赖时可运行 一键打包.bat --online。' }
    $gradleLauncher = Join-Path $root 'gradlew.bat'
    if (-not (Test-Path -LiteralPath $gradleLauncher -PathType Leaf)) {
        throw '找不到 gradlew.bat，请将此脚本放在项目根目录。'
    }

    $missing = New-Object 'System.Collections.Generic.List[string]'
    $javaCandidates = @()
    if ($env:JAVA_HOME) { $javaCandidates += (Join-Path $env:JAVA_HOME 'bin\java.exe') }
    $javaCandidates += @(
        "$env:ProgramFiles\Android\Android Studio\jbr\bin\java.exe",
        "$env:LOCALAPPDATA\Programs\Android Studio\jbr\bin\java.exe"
    )
    $java = $null
    foreach ($candidate in $javaCandidates) {
        if (Test-Path -LiteralPath $candidate -PathType Leaf) { $java = $candidate; break }
    }
    if (-not $java) { $java = Find-Executable 'java.exe' @() }
    if ($java) {
        $ErrorActionPreference = 'Continue'
        $javaInfo = & $java '-XshowSettings:properties' '-version' 2>&1 | Out-String
        $javaExit = $LASTEXITCODE
        $ErrorActionPreference = 'Stop'
        if ($javaExit -ne 0) { throw 'Java 无法运行，请检查 JDK 安装。' }
        $javaHomeMatch = [regex]::Match($javaInfo, '(?m)^\s*java\.home\s*=\s*(.+?)\s*$')
        $javaVersionMatch = [regex]::Match($javaInfo, '(?m)^\s*java\.specification\.version\s*=\s*(\d+)')
        if (-not $javaHomeMatch.Success -or -not $javaVersionMatch.Success) {
            throw '无法识别 Java 环境，请安装 JDK 21 并设置 JAVA_HOME。'
        }
        $env:JAVA_HOME = $javaHomeMatch.Groups[1].Value.Trim()
        if ([int]$javaVersionMatch.Groups[1].Value -lt 21) {
            $missing.Add('JDK 21：当前 Java 版本低于 21，请更新 JAVA_HOME。')
        }
        if (-not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
            $missing.Add('完整 JDK：当前 Java 环境缺少 javac.exe。')
        }
        $env:PATH = (Join-Path $env:JAVA_HOME 'bin') + ';' + $env:PATH
        Write-Status "Java：$env:JAVA_HOME"
    } else {
        $missing.Add('JDK 21：安装 Android Studio 或 JDK 21，并设置 JAVA_HOME。')
    }

    $sdk = $null
    $propertiesPath = Join-Path $root 'local.properties'
    if (Test-Path -LiteralPath $propertiesPath) {
        $properties = [IO.File]::ReadAllText($propertiesPath)
        $sdkMatch = [regex]::Match($properties, '(?m)^\s*sdk\.dir\s*=\s*(.+?)\s*$')
        if ($sdkMatch.Success) {
            $sdk = $sdkMatch.Groups[1].Value.Trim().Replace('\\', '\').Replace('\:', ':')
            $sdk = [regex]::Replace($sdk, '\\u([0-9a-fA-F]{4})', {
                param($m) [char][Convert]::ToInt32($m.Groups[1].Value, 16)
            })
        }
    }
    if (-not $sdk) { $sdk = $env:ANDROID_HOME }
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk) { $sdk = "$env:LOCALAPPDATA\Android\Sdk" }
    $versions = [IO.File]::ReadAllText((Join-Path $root 'gradle\libs.versions.toml'))
    $sdkVersion = [regex]::Match($versions, '(?m)^targetSdk\s*=\s*"([^"]+)"').Groups[1].Value
    $ndkVersion = [regex]::Match($versions, '(?m)^ndk\s*=\s*"([^"]+)"').Groups[1].Value
    if (-not $sdkVersion -or -not $ndkVersion) { throw '无法从版本配置读取 SDK/NDK 版本。' }
    $platformJars = @(
        (Join-Path $sdk "platforms\android-$sdkVersion\android.jar"),
        (Join-Path $sdk "platforms\android-$sdkVersion.0\android.jar")
    )
    $platformInstalled = @($platformJars | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf }).Count -gt 0
    if (-not $platformInstalled) {
        $missing.Add("Android SDK Platform $sdkVersion：在 Android Studio 的 SDK Manager 中安装。SDK 路径：$sdk")
    }
    $ndk = Join-Path $sdk "ndk\$ndkVersion"
    if (-not (Test-Path -LiteralPath (Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe'))) {
        $missing.Add("Android NDK $ndkVersion：在 SDK Manager 的 SDK Tools 中勾选 Show Package Details 后安装。")
    }
    $env:ANDROID_HOME = $sdk
    $env:ANDROID_SDK_ROOT = $sdk
    Write-Status "Android SDK：$sdk"

    $go = $env:GO_EXECUTABLE
    if (-not $go -or -not (Test-Path -LiteralPath $go -PathType Leaf)) {
        $go = Find-Executable 'go.exe' @("$env:ProgramFiles\Go\bin\go.exe", "$env:LOCALAPPDATA\Programs\Go\bin\go.exe")
    }
    if ($go) { $env:GO_EXECUTABLE = $go; Write-Status "Go：$go" }
    else { $missing.Add('Go 1.27 或更高版本：https://go.dev/dl/') }

    # The upstream Gradle script uses this exact Cargo location on Windows.
    $cargoBin = Join-Path $env:USERPROFILE '.cargo\bin'
    $rustup = Join-Path $cargoBin 'rustup.exe'
    if (-not (Test-Path -LiteralPath (Join-Path $cargoBin 'cargo.exe') -PathType Leaf) -or
        -not (Test-Path -LiteralPath $rustup -PathType Leaf)) {
        $missing.Add('Rust 工具链：使用 https://rustup.rs/ 安装到默认目录，并安装 Visual Studio C++ Build Tools。')
    } else {
        $env:PATH = $cargoBin + ';' + $env:PATH
        Write-Status "Rust：$cargoBin（Cargo 会按 rust-toolchain.toml 使用指定工具链及 Android targets）"
    }
    $git = Find-Executable 'git.exe' @("$env:ProgramFiles\Git\cmd\git.exe")
    if (-not $git) { $missing.Add('Git for Windows：https://git-scm.com/download/win') }
    else { $env:PATH = [IO.Path]::GetDirectoryName($git) + ';' + $env:PATH }

    if ($missing.Count -gt 0) {
        Write-Status ''
        Write-Status '环境尚未齐全，请先处理以下项目，再双击本脚本：'
        foreach ($item in $missing) { Write-Status "  - $item" }
        throw '环境检查未通过，未开始构建。'
    }
    if ($mode -eq '--check') {
        Write-Status '基础环境检查通过。完整工具链及依赖兼容性将在实际构建时验证。'
        exit 0
    }

    try {
        $buildLock = [IO.File]::Open((Join-Path $root 'build\package.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
    } catch [IO.IOException] {
        throw ('无法取得打包锁，请确认没有另一个打包窗口正在运行。' + $_.Exception.Message)
    }
    Set-ProjectGitTrust
    Write-Status ''
    Write-Status '[1/3] 准备本机构建依赖...'
    $packages = @(
        [pscustomobject]@{ Abi = 'arm64-v8a'; Name = 'Cunying-ARM64.apk'; Label = 'ARM64 手机' },
        [pscustomobject]@{ Abi = 'x86_64'; Name = 'Cunying-x86_64.apk'; Label = 'x86_64 模拟器' }
    )
    $gradleArguments = @(':app:assembleDebug', "-PABI_FILTERS=$($packages.Abi -join ',')", '--console=plain', '--stacktrace')
    if ($online) {
        Invoke-BuildCommand $git @('-c', 'http.sslBackend=openssl', '-c', 'core.longpaths=true', 'submodule', 'update', '--init', '--recursive')
    } else {
        if (-not (Test-Path -LiteralPath (Join-Path $root 'v2ray-src\go.mod') -PathType Leaf)) {
            throw '本机缺少 v2ray-src 子模块，请先运行 一键打包.bat --online。'
        }
        $gradleUserHome = $env:GRADLE_USER_HOME
        if (-not $gradleUserHome) { $gradleUserHome = Join-Path $env:USERPROFILE '.gradle' }
        # The wrapper itself can download Gradle before --offline takes effect.
        $gradleLauncher = Get-CachedGradle (Join-Path $root 'gradle\wrapper\gradle-wrapper.properties') $gradleUserHome
        $toolchainFile = [IO.File]::ReadAllText((Join-Path $root 'rust_adblock\rust-toolchain.toml'))
        $rustToolchain = [regex]::Match($toolchainFile, '(?m)^channel\s*=\s*"([^"]+)"').Groups[1].Value
        if (-not $rustToolchain) { throw '无法读取本项目的 Rust 工具链版本。' }
        $installedTargets = & $rustup target list --installed --toolchain $rustToolchain
        if ($LASTEXITCODE -ne 0 -or 'aarch64-linux-android' -notin $installedTargets -or 'x86_64-linux-android' -notin $installedTargets) {
            throw "Rust $rustToolchain 或所需 Android targets 未安装，请先运行 一键打包.bat --online。"
        }
        $env:RUSTUP_TOOLCHAIN = $rustToolchain
        $env:CARGO_NET_OFFLINE = 'true'
        $env:GOTOOLCHAIN = 'local'
        $env:GOPROXY = 'off'
        $env:GOSUMDB = 'off'
        $gradleArguments += @('--offline', '-Pandroid.builder.sdkDownload=false')
    }
    $env:SPLITS_INCLUDE = 'true'
    Write-Status '[2/3] 一次构建 ARM64 手机和 x86_64 模拟器 APK...'
    Invoke-BuildCommand $gradleLauncher $gradleArguments

    Write-Status '[3/3] 核验两种架构并发布安装包...'
    $apkDir = Join-Path $root 'app\build\outputs\apk\debug'
    $completed = @(Get-BuiltPackagePair $apkDir $packages)
    $packageVersion = $completed[0].VersionName
    Publish-PackageArtifacts $outputDir $packageVersion $completed
    foreach ($package in $completed) {
        Write-Status "已完成 $($package.Label)：$packageVersion（版本代码 $($package.VersionCode)）"
    }
    Write-Status ''
    Write-Status "两种 APK 打包成功！版本：$packageVersion，已保存带版本号的安装包："
    foreach ($package in $completed) { Write-Status ('  ' + $package.Destination + '（' + $package.Label + '）') }
    Write-Status "完整日志：$logPath"
    try { Invoke-Item -LiteralPath $outputDir -ErrorAction Stop }
    catch { Write-Status "无法自动打开文件夹：$($_.Exception.Message)。请手动打开：$outputDir" }
    exit 0
} catch {
    Write-Status ''
    Write-Status ('打包未完成：' + $_.Exception.Message)
    if (-not $online -and $buildLock) {
        Write-Status '如果日志显示缺少缓存或工具链，请运行 一键打包.bat --online 补齐后重试。'
    }
    Write-Status "完整日志：$logPath"
    exit 1
} finally {
    if ($buildLock) { $buildLock.Dispose() }
}

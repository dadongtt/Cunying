# Executes only the artifact functions extracted from the BAT; never runs Gradle or installs an APK.
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$source = [IO.File]::ReadAllText((Join-Path $project '一键打包.bat'), [Text.Encoding]::UTF8)
$body = ($source -split '(?m)^# POWERSHELL\r?$', 2)[1]
$tokens = $null; $parseErrors = $null
$ast = [Management.Automation.Language.Parser]::ParseInput($body, [ref]$tokens, [ref]$parseErrors)
if ($parseErrors.Count) { throw ($parseErrors | Out-String) }
$names = @('Get-VersionedApkName','Get-SafePackagePath','Get-CachedGradle','Get-BuiltPackagePair','Get-PackageRecords','Save-PackageRecords','Test-PackageRecord','Remove-OldPackageArtifacts','Publish-PackageArtifacts')
$definitions = $ast.FindAll({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in $names }, $false)
if ($definitions.Count -ne $names.Count) { throw 'Artifact helper definitions are missing.' }
foreach ($definition in $definitions) { . ([scriptblock]::Create($definition.Extent.Text)) }
function Write-Status([string]$Message) { Write-Verbose $Message }
function Invoke-BuildCommand { throw 'Tests must never build.' }
function Assert([bool]$Condition, [string]$Message) { if (-not $Condition) { throw $Message } }
function Must-Fail([scriptblock]$Action, [string]$Message) {
    $failed = $false
    try { & $Action } catch { $failed = $true }
    Assert $failed $Message
}
$base = Join-Path $project 'build\package-policy-tests'
$run = Join-Path $base ([guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $run -Force | Out-Null
$script:asserted = 0
function Case([string]$Name, [scriptblock]$Action) {
    $script:directory = Join-Path $run $Name
    $script:staged = Join-Path $directory 'stage'
    $script:output = Join-Path $directory 'output'
    New-Item -ItemType Directory -Path $staged -Force | Out-Null
    & $Action
    $script:asserted++
    Write-Output "PASS $Name"
}
function Sources([int]$Number, [string]$Text = 'fixture') {
    $list = @()
    foreach ($abi in @('ARM64', 'x86_64')) {
        $path = Join-Path $staged "$abi.fixture"
        [IO.File]::WriteAllText($path, "$Text-$Number-$abi")
        $list += [pscustomobject]@{ Name="Cunying-$abi.apk"; Staged=$path; Destination=''; VersionCode=$Number }
    }
    return $list
}
try {
    Case 'offline-gradle-requires-complete-cached-distribution' {
        $properties = Join-Path $directory 'gradle-wrapper.properties'
        [IO.File]::WriteAllLines($properties, @(
            'distributionUrl=https\://services.gradle.org/distributions/gradle-9.8.2-bin.zip',
            'distributionPath=wrapper/dists'
        ))
        $distRoot = Join-Path $directory 'gradle-home\wrapper\dists\gradle-9.8.2-bin\hash'
        $bin = Join-Path $distRoot 'gradle-9.8.2\bin'
        New-Item -ItemType Directory -Path $bin -Force | Out-Null
        $launcher = Join-Path $bin 'gradle.bat'
        [IO.File]::WriteAllText($launcher, 'fixture')
        $gradleHome = Join-Path $directory 'gradle-home'
        Must-Fail { Get-CachedGradle $properties $gradleHome } 'An incomplete cache must not start Gradle.'
        [IO.File]::WriteAllText((Join-Path $distRoot 'gradle-9.8.2-bin.zip.ok'), '')
        Assert ((Get-CachedGradle $properties $gradleHome) -eq $launcher) 'Use the cached launcher for the pinned version.'
    }
    Case 'dual-abi-outputs-use-metadata-and-reject-incomplete-pairs' {
        $packages = @(
            [pscustomobject]@{ Abi='arm64-v8a'; Name='Cunying-ARM64.apk'; Label='ARM64' },
            [pscustomobject]@{ Abi='x86_64'; Name='Cunying-x86_64.apk'; Label='x86_64' }
        )
        $arm = @{ filters=@(@{filterType='ABI'; value='arm64-v8a'}); versionName='local.75'; versionCode=818; outputFile='arm.apk' }
        $x64 = @{ filters=@(@{filterType='ABI'; value='x86_64'}); versionName='local.75'; versionCode=820; outputFile='x64.apk' }
        $metadataPath = Join-Path $staged 'output-metadata.json'
        function Save-Outputs([object[]]$Elements) {
            @{elements=$Elements} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $metadataPath -Encoding UTF8
        }
        [IO.File]::WriteAllText((Join-Path $staged 'arm.apk'), 'arm')
        [IO.File]::WriteAllText((Join-Path $staged 'x64.apk'), 'x64')
        Save-Outputs @($x64, $arm)
        $pair = @(Get-BuiltPackagePair $staged $packages)
        Assert ($pair.Count -eq 2 -and $pair[0].VersionCode -eq 818 -and $pair[1].VersionCode -eq 820) 'Resolve by ABI, independently of output order.'
        Publish-PackageArtifacts $output $pair[0].VersionName $pair
        Assert (Test-PackageRecord $output (@(Get-PackageRecords $output)[0])) 'Publish both split outputs with their verified hashes.'

        $x64.versionName = 'local.76'
        Save-Outputs @($x64, $arm)
        Must-Fail { Get-BuiltPackagePair $staged $packages } 'Mixed versions must fail.'
        $x64.versionName = $arm.versionName
        Save-Outputs @($x64, $arm, @{ filters=@(); outputFile='universal.apk' })
        Must-Fail { Get-BuiltPackagePair $staged $packages } 'A universal or extra APK is unexpected.'
        Save-Outputs @($x64, $arm)
        Remove-Item -LiteralPath (Join-Path $staged 'x64.apk')
        Must-Fail { Get-BuiltPackagePair $staged $packages } 'A missing split leaves the old pair intact.'
        Assert (Test-PackageRecord $output (@(Get-PackageRecords $output)[0])) 'Invalid outputs must preserve the existing pair.'
    }
    Case 'retention-and-unmanaged-files' {
        foreach ($v in 9,10) { Publish-PackageArtifacts $output "0.9.1.2-local.$v" @(Sources $v) }
        $foreign = Join-Path $output 'personal.apk'
        [IO.File]::WriteAllText($foreign, 'untouched')
        Publish-PackageArtifacts $output '0.9.1.2-local.11' @(Sources 11)
        $records = @(Get-PackageRecords $output)
        Assert ($records.Count -eq 2) 'Keep exactly two managed versions.'
        Assert (-not (Test-Path (Join-Path $output 'Cunying-ARM64-v0.9.1.2-local.9.apk'))) 'Retire the oldest complete pair.'
        Assert (Test-Path $foreign) 'Unmanaged files must remain.'
        foreach ($r in $records) { Assert (Test-PackageRecord $output $r) 'Retained pair must match its hashes.' }
    }
    Case 'legacy-brand-retention' {
        foreach ($v in 51,52) { Publish-PackageArtifacts $output "local.$v" @(Sources $v) }
        $legacy = @(Get-PackageRecords $output)
        foreach ($record in $legacy) {
            foreach ($file in $record.Files) {
                $oldName = $file.Name -replace '^Cunying-', 'SuperX-'
                Rename-Item -LiteralPath (Join-Path $output $file.Name) -NewName $oldName
                $file.Name = $oldName
            }
            Assert (Test-PackageRecord $output $record) 'The old name and hashes must still verify.'
        }
        Save-PackageRecords $output $legacy
        Must-Fail { Publish-PackageArtifacts $output 'local.52' @(Sources 52) } 'Use a new version for a brand change.'
        Publish-PackageArtifacts $output 'local.53' @(Sources 53)
        Assert (@(Get-PackageRecords $output).Count -eq 2) 'Retain two versions across brands.'
        Assert (@(Get-ChildItem $output -File -Filter 'SuperX-*-vlocal.51.apk').Count -eq 0) 'Retire the oldest verified legacy pair.'
        Assert (@(Get-ChildItem $output -File -Filter 'SuperX-*-vlocal.52.apk').Count -eq 2) 'Keep the previous legacy pair.'
        Assert (@(Get-ChildItem $output -File -Filter 'Cunying-*-vlocal.53.apk').Count -eq 2) 'Publish the new branded pair.'
    }
    Case 'same-version-overwrite' {
        Publish-PackageArtifacts $output 'local.49' @(Sources 49 'before')
        Publish-PackageArtifacts $output 'local.49' @(Sources 49 'after')
        $records = @(Get-PackageRecords $output)
        Assert ($records.Count -eq 1) 'Same version has one receipt.'
        Assert ((Get-Content (Join-Path $output 'Cunying-ARM64-vlocal.49.apk') -Raw) -eq 'after-49-ARM64') 'Same version must update.'
    }
    Case 'missing-empty-duplicate-sources' {
        foreach ($v in 1,2) { Publish-PackageArtifacts $output "local.$v" @(Sources $v) }
        $before = [IO.File]::ReadAllText((Join-Path $output 'package-index.json'))
        $packages = @(Sources 3)
        Remove-Item -LiteralPath $packages[1].Staged
        Must-Fail { Publish-PackageArtifacts $output 'local.3' $packages } 'Missing source must fail.'
        Assert (-not (Test-Path (Join-Path $output 'Cunying-ARM64-vlocal.3.apk'))) 'No partially published pair.'
        $packages = @(Sources 3); [IO.File]::WriteAllText($packages[1].Staged, '')
        Must-Fail { Publish-PackageArtifacts $output 'local.3' $packages } 'Empty source must fail.'
        $packages = @(Sources 3); $packages[1].Name = $packages[0].Name
        Must-Fail { Publish-PackageArtifacts $output 'local.3' $packages } 'Duplicate architecture must fail.'
        Assert ($before -eq [IO.File]::ReadAllText((Join-Path $output 'package-index.json'))) 'Failures must preserve the registry.'
    }
    Case 'copy-failure-keeps-old-pair' {
        foreach ($v in 1,2) { Publish-PackageArtifacts $output "local.$v" @(Sources $v) }
        $packages = @(Sources 3)
        function Copy-Item { param($LiteralPath,$Destination,[switch]$Force)
            if ($LiteralPath -match 'x86_64') { throw 'Simulated second-copy failure.' }
            Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination -Force
        }
        try { Must-Fail { Publish-PackageArtifacts $output 'local.3' $packages } 'Copy failure must stop publication.' }
        finally { Remove-Item Function:\Copy-Item }
        Assert (@(Get-PackageRecords $output).Count -eq 2) 'Old pairs must remain registered.'
        Assert (-not (Test-Path (Join-Path $output 'Cunying-ARM64-vlocal.3.apk'))) 'No final first copy on failure.'
        Assert (@(Get-ChildItem $output -Filter '*.tmp').Count -eq 0) 'Own partial copies must be removed.'
    }
    Case 'locked-target-rolls-back-pair' {
        Publish-PackageArtifacts $output 'local.3' @(Sources 3 'before')
        $index = Join-Path $output 'package-index.json'
        $before = [IO.File]::ReadAllText($index)
        $locked = Join-Path $output 'Cunying-x86_64-vlocal.3.apk'
        $handle = [IO.File]::Open($locked, 'Open', 'Read', 'Read')
        try {
            Must-Fail { Publish-PackageArtifacts $output 'local.3' @(Sources 3 'after') } 'Locked second target must fail.'
            Assert ($before -eq [IO.File]::ReadAllText($index)) 'Index must remain unchanged.'
            Assert (Test-PackageRecord $output (@(Get-PackageRecords $output)[0])) 'Both original files must match the index.'
        } finally { $handle.Dispose() }
        Assert (@(Get-ChildItem $output -Filter '*.tmp').Count -eq 0) 'Rollback must consume backups.'
        Publish-PackageArtifacts $output 'local.3' @(Sources 3 'after')
        Assert ((Get-Content (Join-Path $output 'Cunying-ARM64-vlocal.3.apk') -Raw) -eq 'after-3-ARM64') 'Retry must update both files.'
    }
    Case 'locked-index-rolls-back-pair' {
        Publish-PackageArtifacts $output 'local.3' @(Sources 3 'before')
        $index = Join-Path $output 'package-index.json'
        $handle = [IO.File]::Open($index, 'Open', 'Read', 'Read')
        try {
            Must-Fail { Publish-PackageArtifacts $output 'local.3' @(Sources 3 'after') } 'Failed index write must stop publication.'
            Assert (Test-PackageRecord $output (@(Get-PackageRecords $output)[0])) 'Restore the pair when the index is locked.'
        } finally { $handle.Dispose() }
        Assert (@(Get-ChildItem $output -Filter '*.tmp').Count -eq 0) 'Index failure must leave no temporary files.'
    }
    Case 'too-old-version-is-not-published' {
        foreach ($v in 2,3) { Publish-PackageArtifacts $output "local.$v" @(Sources $v) }
        $index = Join-Path $output 'package-index.json'
        $before = [IO.File]::ReadAllText($index)
        Must-Fail { Publish-PackageArtifacts $output 'local.1' @(Sources 1) } 'A version outside the retention window must fail.'
        Assert ($before -eq [IO.File]::ReadAllText($index)) 'Existing records must remain unchanged.'
        Assert (@(Get-ChildItem $output -Filter '*.apk').Count -eq 4) 'Keep only the two existing pairs.'
    }
    Case 'modified-old-files-are-protected' {
        foreach ($v in 1,2) { Publish-PackageArtifacts $output "local.$v" @(Sources $v) }
        $changed = Join-Path $output 'Cunying-ARM64-vlocal.1.apk'
        [IO.File]::WriteAllText($changed, 'user-replaced-file')
        Publish-PackageArtifacts $output 'local.3' @(Sources 3)
        Assert ([IO.File]::ReadAllText($changed) -eq 'user-replaced-file') 'Changed files cannot be auto-deleted.'
        Assert (@(Get-PackageRecords $output).Count -eq 3) 'Unverified old pair stays registered for inspection.'
    }
    Case 'cleanup-failure-can-be-retried' {
        foreach ($v in 1,2) { Publish-PackageArtifacts $output "local.$v" @(Sources $v) }
        $locked = Join-Path $output 'Cunying-ARM64-vlocal.1.apk'
        $handle = [IO.File]::Open($locked, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
        try {
            Publish-PackageArtifacts $output 'local.3' @(Sources 3)
            Assert (Test-Path $locked) 'Locked old APK must remain.'
            Assert (@(Get-PackageRecords $output).Count -eq 3) 'Keep pending cleanup in the registry.'
        } finally { $handle.Dispose() }
        Publish-PackageArtifacts $output 'local.3' @(Sources 3)
        Assert (-not (Test-Path $locked)) 'A later successful publish retries old cleanup.'
        Assert (@(Get-PackageRecords $output).Count -eq 2) 'Return to two retained versions.'
    }
    Case 'cleanup-error-keeps-new-publication' {
        foreach ($v in 1,2) { Publish-PackageArtifacts $output "local.$v" @(Sources $v) }
        function Remove-OldPackageArtifacts { throw 'Simulated cleanup error after publication.' }
        try { Publish-PackageArtifacts $output 'local.3' @(Sources 3) }
        finally { Remove-Item Function:\Remove-OldPackageArtifacts }
        $new = Get-PackageRecords $output | Where-Object Version -eq 'local.3'
        Assert (Test-PackageRecord $output $new) 'Post-publication cleanup errors must leave a usable new pair.'
    }
    Case 'path-and-registry-guards' {
        Must-Fail { Get-SafePackagePath $output '..\outside.apk' } 'Path escape must fail.'
        New-Item -ItemType Directory -Path $output -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $output 'package-index.json'), '{"schema":999,"packages":[]}')
        Must-Fail { Publish-PackageArtifacts $output 'local.3' @(Sources 3) } 'Unknown index schema must stop writes.'
        Assert (@(Get-ChildItem $output -Filter '*.apk').Count -eq 0) 'Invalid index cannot publish or delete APKs.'
        $record = [pscustomobject]@{ Version='local.1'; VersionCode=1; Files=@(
            [pscustomobject]@{Name='..\outside.apk'; Sha256=('A'*64)},
            [pscustomobject]@{Name='Cunying-x86_64-vlocal.1.apk'; Sha256=('B'*64)}) }
        Assert (-not (Test-PackageRecord $output $record -AllowMissing)) 'Forged record paths must fail.'
    }
    Write-Output "All $script:asserted packaging policy cases passed; no Gradle/APK build or install executed."
} finally {
    # A single verified absolute fixture directory, one native shell end-to-end.
    $resolvedRun = [IO.Path]::GetFullPath($run)
    $resolvedBase = [IO.Path]::GetFullPath($base).TrimEnd('\') + '\'
    if (-not $resolvedRun.StartsWith($resolvedBase, [StringComparison]::OrdinalIgnoreCase)) { throw 'Fixture cleanup escaped its test directory.' }
    if (Test-Path -LiteralPath $resolvedRun) { Remove-Item -LiteralPath $resolvedRun -Recurse -Force }
}

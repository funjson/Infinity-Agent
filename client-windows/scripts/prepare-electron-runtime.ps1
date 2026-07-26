[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$scriptDirectory = Split-Path -Parent $MyInvocation.MyCommand.Path
$clientRoot = [System.IO.Path]::GetFullPath((Join-Path $scriptDirectory ".."))
$electronPackageRoot = [System.IO.Path]::GetFullPath(
    (Join-Path $clientRoot "node_modules\electron")
)
$electronPackageFile = Join-Path $electronPackageRoot "package.json"
$electronChecksumsFile = Join-Path $electronPackageRoot "checksums.json"
$electronPathFile = Join-Path $electronPackageRoot "path.txt"
$electronDistPath = Join-Path $electronPackageRoot "dist"
$runtimeCacheRoot = Join-Path $clientRoot "node_modules\.cache\infinity-agent-electron"

<#
 .SYNOPSIS
 确保即将覆盖的目录属于 Electron 依赖目录。

 .DESCRIPTION
 Electron 更新需要替换 node_modules/electron/dist。删除前必须再次确认规范化路径仍在
 Electron 包目录内，避免错误变量或路径拼接扩大删除范围。
#>
function Assert-ElectronChildPath {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Path
    )

    $resolvedPath = [System.IO.Path]::GetFullPath($Path)
    $expectedPrefix = $electronPackageRoot.TrimEnd(
        [System.IO.Path]::DirectorySeparatorChar
    ) + [System.IO.Path]::DirectorySeparatorChar
    if (-not $resolvedPath.StartsWith(
            $expectedPrefix,
            [System.StringComparison]::OrdinalIgnoreCase
        )) {
        throw "拒绝操作 Electron 依赖目录以外的路径：$resolvedPath"
    }
}

<#
 .SYNOPSIS
 判断已下载文件是否与 Electron 包内置的官方校验值一致。
#>
function Test-ArchiveChecksum {
    param(
        [Parameter(Mandatory = $true)]
        [string]$ArchivePath,
        [Parameter(Mandatory = $true)]
        [string]$ExpectedChecksum
    )

    if (-not (Test-Path -LiteralPath $ArchivePath)) {
        return $false
    }
    $actualChecksum = (Get-FileHash -LiteralPath $ArchivePath -Algorithm SHA256).Hash
    return $actualChecksum.Equals(
        $ExpectedChecksum,
        [System.StringComparison]::OrdinalIgnoreCase
    )
}

<#
 .SYNOPSIS
 从 Electron 官方 GitHub Release 下载运行时压缩包。

 .DESCRIPTION
 使用 Windows 自带 curl 的断点续传、低速连接检测和有界重试。下载内容仍须经过 Electron
 npm 包携带的 SHA-256 校验，网络成功不代表运行时可以被信任。
#>
function Invoke-OfficialElectronDownload {
    param(
        [Parameter(Mandatory = $true)]
        [string]$DownloadUrl,
        [Parameter(Mandatory = $true)]
        [string]$ArchivePath
    )

    $curlArguments = @(
        "--fail",
        "--location",
        "--silent",
        "--show-error",
        "--continue-at", "-",
        "--connect-timeout", "30",
        "--speed-limit", "1024",
        "--speed-time", "60",
        "--max-time", "900",
        "--retry", "5",
        "--retry-all-errors",
        "--retry-delay", "2",
        "--retry-max-time", "1200",
        "--output", $ArchivePath,
        $DownloadUrl
    )

    # Start-Process 让 curl 的 stderr 保持原生诊断输出，避免 Windows PowerShell 5.1
    # 把正常的原生命令错误流包装成 NativeCommandError。
    $curlProcess = Start-Process `
        -FilePath "curl.exe" `
        -ArgumentList $curlArguments `
        -NoNewWindow `
        -Wait `
        -PassThru
    if ($curlProcess.ExitCode -ne 0) {
        throw "Electron 官方运行时下载失败，curl 退出码：$($curlProcess.ExitCode)"
    }
}

if (-not (Test-Path -LiteralPath $electronPackageFile) -or
    -not (Test-Path -LiteralPath $electronChecksumsFile)) {
    throw "缺少 Electron npm 包，请先执行 npm ci"
}
if (-not (Get-Command "curl.exe" -ErrorAction SilentlyContinue)) {
    throw "当前 Windows 缺少 curl.exe，无法下载 Electron 官方运行时"
}

$electronPackage = Get-Content -LiteralPath $electronPackageFile -Raw |
    ConvertFrom-Json
$electronVersion = "$($electronPackage.version)"
$electronArch = (& node "-p" "process.arch").Trim()
if ($LASTEXITCODE -ne 0) {
    throw "无法识别 Node.js 进程架构"
}
if ($electronArch -notin @("x64", "arm64", "ia32")) {
    throw "Electron 不支持当前 Node.js 架构：$electronArch"
}

$archiveName = "electron-v$electronVersion-win32-$electronArch.zip"
$checksumMap = Get-Content -LiteralPath $electronChecksumsFile -Raw |
    ConvertFrom-Json
$checksumProperty = $checksumMap.PSObject.Properties[$archiveName]
if ($null -eq $checksumProperty) {
    throw "Electron npm 包中缺少 $archiveName 的官方 SHA-256"
}
$expectedChecksum = "$($checksumProperty.Value)"
$downloadUrl = "https://github.com/electron/electron/releases/download/" +
    "v$electronVersion/$archiveName"
$archivePath = Join-Path $runtimeCacheRoot $archiveName

New-Item -ItemType Directory -Path $runtimeCacheRoot -Force | Out-Null
if (-not (Test-ArchiveChecksum $archivePath $expectedChecksum)) {
    Write-Host "正在从 Electron 官方 Release 下载 $archiveName（支持断点续传）..."
    Invoke-OfficialElectronDownload $downloadUrl $archivePath
}

if (-not (Test-ArchiveChecksum $archivePath $expectedChecksum)) {
    # 续传文件校验失败时只清理精确的缓存文件，再执行一次完整下载。这样既能恢复网络中断，
    # 又不会把已经损坏的前缀永久保留在后续启动中。
    Remove-Item -LiteralPath $archivePath -Force
    Write-Host "Electron 缓存校验失败，正在重新下载完整文件..."
    Invoke-OfficialElectronDownload $downloadUrl $archivePath
}
if (-not (Test-ArchiveChecksum $archivePath $expectedChecksum)) {
    throw "Electron 官方运行时 SHA-256 校验失败"
}

$stagingPath = Join-Path $electronPackageRoot "dist.infinity-agent-staging-$PID"
Assert-ElectronChildPath $stagingPath
Assert-ElectronChildPath $electronDistPath
if (Test-Path -LiteralPath $stagingPath) {
    Remove-Item -LiteralPath $stagingPath -Recurse -Force
}

try {
    Expand-Archive -LiteralPath $archivePath -DestinationPath $stagingPath -Force
    $stagedExecutable = Join-Path $stagingPath "electron.exe"
    if (-not (Test-Path -LiteralPath $stagedExecutable)) {
        throw "Electron 压缩包中缺少 electron.exe"
    }

    # 先在独立暂存目录完成解压和校验，再替换 dist，避免下载或解压中断留下半套运行时。
    if (Test-Path -LiteralPath $electronDistPath) {
        Remove-Item -LiteralPath $electronDistPath -Recurse -Force
    }
    Move-Item -LiteralPath $stagingPath -Destination $electronDistPath

    $typeDefinition = Join-Path $electronDistPath "electron.d.ts"
    if (Test-Path -LiteralPath $typeDefinition) {
        Move-Item `
            -LiteralPath $typeDefinition `
            -Destination (Join-Path $electronPackageRoot "electron.d.ts") `
            -Force
    }
    [System.IO.File]::WriteAllText(
        $electronPathFile,
        "electron.exe",
        (New-Object System.Text.UTF8Encoding($false))
    )
} finally {
    if (Test-Path -LiteralPath $stagingPath) {
        Remove-Item -LiteralPath $stagingPath -Recurse -Force
    }
}

Write-Host "Electron $electronVersion ($electronArch) 运行时已通过官方 SHA-256 校验。"

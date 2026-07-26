[CmdletBinding()]
param(
    [switch]$KeepMySqlRunning,
    [switch]$SkipDependencyInstall
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

# 启动脚本可能运行在原生 CMD、IDE 终端或重定向控制台中。
# 这里必须继承宿主进程的代码页；强制 UTF-8 会导致采用系统 GBK 解码的 Windows IDE 显示乱码。

$scriptDirectory = Split-Path -Parent $MyInvocation.MyCommand.Path
$projectRoot = [System.IO.Path]::GetFullPath((Join-Path $scriptDirectory ".."))
$clientRoot = Join-Path $projectRoot "client-windows"
$backendJar = Join-Path $projectRoot "control-plane\target\control-plane-0.10.0-SNAPSHOT.jar"
$mysqlContainer = "infinity-agent-mysql"
$mysqlStartedByScript = $false
$buildProcessorLimit = [Math]::Max(
    1,
    [Math]::Min(4, [Environment]::ProcessorCount)
)

# 构建只服务于本地启动，不应争抢用户机器全部 CPU 或创建过大的构建堆。
$existingMavenOptions = [Environment]::GetEnvironmentVariable("MAVEN_OPTS")
$existingNodeOptions = [Environment]::GetEnvironmentVariable("NODE_OPTIONS")
$existingMySqlHost = [Environment]::GetEnvironmentVariable("MYSQL_HOST")
$existingMySqlPort = [Environment]::GetEnvironmentVariable("MYSQL_PORT")

<#
 .SYNOPSIS
 检查一键启动所依赖的本机命令。
#>
function Assert-CommandAvailable {
    param(
        [Parameter(Mandatory = $true)]
        [string]$CommandName,
        [Parameter(Mandatory = $true)]
        [string]$InstallHint
    )

    if (-not (Get-Command $CommandName -ErrorAction SilentlyContinue)) {
        throw "找不到命令 $CommandName。$InstallHint"
    }
}

<#
 .SYNOPSIS
 执行本机命令，并把非零退出码转换成明确失败。
#>
function Invoke-CheckedCommand {
    param(
        [Parameter(Mandatory = $true)]
        [string]$CommandName,
        [Parameter(Mandatory = $true)]
        [string[]]$Arguments,
        [Parameter(Mandatory = $true)]
        [string]$FailureMessage
    )

    & $CommandName @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$FailureMessage，退出码：$LASTEXITCODE"
    }
}

<#
 .SYNOPSIS
 验证 Java 运行时能够执行项目的 Java 21 字节码。
#>
function Assert-JavaVersion {
    # java -XshowSettings 按 Java 约定把正常属性写入 stderr。Windows PowerShell 5.1
    # 会在 ErrorActionPreference=Stop 时把该输出包装成 NativeCommandError，因此这里
    # 直接使用 Process API 分离物理输出流，不能把正常诊断误判为启动失败。
    $startInfo = New-Object System.Diagnostics.ProcessStartInfo
    $startInfo.FileName = "java"
    $startInfo.Arguments = "-XshowSettings:properties -version"
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true

    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $startInfo
    try {
        if (-not $process.Start()) {
            throw "Java 进程未能启动"
        }
        # 两个流并行排空，避免任一重定向管道写满后互相等待。
        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        $diagnostic = "$($stdoutTask.Result)`n$($stderrTask.Result)"
        if ($process.ExitCode -ne 0) {
            throw "Java 无法启动，退出码：$($process.ExitCode)"
        }
    } finally {
        $process.Dispose()
    }
    if ([string]::IsNullOrWhiteSpace($diagnostic)) {
        throw "Java 无法启动"
    }
    $matched = [regex]::Match(
        $diagnostic,
        "java\.specification\.version\s*=\s*(\d+)"
    )
    if (-not $matched.Success -or [int]$matched.Groups[1].Value -lt 21) {
        throw "Infinity Agent 需要 Java 21 或更高版本"
    }
}

<#
 .SYNOPSIS
 验证 Node.js 满足当前 Electron/Vite 构建基线。
#>
function Assert-NodeVersion {
    $rawVersion = (& node "--version").Trim().TrimStart("v")
    if ($LASTEXITCODE -ne 0) {
        throw "Node.js 无法启动"
    }
    $version = [System.Version]::Parse($rawVersion)
    $supported = $version.Major -ge 22 -and (
            $version.Major -gt 22 -or $version.Minor -ge 12
        )
    if (-not $supported) {
        throw "Infinity Agent Windows 客户端需要 Node.js 22.12 或更高版本"
    }
}

<#
 .SYNOPSIS
 验证至少一个真实模型供应商具备完整的启动配置。

 .DESCRIPTION
 Control Plane 不会注册 Fake 模型作为生产兜底。启动脚本在耗时构建前执行同一边界校验，
 只报告缺失的变量名，绝不读取或打印凭证正文和可信基础指令正文。
#>
function Assert-ModelProviderConfiguration {
    $providers = @(
        @{
            Name = "OpenAI"
            Enabled = "INFINITY_MODEL_OPENAI_ENABLED"
            Required = @(
                "OPENAI_API_KEY",
                "OPENAI_MODEL",
                "OPENAI_BASE_INSTRUCTIONS"
            )
        },
        @{
            Name = "DeepSeek"
            Enabled = "INFINITY_MODEL_DEEPSEEK_ENABLED"
            Required = @(
                "DEEPSEEK_API_KEY",
                "DEEPSEEK_MODEL",
                "DEEPSEEK_BASE_INSTRUCTIONS"
            )
        },
        @{
            Name = "GLM"
            Enabled = "INFINITY_MODEL_GLM_ENABLED"
            Required = @(
                "GLM_API_KEY",
                "GLM_MODEL",
                "GLM_BASE_INSTRUCTIONS"
            )
        },
        @{
            Name = "Kimi"
            Enabled = "INFINITY_MODEL_KIMI_ENABLED"
            Required = @(
                "KIMI_API_KEY",
                "KIMI_MODEL",
                "KIMI_BASE_INSTRUCTIONS"
            )
        },
        @{
            Name = "vLLM"
            Enabled = "INFINITY_MODEL_VLLM_ENABLED"
            Required = @(
                "VLLM_MODEL",
                "VLLM_BASE_INSTRUCTIONS"
            )
        }
    )

    $enabledProviders = @()
    foreach ($provider in $providers) {
        $enabledValue = [Environment]::GetEnvironmentVariable($provider.Enabled)
        if ("$enabledValue".Equals(
                "true",
                [System.StringComparison]::OrdinalIgnoreCase
            )) {
            $enabledProviders += $provider
        }
    }
    if ($enabledProviders.Count -eq 0) {
        throw "未启用真实模型供应商。请设置 INFINITY_MODEL_DEEPSEEK_ENABLED=true " +
            "或其他 INFINITY_MODEL_*_ENABLED=true，并配置对应模型变量"
    }

    $missingVariables = @()
    foreach ($provider in $enabledProviders) {
        foreach ($variableName in $provider.Required) {
            $value = [Environment]::GetEnvironmentVariable($variableName)
            if ([string]::IsNullOrWhiteSpace($value)) {
                $missingVariables += $variableName
            }
        }
    }
    if ($missingVariables.Count -gt 0) {
        throw "已启用模型供应商缺少环境变量：" +
            (($missingVariables | Sort-Object -Unique) -join ", ")
    }
}

<#
 .SYNOPSIS
 判断项目 MySQL 容器是否已经由其他终端启动。
#>
function Test-MySqlContainerRunning {
    $running = & docker "inspect" "--format" "{{.State.Running}}" $mysqlContainer 2>$null
    return $LASTEXITCODE -eq 0 -and "$running".Trim() -eq "true"
}

<#
 .SYNOPSIS
 等待 MySQL 健康检查完成，避免 Java 启动阶段反复连接失败。
#>
function Wait-MySqlHealthy {
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(90)
    while ([DateTimeOffset]::UtcNow -lt $deadline) {
        $status = & docker "inspect" "--format" `
            "{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}" `
            $mysqlContainer 2>$null
        if ($LASTEXITCODE -eq 0) {
            $normalized = "$status".Trim()
            if ($normalized -eq "healthy" -or $normalized -eq "running") {
                return
            }
            if ($normalized -eq "exited" -or $normalized -eq "dead") {
                throw "MySQL 容器已经异常退出"
            }
        }
        Start-Sleep -Seconds 1
    }
    throw "等待 MySQL 健康状态超时"
}

<#
 .SYNOPSIS
 读取项目 MySQL 容器当前真实发布的宿主端口。

 .DESCRIPTION
 Docker 已存在的同名容器可能由较早版本 Compose 创建，其宿主端口不一定等于当前 YAML。
 客户端不能仅凭容器名称假定 3307，也不能为了修正端口擅自重建用户正在使用的容器。
#>
function Set-MySqlConnectionFromContainer {
    $bindings = & docker "port" $mysqlContainer "3306/tcp" 2>$null
    if ($LASTEXITCODE -ne 0 -or $null -eq $bindings) {
        throw "无法读取 MySQL 容器的 3306/tcp 宿主端口"
    }
    $publishedPort = $null
    foreach ($binding in @($bindings)) {
        $match = [regex]::Match("$binding".Trim(), ":(\d+)$")
        if ($match.Success) {
            $publishedPort = $match.Groups[1].Value
            break
        }
    }
    if ([string]::IsNullOrWhiteSpace($publishedPort)) {
        throw "MySQL 容器没有发布 3306/tcp 到宿主机"
    }

    # App Server 与 Docker Desktop 位于同一 Windows 宿主机，统一走 loopback，
    # 不把 Docker 内部地址或旧 Compose 端口写入持久配置。
    $env:MYSQL_HOST = "127.0.0.1"
    $env:MYSQL_PORT = $publishedPort
}

try {
    Assert-CommandAvailable "java" "请安装或配置 JDK 21。"
    Assert-CommandAvailable "node" "请安装 Node.js 22.12 或更高版本。"
    Assert-CommandAvailable "npm.cmd" "请确认 Node.js 的 npm 已加入 PATH。"
    Assert-CommandAvailable "docker" "请安装并启动 Docker Desktop。"
    Assert-JavaVersion
    Assert-NodeVersion
    Assert-ModelProviderConfiguration

    $env:MAVEN_OPTS = "$existingMavenOptions -Xmx1024m -XX:ActiveProcessorCount=$buildProcessorLimit".Trim()
    $env:NODE_OPTIONS = "$existingNodeOptions --max-old-space-size=512".Trim()
    Push-Location $projectRoot
    try {
        # 只检查 Docker Engine 是否可用，不在失败时自动修改 Docker Desktop 配置。
        Invoke-CheckedCommand "docker" @(
            "info",
            "--format",
            "{{.ServerVersion}}"
        ) "Docker Engine 不可用"

        if (-not (Test-MySqlContainerRunning)) {
            Write-Host "正在启动 Infinity Agent MySQL..."
            Invoke-CheckedCommand "docker" @("compose", "up", "-d", "mysql") `
                "MySQL 启动失败"
            $mysqlStartedByScript = $true
        }
        Wait-MySqlHealthy
        Set-MySqlConnectionFromContainer

        # App Server 子进程使用明确工作区和 Jar，避免其工作目录随 Electron 启动位置漂移。
        $env:INFINITY_WORKSPACE_ROOT = $projectRoot
        $env:INFINITY_WORKSPACE_CWD = "."
        $env:INFINITY_APP_SERVER_JAR = $backendJar

        Write-Host "正在构建 Java App Server..."
        Invoke-CheckedCommand ".\mvnw.cmd" `
            @("-pl", "control-plane", "-am", "package", "-DskipTests") `
            "Java App Server 构建失败"

        Push-Location $clientRoot
        try {
            $installedLock = Join-Path $clientRoot "node_modules\.package-lock.json"
            $sourceLock = Join-Path $clientRoot "package-lock.json"
            $electronPathFile = Join-Path $clientRoot "node_modules\electron\path.txt"
            $dependenciesNeedInstall = -not (Test-Path $installedLock)
            if (-not $dependenciesNeedInstall) {
                $dependenciesNeedInstall =
                    (Get-Item $sourceLock).LastWriteTimeUtc -gt
                    (Get-Item $installedLock).LastWriteTimeUtc
            }

            if ($dependenciesNeedInstall -and -not $SkipDependencyInstall) {
                Write-Host "正在安装锁定的客户端依赖..."
                Invoke-CheckedCommand "npm.cmd" @("ci") "客户端依赖安装失败"
            } elseif ($dependenciesNeedInstall) {
                throw "客户端依赖尚未安装或已过期，不能使用 SkipDependencyInstall"
            }

            $electronExecutableReady = $false
            if (Test-Path $electronPathFile) {
                $electronRelativePath = (Get-Content $electronPathFile -Raw).Trim()
                if (-not [string]::IsNullOrWhiteSpace($electronRelativePath)) {
                    $electronExecutableReady = Test-Path (
                        Join-Path $clientRoot "node_modules\electron\dist\$electronRelativePath"
                    )
                }
            }
            if (-not $electronExecutableReady -and -not $SkipDependencyInstall) {
                # Electron 43 不再通过 package.json postinstall 自动下载二进制。客户端模块使用
                # 官方 Release、断点续传和包内 SHA-256 准备运行时，避免弱网下无限等待或反复下载。
                Write-Host "正在准备 Electron 运行时..."
                Invoke-CheckedCommand "powershell.exe" @(
                    "-NoProfile",
                    "-ExecutionPolicy",
                    "Bypass",
                    "-File",
                    (Join-Path $clientRoot "scripts\prepare-electron-runtime.ps1")
                ) `
                    "Electron 运行时下载失败"
            } elseif (-not $electronExecutableReady) {
                throw "Electron 运行时尚未准备，不能使用 SkipDependencyInstall"
            }
            if (-not (Test-Path $electronPathFile)) {
                throw "Electron 运行时准备完成后仍缺少 path.txt"
            }
            $electronRelativePath = (Get-Content $electronPathFile -Raw).Trim()
            if ([string]::IsNullOrWhiteSpace($electronRelativePath) -or -not (Test-Path (
                Join-Path $clientRoot "node_modules\electron\dist\$electronRelativePath"
            ))) {
                throw "Electron 运行时准备完成后仍缺少可执行文件"
            }

            Write-Host "正在构建 Windows 客户端..."
            Invoke-CheckedCommand "npm.cmd" @("run", "build") "Windows 客户端构建失败"

            Write-Host "正在启动 Infinity Agent..."
            Invoke-CheckedCommand "npm.cmd" @("run", "dev:electron") "Windows 客户端异常退出"
        } finally {
            Pop-Location
        }
    } finally {
        Pop-Location
        if ($mysqlStartedByScript -and -not $KeepMySqlRunning) {
            Write-Host "正在停止本次启动的 MySQL 容器..."
            & docker "compose" "-f" (Join-Path $projectRoot "docker-compose.yml") `
                "stop" "mysql"
            if ($LASTEXITCODE -ne 0) {
                Write-Warning "MySQL 容器停止失败，请稍后执行 docker compose stop mysql"
            }
        }
        $env:MAVEN_OPTS = $existingMavenOptions
        $env:NODE_OPTIONS = $existingNodeOptions
        $env:MYSQL_HOST = $existingMySqlHost
        $env:MYSQL_PORT = $existingMySqlPort
    }
} catch {
    # 用户启动入口只展示可执行的失败原因，不把 PowerShell 调用栈和内部位置噪声当作产品提示。
    Write-Host ""
    Write-Host "Infinity Agent 启动失败：$($_.Exception.Message)" -ForegroundColor Red
    exit 1
}

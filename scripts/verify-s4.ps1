[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [Console]::OutputEncoding
$env:PYTHONUTF8 = '1'

function Invoke-CheckedCommand {
    param(
        [Parameter(Mandatory = $true)]
        [string] $Command,
        [Parameter(ValueFromRemainingArguments = $true)]
        [string[]] $Arguments
    )

    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "命令执行失败：$Command，退出码：$LASTEXITCODE"
    }
}

# Windows 优先使用 Python Launcher，兼容未将 python.exe 加入 PATH 的标准安装。
if (Get-Command py -ErrorAction SilentlyContinue) {
    Invoke-CheckedCommand py -3 "$projectRoot\scripts\check-source-policy.py"
    Invoke-CheckedCommand py -3 "$projectRoot\scripts\mysql-context-contract.py"
} elseif (Get-Command python -ErrorAction SilentlyContinue) {
    Invoke-CheckedCommand python "$projectRoot\scripts\check-source-policy.py"
    Invoke-CheckedCommand python "$projectRoot\scripts\mysql-context-contract.py"
} else {
    throw '需要 Python 3 执行源码策略门禁。'
}

Invoke-CheckedCommand java "$projectRoot\scripts\JavaCommentAudit.java" $projectRoot

# 仅仓库工作区检查空白错误和冲突标记，普通源码压缩包无需携带 Git 元数据。
if ((Test-Path "$projectRoot\.git") -and (Get-Command git -ErrorAction SilentlyContinue)) {
    # PowerShell 会把 `-C` 解析成 `-Command` 的缩写；显式传递参数数组，避免把
    # projectRoot 误当成待执行程序。
    Invoke-CheckedCommand -Command git -Arguments @('-C', $projectRoot, 'diff', '--check')
}

Invoke-CheckedCommand "$projectRoot\mvnw.cmd" -B -ntp clean verify

Write-Host 'S4.1 REAL BUILD GATE PASSED'

@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
title CodexAgent - Shizuku 一键启动

echo ============================================
echo  CodexAgent - Shizuku 自动启动/授权
echo ============================================

REM ---- locate adb ----
set "ADB=adb"
where adb >nul 2>nul
if errorlevel 1 (
  set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\platform-tools\adb.exe"
  if not exist "%ADB%" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
  if not exist "%ADB%" set "ADB=%USERPROFILE%\AppData\Local\Android\Sdk\platform-tools\adb.exe"
  if not exist "%ADB%" (
    echo [错误] 未找到 adb，请安装 Android SDK platform-tools 或把 adb 加入 PATH
    pause & exit /b 1
  )
)

echo [1/6] 等待设备连接...
"%ADB%" wait-for-device
"%ADB%" get-state >nul 2>nul
if errorlevel 1 ( echo [错误] 没有检测到设备 & pause & exit /b 1 )

echo [2/6] 从应用提取内置的 Shizuku 资产...
"%ADB%" exec-out run-as com.example.codexagent cat files/shizuku/shizuku_starter > "%TEMP%\sz_starter" 2>nul
if errorlevel 1 (
  echo [错误] 提取失败。请先安装并启动一次 CodexAgent 应用后重试。
  pause & exit /b 1
)
"%ADB%" exec-out run-as com.example.codexagent cat files/shizuku/shizuku_manager.apk > "%TEMP%\sz_manager.apk" 2>nul
"%ADB%" exec-out run-as com.example.codexagent cat files/shizuku/start.sh > "%TEMP%\sz_start.sh" 2>nul

echo [3/6] 部署 Shizuku 引导程序到设备...
"%ADB%" push "%TEMP%\sz_starter" /data/local/tmp/shizuku_starter >nul
"%ADB%" shell chmod 700 /data/local/tmp/shizuku_starter
"%ADB%" shell chown 2000 /data/local/tmp/shizuku_starter
"%ADB%" push "%TEMP%\sz_start.sh" /data/local/tmp/start.sh >nul

echo [4/6] 检查 Shizuku 安装状态...
"%ADB%" shell pm list packages | findstr /c:"moe.shizuku.privileged.api" >nul 2>nul
if errorlevel 1 (
  echo     未安装，正在从应用内置包安装 Shizuku...
  "%ADB%" install -r "%TEMP%\sz_manager.apk"
  if errorlevel 1 ( echo [错误] Shizuku 安装失败 & pause & exit /b 1 )
) else (
  echo     已安装，跳过
)

echo [5/6] 启动 Shizuku server...
"%ADB%" shell "sh /data/local/tmp/start.sh"

echo [6/6] 启动 CodexAgent 并自动授权...
"%ADB%" shell am start -n com.example.codexagent/.ui.MainActivity >nul

REM ---- 自动点击授权框的"始终允许"按钮 ----
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0auto_grant.ps1" -Adb "%ADB%"

:done
echo.
echo 完成！Shizuku 已启动，应用已打开。
echo 若授权框未自动点击，请在手机上手动点击"允许"。
pause

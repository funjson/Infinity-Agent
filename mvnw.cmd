@echo off
setlocal enabledelayedexpansion
set MAVEN_VERSION=3.9.16
set MAVEN_SHA512=ed41650d42485cfc243fad22158caf9cbb5dc408ce7a09ddb94dd42a019de929ca43065bfa450612cf12bf78b5cafa3884b96c090de326ff590448c933454af3
if "%MAVEN_USER_HOME%"=="" set MAVEN_USER_HOME=%USERPROFILE%\.m2
set BASE_DIR=%MAVEN_USER_HOME%\wrapper\dists\apache-maven-%MAVEN_VERSION%
set MAVEN_HOME=%BASE_DIR%\apache-maven-%MAVEN_VERSION%
set ARCHIVE=%BASE_DIR%\apache-maven-%MAVEN_VERSION%-bin.zip
set URL=https://dlcdn.apache.org/maven/maven-3/%MAVEN_VERSION%/binaries/apache-maven-%MAVEN_VERSION%-bin.zip

if not exist "%MAVEN_HOME%\bin\mvn.cmd" (
  if not exist "%BASE_DIR%" mkdir "%BASE_DIR%"
  if not exist "%ARCHIVE%" powershell -NoProfile -ExecutionPolicy Bypass -Command "Invoke-WebRequest -UseBasicParsing '%URL%' -OutFile '%ARCHIVE%'"
  for /f %%H in ('powershell -NoProfile -Command "(Get-FileHash -Algorithm SHA512 '%ARCHIVE%').Hash.ToLower()"') do set ACTUAL_SHA512=%%H
  if /I not "!ACTUAL_SHA512!"=="%MAVEN_SHA512%" (
    echo Maven archive checksum mismatch.
    del /q "%ARCHIVE%"
    exit /b 1
  )
  powershell -NoProfile -ExecutionPolicy Bypass -Command "Expand-Archive -Path '%ARCHIVE%' -DestinationPath '%BASE_DIR%' -Force"
)

call "%MAVEN_HOME%\bin\mvn.cmd" %*

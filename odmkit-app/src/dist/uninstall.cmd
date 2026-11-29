@echo off
rem Removes the odmkit program and its PATH entry. Run "odmkit uninstall" first to disconnect assistants.
setlocal
set "PROG=%LOCALAPPDATA%\Programs\odmkit"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$p = [Environment]::GetEnvironmentVariable('Path', 'User'); if ($p) { [Environment]::SetEnvironmentVariable('Path', ((($p -split ';') | Where-Object { $_ -and $_ -ne $env:PROG }) -join ';'), 'User') }"
echo Removing %PROG%.
cd /d "%TEMP%"
(goto) 2>nul & rmdir /s /q "%PROG%"

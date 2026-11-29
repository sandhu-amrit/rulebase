@echo off
rem Installs odmkit for this user (no admin rights): %LOCALAPPDATA%\Programs\odmkit, added to the user PATH.
setlocal
set "HERE=%~dp0"
set /p VER=<"%HERE%VERSION"
set "PROG=%LOCALAPPDATA%\Programs\odmkit"
if not exist "%PROG%\versions\%VER%" mkdir "%PROG%\versions\%VER%"
for %%F in (odmkit.jar VERSION odmkit.cmd odmkit uninstall.cmd uninstall.sh) do copy /y "%HERE%%%F" "%PROG%\versions\%VER%\" >nul
copy /y "%HERE%odmkit.cmd" "%PROG%\" >nul
copy /y "%HERE%uninstall.cmd" "%PROG%\" >nul
>"%PROG%\current" echo %VER%
powershell -NoProfile -ExecutionPolicy Bypass -Command "Get-ChildItem -Recurse -LiteralPath $env:PROG | Unblock-File; $p = [Environment]::GetEnvironmentVariable('Path', 'User'); if (-not $p) { $p = '' }; if (-not (($p -split ';') -contains $env:PROG)) { [Environment]::SetEnvironmentVariable('Path', (($p.TrimEnd(';') + ';' + $env:PROG).TrimStart(';')), 'User') }"
echo odmkit %VER% installed in %PROG%.
echo Open a new terminal and run: odmkit setup

@echo off
rem odmkit launcher: runs the version named in "current" with ODMKIT_JAVA, JAVA_HOME's java, or java on the PATH.
setlocal
set "HERE=%~dp0"
set /p VER=<"%HERE%current"
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java.exe"
if defined ODMKIT_JAVA set "JAVA=%ODMKIT_JAVA%"
"%JAVA%" -Dfile.encoding=UTF-8 -jar "%HERE%versions\%VER%\odmkit.jar" %*

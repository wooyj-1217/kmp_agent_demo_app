@echo off
setlocal
set GRADLE_USER_HOME=%~dp0tools\.runtime\gradle-home
set KONAN_DATA_DIR=%~dp0tools\.runtime\konan
if defined JAVA_HOME (set JAVA_EXE=%JAVA_HOME%\bin\java.exe) else (set JAVA_EXE=java.exe)
"%JAVA_EXE%" -classpath "%~dp0gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*

@echo off
rem Baut die Mod. Benoetigt JDK 21 (z.B. https://adoptium.net).
call gradlew.bat build
if errorlevel 1 (echo FEHLER beim Bauen & pause & exit /b 1)
if not exist fertig mkdir fertig
copy /Y build\libs\ahfill-1.0.0.jar fertig\ahfill-1.0.0.jar
echo.
echo Fertig: fertig\ahfill-1.0.0.jar
pause

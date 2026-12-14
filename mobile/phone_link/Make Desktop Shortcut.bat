@echo off
rem Puts a "Start Phone Link" icon on your Desktop, pointing at the file next to this one.
rem Keep this folder where it is afterwards; if you move it, run this again.
set "HERE=%~dp0"
powershell -NoProfile -Command "$s = (New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path ([Environment]::GetFolderPath('Desktop')) 'Start Phone Link.lnk')); $s.TargetPath = Join-Path $env:HERE 'Start Phone Link.bat'; $s.WorkingDirectory = $env:HERE; $ico = Join-Path $env:HERE '..\..\assets\icons\wisperno.ico'; if (Test-Path $ico) { $s.IconLocation = (Resolve-Path $ico).Path }; $s.Save()"
if errorlevel 1 (echo Couldn't make the shortcut.) else (echo Done. Look for "Start Phone Link" on your Desktop.)
pause

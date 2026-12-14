@echo off
setlocal
title Wisperno Phone Link
set "HERE=%~dp0"
set "REPO=%~dp0..\.."
set "PY="

rem 1) Reuse Wisperno Pro's own Python setup if it exists (no big downloads).
if exist "%REPO%\.venv\Scripts\python.exe" set "PY=%REPO%\.venv\Scripts\python.exe"
rem 2) Otherwise Phone Link's own small setup from an earlier run.
if not defined PY if exist "%HERE%.venv\Scripts\python.exe" set "PY=%HERE%.venv\Scripts\python.exe"
rem 3) Otherwise make one now (first run only).
if not defined PY call :make_venv || goto :fail

rem Phone Link's two extra packages go in its own folder, so Wisperno Pro's setup is never changed.
"%PY%" -c "import sys; sys.path.insert(0, r'%HERE%.deps'); import cryptography, qrcode" 2>nul
if errorlevel 1 (
  echo Installing Phone Link's extra pieces, one time only...
  "%PY%" -m pip install --quiet --disable-pip-version-check --target "%HERE%.deps" -r "%HERE%requirements.txt" || goto :fail
)

"%PY%" "%HERE%phone_link.py" %*
echo.
pause
exit /b 0

:make_venv
echo First run: setting up Phone Link. This downloads about 1 GB, one time only...
where py >nul 2>nul
if not errorlevel 1 (
  py -3.12 -m venv "%HERE%.venv" 2>nul || py -3 -m venv "%HERE%.venv" || exit /b 1
) else (
  python -m venv "%HERE%.venv" || exit /b 1
)
"%HERE%.venv\Scripts\python.exe" -m pip install --quiet --disable-pip-version-check -r "%HERE%requirements-standalone.txt" || exit /b 1
set "PY=%HERE%.venv\Scripts\python.exe"
exit /b 0

:fail
echo.
echo Phone Link couldn't finish setting up. Check that Python 3.12 is installed and the internet is on,
echo then double-click this file again.
pause
exit /b 1

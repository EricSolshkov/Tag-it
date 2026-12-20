@echo off
setlocal
cd /d "%~dp0"
if exist "Tag-it.local.bat" call "Tag-it.local.bat"
echo Local
curl.exe -fsS --max-time 5 --noproxy "*" -w "   HTTP %%{http_code}\n" http://127.0.0.1:8191/api/health
if not defined TAG_IT_PUBLIC_URL goto end
if "%TAG_IT_PUBLIC_URL:~-1%"=="/" set "TAG_IT_PUBLIC_URL=%TAG_IT_PUBLIC_URL:~0,-1%"
echo Public IPv4
curl.exe -4 -fsS --max-time 12 -w "   HTTP %%{http_code}\n" "%TAG_IT_PUBLIC_URL%/api/health"
echo Public IPv6
curl.exe -6 -fsS --max-time 12 -w "   HTTP %%{http_code}\n" "%TAG_IT_PUBLIC_URL%/api/health"
:end
pause

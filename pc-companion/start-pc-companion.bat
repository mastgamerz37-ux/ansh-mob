@echo off
title ANSH Windows PC Companion
cd /d "%~dp0"
where node >nul 2>&1
if errorlevel 1 (
  echo Node.js is required to run ANSH PC Companion.
  echo Install Node.js LTS from https://nodejs.org/ and run this file again.
  pause
  exit /b 1
)
echo Starting ANSH PC Companion on port 8787...
node server.mjs
pause

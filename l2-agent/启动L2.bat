@echo off
chcp 936 >nul
cd /d "%~dp0"
set "L2_DB_URL=postgresql://ledger_ai:CHANGE_ME_ai_password@127.0.0.1:5433/ledger"
set "PYTHON_EXE=python"
if exist "D:\Anaconda\envs\llm_conda\python.exe" set "PYTHON_EXE=D:\Anaconda\envs\llm_conda\python.exe"

if not exist "data\accounting.db" (
  echo �״����У����� demo ����...
  %PYTHON_EXE% scripts\make_demo_data.py
  %PYTHON_EXE% scripts\import_project.py --project data\demo_project.json
)

echo.
echo ��� L2 Agent: http://127.0.0.1:8787/
echo �رմ��ڼ�ֹͣ��
echo.
%PYTHON_EXE% app\server.py
pause


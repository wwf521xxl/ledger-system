# L2 deployment note

`server-deploy/l2-agent` is **not committed as a second copy** anymore.

Build it from the single source `D:\电商订单的助手统计\l2-agent`:

```powershell
powershell -ExecutionPolicy Bypass -File .\server-deploy\build-l2.ps1
```

The script copies the current L2 source, excludes `data/` and `__pycache__/`,
and leaves `.env` to the deploy operator (use `.env.example`).
Run it before `server-deploy\安装服务.bat` or before zipping the deploy bundle.

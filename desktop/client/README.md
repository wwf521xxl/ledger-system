# 统计店铺账务助手 · 客户端

## 开发运行

```powershell
cd D:\电商订单的助手统计\desktop\client
$env:ELECTRON_RUN_AS_NODE=$null
node_modules\.bin\electron.cmd .
```

## 打包安装包

```powershell
$env:ELECTRON_RUN_AS_NODE=$null
node_modules\.bin\electron-builder.cmd --win nsis
```

输出：

```
dist\统计店铺账务助手-0.1.0-Setup.exe
```

## 首次使用

- 员工/管理员：`http://192.168.116.26:8080`
- 老板：`http://192.168.0.113:8080`

只填 IP 和端口，不要带 `/login`。

## 说明

客户端只负责连接主机，不安装 PostgreSQL、Java、Python。
主机继续运行 PostgreSQL 5433、Java 8080、L2 8787。

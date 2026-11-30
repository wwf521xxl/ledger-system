# 测试

同一组 fixtures 同时给 Python 和 JS 用：

```powershell
cd "D:\电商订单的助手统计"
py -3 -m unittest -v tests\test_ledger_core.py
node tests\test_js_parser.mjs
```

覆盖：

- GBK CSV
- UTF-8 CSV
- XLSX
- 1月 / 10月 / 1-10月 文件名
- 重复订单
- 缺表头
- 空金额

Python 解析在 `ledger_core/`；JS 解析从 `多店账务统计-AI版.html` 中抽取运行。

#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""pl-1.6.163：Ui.java 是**分块拼接**的 Java 字符串常量（每块 ≈22KB）。
页面每加几行，块边界就往后挪一次 —— 长特征串很容易正好被切在边界上
（实测 "…nightFill(NIGHT, true);\\nfuncti" + "on nightLock() { NIGHT.lock …"），
这时 grep 找不到**不等于代码没了**。

本脚本把 `",\\s*"` 这种块拼接点合并回整页文本，再判断特征串在不在。
用法：python _uichk.py <Ui.java> <特征串>   → 在 = 退出码 0，不在 = 1

★ 特征串从 **stdin** 读（不是 argv/环境变量）：Git Bash（MSYS2）会把「看起来像 POSIX
  路径」的参数和**环境变量值**都改写成 `C:/Program Files/Git/...`
  （`/api/ablplay` 就吃过这个亏，自检永远 FAIL 而代码明明在）。stdin 不做这层转换。
"""
import io
import re
import sys

needle = sys.stdin.buffer.read().decode('utf-8', 'replace')
if needle == '':
    sys.exit(2)

src = io.open(sys.argv[1], encoding='utf-8', errors='replace').read()
src = re.sub(r'",\s*"', '', src)
sys.exit(0 if needle in src else 1)

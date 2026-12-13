#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""由 build_pv81.sh 生成 player release 构建脚本 build_rel_V208.sh。

与 _gen_rel_v207.py 同构，只改五处：
  1. 头部说明：基线换成 pl-1.6.171（2026-12-13 测试线末端）；
  2. 中间产物编号 V: pv81 -> pv208；
  3. 产物名 xiaozhi_EchoService_pv81.apk -> XiaoZhi_EchoService_V2.0.8.apk；
  4. javac 之前把 Boot.VER 注入成 pl-2.0.8，构建完立刻还原源码树；
  5. ★ 新：静态自检里硬编码 'VER = "pl-1.6.171"' 同步改成 'VER = "pl-2.0.8"'
     （注入在自检之前，不换会挂）。

★ 2026-12-13：V2.0.8（基线 pl-1.6.171），相对 V2.0.7（pl-1.6.167）新增：
  本地节目书单分页、音乐源可编辑行列表、空词不洗牌、曲库结果不显序号、
  长按歌词手动匹配弹层（列全部候选 / 搜索 / 指定 / 恢复自动）。
"""
import io

s = io.open('build_pv81.sh', encoding='utf-8').read()

HEAD = """#!/bin/bash
# =============================================================================
#  jp2-player RELEASE V2.0.8 —— 与测试版(pl-1.6.x)分开的第二条版本序列。
#
#  基线 = 测试版 pl-1.6.171，相对 V2.0.7（pl-1.6.167）的变化（2026-12-13 全天）：
#    · 本地节目书单分页（pl-1.6.168）：/api/abl/books 透传 page/size，页面 ABLB_PAGE
#      + ablGoto() + 分页条，几百本有声书不再整表 JSON；Ui.java 由 player.html 经 gen_java.py 生成
#    · 音乐源可编辑行列表（pl-1.6.169）：每行 input + 行尾「N 曲 / M 台」+ ×，
#      限高 230px 内部滚动；删掉重复的 textarea / srcList；空词且 QLIM=0 不洗牌、按顺序列全部
#    · 曲库结果不显序号（pl-1.6.170）：.n 留空只对齐，点击仍按 it.index 走 play_index
#    · 长按歌词手动匹配（pl-1.6.171）：长按歌词框/「歌词」按钮 0.55s 弹层，
#      列落雪全部候选（行数 + 开头两行预览）、可搜歌词、点一份永久绑定、可恢复自动；
#      WebSrv /api/lrc 透传 cand/q/pick/clear
#  仅在用户明确要求出 release 时才执行本脚本。
#
#  ★ 版本号策略：
#      release 序列 pl-2.0.x   <- 只有本脚本产出，产物名 XiaoZhi_EchoService_V2.0.8.apk
#      测试序列   pl-1.6.x     <- 日常迭代（build_pv81.sh 等），只在开发目录流转
#    本脚本在 javac 之前把 Boot.VER 临时改成 pl-2.0.8，
#    d8 构建完立刻还原 —— 源码树永远回到测试序列，两条线不会串。
# =============================================================================
"""
if s.startswith('#!'):
    s = HEAD + s.split('\n', 1)[1]
else:
    s = HEAD + s

# 1) 中间产物编号隔离
assert 'V=pv81\n' in s, 'V anchor'
s = s.replace('V=pv81\n', 'V=pv208\n', 1)

# 2) 产物名
old_out = 'OUT="xiaozhi_EchoService_$V.apk"'
new_out = 'OUT="XiaoZhi_EchoService_V2.0.8.apk"'
assert old_out in s, 'OUT anchor'
s = s.replace(old_out, new_out, 1)

# 3) javac 之前注入 + 之后还原
MARK = 'echo "=========== [1/8] 静态自检 ==========="'
assert MARK in s, 'javac anchor'
BS = chr(92) + 'n'
INJ = (
    'echo "=========== [0.5/8] RELEASE 版本号注入：VER -> pl-2.0.8 ==========="\n'
    '"$PY" - <<\'INJEOF\'\n'
    'import io, os, re\n'
    'p = \'plsrc/cn/workbuddy/r1web/Boot.java\'\n'
    'src = io.open(p, encoding=\'utf-8\').read()\n'
    'if os.path.exists(\'_VER_dev.bak\'):\n'
    '    print(\'  [warn] 已有 _VER_dev.bak（上次构建没走到还原），沿用旧备份、不覆盖\')\n'
    'else:\n'
    "    io.open('_VER_dev.bak', 'w', encoding='utf-8', newline='" + BS + "').write(src)\n"
    's = re.sub(r\'public static final String VER = "[^"]*"\',\n'
    '           \'public static final String VER = "pl-2.0.8"\', src)\n'
    'assert \'VER = "pl-2.0.8"\' in s, \'release 版本注入失败\'\n'
    "io.open(p, 'w', encoding='utf-8', newline='" + BS + "').write(s)\n"
    'print("  VER -> pl-2.0.8  (release 序列；测试序列 pl-1.6.x 保留在源码树)")\n'
    'INJEOF\n\n'
)
s = s.replace(MARK, INJ + MARK, 1)

# 4) ★ 注入在静态自检之前：自检里硬编码的测试序列版本串必须同步换掉
OLD = "'版本 pl-1.6.171' 'VER = \"pl-1.6.171\"'"
NEW = "'版本 pl-2.0.8' 'VER = \"pl-2.0.8\"'"
assert s.count(OLD) == 1, '自检版本串处数 %d' % s.count(OLD)
s = s.replace(OLD, NEW)
print('自检版本串同步: 1 处')

s = s.rstrip('\n') + (
    '\n\necho "=========== [9/8] 源码树版本号还原（回到测试序列 pl-1.6.x） ==========="\n'
    '"$PY" - <<\'RSTEOF\'\n'
    'import io, os\n'
    'p = \'plsrc/cn/workbuddy/r1web/Boot.java\'\n'
    "io.open(p, 'w', encoding='utf-8', newline='" + BS + "').write(\n"
    "    io.open('_VER_dev.bak', encoding='utf-8').read())\n"
    'os.remove(\'_VER_dev.bak\')\n'
    'print("  源码树 VER 已还原为测试序列")\n'
    'RSTEOF\n\n'
    'echo "RELEASE DONE: XiaoZhi_EchoService_V2.0.8.apk"\n'
    'echo "  本版新增：本地节目书单分页、音乐源可编辑行列表、曲库结果不显序号、"\n'
    'echo "  长按歌词手动匹配（列全部候选 / 搜索 / 指定 / 恢复自动）"\n'
)

io.open('build_rel_V208.sh', 'w', encoding='utf-8', newline='\n').write(s)
print('written build_rel_V208.sh')

#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""由 build_pv81.sh 生成 player release 构建脚本 build_rel_V207.sh。

与 _gen_rel_v206.py 同构，只改四处：
  1. 头部说明：基线换成 pl-1.6.167（pv81）；
  2. 中间产物编号 V: pv81 -> pv207；
  3. 产物名 xiaozhi_EchoService_pv81.apk -> XiaoZhi_EchoService_V2.0.7.apk；
  4. javac 之前把 Boot.VER 注入成 pl-2.0.7，构建完立刻还原源码树。

★ 2026-11-29：V2.0.7（基线 pl-1.6.167），相对 V2.0.6（pl-1.6.163）新增：
  连续对话开关 UI、媒体让路两级 UI、在线书真时长（从集表取 duration）
  修正进度条上限 + seek 落点比例（NAS 基址走 WebSrv.nasBase()）。
"""
import io

s = io.open('build_pv81.sh', encoding='utf-8').read()

HEAD = """#!/bin/bash
# =============================================================================
#  jp2-player RELEASE V2.0.7 —— 与测试版(pl-1.6.x)分开的第二条版本序列。
#
#  基线 = 测试版 pl-1.6.167，相对 V2.0.6（pl-1.6.163）的变化：
#    · 连续对话开关 UI（pl-1.6.164）：设置页「行为」区加开关，关 = 单轮模式，
#      小智说完一轮就下线，下一句重新喊唤醒词
#    · 媒体让路两级 UI（pl-1.6.165）：大项「媒体为小智让路」+ 子项「媒体为本人让路」，
#      大项关 ⇒ 子项置灰且整体不让路
#    · 在线书真时长 + seek 落点（pl-1.6.166/167）：酷我 OGG 标称码率虚高，
#      MediaPlayer 把 12:58 估成 8:36 ⇒ 进度条上限和 seek 全错。现在从 NAS 集表
#      /api/ab/episodes 取真 duration，/api/status.durMs 覆盖、seekTo 按「错/真」比例
#      缩放；NAS 基址走 WebSrv.nasBase()，不用直连 URL 的 host（酷我 CDN 无集表接口）
#  仅在用户明确要求出 release 时才执行本脚本。
#
#  ★ 版本号策略：
#      release 序列 pl-2.0.x   <- 只有本脚本产出，产物名 XiaoZhi_EchoService_V2.0.7.apk
#      测试序列   pl-1.6.x     <- 日常迭代（build_pv81.sh 等），只在开发目录流转
#    本脚本在 javac 之前把 Boot.VER 临时改成 pl-2.0.7，
#    d8 构建完立刻还原 —— 源码树永远回到测试序列，两条线不会串。
# =============================================================================
"""
if s.startswith('#!'):
    s = HEAD + s.split('\n', 1)[1]
else:
    s = HEAD + s

# 1) 中间产物编号隔离
assert 'V=pv81\n' in s, 'V anchor'
s = s.replace('V=pv81\n', 'V=pv207\n', 1)

# 2) 产物名
old_out = 'OUT="xiaozhi_EchoService_$V.apk"'
new_out = 'OUT="XiaoZhi_EchoService_V2.0.7.apk"'
assert old_out in s, 'OUT anchor'
s = s.replace(old_out, new_out, 1)

# 3) javac 之前注入 + 之后还原
MARK = 'echo "=========== [1/8] 静态自检 ==========="'
assert MARK in s, 'javac anchor'
BS = chr(92) + 'n'
INJ = (
    'echo "=========== [0.5/8] RELEASE 版本号注入：VER -> pl-2.0.7 ==========="\n'
    '"$PY" - <<\'INJEOF\'\n'
    'import io, os, re\n'
    'p = \'plsrc/cn/workbuddy/r1web/Boot.java\'\n'
    'src = io.open(p, encoding=\'utf-8\').read()\n'
    'if os.path.exists(\'_VER_dev.bak\'):\n'
    '    print(\'  [warn] 已有 _VER_dev.bak（上次构建没走到还原），沿用旧备份、不覆盖\')\n'
    'else:\n'
    "    io.open('_VER_dev.bak', 'w', encoding='utf-8', newline='" + BS + "').write(src)\n"
    's = re.sub(r\'public static final String VER = "[^"]*"\',\n'
    '           \'public static final String VER = "pl-2.0.7"\', src)\n'
    'assert \'VER = "pl-2.0.7"\' in s, \'release 版本注入失败\'\n'
    "io.open(p, 'w', encoding='utf-8', newline='" + BS + "').write(s)\n"
    'print("  VER -> pl-2.0.7  (release 序列；测试序列 pl-1.6.x 保留在源码树)")\n'
    'INJEOF\n\n'
)
s = s.replace(MARK, INJ + MARK, 1)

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
    'echo "RELEASE DONE: XiaoZhi_EchoService_V2.0.7.apk"\n'
    'echo "  本版新增：连续对话开关 UI、媒体让路两级 UI、在线书真时长"\n'
    'echo "  （从集表取 duration 修正进度条上限与 seek 落点比例）"\n'
)

io.open('build_rel_V207.sh', 'w', encoding='utf-8', newline='\n').write(s)
print('written build_rel_V207.sh')

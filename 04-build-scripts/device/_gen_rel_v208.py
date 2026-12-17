#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""由 build_v205.sh 生成 release 构建脚本 build_rel_V208.sh（device 侧）。

与 _gen_rel_v207.py 同构，只改五处：
  1. 头部说明：基线换成 v1.3.375（2026-12-13 测试线末端）；
  2. 产物名 xiaozhi_Unisound_v205.apk -> XiaoZhi_Unisound_V2.0.8.apk；
  3. javac 之前注入 VERSION=2.0.8，janus 构建完之后还原源码树；
  4. ★ 新：把 build_v205.sh 自检里 5 处硬编码 'VERSION = "1.3.375"'
     同步改成 'VERSION = "2.0.8"'（版本号注入在静态自检之前，不换会挂）；
  5. 结尾提示语换成 V2.0.8 的要点。

★ 2026-12-13：V2.0.8（基线 v1.3.375），相对 V2.0.7（v1.3.370）新增：
  本地曲库/节目按需分页（light 模式）、OpenList 分享直连、曲库快照自愈、
  长按歌词手动匹配。配套 player pl-2.0.8、服务端 V1.7.71。
"""
import io

s = io.open('build_v205.sh', encoding='utf-8').read()

HEAD = """#!/bin/bash
# =============================================================================
#  jp2 RELEASE V2.0.8 —— 与测试版(1.3.x)分开的第二条版本序列。
#
#  基线 = 测试版 v1.3.375，相对 V2.0.7（v1.3.370）的变化（2026-12-13 全天）：
#
#   一、大曲库按需拉取（v1.3.371 / 372 + 服务端 V1.7.70 / 71）
#    · 设备 /index.json?light=1 只回在线池+电台+真实 localCount，本地曲目一条不吐；
#      点歌 / 随机 / Web 曲库搜索按需现拉 /api/lib/local?q=&size=&random=1
#    · 老服务端不认 light ⇒ 照旧全量，零兼容风险；via=localpage 共用在线 append 回收额度
#
#   二、OpenList 分享直连（v1.3.373）
#    · 音乐源可直接填 http://host:port/@s/<id>，设备端递归 POST /api/fs/list 扫描，
#      直链 /sd/<id>/<path> 播；不经服务端，via 空并入本地段，可与普通 index.json 源共存
#
#   三、曲库快照自愈（v1.3.374）+ 音乐源 UI（pl-1.6.169 / 170）
#    · tracks 一肩挑曲库+队列，被换批 clear() 后没人还原 ⇒ 新增只读 sLibrary 快照，
#      在 searchJson / play_index 曲库视角入口自愈；status 加 library 字段
#    · 音乐源改可编辑行列表（行尾 N 曲 / M 台）、内部滚动；空词不洗牌、曲库结果不显序号
#
#   四、歌词手动匹配（v1.3.375 + pl-1.6.171）
#    · lyricOf/lyricListJson/lyricPickJson/lyricClearJson + files/lrc_picks.json；
#      人工指定优先自动；WebConsole /api/lrc 按 cand/q/pick/clear 分派
#
#   五、服务端配套（V1.7.70 / 71，另含 63~69 的有声书链路修复）
#    · /api/lib/local 服务端过滤分页、/api/abl/books 显式分页、/index.json?light=1
#
#  仅在用户明确要求出 release 时才执行本脚本。
#
#  ★ 版本号策略：
#      release 序列 2.0.x   <- 只有本脚本产出，产物名 XiaoZhi_Unisound_V2.0.8.apk
#      测试序列   1.3.x     <- 日常迭代（build_v205.sh 等），只在开发目录流转
#    本脚本在 javac 之前把 XzBootstrap.VERSION 临时改成 2.0.8，
#    janus 构建完立刻还原 —— 源码树永远回到测试序列，两条线不会串。
# =============================================================================
"""
if s.startswith('#!'):
    s = HEAD + s.split('\n', 1)[1]
else:
    s = HEAD + s

n = s.count('xiaozhi_Unisound_v205')
assert n >= 4, 'out name count %d' % n
s = s.replace('xiaozhi_Unisound_v205', 'XiaoZhi_Unisound_V2.0.8')
print('产物改名处数:', n)

MARK = 'echo "== [1/6] javac =='
assert MARK in s, 'javac anchor'
BS = chr(92) + 'n'          # 让内层 python 源码里是 \\n
INJ = (
    'echo "== [0.9/6] RELEASE 版本号注入：VERSION -> 2.0.8 =="\n'
    '"$PY" - <<\'INJEOF\'\n'
    'import io, os, re\n'
    'p = \'v2src/cn/workbuddy/r1client/XzBootstrap.java\'\n'
    'src = io.open(p, encoding=\'utf-8\').read()\n'
    'if os.path.exists(\'_VERSION_dev.bak\'):\n'
    '    print(\'  [warn] 已有 _VERSION_dev.bak（上次构建没走到还原），沿用旧备份、不覆盖\')\n'
    'else:\n'
    '    io.open(\'_VERSION_dev.bak\', \'w\', encoding=\'utf-8\', newline=' + "'" + BS + "'" + ').write(src)\n'
    's = re.sub(r\'public static final String VERSION = "[^"]*"\',\n'
    '           \'public static final String VERSION = "2.0.8"\', src)\n'
    'assert \'VERSION = "2.0.8"\' in s, \'release 版本注入失败\'\n'
    'io.open(p, \'w\', encoding=\'utf-8\', newline=' + "'" + BS + "'" + ').write(s)\n'
    'print(\'  VERSION -> 2.0.8  (release 序列；测试序列 1.3.x 保留在源码树)\')\n'
    'INJEOF\n\n'
)
s = s.replace(MARK, INJ + MARK, 1)

# ★ release 版本注入发生在静态自检之前：自检里硬编码的测试序列版本串必须同步换掉
OLD = '\'版本 1.3.375\', \'VERSION = "1.3.375"\''
NEW = '\'版本 2.0.8\', \'VERSION = "2.0.8"\''
c = s.count(OLD)
assert c == 5, '自检版本串处数 %d' % c
s = s.replace(OLD, NEW)
print('自检版本串同步:', c, '处')

s = s.rstrip('\n') + (
    '\n\necho "== [7/6] 源码树版本号还原（回到测试序列 1.3.x） =="\n'
    '"$PY" - <<\'RSTEOF\'\n'
    'import io, os\n'
    'p = \'v2src/cn/workbuddy/r1client/XzBootstrap.java\'\n'
    "io.open(p, 'w', encoding='utf-8', newline='" + BS + "').write(\n"
    "    io.open('_VERSION_dev.bak', encoding='utf-8').read())\n"
    'os.remove(\'_VERSION_dev.bak\')\n'
    'print(\'  源码树 VERSION 已还原为测试序列\')\n'
    'RSTEOF\n\n'
    'echo "RELEASE DONE: XiaoZhi_Unisound_V2.0.8.apk"\n'
    'echo "  本版新增：大曲库按需 light 模式、OpenList 分享直连、曲库快照自愈、"\n'
    'echo "  歌词手动匹配（人工指定优先自动）"\n'
)

io.open('build_rel_V208.sh', 'w', encoding='utf-8', newline='\n').write(s)
print('written build_rel_V208.sh')

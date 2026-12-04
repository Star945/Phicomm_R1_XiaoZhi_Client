#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""由 build_v205.sh 生成 release 构建脚本 build_rel_V207.sh（device 侧）。

与 _gen_rel_v206.py 同构，只改四处：
  1. 头部说明：基线换成 v1.3.370（jp2 v206）；
  2. 产物名 xiaozhi_Unisound_v205.apk -> XiaoZhi_Unisound_V2.0.7.apk；
  3. javac 之前注入 VERSION=2.0.7，janus 构建完之后还原源码树；
  4. 结尾提示语换成 V2.0.7 的要点。

★ 2026-11-29：V2.0.7（基线 v1.3.370），相对 V2.0.6（v1.3.360）新增：
  连续对话开关（单轮模式）、媒体让路拆两级、起播门禁 + 真静音即播、
  停止不把进度清零、在线书来源按 URL 显式上报。配套 player pl-2.0.7。
"""
import io

s = io.open('build_v205.sh', encoding='utf-8').read()

HEAD = """#!/bin/bash
# =============================================================================
#  jp2 RELEASE V2.0.7 —— 与测试版(1.3.x)分开的第二条版本序列。
#
#  基线 = 测试版 v1.3.370，相对 V2.0.6（v1.3.360）的变化：
#
#   一、会话行为（v1.3.362 / 363）
#    · 连续对话开关：设置页关掉「连续对话」= 单轮模式，小智说完一轮就挂断下线，
#      下一句要重新喊唤醒词；开着保持现状。配套 player pl-2.0.7
#    · 媒体让路拆两级：大项「媒体为小智让路」（音乐/有声书/电台）+ 子项
#      「媒体为本人让路」（唤醒即暂停）；大项关 ⇒ 子项置灰且整体不让路
#
#   二、起播门禁 + 真静音即播（v1.3.365 / 366）
#    · 语音下 ab_play 等指令先等播报语说完再起播（PlayerBridge.kickPlay 守门），
#      不再「小智还在说话音乐就起来」；TtsPlayer.isAudiblySilent 判真静音
#      （真音频全播完，补写的静音不算），静音即播、不再等 2 秒
#    · 修「让路永久失效」：ab_play/ab_next/ab_prev/ab_resume 起播也清 userPaused
#      （以前漏了 ⇒ 用户说过一次暂停后再也让不了路）；媒体在播自动清旧标记兜底
#
#   三、进度不再被清零（v1.3.368）
#    · 停止播放后 player 的 posMs 归 0，以前被 ProgProgress.tick 当「用户拖回开头」
#      ⇒ 服务端记录 + 本地 SP 双双写 0、续播从头。现在停止态一律不写，结算只交给 srvFinal
#
#   四、在线书来源显式上报（v1.3.369 / 370）
#    · 按 URL 形态显式给 src：/m/=本地、/r/ 或外链=在线，修在线书被同名本地残卷
#      误标「本地节目」；带 srv src from url 日志便于核验。配套服务端 V1.7.60
#
#   五、服务端配套（V1.7.59 / 60）
#    · 续播书名相似度兜底（拼音/编辑距离）、设备记录来源标签跟随显式上报
#
#  仅在用户明确要求出 release 时才执行本脚本。
#
#  ★ 版本号策略：
#      release 序列 2.0.x   <- 只有本脚本产出，产物名 XiaoZhi_Unisound_V2.0.7.apk
#      测试序列   1.3.x     <- 日常迭代（build_v205.sh 等），只在开发目录流转
#    本脚本在 javac 之前把 XzBootstrap.VERSION 临时改成 2.0.7，
#    janus 构建完立刻还原 —— 源码树永远回到测试序列，两条线不会串。
# =============================================================================
"""
if s.startswith('#!'):
    s = HEAD + s.split('\n', 1)[1]
else:
    s = HEAD + s

n = s.count('xiaozhi_Unisound_v205')
assert n >= 4, 'out name count %d' % n
s = s.replace('xiaozhi_Unisound_v205', 'XiaoZhi_Unisound_V2.0.7')
print('产物改名处数:', n)

MARK = 'echo "== [1/6] javac =="'
assert MARK in s, 'javac anchor'
BS = chr(92) + 'n'          # 让内层 python 源码里是 \\n
INJ = (
    'echo "== [0.9/6] RELEASE 版本号注入：VERSION -> 2.0.7 =="\n'
    '"$PY" - <<\'INJEOF\'\n'
    'import io, os, re\n'
    'p = \'v2src/cn/workbuddy/r1client/XzBootstrap.java\'\n'
    'src = io.open(p, encoding=\'utf-8\').read()\n'
    'if os.path.exists(\'_VERSION_dev.bak\'):\n'
    '    print(\'  [warn] 已有 _VERSION_dev.bak（上次构建没走到还原），沿用旧备份、不覆盖\')\n'
    'else:\n'
    '    io.open(\'_VERSION_dev.bak\', \'w\', encoding=\'utf-8\', newline=' + "'" + BS + "'" + ').write(src)\n'
    's = re.sub(r\'public static final String VERSION = "[^"]*"\',\n'
    '           \'public static final String VERSION = "2.0.7"\', src)\n'
    'assert \'VERSION = "2.0.7"\' in s, \'release 版本注入失败\'\n'
    'io.open(p, \'w\', encoding=\'utf-8\', newline=' + "'" + BS + "'" + ').write(s)\n'
    'print(\'  VERSION -> 2.0.7  (release 序列；测试序列 1.3.x 保留在源码树)\')\n'
    'INJEOF\n\n'
)
s = s.replace(MARK, INJ + MARK, 1)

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
    'echo "RELEASE DONE: XiaoZhi_Unisound_V2.0.7.apk"\n'
    'echo "  本版新增：连续对话开关（单轮模式）、媒体让路拆两级、起播门禁 +"\n'
    'echo "  真静音即播、停止不把进度清零、在线书来源按 URL 显式上报"\n'
)

io.open('build_rel_V207.sh', 'w', encoding='utf-8', newline='\n').write(s)
print('written build_rel_V207.sh')

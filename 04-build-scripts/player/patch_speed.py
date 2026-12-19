#!/usr/bin/env python3
# -*- coding: utf-8 -*-
r"""
打「倍速播放（仅 ExoPlayer 生效，老 MediaPlayer 硬屏蔽）」通路（幂等：打过就跳过）。

架构完全对齐 patch_seek.py + patch_seek_exo.py：
  1. IPlayer$Stub.onTransact    新增事务码 0x16 → invoke-virtual p0.setSpeed(I)I
  2. IPlayer$Stub               新增 abstract setSpeed(I)I
  3. PlayerBinderWrapper$2      实现 setSpeed(I)I → 委托 this$0.mPlayer（AbsPlayer）
  4. AbsPlayer                  新增 setSpeed(I)I 默认返回 -1（老 MediaPlayer / 蓝牙 / DLNA 全部硬拒绝）
  5. new_NetPlayer              覆写 setSpeed(I)I → ExoSpeed.setSpeed(mPlayer, speedPct)
  6. ExoMediaPlayer.<init>/prepare 插桩通知 ExoSpeed，确保新实例与切歌自动保持倍速且线程安全

用法：python patch_speed.py <smali树根目录>
"""
import io
import os
import sys

STUB = "com/phicomm/speaker/player/IPlayer$Stub.smali"
WRAP = "com/phicomm/speaker/player/PlayerBinderWrapper$2.smali"
ABS = "com/phicomm/speaker/player/model/AbsPlayer.smali"
NEWNET = "com/phicomm/speaker/player/model/new_NetPlayer.smali"
EXOMP = "com/phicomm/speaker/player/exomedia/core/exoplayer/ExoMediaPlayer.smali"

MARK = "r1web: speed (exo)"

F_SPEED = ".field static final TRANSACTION_setSpeed:I = 0x16\n"
A_SEEK_FIELD = ".field static final TRANSACTION_seek:I = 0x15\n"

A_SW_15 = "        0x15 -> :sswitch_seek\n"
SW_SPEED = "        0x16 -> :sswitch_speed\n"

BRANCH = (
    "    :sswitch_speed\n"
    "    const-string v6, \"com.phicomm.speaker.player.IPlayer\"\n"
    "\n"
    "    invoke-virtual {p2, v6}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V\n"
    "\n"
    "    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I\n"
    "\n"
    "    move-result v0\n"
    "\n"
    "    .local v0, \"_arg0\":I\n"
    "    invoke-virtual {p0, v0}, Lcom/phicomm/speaker/player/IPlayer$Stub;->setSpeed(I)I\n"
    "\n"
    "    move-result v3\n"
    "\n"
    "    invoke-virtual {p3}, Landroid/os/Parcel;->writeNoException()V\n"
    "\n"
    "    invoke-virtual {p3, v3}, Landroid/os/Parcel;->writeInt(I)V\n"
    "\n"
    "    goto/16 :goto_9\n"
    "\n"
)
A_SWDATA = "    .line 40\n    nop\n\n    :sswitch_data_1f0"

M_ABSTRACT = (
    "\n"
    "# " + MARK + "\n"
    ".method public abstract setSpeed(I)I\n"
    "    .annotation system Ldalvik/annotation/Throws;\n"
    "        value = {\n"
    "            Landroid/os/RemoteException;\n"
    "        }\n"
    "    .end annotation\n"
    ".end method\n"
)

M_WRAP = (
    "\n"
    "# " + MARK + "\n"
    ".method public declared-synchronized setSpeed(I)I\n"
    "    .registers 5\n"
    "    .param p1, \"speedPct\"    # I\n"
    "    .annotation system Ldalvik/annotation/Throws;\n"
    "        value = {\n"
    "            Landroid/os/RemoteException;\n"
    "        }\n"
    "    .end annotation\n"
    "\n"
    "    .prologue\n"
    "    monitor-enter p0\n"
    "\n"
    "    :try_start_1\n"
    "    iget-object v1, p0, Lcom/phicomm/speaker/player/PlayerBinderWrapper$2;->this$0:Lcom/phicomm/speaker/player/PlayerBinderWrapper;\n"
    "\n"
    "    invoke-static {v1}, Lcom/phicomm/speaker/player/PlayerBinderWrapper;->access$000(Lcom/phicomm/speaker/player/PlayerBinderWrapper;)Lcom/phicomm/speaker/player/model/AbsPlayer;\n"
    "\n"
    "    move-result-object v0\n"
    "\n"
    "    if-eqz v0, :cond_15\n"
    "\n"
    "    invoke-virtual {v0, p1}, Lcom/phicomm/speaker/player/model/AbsPlayer;->setSpeed(I)I\n"
    "\n"
    "    move-result v1\n"
    "    :try_end_11\n"
    "    .catchall {:try_start_1 .. :try_end_11} :catchall_17\n"
    "\n"
    "    :goto_12\n"
    "    monitor-exit p0\n"
    "\n"
    "    return v1\n"
    "\n"
    "    :cond_15\n"
    "    const/4 v1, -0x1\n"
    "\n"
    "    goto :goto_12\n"
    "\n"
    "    :catchall_17\n"
    "    move-exception v2\n"
    "\n"
    "    monitor-exit p0\n"
    "\n"
    "    throw v2\n"
    ".end method\n"
)

M_ABS = (
    "\n"
    "# " + MARK + "\n"
    ".method public declared-synchronized setSpeed(I)I\n"
    "    .registers 3\n"
    "    .param p1, \"speedPct\"    # I\n"
    "\n"
    "    .prologue\n"
    "    monitor-enter p0\n"
    "\n"
    "    const/4 v0, -0x1\n"
    "\n"
    "    monitor-exit p0\n"
    "\n"
    "    return v0\n"
    ".end method\n"
)

M_NEWNET = (
    "\n"
    "# " + MARK + "\n"
    ".method public declared-synchronized setSpeed(I)I\n"
    "    .registers 5\n"
    "    .param p1, \"speedPct\"    # I\n"
    "\n"
    "    .prologue\n"
    "    monitor-enter p0\n"
    "\n"
    "    :try_start_1\n"
    "    iget-object v1, p0, Lcom/phicomm/speaker/player/model/new_NetPlayer;->mPlayer:Lcom/phicomm/speaker/player/model/MultiExoPlayer;\n"
    "\n"
    "    if-eqz v1, :cond_13\n"
    "\n"
    "    invoke-static {v1, p1}, Lcn/workbuddy/r1web/ExoSpeed;->setSpeed(Ljava/lang/Object;I)I\n"
    "\n"
    "    move-result v0\n"
    "    :try_end_d\n"
    "    .catchall {:try_start_1 .. :try_end_d} :catchall_15\n"
    "\n"
    "    :goto_e\n"
    "    monitor-exit p0\n"
    "\n"
    "    return v0\n"
    "\n"
    "    :cond_13\n"
    "    const/4 v0, -0x1\n"
    "\n"
    "    goto :goto_e\n"
    "\n"
    "    :catchall_15\n"
    "    move-exception v2\n"
    "\n"
    "    monitor-exit p0\n"
    "\n"
    "    throw v2\n"
    ".end method\n"
)


def read(p):
    return io.open(p, encoding="utf-8", errors="ignore").read().replace("\r\n", "\n")


def write(p, s):
    io.open(p, "w", encoding="utf-8", newline="\n").write(s)


def ins_after(s, anchor, add, tag):
    if add.strip() in s:
        return s
    k = s.find(anchor)
    if k < 0:
        print("  [FAIL] 找不到锚点：%s" % tag)
        return None
    j = k + len(anchor)
    return s[:j] + add + s[j:]


def ins_before(s, anchor, add, tag):
    if add.strip() in s:
        return s
    k = s.find(anchor)
    if k < 0:
        print("  [FAIL] 找不到锚点：%s" % tag)
        return None
    return s[:k] + add + s[k:]


def append_method(path, body, tag):
    if not os.path.exists(path):
        print("  [FAIL] 缺文件 %s" % path)
        return 1
    s = read(path)
    if MARK in s:
        print("  [skip] %s 已存在" % tag)
        return 0
    if not s.endswith("\n"):
        s += "\n"
    write(path, s + body)
    print("  [OK] %s" % tag)
    return 0


def patch_exo_mp(path):
    if not os.path.exists(path):
        print("  [FAIL] 缺文件 %s" % path)
        return 1
    s = read(path)
    if MARK in s:
        print("  [skip] ExoMediaPlayer 已打过 speed 钩子")
        return 0

    # Hook 1: <init> 末尾 addListener 之后
    a1 = (
        "    invoke-interface {p1, p0}, Lcom/google/android/exoplayer2/ExoPlayer;->addListener(Lcom/google/android/exoplayer2/Player$Listener;)V\n"
        "\n"
        "    return-void\n"
    )
    r1 = (
        "    invoke-interface {p1, p0}, Lcom/google/android/exoplayer2/ExoPlayer;->addListener(Lcom/google/android/exoplayer2/Player$Listener;)V\n"
        "\n"
        "    # " + MARK + "\n"
        "    invoke-static {p0}, Lcn/workbuddy/r1web/ExoSpeed;->onExoCreated(Ljava/lang/Object;)V\n"
        "\n"
        "    return-void\n"
    )
    if a1 not in s:
        print("  [FAIL] ExoMediaPlayer.<init> 锚点未找到")
        return 1
    s = s.replace(a1, r1, 1)

    # Hook 2: prepare() 末尾 return-void 之前（先定位 prepare 方法避免命中其他方法的 :cond_1c）
    prep_sig = ".method public prepare()V\n"
    pi = s.find(prep_sig)
    if pi < 0:
        print("  [FAIL] 找不到 ExoMediaPlayer.prepare()V")
        return 1
    a2 = (
        "    :cond_1c\n"
        "    return-void\n"
        ".end method\n"
    )
    r2 = (
        "    :cond_1c\n"
        "    invoke-static {p0}, Lcn/workbuddy/r1web/ExoSpeed;->onExoPrepared(Ljava/lang/Object;)V\n"
        "\n"
        "    return-void\n"
        ".end method\n"
    )
    pj = s.find(a2, pi)
    if pj < 0 or pj - pi > 2000:
        print("  [FAIL] ExoMediaPlayer.prepare 末尾锚点未找到")
        return 1
    s = s[:pj] + r2 + s[pj + len(a2):]

    write(path, s)
    print("  [OK] ExoMediaPlayer.<init>/prepare -> ExoSpeed 钩子")
    return 0


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else "smali_build"
    print("== 打 ExoPlayer 倍速通路：%s ==" % root)
    rc = 0

    # 1. IPlayer$Stub
    p = os.path.join(root, STUB)
    if not os.path.exists(p):
        print("  [FAIL] 缺文件 %s" % STUB)
        return 1
    s = read(p)
    if ":sswitch_speed" in s:
        print("  [skip] IPlayer$Stub 已打过 speed")
    else:
        for fn, a, add, tag in (
            (ins_after, A_SEEK_FIELD, F_SPEED, "TRANSACTION_setSpeed 常量"),
            (ins_after, A_SW_15, SW_SPEED, "分派表 0x16"),
            (ins_before, A_SWDATA, BRANCH, "speed 分支体"),
        ):
            s = fn(s, a, add, tag)
            if s is None:
                return 1
        s = s.rstrip("\n") + "\n" + M_ABSTRACT
        write(p, s)
        print("  [OK] IPlayer$Stub 事务 0x16 -> setSpeed")

    # 2. PlayerBinderWrapper$2 / AbsPlayer / new_NetPlayer / ExoMediaPlayer
    rc |= append_method(os.path.join(root, WRAP), M_WRAP, "PlayerBinderWrapper$2.setSpeed")
    rc |= append_method(os.path.join(root, ABS), M_ABS, "AbsPlayer.setSpeed 默认 -1（屏蔽 MediaPlayer）")
    rc |= append_method(os.path.join(root, NEWNET), M_NEWNET, "new_NetPlayer.setSpeed -> ExoSpeed")
    rc |= patch_exo_mp(os.path.join(root, EXOMP))
    return rc


if __name__ == "__main__":
    sys.exit(main())

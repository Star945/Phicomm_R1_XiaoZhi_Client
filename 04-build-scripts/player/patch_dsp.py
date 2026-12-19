#!/usr/bin/env python3
# -*- coding: utf-8 -*-
r"""
打「ExoPlayer 轻量级自定义 AudioProcessor（动态响度拉平 + 防破音软限幅 + 清晰空气感 + 跳过静音）」通路（幂等）。

1. DefaultRenderersFactory.buildAudioSink：在 DefaultAudioSink$Builder.build() 前挂入 R1Dsp.createProcessors()
2. IPlayer$Stub.onTransact：新增事务码 0x17 → setDsp(I)I
3. PlayerBinderWrapper$2：实现 setDsp(I)I → AbsPlayer.setDsp(I)I
4. AbsPlayer：默认返回 -1（老 MediaPlayer / 蓝牙 / DLNA 全部硬屏蔽）
5. new_NetPlayer：覆写 setDsp(I)I → R1Dsp.applyInNetPlayer(mPlayer, flags)

用法：python patch_dsp.py <smali树根目录>
"""
import io
import os
import sys

STUB = "com/phicomm/speaker/player/IPlayer$Stub.smali"
WRAP = "com/phicomm/speaker/player/PlayerBinderWrapper$2.smali"
ABS = "com/phicomm/speaker/player/model/AbsPlayer.smali"
NEWNET = "com/phicomm/speaker/player/model/new_NetPlayer.smali"
FACTORY = "com/google/android/exoplayer2/DefaultRenderersFactory.smali"

MARK = "r1web: dsp (exo)"

F_DSP = ".field static final TRANSACTION_setDsp:I = 0x17\n"
A_SPEED_FIELD = ".field static final TRANSACTION_setSpeed:I = 0x16\n"

A_SW_16 = "        0x16 -> :sswitch_speed\n"
SW_DSP = "        0x17 -> :sswitch_dsp\n"

BRANCH = (
    "    :sswitch_dsp\n"
    "    const-string v6, \"com.phicomm.speaker.player.IPlayer\"\n"
    "\n"
    "    invoke-virtual {p2, v6}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V\n"
    "\n"
    "    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I\n"
    "\n"
    "    move-result v0\n"
    "\n"
    "    .local v0, \"_arg0\":I\n"
    "    invoke-virtual {p0, v0}, Lcom/phicomm/speaker/player/IPlayer$Stub;->setDsp(I)I\n"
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
    ".method public abstract setDsp(I)I\n"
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
    ".method public declared-synchronized setDsp(I)I\n"
    "    .registers 5\n"
    "    .param p1, \"flags\"    # I\n"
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
    "    invoke-virtual {v0, p1}, Lcom/phicomm/speaker/player/model/AbsPlayer;->setDsp(I)I\n"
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
    ".method public declared-synchronized setDsp(I)I\n"
    "    .registers 3\n"
    "    .param p1, \"flags\"    # I\n"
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
    ".method public declared-synchronized setDsp(I)I\n"
    "    .registers 5\n"
    "    .param p1, \"flags\"    # I\n"
    "\n"
    "    .prologue\n"
    "    monitor-enter p0\n"
    "\n"
    "    :try_start_1\n"
    "    iget-object v1, p0, Lcom/phicomm/speaker/player/model/new_NetPlayer;->mPlayer:Lcom/phicomm/speaker/player/model/MultiExoPlayer;\n"
    "\n"
    "    if-eqz v1, :cond_13\n"
    "\n"
    "    invoke-static {v1, p1}, Lcn/workbuddy/r1web/R1Dsp;->applyInNetPlayer(Ljava/lang/Object;I)I\n"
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


def patch_factory(path):
    if not os.path.exists(path):
        print("  [FAIL] 缺文件 %s" % path)
        return 1
    s = read(path)
    if MARK in s:
        print("  [skip] DefaultRenderersFactory 已挂入 R1AudioProcessor")
        return 0
    sig = ".method protected buildAudioSink(Landroid/content/Context;ZZZ)Lcom/google/android/exoplayer2/audio/AudioSink;\n"
    bi = s.find(sig)
    if bi < 0:
        print("  [FAIL] 找不到 DefaultRenderersFactory.buildAudioSink")
        return 1
    anchor = "    invoke-virtual {p1}, Lcom/google/android/exoplayer2/audio/DefaultAudioSink$Builder;->build()Lcom/google/android/exoplayer2/audio/DefaultAudioSink;\n"
    aj = s.find(anchor, bi)
    if aj < 0 or aj - bi > 2500:
        print("  [FAIL] buildAudioSink 找不到 DefaultAudioSink$Builder.build() 锚点")
        return 1
    inject = (
        "    # " + MARK + "\n"
        "    invoke-static {}, Lcn/workbuddy/r1web/R1Dsp;->createProcessors()[Lcom/google/android/exoplayer2/audio/AudioProcessor;\n"
        "\n"
        "    move-result-object v0\n"
        "\n"
        "    invoke-virtual {p1, v0}, Lcom/google/android/exoplayer2/audio/DefaultAudioSink$Builder;->setAudioProcessors([Lcom/google/android/exoplayer2/audio/AudioProcessor;)Lcom/google/android/exoplayer2/audio/DefaultAudioSink$Builder;\n"
        "\n"
        "    move-result-object p1\n"
        "\n"
    )
    s = s[:aj] + inject + s[aj:]
    write(path, s)
    print("  [OK] DefaultRenderersFactory.buildAudioSink -> R1AudioProcessor")
    return 0


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else "smali_build"
    print("== 打 ExoPlayer 自定义 DSP 通路：%s ==" % root)
    rc = 0

    # 1. DefaultRenderersFactory
    rc |= patch_factory(os.path.join(root, FACTORY))

    # 2. IPlayer$Stub
    p = os.path.join(root, STUB)
    if not os.path.exists(p):
        print("  [FAIL] 缺文件 %s" % STUB)
        return 1
    s = read(p)
    if ":sswitch_dsp" in s:
        print("  [skip] IPlayer$Stub 已打过 dsp")
    else:
        for fn, a, add, tag in (
            (ins_after, A_SPEED_FIELD, F_DSP, "TRANSACTION_setDsp 常量"),
            (ins_after, A_SW_16, SW_DSP, "分派表 0x17"),
            (ins_before, A_SWDATA, BRANCH, "dsp 分支体"),
        ):
            s = fn(s, a, add, tag)
            if s is None:
                return 1
        s = s.rstrip("\n") + "\n" + M_ABSTRACT
        write(p, s)
        print("  [OK] IPlayer$Stub 事务 0x17 -> setDsp")

    # 3. PlayerBinderWrapper$2 / AbsPlayer / new_NetPlayer
    rc |= append_method(os.path.join(root, WRAP), M_WRAP, "PlayerBinderWrapper$2.setDsp")
    rc |= append_method(os.path.join(root, ABS), M_ABS, "AbsPlayer.setDsp 默认 -1（屏蔽 MediaPlayer）")
    rc |= append_method(os.path.join(root, NEWNET), M_NEWNET, "new_NetPlayer.setDsp -> R1Dsp")
    return rc


if __name__ == "__main__":
    sys.exit(main())

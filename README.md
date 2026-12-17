# Phicomm R1 专用小智 —— V2.0.8 发布说明

[![license: PolyForm Noncommercial 1.0.0](https://img.shields.io/badge/license-PolyForm%20Noncommercial%201.0.0-2f6f4e)](LICENSE)
[![usage: personal / noncommercial](https://img.shields.io/badge/usage-personal%20%2F%20noncommercial-555)](NOTICE.md)

> **仅供个人非商业使用**（PolyForm Noncommercial 1.0.0）：可以自用、改、给朋友，
> **不可以**卖、不可以做收费刷机、不可以拿去做商业产品。原厂 APK 与反编译留档
> 版权不归本项目所有，详见 [NOTICE.md](NOTICE.md)。

本仓库是**源码与构建输入**，不是装机压缩包：

- 构建源码：`04-build-scripts/`（device = 寄生原厂 Pandora，player = 寄生原厂 EchoService）
- 构建好的安装包：本地构建后放在 `apps/`（`XiaoZhi_Unisound_V2.0.8.apk` / `XiaoZhi_EchoService_V2.0.8.apk`），
  该目录**不进仓库**（二进制太大），发布时作为 Release 附件上传；校验值见 `apps/md5.txt`
- 原厂包与逆向资料：`03-stock-rom/`、`02-reverse-smali/`、`05-reverse-docs/`
- 配套服务端（NAS 媒体库 / 落雪）**不在本仓库**：https://github.com/shj4588/MyXiaoZhi_MediaServer

**对应关系**：

| 包 | 产物名 | 包内版本号 | 基线（测试序列） |
|---|---|---|---|
| device（小智本体，寄生在原厂 Pandora） | `XiaoZhi_Unisound_V2.0.8.apk` | `XzBootstrap.VERSION = 2.0.8` | `v1.3.375` |
| player（Web 控制台，寄生在原厂 EchoService） | `XiaoZhi_EchoService_V2.0.8.apk` | `Boot.VER = pl-2.0.8` | `pl-1.6.171` |
| so 宿主（Opus 编解码 so，无 root 只能由系统安装器解出） | `XiaoZhi_SoHost_V2.0.1.apk` | 沿用 V2.0.1 | — |

> 升级时**按 md5 判断**，不要只看版本号字符串。

---

## ★ 相比 V2.0.7 更新了什么

V2.0.7 的基线是 device `v1.3.370` + player `pl-1.6.167`；
V2.0.8 的基线是 device `v1.3.375` + player `pl-1.6.171`，配套服务端 `V1.7.71`。

主线是**大曲库（几万首歌 / 几百本有声书）按需拉取**：本地内容不再整表 JSON 载入，
服务端、Web、设备端、控制台四条路径全部改成服务端过滤 + 分页 / 现拉。
在此之上补了 OpenList 分享直连、曲库快照自愈、音乐源可编辑行列表，以及长按歌词手动匹配。

### 一、本地内容整表 JSON → 按需分页（服务端 V1.7.70 / 71 + Web）

| # | 变化 |
|---|---|
| 1 | Web 首屏改 `/api/lib?light=1`，不再吐整份本地曲目（3 万首原 **4.31 MB → 0**）；真总数走 `counts.local`（`local.count()` 只 walk 数文件，3 万首 126ms） |
| 2 | 新 `/api/lib/local?q=&page=&size=`：服务端按歌名/歌手/专辑/路径子串匹配后只映射当前页（单页 **7.2 KB**）；Web `LOCD/LOCP` 页缓存 + 骨架行 + `seq` 防迟到应答 |
| 3 | `/api/abl/books` 显式带 `page` 才切片回 `total/page/size/hasMore`；不带 `page` 仍全量返回，设备 `?q=` 挑书行为一字未改；Web 书单加搜索框与分页条 |
| 4 | 服务端 V1.7.71 新增 `/index.json?light=1`（只回在线池 + 电台 + 真实 `localCount` + `light:1` + `localPageApi`）和 `/api/lib/local?random=1`（Fisher-Yates 抽 N 首、不洗整表） |

### 二、设备端 light 模式 + Web 本地搜索（device 1.3.371 / 372 + pl-1.6.168）

| # | 变化 |
|---|---|
| 1 | `loadIndex` 给音乐源 URL 追加 `?light=1`：只把在线池 + 电台塞进 `tracks`，本地段留空；真实本地数存 `sLocalCount`。**老服务端不认 light ⇒ 整表老行为，零兼容风险** |
| 2 | 语音点歌 /「随便听」在匹配前现拉 `/api/lib/local?q=` / `?random=1`；`via=localpage` 与 online/rand 共用 append 额度回收；status 加 `indexLight/localCount` |
| 3 | `searchJson` light 分支本地搜索改走现拉（player 8080 `/api/search` 是纯反代 device 8088），修「Web 曲库搜本地歌搜不到」；收藏 / 按歌手 / findLocal 维持原逻辑 |
| 4 | player 本地节目书单：`WebSrv /api/abl/books` 透传 page/size、result 回 page/total/hasMore；页面 `ABLB_PAGE/ABL_SIZE=60` + `ablGoto()` + 分页条（`ABL_PAGE` 已被集表占用），缓存只存第 1 页 |

### 三、OpenList 分享直连（device 1.3.373）

| # | 变化 |
|---|---|
| 1 | 音乐源可直接填 `http://host:port/@s/<id>`（兼容 `/%40s/`、`?pwd=`）：设备端递归 `POST /api/fs/list`（`path=/@s/<id>/<子目录>`）扫描，直链 `<base>/sd/<id>/<逐段 encodeURIComponent>` 支持 Range |
| 2 | 文件名去前导序号、按 `" - "` 拆歌手/歌名；上限 20000 首 / 400 目录 / 9s；**完全不经服务端**，via 空并入本地段，可与普通 index.json 源逐行共存 |
| 3 | 真机：单填分享链接 ⇒ 1188 首、零服务端依赖；两源共存 ⇒ 1288 首 + 电台 51；点歌 / 随机 / 中文搜索全通 |

### 四、曲库自愈 + 音乐源 UI + 序号（device 1.3.374 + pl-1.6.169 / 170）

| # | 变化 |
|---|---|
| 1 | 根因：`tracks` 历史上一肩挑「内存曲库」+「播放队列」，被收藏导入 / 点播 / 在线节目 / `random_online` 换批 `clear()` 后**没人还原** ⇒ 点过「随便听」后空词搜索只剩几十首、旧缓存点大序号 `play_index` 报「库里只有 N 首」 |
| 2 | 新增只读副本 `sLibrary`（loadIndex 存 clone）+ `restoreLibraryIfShrunk()`，只在曲库视角入口 `searchJson`/`play_index` 自愈；下标语义不变、播放队列不受影响，status 加 `library` |
| 3 | 音乐源改成**一份可编辑行列表**：每行 input + 行尾「N 曲 / M 台」+ ×，支持「＋ 添加一行 / 恢复已保存」；编辑中不重建、限高 230px 内部滚动；删掉重复的底部链接列表 |
| 4 | 本地数量不设限时，空词搜索不洗牌、按顺序列出全部曲目；曲库搜索结果不显示序号（`.n` 留空只对齐，点击仍按 `it.index` 走 `play_index`） |

### 五、长按歌词手动匹配（device 1.3.375 + pl-1.6.171）

| # | 变化 |
|---|---|
| 1 | 原来自动取词只认「`ridCandidates` 里第一个有词的」⇒ 翻唱 / Live / 伴奏版撞错词、没法挑 |
| 2 | device 新增 `lyricOf` / `lyricListJson` / `lyricPickJson` / `lyricClearJson`：候选并发取词回**行数 + 开头两行预览**，指定一份落盘 `files/lrc_picks.json`，**人工指定优先自动**；`WebConsole /api/lrc` 按 `cand=1` / `pick=src:rid` / `clear=1` 分派，无参数仍是老自动取词 |
| 3 | player `WebSrv /api/lrc` 透传上述参数（候选 25s）；长按**歌词框或「歌词」按钮 0.55s** 弹「手动匹配歌词」层：列落雪匹配到的全部候选、可改词搜索歌词、点一份立即换词并永久绑定、可「恢复自动匹配」 |
| 4 | 词本身仍由落雪 `/api/lyric` 出；长按复用既有 `LP_TIMER/LP_DONE`（移动 >12px 取消、吞掉随后 click），不影响歌词框滚动 |

### 六、服务端配套与有声书链路（V1.7.63~71）

| # | 变化 |
|---|---|
| 1 | 「补」角标只认专辑号（V1.7.69）：`resc` 是身份标记、`rescued` 只是展示字段，`asFull` 出口自愈；`seqFixed` 同口径 |
| 2 | 探针 `songnum` 只是起点不是天花板（V1.7.68）：`hi=min(L*sz,total)`、`lo>total→404`、超范围页钳到首/末物理页；`probe` 用 `pn=0&rn=1` 行集号校准真实最大集号 |
| 3 | `ep<=0` 会被全方位丢弃 ⇒ 解析型改动落盘前 + 读盘时 `fillEps` 各兜一次；`epSeq` 顺序号兜底加闸门（集号解析率≥70% + 去重率≥90% 时禁用，避免错位重复） |
| 4 | 详情加载不整页阻塞：fetch 前按已知 total 铺骨架，只拉当前页（`ABPAGES` + 服务端 `pageMem` 60s）；另含集表三修、点歌快搜、记录按身份折叠、hist 8s 轮询、书名相似度、Web 删设备 |
| 5 | 生书 15~24s 是落雪 `SEARCH_MAX_MS=15000` 串行预算绕不过，用 `logicPage` 单页直连不落整本缓存 |

### 七、已知遗留（不影响日常使用）

| 项 | 说明 |
|---|---|
| 播放列表不持久 | 设备重启 / 重装任何一个包，播放进程一起重启 ⇒ 播放列表清空 |
| 红标是内存态 | 「没配上」是 player 的会话内判定，重启后全部消失。**重启后不红了 ≠ 修好了** |
| 自动歌词仍可能配到翻唱 | 现在**长按歌词 → 手动匹配**可列全部候选挑一份并永久绑定；歌名重链接仍是另一套兜底 |
| 本地库残卷 | 同名书本地只剩几集时会先按本地播，集号超范围才降级到在线 |
| 书名号套娃 | 本地书 name 自带书名号时，语音回话会出现「《《庆余年》有声小说》」（能播，文案难看） |
| 随机闹钟只吃在线池 | 断网时随机响铃可能放不出声（指定铃声有缓存，不受影响） |
| 机身长按 / 三击未接管 | 仍是原厂的 WiFi 配网 / 蓝牙配对（与歌词框长按是两回事） |

---

## 构建

```bash
cd 04-build-scripts/device   && bash build_rel_V208.sh    # → XiaoZhi_Unisound_V2.0.8.apk
cd 04-build-scripts/player   && bash build_rel_V208.sh    # → XiaoZhi_EchoService_V2.0.8.apk
```

发布脚本是**生成**出来的（`_gen_rel_v208.py` 读日常脚本改名、并在 javac 前临时把版本串
改成 `2.0.8` / `pl-2.0.8`，构建完立刻还原）；源码树永远停在测试序列
（`XzBootstrap.VERSION = 1.3.370`、`Boot.VER = pl-1.6.171`），两条线不会串。
工具链放 `04-build-scripts/tools/`（或 `R1_TOOLS=<目录>`），详见 `04-build-scripts/环境说明.md`。

## 安装 / 升级

> 完整图文步骤（装 APK、落雪、MyXiaoZhi_MediaServer、各端配置、语音工具全表、排错）见
> **[安装使用说明_通用版.md](安装使用说明_通用版.md)**；服务端单独维护在
> https://github.com/shj4588/MyXiaoZhi_MediaServer 。

1. 音箱固件必须是 **3448**，与电脑同一网络、已开 adb 网络调试。
2. 装两个包（覆盖安装，收藏、闹钟、「我的节目」与设置都保留）：
   `XiaoZhi_Unisound_V2.0.8.apk` → `com.phicomm.speaker.device`；
   `XiaoZhi_EchoService_V2.0.8.apk` → `com.phicomm.speaker.player`；
   首次装还需 `XiaoZhi_SoHost_V2.0.1.apk`（Opus so 只能由系统安装器解出）。
3. 浏览器打开 `http://<音箱IP>:8080/` → 顶部「激活」卡片取 6 位激活码 → 到小智服务端绑定。

**升级提示**

- 装完 device 包，播放列表会清空（见「已知遗留」），收藏、闹钟、「我的节目」不受影响。
- 从 V2.0.7 及更早升级，浏览器可能还压着旧页面（旧版给了 10 分钟强缓存）：
  等顶部「页面已过时」横幅出现点一下，或手动刷新一次。
- 本地有声书库要服务端 ≥ v1.2.1（`/api/abl/*`）；V2.0.8 的本地内容按需分页 / 设备端 light 模式建议配
  MyXiaoZhi_MediaServer ≥ V1.7.71（老服务端不认 light ⇒ 照旧整表载入，功能正常）。

## 语音控制：MCP 工具全表（37 个）

R1 作为 MCP 端点注册到小智服务端，工具分四组前缀：`self.r1player.*`（播放，28 个）、
`self.r1light.*`（灯，2 个）、`self.r1alarm.*`（闹钟，6 个）、`self.r1session.*`（会话，1 个）。

两条使用前提：

- 服务端**只在连接握手时拉一次**工具表。改过设置里的「自定义音乐库」开关后，要重新唤醒
  （说一句「小智小智」）或点控制台「重启小智」，新表才生效。
- 关掉「自定义音乐库」开关 ⇒ 只下发 9 个（灯 2 + 闹钟 6 + 退下 1），音乐工具全部消失。

### 1. 播放 `self.r1player.*`（28 个）

| 工具 | 语音示例 | 参数 / 说明 |
|---|---|---|
| `play_song` | 「播放晴天」「我想听周杰伦的晴天」 | `title`：歌手+歌名一起给更准；本地没有就自动在线搜 |
| `play_artist` | 「放周杰伦的歌」「来三首邓丽君」 | `artist`、`count`（不传 = 一直连播） |
| `play_index` | 「放第 8 首」 | `index`：**曲库**里的第 N 首（从 1 开始） |
| `play_at` | 「跳到列表第 3 首」 | `index`：**当前播放列表**里的第 N 首 |
| `search` | 「库里有没有邓丽君」「有哪些歌手」 | `keyword`：只查不播 |
| `list` | 「曲库里都有什么」 | 无参：本地曲库概况（歌手/数量） |
| `random` | 「来点音乐」「随机放 5 首」 | `count`：不传 = 整库随机一直放 |
| `random_online` | 「随机播放在线音乐」「换一批」 | `count`：默认 100，每次换一批新的 |
| `pause` / `play` / `stop` | 「暂停」「继续」「停止」 | 无参；`play` = 从暂停处续播 |
| `next` / `prev` | 「下一首」「上一首」 | 无参；播有声书时 `next` 也按「下一集」处理 |
| `volume` | 「音量调到 50」「声音大点」 | `level`：0~100 |
| `play_radio` | 「播放先锋898」「第三个电台」 | `name` 或 `index` |
| `play_radio_all` | 「所有电台都放一遍」 | `name` / `index` 可选，不传 = 全部 |
| `play_url` | 「放这个链接 https://…」 | `url`：只播用户明确给出的完整地址 |
| `status` | 「现在放的什么歌」「在放吗」 | 无参：本地记录 + DLNA 状态 + **进度（已播到/共/还剩）** |
| `seek_play` | 「这集还剩多久」「快进 30 秒」「跳到第 12 分钟」 | `sec` 绝对秒 / `delta` 相对秒 / **都不传 = 只查进度**（详见下表） |
| `fav_add` / `fav_del` | 「收藏这首歌」「取消收藏」 | `title`/`artist` 可空 = 对当前在放这首操作 |
| `play_fav` | 「播放我喜欢的歌」 | 无参：播放收藏列表 |
| `ab_search` | 「有没有三体的有声书」 | `keyword`、`narrator`（主播，可选） |
| `ab_play` | 「放三体」「听凡人修仙传」 | `book`、`ep`（集号，**不传 = 接着上次听到的那一集**；从没听过的书才从第 1 集起）、`narrator`；**合集子书可点名**（说「黑暗森林」就播那一部） |
| `ab_next` / `ab_prev` | 「下一集」「上一集」 | 无参：只在有声书语境生效 |
| `ab_resume` | 「继续听上次那本」 | `book` 可空 = 用上次那本；查找顺序 **本地库 → 缓存 → 在线 → 最近集** |
| `prog_addcur` | 「收藏这本书」 | 无参；**toggle** 语义，再调一次即移出「我的节目」 |

**`seek_play` 参数语义**（与 AlphaPi STEM 固件的 `self.stem.seek_play` 一致）

| 调用 | 含义 |
|---|---|
| 不传参数 | 只查：「已播到 7:05，共 14:07，还剩 7:02」 |
| `sec=720` | 跳到绝对 720 秒（第 12 分钟） |
| `delta=30` / `delta=-120` | 快进 30 秒 / 后退 2 分钟 |
| 直播流 | **`durMs<=0` 一律拒绝**并说明原因（电台 `liveStream` 起播瞬间是 false，不能靠它判） |
| 越界 | 钳到片尾前 2 秒，避免拖到结尾直接跳下一集 |

### 2. 灯光 `self.r1light.*`（2 个）

| 工具 | 语音示例 | 参数 |
|---|---|---|
| `ambient` | 「开氛围灯」「调成蓝色」「亮一点」「渐变快点」「关掉氛围灯」 | `on`(on/off)、`mode`(0 官方 / 1 七彩旋转 / 2 七彩 / 3 七彩旋转1 / 4 单色)、`luma`(1~200)、`chroma`(0~100)、`color`(单色模式用) |
| `night` | 「开夜灯」「夜灯只开下面的灯」「夜灯调成暖橙色」「关掉夜灯」 | `on`、`top`(顶部拾音灯)、`amb`(底部氛围灯)、`color`、`luma`(0~100，默认 30)；夜灯期间唤醒/播报灯全部停用 |

### 3. 闹钟 `self.r1alarm.*`（6 个）

| 工具 | 语音示例 | 参数 |
|---|---|---|
| `add` | 「每天早上七点叫我」「周一到周五七点半」「明天七点叫我」 | `hour`、`minute`、`repeat`(once/daily/weekly)、`days`(1~7，可 `1-5`)、`date`(2026-10-27)、`label`；默认随机播一首歌当铃，响铃音量独立、事后自动还原 |
| `list` | 「我有哪些闹钟」 | 无参 |
| `toggle` | 「把七点的闹钟停用」（以后都不响） | `index` 或 `hour`/`minute` 定位；`enabled`(on/off，不传 = 翻转) |
| `dismiss` | 「把七点的闹钟关掉别响了」（**正在响时**） | 只关这一次，明天照响 |
| `del` | 「把七点的闹钟删了」 | `index` 或 `hour`/`minute` |
| `vol` | 「闹钟音量调到 60」 | `v`：20~100，不传 = 只查 |

> 「关闭 / 停用 / 删除」是三件事：响铃中喊「关闭」= `dismiss`（这次别响）、「停用」= `toggle`（以后不响）、
> 「删除」= `del`（彻底没了）。

### 4. 会话 `self.r1session.*`（1 个）

| 工具 | 语音示例 | 行为 |
|---|---|---|
| `quit` | 「退下」「别说了」「安静」「下线」「再见」「不用你了」 | 结束本轮会话：停麦、退出聆听、断连、熄拾音灯，等下次唤醒词。**不要**用 `pause`/`stop` 代替。云端不一定把「退下」映射到工具，本地同时保留了高置信度短语的兜底退出 |

> 同一套入口网页/脚本也能调（便于排查，不用对着音箱喊）：
> `http://<音箱IP>:8080/api/act?op=<工具名>&<参数键>=<值>`，例如
> `/api/act?op=seek_play&sec=300`、`/api/act?op=progress`、`/api/act?op=ab_play&book=三体&ep=2`。
> 中文参数记得 URL 编码。

---

## 项目地址

https://github.com/shj4588/Phicomm_R1_XiaoZhi_Client

配套服务端（媒体库）：https://github.com/shj4588/MyXiaoZhi_MediaServer

---

## 许可

本项目采用 **[PolyForm Noncommercial 1.0.0](LICENSE)**（非商业许可）。

**允许**：自己刷机使用、读源码、改代码、修 bug、给朋友刷、提 PR。
**不允许**：任何商业用途 —— 卖刷好的机器、收费刷机服务、内置进商业产品；
企业或机构内部使用也算商业用途，需另行授权。

### 为什么不用 MIT / AGPL

| 许可 | 挡得住「有人拿这个包刷好机器去卖」吗 |
|---|---|
| MIT / Apache-2.0 | ❌ 完全挡不住 |
| AGPL-3.0 | ❌ 挡不住。他只要附上源码，卖机器完全合法 —— AGPL 只挡「闭源分发」，不挡商业 |
| **PolyForm Noncommercial 1.0.0** | ✅ 商业用途本身就不在授权范围内 |

代价也说清楚：它不是 OSI 认可的开源许可，GitHub 侧栏不会显示徽标（识别为 Other）；
与 GPL / AGPL 不兼容，不能被 GPL 项目合并；想商用必须单独取得授权。

### 范围

- ✅ **本许可覆盖**：`04-build-scripts/` 的构建脚本、补丁脚本、Janus 拼包脚本，
  以及 `cn.workbuddy.r1client` / `cn.workbuddy.r1web` 的 Java 源码与本文档
- ❌ **不覆盖**：`03-stock-rom/`、`02-reverse-smali/`、`05-reverse-docs/` 里的原厂代码与产物
  （版权归斐讯 / 云知声，本项目不主张也不授予任何权利），以及 `javacp/`、`libr1opus.so`
  等第三方组件（各自保留原许可）

第三方组件许可（OkHttp / Okio / Kotlin stdlib / sherpa-onnx = Apache-2.0，
JSON-java = JSON License，libopus = BSD-3-Clause）与上述范围声明见 [NOTICE.md](NOTICE.md)。
**分发自己构建的 APK 时请一并附带该文件**，这是 Apache-2.0 与 BSD-3-Clause 的要求。

### 免责

本项目用 Janus（CVE-2017-13156）签名绕过，让自有代码跑进原厂包的 `platform_app` 域以取得
四麦阵列 HAL。**只用于你本人拥有的设备**，刷机风险自负；不含任何音乐/有声书资源，
也不用于规避付费内容或他人设备的授权校验。

# 红果漫剧助手（LibXposed API 102）

基于 LibXposed API 102 的红果免费漫剧辅助模块，包名 `com.hg.assist`。
适配：红果免费漫剧 **7.2.1.33**（`com.kylin.read`，versionCode `72133`）。
框架：LSPosed 2.2.x / libxposed API 102，作用域仅 `com.kylin.read` 主进程。

## v1.0.11 功能

> v1.0.11 新增金币红包雨活动支持：活动页面发起 `redpacket_rain` 的活动广告任务时，
> 模块不再播放广告，而是直接在后台调用应用自己的 LuckyDog `do_action` 请求完成
> 任务并领取奖励。只有服务端返回成功才向页面回报成功；服务端拒绝时会回报失败，
> 冷却 5 分钟后回退正常广告流程。模块只读取任务状态，不会自动进入活动页或点击界面。

> v1.0.10 修正储金罐等 KMP 任务的失败处理：服务端返回 `10003` / `10009` 时，
> 不再重复调用应用成功回调把界面伪装成成功，而是用应用自己的 KMP 任务仓库
> 原样重发请求；只有服务端 `code=0` 才把成功结果交给应用。重试次数和间隔沿用
> `ad_task_retry_max`、`ad_task_retry_delay_ms`（默认 2 次、3000ms）。
> v1.0.9 的 LuckyCat 发奖重试仍保留，并同样覆盖 10003/10009。

1. **听读赚金币：一个时间段一个时间段自动领取**
   - 前台时约每 4 秒检查一次旧版听读任务管理器（`ggggQ.Ggg9qG`），读取真实任务节点列表；
     不依赖金币页是否返回阅读/听书模块，也不切页、不点界面。
   - 每轮只处理任务列表里第一个未完成节点：
     - 时长没到：只把 `ReadingCache` 补到该节点阈值上方约 1 秒，保存并刷新；
     - 时长已到：调用应用自己的领奖接口领取这一个节点，成功后刷新任务列表，再处理下一段；
     - 节点要求先看广告：停在该节点并记录日志，不越级领取后续节点。
   - 原有缓存偏高时不会压低，避免破坏当天已有进度；跨天后重新开始。
   - 金币页的旧 KMP `read_merge` / `listen_merge` 扫描仍保留作兜底。

2. **每日开宝箱：领取后立即同步界面**
   - 按服务端返回的 `currentTime` / `nextTime` 调度，不再固定等 5 分钟。
   - 宝箱领取已经移到每轮扫描开始前处理，不依赖金币页接口是否成功返回。
   - 领取成功后调用当前 `GoldCoinBoxViewModel.qqqG("auto_treasure")` 重新加载金币页数据，
     同时调用金币服务刷新，宝箱入口、进度和余额会同步更新。
   - 失败会记录返回状态并退避，不会把失败当成功继续刷。

3. **手动看广告：先正常发奖，再自动关闭**
   - 默认 `ad_skip=safe`：广告展示后不再按 2.5 秒强行调用 `closeFragment(true)`。
   - 等应用自身收到 `RewardDisplayImpl.onRewardVerify`（储金罐还会要求该验证）或
     `onVideoComplete` 后，再等待 `ad_verify_grace_ms`（默认 500ms）并自动关闭广告。
   - 不再把“我们主动关闭时 SDK 生成的合成回调”当成真实发奖；广告完成后仍由
     应用自己的请求发奖。若服务端返回 `10003` / `10009`，会真正重发应用请求，
     重试成功才更新状态，不会把失败伪造成到账。
   - 可配置 `ad_speed`（默认 1.0；1.0–2.0 更稳）在广告播放时加速，但仍必须等待真实完成/验证。
   - `force` 只保留为显式测试模式，提前关闭拿不到奖励的任务会被记入持久化的
     `skip-safe=false`，以后自动恢复正常播放；储金罐始终不提前强关。
   - 默认 `ad_skip=safe`，旧配置里的 `auto` 也按安全模式解释；`off` 完全不自动关闭。

4. **金币红包雨：静默完成活动任务**
   - 同时监听活动广告桥接 `luckydogShowActivityRewardVideoAd` 和普通激励广告桥接
     `luckycatShowRewardVideoAd`，只处理 `task_key` 含 `redpacket_rain` 的调用。
   - 从应用传给桥接的参数读取 `group`、`task_id`、`token`，走应用自己的
     `LuckyDog do_action` 接口完成活动任务并领取奖励，不展示广告。
   - 只有服务端成功才向页面返回成功；失败会返回失败并记录原始错误码，冷却
     `redpacket_silent_cooldown_ms`（默认 5 分钟）后自动回退正常广告。
   - 读取并记录福利页 tabs、`redpacket_rain` 任务状态和第二楼返回数据，便于排查。

5. **其他原有功能**
   - 短视频任务、每日阅读挑战、每日签到、页面任务模块扫描仍按应用自己的接口领取。
   - 自动领取已被服务端标记为「待领取」的短视频节点、阅读/听书合并节点、
     阅读挑战节点、组队/混合任务节点。
   - 不点击、不滑动、不遍历或修改视图，不自动打开广告，不切页。

## 不做什么

- 不自动完成需要真实离开当前视频页去「逛页面/下载/邀请」的操作。
- 不自动打开广告；除金币红包雨的 `redpacket_rain` 活动任务外，激励广告仍由你手动点。
- 不自动进入福利页/活动页；金币红包雨要在应用已经发起对应桥接调用时才能静默完成。
- 金币红包雨做不了页面内需要真实点击、分享或下载的其它任务。
- 不伪造金币余额、不伪造广告回调，也不把重试失败伪装成成功。
- 储金罐「直接领取」需要动态的 `collect_amount`，当前版本不自动领取，避免猜错金额。

## 安装

1. 设备已安装并启用 LSPosed 2.2.x、Zygisk/对应 Root 方案。
2. 安装 `红果漫剧助手-v1.0.11.apk`（覆盖旧版即可）。
3. 打开 LSPosed 管理器 → 模块 → 启用「红果漫剧助手」。
4. 作用域只勾选「红果免费漫剧」（`com.kylin.read`）。
5. 强行停止红果后重新打开，正常刷视频即可。

首次打开后约 8–12 秒开始检查，之后听读约每 4 秒检查，页面扫描仍约每 65 秒一次。
更新安装后如果模块没立即生效，强行停止红果再打开，或重启一次手机。

## 日志排查

默认只写以下位置，不会往公共存储目录写日志：

- LSPosed 管理器 → 日志，筛选标签 `HgAssist`（通过 libxposed 的 `log()` 上报）。
- 应用外置目录：`/sdcard/Android/data/com.kylin.read/files/hgassist.log`。
- Root 下可看目标应用私有文件：`/data/data/com.kylin.read/files/hgassist.log`
  （超过 512KB 自动轮转为 `.1`）。

需要在手机文件管理里直接查看时，在配置里加 `log_public=1`，会额外写
`/sdcard/Download/HgAssist/hgassist.log`（没有存储权限时改用 MediaStore）。
该目录其他有存储权限的应用也能读取，排查完建议关掉并删除日志。

默认日志不包含服务端原始响应和请求体。需要排查时加 `log_verbose=1`
（强行停止红果后重新打开生效），会额外输出原始响应/请求体，并启用
`RP tabs` / `RP task` / `RP secondfloor` / `RP notify` / `RP do_action`、
`TASK data` 等诊断日志。这些内容可能含账号相关数据，分享日志前请先检查。

关键日志：

| 日志 | 含义 |
|---|---|
| `BOOT app=com.kylin.read` | 模块已注入主进程并拿到 Application |
| `BOOT app=... log=...` | 日志路径已确定（`private-only` 表示未开启公共日志） |
| `SEG loop scheduled` | 听读分段领取循环已启动 |
| `SEG task id=... safe=.. coin=.. completed=.. auto=..` | 读取到一段听读任务节点 |
| `SEG advance ... current=.. target=.. after=..` | 本地时长已只补到下一段阈值 |
| `SEG claim key=... coin=...` / `SEG claim ok ...` | 正在领取/已领取该段 |
| `SEG blocked ad key=...` | 该节点需要先看广告，队列已暂停 |
| `SEG all done` / `SEG list empty` | 当前任务列表已无未完成节点/列表为空 |
| `CLAIM treasure result => ...` / `CLAIM treasure next in ...` | 宝箱服务端返回与下一次调度 |
| `PAGE ui refresh requested reason=auto_treasure` | 宝箱领取后已请求金币页重新加载 |
| `AD shown` / `AD natural reward-verified` / `AD natural video-complete` | 广告真实展示/真实发奖验证/真实完成 |
| `AD close-after-verify armed` / `AD auto-closed reason=after-verify` | 发奖/完成后自动关闭广告 |
| `AD wait-verify` / `AD force-close disabled` | 还在等应用自身验证/该任务禁止提前强关 |
| `AD skip-safe taskKey=... -> false` | 提前关闭导致无奖励，已禁用该任务以后强关 |
| `TASK raw url=... code=... msg=... data=...` | KMP `task/done` 原始服务端返回 |
| `AD piggy callback success` / `TASK data key=...` | 存钱罐广告成功回调及奖励数据 |
| `AD settle wait where=... url=... wait=...` | 广告完成后正在等待服务端落账再发领奖请求 |
| `TASK retry wait n=... url=... code=...` | KMP 任务返回 10003/10009，等待后真实重发 |
| `TASK retry response n=... code=... url=...` | KMP 任务重发后的服务端返回码 |
| `AD task retry wait n=...` / `AD task retry response n=...` | LuckyCat 领奖请求返回 10003/10009 时重发 |
| `AD natural reward-verified ... ok=... type=... stage=... custom=... source=...` | 广告发奖校验结果明细 |
| `TREASURE raw response code=... msg=... data=...` | 宝箱领取的服务端原始返回 |
| `RP bridge activity/reward ...` / `RP silent start ...` | 红包雨活动广告桥接参数与静默任务开始 |
| `RP silent ok/failed code=... msg=... data=...` | 红包雨 `do_action` 的真实服务端结果 |
| `RP do_action tokenLen=... extra=... params=...` | LuckyDog 任务动作请求 |
| `RP tabs=...` / `RP task ...` | 福利页标签和 `redpacket_rain` 任务当前状态 |
| `RP secondfloor=...` / `RP notify reward=...` | 第二楼页面返回及页面奖励通知 |
| `HOOK not found ...` / `HOOK fail ...` | 目标版本可能已变化，需要按新 APK 适配 |

如果完全没有 `HgAssist` 日志：先确认模块已启用、作用域包含 `com.kylin.read`，再强行停止红果重新打开。

可选配置 `/sdcard/Download/HgAssist/hgassist.conf`（不存在则用默认值）：

```ini
ad_skip=safe                # safe/auto=完成后关闭，force=提前强关，off=不自动关
ad_skip_delay_ms=2500       # 仅 force 使用
ad_speed=1.0                # 广告加速，建议不超过 2.0
ad_verify_grace_ms=500      # 收到验证后等待多久再关闭
ad_reward_settle_ms=3000    # 广告自然完成后等待服务端落账再发领奖请求
ad_task_retry_max=2         # 广告/KMP 任务返回 10003/10009 时的真实重试次数
ad_task_retry_delay_ms=3000 # 广告任务重试间隔
redpacket_silent=1          # 1=金币红包雨活动广告任务静默完成；0=不拦截
redpacket_silent_cooldown_ms=300000 # 静默失败后多久回退正常广告

read_segment_claim=1        # 1=逐段完成并领取；0=恢复旧的整段灌满
read_segment_margin_ms=1000 # 补到阈值以上的余量
read_claim_pause_ms=1500    # 每段领取后的等待
read_claim_retry_max_ms=60000
read_segment_max_ms=0       # 0=按任务列表，不额外限制总时长

read_boost=1                # 仅 read_segment_claim=0 时使用
read_boost_target_ms=3600000

log_public=0                # 1=额外写公共日志 /sdcard/Download/HgAssist/hgassist.log
log_verbose=0               # 1=输出原始响应/请求体并启用诊断 hook（需重启红果）
```

## 构建

需要 JDK 17+、Android build-tools（`aapt`、`zipalign`、`apksigner`）、`python3`，以及：

```sh
export ANDROID_SDK_ROOT=/path/to/android-sdk   # 默认使用 platforms/android-35/android.jar
export LIBXPOSED_JAR=/path/to/libxposed-api-classes.jar
export D8=/path/to/r8-9.6.3.jar
# 可选：export ANDROID_JAR=... AAPT_JAR=...
sh build.sh hongguo-assist-v1.0.11
# 产物: build/hongguo-assist-v1.0.11.apk
```

默认会生成本地调试用 keystore（口令 `android`），仅用于自己测试。
正式发布请自备签名：设置 `KEYSTORE`、`KEY_ALIAS`、`KEYSTORE_PASS`、`KEY_PASS`。

源码入口：`src/com/hg/assist/HgModule.java`。

## 风险说明

模块只调用红果自身的领奖接口、任务接口和广告完成回调，不伪造金币余额；服务端仍可能按账号、风控和每日上限拒发。该类自动化可能触发账号风控，请自行评估。

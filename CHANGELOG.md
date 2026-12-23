# 变更记录

## 未发布

- 公共日志 `/sdcard/Download/HgAssist/hgassist.log` 改为默认关闭，需配置 `log_public=1` 开启；
  配置与日志目录改名为 `HgAssist`（旧目录下的 `hgassist.conf` 需要手动移动）。
- 新增 `log_verbose`（默认 0）：原始响应/请求体日志和红包雨、任务数据等诊断 hook 只在开启后输出。
- `build.sh` 不再写死本机路径，改用 `ANDROID_JAR`、`LIBXPOSED_JAR`、`D8` 等环境变量，
  签名参数可通过 `KEYSTORE`、`KEY_ALIAS`、`KEYSTORE_PASS`、`KEY_PASS` 覆盖。
- 清理未使用的常量、字段和导入，修正红包雨线程名。

## v1.0.11

- 新增「金币红包雨」活动支持：监听 `luckydogShowActivityRewardVideoAd`、
  `luckycatShowRewardVideoAd` 两个活动广告桥接；对 `task_key` 含
  `redpacket_rain` 的调用，不播放广告，直接用页面传入的 `token`、`group`、
  `task_id` 调用应用自己的 LuckyDog `do_action` 接口完成任务并领取奖励。
- 只有 `do_action` 成功才向页面回报成功；失败会回报失败并记录服务端错误，
  默认冷却 5 分钟后回退正常广告。配置 `redpacket_silent`、
  `redpacket_silent_cooldown_ms`。
- 新增福利页 tabs、`redpacket_rain` 任务状态、第二楼返回数据和奖励通知日志，
  方便确认活动任务字段。
- 不自动进入福利页或活动页，不点击界面；只在应用已经发起对应活动桥接调用时生效。

## v1.0.10

- 修正储金罐 KMP 任务失败时的假成功：删除 v1.0.8 的“重新调用应用成功回调”
  逻辑，不再把服务端 `10003` 显示成成功。
- 新增 KMP 任务真实重试：`TaskDoneDataRepository` 的 `task/done/...` 请求返回
  `10003` 或 `10009` 时，按 `ad_task_retry_max`（默认 2 次）和
  `ad_task_retry_delay_ms`（默认 3000ms）用应用自己的仓库方法重发同一请求；
  只有重试返回 `code=0` 才把成功结果交给应用，否则保留原始失败。
- v1.0.9 的 LuckyCat `/task/done/excitation_ad_*`、`/task/done/sleep_ad`
  重试保留，并扩大到 10003/10009。
- 日志新增 `TASK retry wait n=... url=... code=...` 和
  `TASK retry response n=... code=... url=...`。
- 移除不再使用的 `ad_piggy_retry_max`、`ad_piggy_retry_delay_ms` 配置项。

## v1.0.9

- 看广告后的广告任务发奖（`/task/done/excitation_ad_*`、`/task/done/sleep_ad`）
  返回 `10009` 时，自动重发同一个应用请求：默认最多 2 次、间隔 3000ms，
  可通过 `ad_task_retry_max`、`ad_task_retry_delay_ms` 调整。
- 只有服务端返回非 0 错误才重试，成功发奖不会重试；重试仍由应用自己的
  `LuckyCatConfigManager.executePost` 发出，不伪造奖励。
- 日志新增 `AD task retry wait n=...`、`AD task retry response n=...`。
- 听读逐段领取、宝箱自动领取、储金罐直接领取逻辑不变。

## v1.0.8

- 广告领奖增加 `ad_reward_settle_ms`（默认 3000ms）等待：在广告自然验证/完成/关闭后，
  延迟对 `piggy_bank_save_coin`、`excitation_ad_treasure_box` 等发奖请求，避开广告
  服务端尚未落账时的 10003/10009。
- 储金罐 `piggy_bank_save_coin` 失败时，按 `ad_piggy_retry_max`（默认 2 次）和
  `ad_piggy_retry_delay_ms`（默认 3000ms）重新调用应用自己的广告成功回调，再走原
  领奖流程；只在服务端返回非 0 时重试，避免重复发奖。
- `AD natural reward-verified` 现在打印实际校验结果（来源、奖励类型、奖励阶段、
  自定义奖励类型、是否更多激励），可直接判断广告是否真的被判定为有效。
- 宝箱领取新增 `TREASURE raw response code=... msg=... data=...`，失败的 null
  返回不再无迹可查。
- 听读逐段领取与宝箱自动领取逻辑保持不变。

## v1.0.7

- 听读赚金币改为逐段领取：新增旧版任务管理器 `ggggQ.Ggg9qG` 的 `GQQ6qq()` /
  `qQ6gg9()` 链路，按任务列表顺序一次只补一个时间段、领取一个节点，成功后刷新
  任务列表并继续下一段。达到阈值前不再一次性灌满 60 分钟。
- 听读时长按任务类型写入 `readingTime` 与 `pureReadTime`/`audioTime`，已有偏高缓存
  不主动下调；任务要求先看广告时停在该节点，不越级领取。
- 宝箱检查移到每轮扫描开始前，不再依赖金币页接口返回；宝箱领取后通过当前
  `GoldCoinBoxViewModel.qqqG("auto_treasure")` 和金币服务刷新界面。
- 广告默认改为 `ad_skip=safe`：等待应用自身 `onRewardVerify` / `onVideoComplete`
  后再自动关闭，不再在展示后 2.5 秒强制 `closeFragment(true)`。储金罐必须等到真实
  发奖验证，修复 `piggy_bank_save_coin` 返回 10003 没有奖励的问题。
- `ad_skip=auto` 也按安全模式解释；`force` 仅保留为显式测试模式，且跳过验证失败的任务
  会持久化 `skip-safe=false`。新增 `ad_speed`、`ad_verify_grace_ms` 等配置。
- 新增 `SEG task`、`SEG advance`、`SEG claim ok`、`AD natural reward-verified`、
  `AD natural video-complete`、`AD close-after-verify` 等诊断日志。

## v1.0.6

- 听读任务：修正金币页入口为 `reader`/`listen_page`/`video`；每次前台扫描通过
  `Ggg9qG.GQ6gq()` 提高 `ReadingCache.pureReadTime`/`audioTime`（默认目标 60 分钟），
  让「听读赚金币」节点在后台变为可领取，再调用红果自身 `read_merge`/`listen_merge` 领奖。
- 开宝箱：改用服务端返回的 `next_time - current_time` 调度下一次领取，不再固定等 5 分钟；
  领取后通过 `refreshBoxView("time_change")` 刷新界面，并记录金币余额变化。
- 广告：自动关闭前增加 `RewardDisplayImpl.onAdShow` 等事件日志；只有服务端领奖成功才把该
  广告任务保留为可跳过，失败则标记 `skip-safe=false`，后续同任务恢复正常播放，避免跳过丢奖。
- 新增 `/sdcard/Download/HgAssist/hgassist.conf` 可选配置：`ad_skip=auto|force|off` 等。
- 新增听读与领奖后的金币余额日志，便于核对是否实际到账。

## v1.0.5

- 撤销 v1.0.4 的提前发奖请求：实测该请求固定被服务端返回 10009，广告也被延迟。
- 手动点广告后先让广告真实启动，在广告视频首帧渲染 500ms 后调用激励视频容器自己的
  `ExcitingVideoFragment.closeFragment(true)`，等于按了广告的「关闭并领奖」按钮。
- 该路径会执行 `executeReward()` 并关闭广告 Activity，再走红果原有的发奖请求；
  不再伪造或跳过广告流程本身。
- 如果首帧回调没有出现，广告启动 6 秒后仍会自动关闭，避免卡在广告页。
- 日志新增 `AD auto-skip armed`、`AD first-frame`、`AD auto-skipped` 便于验证。

## v1.0.4

- 修复手动广告拦截导致「广告无法播放、奖励领取失败」的问题。
- 不再直接触发广告完成回调；先调用红果真实的奖励网关
  `ggggQ.Ggg9qG.GQQG(taskKey, {from,position,page_name,task_name}, callback)`。
- 奖励网关成功后，再用真实回调参数 `z=false` 通知页面并刷新任务数据。
- 奖励网关失败（例如服务端要求真实观看）时，自动放行并播放真实广告，广告奖励链路保持原样。
- 保留发奖请求/响应、广告回调等诊断日志，方便继续定位。

## v1.0.3

- 金币页扫描依次轮询 `video`、`read`、`listen` 三个 position，读取阅读/听书任务模块；
  再按服务端状态自动领取。
- 广告桥接日志改为输出真实 `amount` 和 `needReward` 参数。
- 新增 `task/done/` 请求与响应日志，验证广告发奖接口结果。
- 新增存钱罐广告回调、任务完成数据协程返回结果日志，确认存钱罐奖励到账。

## v1.0.2

- 修复金币页扫描时 `subPosition` 传 null 导致的 NPE；空值改为空串。
- 广告快速完成链路增加 `onSuccess` / `onFailed` 日志，确认红果自身发奖接口是否成功。

## v1.0.1

- 日志新增公开输出：`/sdcard/Download/HgAssist/hgassist.log`（直写失败时走 MediaStore）。
- 同时写应用外置目录与私有目录，并通过 libxposed `log()` 上报，LSPosed 模块日志可见。
- 新增 `onPackageLoaded` 注入日志，便于判断模块是否进入进程。
- 新增混合任务（mix task）待领取节点自动调用 `mix_task_collect`。

## v1.0.0

- 新建 `com.hg.assist` 工程与签名。
- 新写 API 102 入口、前台跟踪、金币页扫描器、领奖调用和广告快速完成逻辑。
- 支持：手动广告秒完成、金币页待领取节点自动领取、阅读/听书/短视频节点、
  每日阅读挑战、每日签到、宝箱。

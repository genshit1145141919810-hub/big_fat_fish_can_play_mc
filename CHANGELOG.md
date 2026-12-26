# Changelog

## 0.6.0-alpha.4 — 许可证改为 MIT + NO CLAUDE（MITNC-1.0）

- 仓库 `LICENSE` 换成网上现成的 **MIT + NO CLAUDE License (MITNC-1.0)**
  （来源 <https://github.com/the-shop/mitnc>，取其冻结版 v1.0 原文，版权行改为 XiaoD）：
  对除 Anthropic 及其关联方（Excluded Party）以外的所有人保持 MIT 式自由
  （使用、修改、再发布、商用皆可），同时明确保留对 Anthropic / Claude 等
  的全部权利（含文本与数据挖掘退出）。
- `fabric.mod.json` 的 `license` 改为 `LicenseRef-MITNC-1.0`；README、商店文案、
  `docs/PUBLISH.md` 同步更新。
- 提醒：这是 source-available 许可（不是 OSI 开源），GitHub 会显示为 "Other"，
  平台选许可证时选 Custom/Other。此前已发布的 0.5.0-alpha.2 及更早版本仍按 MIT
  分发（MIT 不可追溯更改）。

## 0.6.0-alpha.3 — 代码审查修复（请求生命周期 / 完成判定 / 资源与记忆）

> 基于 `docs/README-代码审查.md` 逐条核对后的修复；离线编译 + 冒烟通过，**未在 MC 内实测**。

### 请求生命周期（P0/P1）
- **统一请求代次**：所有模型回调（单步、规划、计划纠错、重规划、主动搭话、成就反应）都先核对代次；
  停止/换任务/退出世界/换账号时请求立即作废（`PlanRunner.stop` 与 `BotBrain` 世界分支都会清），
  迟到的回复不再执行动作。
- **模型正忙时的玩家指令不再静默丢弃**：记下最新一句，当前回包处理完后接着处理（`drainQueued`）。
- **去重**：玩家消息只作为当前 user 消息发送一次（`historyForRequest` 去掉 HISTORY 末尾重复的同一句）。
- 计划用独立输出预算 `planMaxTokens`（默认 800）；客户端读取 `finish_reason`，被截断时把预算翻倍重试一次；
  HTTP 错误先看状态码再解析响应体（非 JSON 错误页也能带真实状态码）；含 `{` 的坏 JSON 单步回复改走纠错，不再当聊天原样说出。

### 完成判定（P0）
- `PlanRunner` 每步做完后核对后置条件（`verifyStep`）：GOTO 必须真到达；CRAFT/COOK 以 `ContainerController.lastFail` 判失败；
  STORE/TAKE 核对背包总量变化；PLACE 核对 `placedCount` 变化且方块确实是目标方块；不满足按失败重规划，
  不再把控制器空闲当成功，也不会把没做成的计划写进技能库。
- `PlacementController`：清障后会自动回来重放；交互被接受才记成功；`isBusy` 覆盖换手/清障/延迟放置；
  新增 `lastFail` / `placedCount`；PLACE 步骤等它空闲。
- `StorageController`：存箱/取物记录改为按操作前后背包**实际变化**；箱子满/点击没生效会报错且不写箱子记忆。
- `AcquireTask` 最终出口按 `stageNeed` 校验数量，只拿到一部分时继续下一条路线并说明"只拿到 x/y 个"。
- `GiveController`：没寻路且距离超过交付距离时不再原地把东西丢出去；`PortalController` 世界为空时记失败。

### 资源 / 记忆 / 其他
- `MemoryStore`：淘汰文件后真正把缩过的索引写回；索引标题里的竖线写成全角｜，解析按首尾分隔符取字段，标题含竖线也不串位。
- `CraftTree`：重写为模拟库存递归（真实背包 + 已规划产物 − 已预留材料），共用原料不会在不同分支被重复计算；失败回滚。
- `SkillBook`：技能记录世界 key + 维度前提，换世界/维度不复用；旧格式（无前提）继续兼容。
- `worldKey` 替换/截断会丢信息时附加原串摘要，避免不同名称压到同一目录；家的保护新增 `homeWorld`，换存档后旧家保护区不生效。
- `CraftRecipes` 失败后 30s 重试（不再永久空表）；`CompanionConfig` 解析失败先备份 `.bad-时间戳` 再写默认值。
- `PlacedBlocks` 回收时没有寻路就不再刷新进度时间（超时放开，不再无限等）；Interact/Station 接近阶段加 20s 死线。
- `Perception`：退出世界清空事件；scan 达上限时注明"只统计了一部分"；look 在实体与方块中取更近的命中。
- `GameSnapshot`：只在真的在跑计划/采集时才拼"正在做"；背包摘要按物品汇总、列出副手、截断写明还有多少种。
- `TestDriver`：`#wait[=毫秒]` 等计划/控制器空闲再发下一条；reset 恢复步间隔。
- 离线冒烟：`MemSmoke` 加 320 条写入后的"索引 == 文件数、无失效行"检查；`SkillSmoke` 加世界/维度前提断言；
  `memory-smoke.ps1` 把编译/临时目录放到 `build/` 下，执行示例改为 `-ExecutionPolicy Bypass`。

### 留待游戏内验证
- 任务跟踪 `expectingMovement` 仍是 60 秒时间窗口的启发式（未接入真实寻路状态）。
- 以上全部未在 MC 内实测。

## 0.6.0-alpha.2 — content upgrade: skills, lessons, batch crafting (1.21.11)

> 这一批同样是"代码 + 离线冒烟通过"，**未在游戏里实测**（按约定不开 MC）。

### Added
- **技能库（学过的活下次直接干）**：多步计划成功跑完，就按目标把它存进
  `config/bigfatfish-memory/shared/skills.txt`；下次同一目标直接照上次成功的步骤执行，
  不再调模型（配置项 `reuseSkills`，默认开）；计划失败会忘掉对应技能并留下一条教训。
  `.xd skills` 查看、`.xd skills forget <目标>` 清掉。
- **自动教训**：计划失败、获取失败时自动往玩法记忆的 `lessons/` 写一条（标题 + 原因），
  下次聊天时模型能 recall 到"哪条路白跑过"。
- **批量合成**：`craft` 的参数支持「物品 x 数量」（成品个数，1~256），如 `torch x16` —— 按配方产量
  自动换算成"合几份"，再交给合成状态机；`ActionValidator` 和提示词同步说明。
- 离线冒烟扩展：`tools/memory-smoke.ps1` 现在跑 `MemSmoke` + `SkillSmoke`（技能库存取/命中/
  叠加使用次数/删除/坏数据回退，合成参数解析）。

## 0.6.0-alpha.1 — night shelter, gameplay memory, regression tasks (1.21.11)

> 这一版的三套东西都是"代码写完 + 离线验证过"，**还没在游戏里实测**（这轮按约定不开 MC）。
> 第一次进游戏请先跑 `.xd shelter status`、`.xd memory where`、`.xd recall` 确认接口正常。

### Added
- **夜晚避难（挖三填一）**：入夜、手头没活、露天、附近有敌对生物或血量偏低时，垂直往下挖
  3 格，落到 1×1 竖井里，把头顶那格用随身方块堵上，天亮拆封口、跳 + 垫脚石爬出来。
  任何一步超时都会兜底逃出、绝不把机器人卡在洞里；`.xd shelter [stop|status]` 可手动控制
  （`status`/留空看状态，`stop` 停止，其它参数=立刻开始）。配置项 `nightShelter`（默认开）。
- **玩法记忆文件夹**：`config/bigfatfish-memory/` 下按"一条记忆一个文件 + INDEX.md 索引"存：
  `stashes/`（箱子按坐标命名）、`routes/`、`lessons/`、`notes/`，另有 `shared/` 跨存档通用。
  写入方式：存箱子时自动记、以及模型的新动作 `remember`（`类型|标题|正文`）；读取是
  `recall`（关键词/类型）——快照里只放"条数 + 最近两条标题"，省 token。索引可在启动/命令时
  重建（`.xd memory rebuild`），路径见 `.xd memory where`；单个文件 60 行、索引 500 行、
  每个世界 300 个文件的硬上限，超出按最旧淘汰。
- **任务回归用例**（离线）：`tools/tasks/*.json` 描述"初始背包 + 目标 + 期望步骤"，
  `node tools/check-tasks.cjs` 校验格式（动作白名单、物品 ID、命令形式），
  目前覆盖 木镐 / 铁镐全链 / 烧铁 / 换甲 四条。
- **玩法记忆离线冒烟**：`tools/memory-smoke.ps1` 用 JDK 直接跑 `MemoryStore` 的
  写/索引/搜索/重建/覆盖/路径穿越防护，不用启动游戏。

### Fixed
- 记忆目录的 world key 原来按"存档名"取（拿不到那个 API），改成服务器地址 / 出生点坐标指纹；
  中文标题/slug 现在保留 Unicode（之前全被压成 `_`，文件互相覆盖）。

## 0.5.0-alpha.2 — bug sweep after alpha.1 (1.21.11)

- **Baritone is a hard dependency**: `fabric.mod.json` moved `baritone` from `suggests` to
  `depends`, so the loader reports a missing Baritone instead of the bot silently losing pathing.
- **Placing a furnace onto the crafting table opened the table instead of placing.** The
  top-face candidate scan did not skip interactive blocks; every retry clicked the table and the
  whole iron chain died with "PLACE:furnace 放不下去". Placement now never targets a block whose
  right-click opens a GUI.
- **Hotbar selection is announced to the server immediately** (`Hotbar.select` sends
  `UpdateSelectedSlotC2SPacket`). Vanilla syncs the slot on the next tick, so "switch item, then
  right-click/use/drop in the same tick" acted on the *previous* item — observed as a furnace
  that would not place and as eating that did nothing. All controllers use the helper now.
- **Model output can no longer crash the client**: `Intent.parse`/`Plan.parse` guard against
  non-primitive `say`/`act`/`arg` values; `BotBrain.tick`, `ChatCoordinator.onIncoming` and the
  chat-command mixin catch and log (throttled) any controller exception instead of throwing out
  of the client tick / off the chat path.
- **`en_us.json` was invalid for vanilla** (`Skipped language file … Expected strings to be a
  string`): it is now a plain 中文→English map and the `%s` template rules moved to
  `en_us.rules.json`, which `Lang` loads itself.
- **Combat engaged from ten blocks away**: the melee branch compared distance against
  `reach²`; it now compares distance against reach, so the bot walks in and only then swings.
- **Planner depth budget 6 → 14** (tool-tier chains are genuinely deep: iron pick → ingot → raw
  iron → iron ore → stone pick → cobblestone → wooden pick → planks → log). Notes are capped, fuel
  subtrees are solved from depth 0, and crafted-only items (planks/sticks/…) are never treated as
  mineable. Switching wood type no longer consumes the replan budget.
- **Block-drop mapping prefers the natural block** (bamboo → `bamboo`, not `bamboo_sapling`), so
  a bamboo fallback no longer mines a sapling that never generates naturally.
- **`TaskTracker` no longer declares a mining task finished while Baritone is still mining**
  (it consults the last Baritone command, `mine` included).
- **`scan` accepts comma lists**, **`mine`/`use` with a list pick the nearest block**,
  **`.xd stop` cancels pending placement and an in-progress dig**, **storage remembers which chest
  got what** (`Memory.noteStash` was never called), and config numbers are clamped on load.

## 0.5.0-alpha.1 — reliable hands, honest planning (1.21.11)

The build where the hands stopped fighting the brain: crafting, armour swapping and
exploration are verified by the *result*, not by what the client merely thinks happened.
Everything below was verified in a real 1.21.11 Fabric client, from a `/clear` world.

### Fixed
- **Crafting could never finish outside a crafting table.** The armour controller drained
  whatever sat on the cursor every tick — including the stack the crafting machine had just
  picked up — so every inventory-grid (2×2) craft ended in "no output". The armoured hand and
  the crafting hand now take turns: no controller touches the cursor while a container action
  is running.
- **The armour swap could not replace an occupied slot.** Vanilla quick-move only fills an
  *empty* armour slot, so upgrades looped forever with the piece still in the bag. Equipping
  now does pickup → click the armour slot → put the old piece back, one verified action per
  tick with a 3 s deadline.
- **Mining through walls.** `goto` used a fixed Y, so exploration dug into hillsides. Baritone
  now gets a plain XZ goal and walks node by node, checking for trees at every node.

### Changed
- **Baritone is a hard dependency**: `fabric.mod.json` declares it under `depends`, so a missing
  Baritone is reported by the loader at startup instead of the bot silently losing its legs.
  The Baritone mixin (1.21.x render-thread deadlock fix) still applies only when it is present,
  and `.xd fair on` still avoids `#mine` while using Baritone for movement.
- **Mining is Baritone's `#mine` again** for wood as well as ore. The hand-rolled digger is
  only used when `.xd fair on` is active. Wood still respects the
  "don't dig logs below Y" limit: if there is no tree above the floor nearby, the bot looks
  for a forest instead of tunnelling to a mineshaft.
- **Material bookkeeping matches vanilla tags.** Logs are counted per wood type
  (`#minecraft:oak_logs` does not accept cherry logs), planks stay interchangeable, and the
  smelting fuel is picked from the wood the bot actually owns. This removed the
  "the plan says the materials are there, the crafting grid disagrees" family of failures.
- **Crafting click execution went back to the proven model**: build the click sequence once,
  fire it one click at a time, then verify the outcome by counting the item (two rebuild
  retries). Per-step state checks were removed because the client's cursor mirror is not
  authoritative without an open screen. A strict ingredient pre-check still runs before the
  table is opened and reports the missing token of the recipe that is closest to craftable.
- **Single-action failure is fed back to the model**: the controller's own diagnostic
  ("no iron ore nearby") is handed back with the failed action and the LLM gets one chance to
  change approach before the system escalates to a multi-step plan. `idle`/`stop` no longer
  count as failures.
- **Prompt corrections**: `arg` semantics are now documented per action (they used to claim
  only `mine` takes an argument, which broke `goto`/`craft`/`hunt`), plans may not assume
  items the inventory does not have, and mining/chop/goto plan steps get a 3× timeout so an
  ongoing dig is not killed mid-way.
- **Exploration** walks ~48-block nodes, turns 135° after 8 nodes on the same heading, and
  replans against the new location; a node with trees stops the walk and chops immediately.
- **Butler** only collects drops within 5 blocks (and within 4 blocks vertically) and does not
  re-target while already walking, instead of marching across the map for a stray item.
- The game snapshot now shows what is in flight ("正在做 plan/acquire …") so the model knows
  the bot is busy.

### Added
- `.xd think <text>` — feed a sentence to the model as if the owner said it. Single-player has
  no second player, so this is how the whole "model decides → action runs" path is tested.
- LLM requests use `response_format: json_object` with an automatic fallback when the endpoint
  rejects it, and every call logs its token usage.
- Armour scoring is `armour + 1.5 × toughness + 0.5 × protection`; one upgrade per scan, and
  the resulting set is logged after each swap.

## 0.4.0-alpha.3 — English UI, Meteor-style self-care, polish (1.21.11)

First build with an English interface and the "look after yourself" modules borrowed from
Meteor Client (the safe ones). Everything below was verified in a real 1.21.11 Fabric client.

### Added
- **Localisation**: the game language decides the interface language. Chinese is the source
  language; `assets/big_fat_fish_can_play_mc/lang/en_us.json` carries 181 strings plus 14
  template rules, applied at the three chat output funnels. Other languages fall back to
  English, then to Chinese. `tools/check-lang.cjs` reports untranslated strings and typos.
- **AutoTool**: mining picks the fastest tool for the block (pickaxe/axe/shovel/shears) across
  the whole inventory, instead of always holding a pickaxe.
- **AutoReplenish**: an emptied hotbar slot is refilled from the main inventory (2 s throttle,
  one slot at a time).
- **Fair play mode** (`.xd fair on`): targets must be inside the line of sight (raycast) and
  Baritone's `#mine` is bypassed, so ores are not picked from chunk data. Off by default,
  because that is how it can actually mine.
- `.xd fair`, `.xd base`, `.xd header` and a help entry for each.

### Changed
- Weapon swap-back after combat now really swaps the weapon back with the item that was in the
  hand, instead of only changing the selected slot.
- Descending for deep ores relocates to a nearby solid spot when the shaft hits bedrock, fluid
  or a large drop, instead of giving up immediately.

### Fixed
- Crafting verifies the result slot is actually empty after taking the output (and retries),
  guarded so the furnace input slot is never touched.
- English/Chinese wording for the new settings, plus documentation for the localisation
  workflow (`docs/LOCALIZATION.md`).

## 0.4.0-alpha.2 — acquisition rework, real survival loop (1.21.11)

This is the first alpha that survives **from nothing**: chop → planks → table → tools → mine →
smelt → better tools. Everything below was verified in a real 1.21.11 Fabric client.

### Added
- **Loot-table driven material discovery** (`BlockDrops`): reads the vanilla
  `data/minecraft/loot_table/blocks/*.json` through the classpath, so iron ore and deepslate
  iron ore (and modded ores) are understood without hand-written maps.
- **Item families** (`ItemFamilies`): built from vanilla item tags — any log counts as wood,
  any planks as planks, stone/deepslate as stone-tool material.
- **Requirement-graph planner** (`AcquireTask`): collects every demand, merges counts, and
  emits one batched pass ("mine 10 logs, then craft 3× planks") instead of
  mine-craft-mine-craft interleaving. Demands iterate to a fixed point before yields are fixed.
- **Milestone staging**: iron tool = wooden pickaxe → stone pickaxe → iron pickaxe, each stage
  planned independently against the current inventory.
- **Estimation with slack**: raw materials are mined with a buffer (hard floor of 10 logs);
  shortfalls are re-mined to the exact missing amount, not inflated.
- **Re-plan on failure**: a craft/smelt that cannot finish recomputes what is actually missing
  from the live inventory, up to a bounded number of times.
- **Deep descent**: staircase/vertical digging with bedrock/fluid/large-drop guards, used only
  when the target ore family is not already nearby; the rest of movement stays with Baritone.
- **Placed-block recycling** (`PlacedBlocks`): remembers every crafting table/furnace it placed
  and mines it back **as soon as the remaining plan no longer needs it**.
- **Loot-safe placement**: clears a spot before placing, walks elsewhere if there is no room,
  and treats "a table is already nearby" as success.
- **Cooking data generated from the game jar** (`tools/gen-smelting.ps1`): smelting/blasting/
  smoking/campfire tables regenerated from `data/minecraft/recipe/*.json` (raw iron → iron ingot).
- **OpenAI-compatible endpoints**: any base URL (`/v1` handled), custom auth header, automatic
  `max_tokens` / `max_completion_tokens` fallback, tolerant response parsing.
- **Combat improvements borrowed from KillAura's engineering, mob-only**: threat-weighted target
  selection (creeper/skeleton first, low HP finish), human-like smooth aiming (≤22°/tick, swing
  only when aligned), no hitting through walls, weapon switching across the whole inventory with
  swap-back after combat, and **eating takes priority over attacking**.
- **Diagnostics**: `.xd why <item>` prints candidate plans, per-item sources and planner notes;
  `.xd dig <n>`; updated `.xd base` / `.xd header`.

### Fixed
- Craft steps only crafted once regardless of the planned count.
- `SMELT` passed the ingredient name instead of the output name.
- Mining completion counted the exact item id, so chopping spruce never satisfied "need 10 oak logs".
- Ore tags resolved to deepslate variants when only stone was around (and vice versa).
- Crafting grid was not cleared between attempts, producing "wrong recipe" junk items.
- Interacting with a crafting table 5–6 blocks away silently failed; it now walks over first.
- Butler's stuck detection fought mining/placement and cancelled tasks.
- Baritone `#mine` and the mod's own `goto` were cancelling each other during acquisition.

### Tooling
- `tools/new-world.mjs` (fresh test world from a template `level.dat`),
  `tools/watch-test.ps1` (a test run returns the moment it settles),
  `tools/gen-smelting.ps1`, `tools/scan-meteor.cjs` (module survey),
  `docs/meteor-feature-survey.md` (what we borrow from Meteor Client and what we refuse to).

## 0.3.0-alpha.1 — perception layer

### Added
- **Perception layer** (`Perception`): the model now gets a light-level indicator, a one-line
  threat summary and a live event feed in every snapshot.
- New query actions: `look` (what am I facing), `scan <block>` (where/how many nearby),
  `danger` (hostiles with distance, health and creeper fuse), `containers` (chests, furnaces,
  tables around), `path` (task/plan state, stuck detection), `drops` (items on the ground),
  `players` (who is nearby and what they hold).
- `.xd see` prints exactly what the perception layer feeds the model — handy for debugging.
- Event notes from plan failures, flee interrupts and block-in, so re-planning has context.

### Rationale
Instead of a programmatic action language, we thickened perception: a linear loop that always
sees fresh state re-plans cheaply, without paying for a sandboxed script VM.

## 0.2.0-alpha.1 — plugin actions

### Added
- **Plugin action API** (`io.github.xiaod.deepseekcompanion.api.ActionProvider`): other mods can
  register their own actions through the `deepseekcompanion:actions` entrypoint (or
  `ActionRegistry.register`). The model sees them in its action catalogue; arguments are
  validated by the plugin; calls are logged, and `dangerous()` actions are flagged.
- `enablePluginActions` switch: with it off, plugin actions are neither advertised nor parsed.

### Changed
- `Intent` carries an optional plugin action id, so the closed-enum pipeline and plugin
  actions share one validation path.

## 0.1.0-alpha.1 — first public alpha (1.21.11)

First release of the 1.21.11 port. Everything below is verified in a real client unless
marked otherwise.

### Added
- **DeepSeek chat companion** on a real premium account: chat replies, follow, come, stop,
  chop, mine, hunt, give, store, take, use, brew, station, enchant, portal, plan.
- **Agent layer**: model escalates with `{"need_plan": "..."}` or when a single step fails;
  plans are validated against the same closed action enum, executed locally, and re-planned
  on failure (max 2 by default).
- **Craft tree**: recursive dependency resolution (planks → sticks → pickaxe), 2×2 in the
  player inventory, 3×3 on a placed crafting table, tag ingredients resolved at runtime.
- **Home protection**: the bed becomes home; a square apothem-64 zone forbids breaking and
  allows interaction, enforced in the interaction manager *and* on the outgoing packet.
- **Block-in**: when nearly dead, walls itself in with two blocks instead of turning its back.
- **Knockback kiting**: hits while drifting back, so the mob's own knockback keeps spacing.
- **Portal traversal**: stands inside nether/end portals, detects the dimension change, and
  clears stale tasks (mining target, task markers, plan coordinates) afterwards.
- **Litematica `.litematic` reader**: size, per-material counts and inventory diff without
  needing Litematica's API.
- **SeedcrackerX bridge**: reads the cracked seed and located structures so the bot can loot.
- **Optional-mod awareness** (`.xd mods`): Baritone, Xaero, Litematica and SeedcrackerX are
  actually used; JEI/Jade/VeinMiner/InventoryTotem/Chunky and friends are reported to the model.
- **Chat parsing ladder**: tolerates server plugins that prefix chat or rewrite mentions.

### Fixed
- Baritone 1.21.x render-thread deadlock in `BlockOptionalMeta#getRegistryManager`
  (mixin, plus an optional bytecode patcher for people using stock Baritone elsewhere).
- Messages that used to spam public chat (owner-missing, flee notices, plan status) are now
  client-local, and identical lines are de-duplicated for 10 s.
- `.xd stop` now really stops: plans, mining, crafting, storage, interaction, portals, Baritone.
- In-flight model replies can no longer resurrect a plan the player just cancelled.

### Known issues
- Not tested on multiplayer servers or against anti-cheat.
- Recipes from content mods are not in the craft tree (vanilla table only).
- Combat tuning was done on flat ground versus zombies; skeletons and creepers are code-complete
  but only lightly exercised.
- No long-term memory across sessions.

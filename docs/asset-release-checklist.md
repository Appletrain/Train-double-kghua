# 资源与发布核对清单

本文件记录当前源码事实，不替代素材授权证明或客户端渲染验收。

## 打包与生成关系

| 资源组 | 打包位置 | 相关生成/验证工具 | 发布前所缺证据 |
| --- | --- | --- | --- |
| K卡目录、卡面/背面/特效/UI | `assets/western_cowboy/kcard_catalog.json`、`textures/kcard/`、`shaders/core/kcard_holo.*` | `tools/make_kcard_textures.py`、`make_kcard_ui_textures.py`、`check_kcard_shader.py`、`verify_kcard_*` | 源卡图/网站素材的原始授权与可再分发证明；非所有外部输入均随快照提供 |
| 玥饼手雷 | `assets/starrailexpress/models/item/skins/grenade/`、`assets/western_cowboy/yuebing_*.txt`、贴图 | `tools/bake_yuebing_grenade*.py`、`gen_yuebing_item_model.py` | 原始模型输入及授权证明 |
| 一一刃/圣刃、K左轮/护手剑 | `assets/starrailexpress/models/item/skins/`、`assets/western_cowboy/*blade*.txt`、`kg_*.txt`、音效 | `tools/bake_yiyi_*.py`、`gen_yiyi_*.py`与相关模型工具 | 各源模型/贴图/声音的来源与授权证明 |
| NPC/接待/网站场景/展示柜 | `assets/western_cowboy/models/`、对应动画文本和贴图 | `tools/bake_npc_model.py`、`bake_reception_model.py`、`bake_website_model.py`、`bake_kcard_cabinet.py` | 未随快照提交的原始输入、素材来源及授权证明 |
| 监守者 | `textures/entity/warden_arms.png`、`textures/gui/warden_*`、动画文本、音效 | `tools/bake_warden_*.py`、`verify_warden_girl.py`、`make_warden_ripple.py` | 原模型/声音来源与24人实际加载/性能验收 |
| 内置开锁器资源包 | `resourcepacks/warden_lockpick/` | 当前为现成JSON | 与固定Wathe/SRE模型父链运行时兼容 |
| 结构与战利品 | `data/` | 当前为现成NBT/JSON | 专服结构加载与玩法验收 |

源码当前assets有384个普通文件、data有8个。`ResourceGraphSelfTest`接入`check`，解析JSON/MCMeta，校验本地模型父链、纹理、覆盖模型、blockstate、粒子、声音、K卡目录所需卡面与卡背、关键shader/监守者资源。它不会验证像素渲染、Minecraft注入、许可，也不能自动恢复缺少的外部原始输入。

## 许可边界

保留项目现有GPL-3.0声明及各前置自身许可；**整体许可证不能推定全部第三方卡图、角色、模型、音乐/音效均已取得再分发授权**。没有材料的条目明确待发布者补充，不生成虚构作者、出处或授权声明。运行前置不作为本目标JAR的素材授权替代物。

## 源码与成品

生成工具不是本轮执行入口，没有运行下载、烘焙或外部网站脚本。当前构建直接打包`src/main/resources`现成资源；清洁源码快照还需在正常权限下完整构建验证。历史build产物不是本轮交付。

`tools/`内的Python脚本应保留用途，不把未查看的脚本当“无用缓存”删除；禁止为发布清理真实玩家数据、资产账本、恢复日志或待确认队列。

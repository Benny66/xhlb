# 变更状态

mode: standard
档位: S
形态: Blender 资产（离线建模 + 烘焙 + 渲染），不改 Android 工程代码
技术栈: Blender 5.3.1（bpy / 烘焙 / 渲染），bpy 走 blender-mcp 或 `--background --python`
验收方式: `tools/check_carrot_asset.py`（几何 / UV / 贴图 / 轮廓判据，一条命令）+ 效果图人工确认
已定口径: 只做资产并出效果图（App 接入下一轮）；写实照片级；新开变更，refine-peel-feel 原样保留
推断口径（待确认）: 形体 / UV 沿用现有口径与契约（下一轮可直接替换程序化网格）；1024 贴图套件 + glb；无叶、无几何根须
更新: 2026-12-24
验收结论: 通过（含待人工确认）
验收证据: `blender --background --python tools/check_carrot_asset.py` 退出码 0，六组 93/93 PASS（日志 /tmp/check_C.log）；干净目录重跑（删 export/、textures/、docs/renders/carrot-blender/）退出码 0，连续两次重跑 verts/tris/bbox/9 点表一致、四张贴图逐通道均值差 0.00000、glb 逐字节相同；改坏 glb 9 点表某层半径（×1.15）时「9 点半径表」FAIL 且退出码 1（已还原）
待人工确认: 写实度/观感需用户亲眼看 `docs/renders/carrot-blender/`（front / three-quarter / closeup-skin / closeup-crown / contact-sheet）拍板；「写实照片级」无法自动化判定
偏离: ① 贴图由「Blender 节点 + Cycles 烘焙」改为 Blender 自带 numpy 程序化合成（design.md D4 已回改）；② 蒂盘 UV 复用顶端带 v∈[0,0.03] 且 v 与柱身反向以保证有向面积同号（spec UV 条已说明）；③ 渲染默认 CPU（Metal 首帧 289 s/张）

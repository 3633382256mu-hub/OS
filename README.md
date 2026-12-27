# 分页管理系统页面置换算法设计与实现

在 IDEA 中用 JDK 21 打开 Maven 项目，运行 `src/main/java/com/charging/os/Launcher.java` 中的 main 方法。Windows 运行版请先完整解压，再双击 `PageLab/PageLab.exe`。保留旁边的 app 和 runtime 目录。

[课程设计说明书](docs/课程设计说明书.md) · [验收记录与缺口核对](docs/验收记录.md) · [五种子实验数据](docs/五种子实验.csv)

## 快速验收

1. 使用默认 3 个页框，开启快表。按“阶段微步”查看首条 0E8AH 的拆分过程，确认 P3、偏移 650，装入 F0 后物理地址为 028AH，耗时 2 220 ns。
2. 使用“地址单步”播放一个地址的所有阶段，结束后自动暂停。播放时打开“页表与 TLB”可跟随阶段，暂停后勾选“操作前”核对变化。第 4 步命中 P3，第 5 步 FIFO 换出 P3，LRU 和 OPT 换出 P2。选中任意明细，再点“页表与 TLB”检查该步映射。
3. 点击“继续”，可暂停、切换速率或跳过动画。完成后在“性能分析”核对下表。重新开始时各算法独立初始化。
4. “Belady 实验”只运行 FIFO。1 至 6 个页框对应缺页次数为 12、12、9、10、5、5。每组独立保存。
5. 在“历史记录”选择算法后点“查询”，摘要、查看结果、复跑和回放仅包含所选算法。选中实验后，回放读取已保存的步骤，复跑按原始输入重新计算。“载入参数”可更改设置再进行三算法对比。
6. 在模拟器导出当前明细。导出的 CSV 含表头和多个统计字段，文件导入只接受纯地址列表。

| 默认示例 | 缺页 | TLB 命中 | 开快表总时间 | 关快表总时间 |
|---|---:|---:|---:|---:|
| FIFO | 6 | 2 | 13 540 ns | 14 200 ns |
| LRU | 5 | 3 | 11 430 ns | 12 100 ns |
| OPT | 5 | 3 | 11 430 ns | 12 100 ns |

## 批量实验与结论

在模拟器设置 3 个页框，启用 TLB，时间保持默认值。进入“批量实验”，分别选择“均匀随机”和“局部性”，每组 1,000 条，种子填 `1 2 3 4 5`。每批得到 15 条算法结果。切换柱状图指标可比较缺页率、TLB 命中率、总耗时及平均耗时。关闭快表时隐藏命中率。点击“导出批次 CSV”保存汇总与逐组数据。在历史页选择带批次号的记录，点击“查看整批”恢复完整对比。

两批实测中，LRU 比 FIFO 的平均缺页率分别低 0.30 和 3.94 个百分点。局部性模式以 85% 的概率访问 P1、P2、P3，近期访问对选择保留页更有帮助。OPT 使用未来信息，适合作为离线参照。详见说明书。

## 输入和计时

- UTF-8 TXT 或 CSV。每项为十六进制地址，支持 0x 前缀或 H 后缀。空白、英文或中文逗号、顿号、分号都可分隔。限制为 1 至 50 000 条，导入文件不超过 2 MB。超过 500 条默认跳过动画。
- 按计划书采用 16 位地址，拒绝 53245H 等五位地址。每页 1 024 字节，页号为 0 至 63。生成器用十六进制地址上下界限制页号范围，热页和循环列表使用十进制。顺序模式按页递增，页内偏移按种子生成。
- 快表容量足够大。发生缺页时已更新快表和页表，返回后重新查询。命中统计只看首次查询。时间参数按 ns 累加，暂停和调速只影响显示。
- 历史库在 `%USERPROFILE%\.os-paging\os-data.db`。可以通过 JVM 参数 `-Dpager.home=目录` 修改。项目根目录旧数据库不参与运行。
- 停止、重置或关闭窗口时，仅保存已经完成的地址。回放不会重复写入。

## 构建与测试

在项目根目录的 PowerShell 中执行，按本机 JDK 路径调整 JAVA_HOME。首次构建需要联网下载依赖。

```powershell
$env:JAVA_HOME = Split-Path (Split-Path (Get-Command jpackage.exe).Source) # 选用 JDK 21
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd test
.\mvnw.cmd "-Dtest=GuiSmokeIT" test   # 需要图形桌面
.\mvnw.cmd javafx:run
.\package.cmd
```

Windows x64 推荐执行 `.\package.cmd`，也可用 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\package.ps1`，仅对本次进程生效。脚本查找 JDK 21，使用默认 Maven 本地仓库和 jpackage。首次写入 `target/release/PageLab`，已有同名目录时生成带时间戳的新目录。**请运行脚本末行打印的新版路径**，发布时复制整个 PageLab 文件夹。

旧版将 JavaFX 放在 classpath 上，会出现 `Unsupported JavaFX configuration`。新版运行镜像通过模块路径加载 JavaFX，随附图形库和 SQLite DLL。单独运行 GUI 测试时 Surefire 仍按 classpath 加载，可能打印这条警告。

`AcceptanceTest` 增加快表快照、旧库升级、单算法回放、多种子统计、CSV 与 30,000 地址回读。单独执行的 `GuiSmokeIT` 使用隔离数据库并将截图输出到 target 目录。

测试类 `SimulationTest` 覆盖地址边界、快表失效、五条计时路径、策略差异、Belady 实验、生成器、并发分批一致性、SQLite 及 CSV。测试输出中以 DATA 开头的行对应 156 条算法结果。随机和局部性实验取三个种子，每次生成 1 000 条。

## 代码入口

- `Simulation` 负责内存映射、置换策略和计时，`ParallelRun` 负责每个算法的专用线程及地址屏障。
- `HelloController` 控制播放、微步和历史操作，`Inputs` 与 `Sequences` 处理录入和生成。
- `Inspector` 提供分阶段映射检查，`Batch`、`BatchView` 负责批量实验。`Views`、`Reports` 展示各算法的页框与统计，`History` 保存实验及导出 CSV。

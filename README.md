# KJEval：矿井安全监控网络仿真与通信可靠性测评平台

KJEval 是一个用纯 Java 编写的平台，测评煤矿安全监控系统在通信故障下是否仍然可靠。它在“井下分站—地面中心站”链路上注入断线、半开、停顿、延迟抖动、拆包、逐字节、限速等故障，然后按《煤矿安全规程》（2025）、AQ 6201-2019 和安监总厅规划〔2016〕138 号文自动测量以下几方面，最后输出附有条款依据的检测报告：

- 闭锁断电是否有效、执行时间是否达标；
- 数据是否完整续传；
- 主备能否按时切换；
- 联网上传是否合规。

平台自带一套仿真 KJ 监控系统作为被测对象，包括 3 个井下分站和双机热备中心站，测点数据来自公开数据集回放。被测系统有两种配置：合规配置全部通过；缺陷配置可逐项打开，用来证明平台能发现问题。

## 快速开始（Windows）

| 想做什么 | 操作 |
|---|---|
| 看演示 | 双击根目录 `start.cmd`：启动仿真被测系统（3 个分站、主机 A/B、链路故障服务），约 20 秒后以调度主任身份打开桌面端 |
| 验收案例 | 打开桌面端后点左侧“验收案例”页：4 个案例（见下文），点“运行”或“全部运行”，结果直接显示在页面上 |
| 跑一遍测评 | 演示运行时另开命令行：`bin\kj-eval.cmd --config config\mine-dev.json --out runtime\reports\result.json`（约 3 分钟，16 项） |
| 用指派地址实测 | 双击 `lab-test.cmd`（需管理员权限）：配置 172.22.17～36、以 lab 模式启动、测评并收集证据 |
| 停止 | `bin\kj-system.cmd stop` |

- 各页面打开即有数据，不必自己先制造：`start.cmd` 启动被测系统后自动生成样例数据（`bin\kj-samples.cmd`）。首次运行载入 `samples/` 中实际运行得到的检测报告（合规、缺陷）、容量测评与知识库回测结果，并执行一遍闭锁全覆盖测试写入台账；每次启动在三个区域同时制造甲烷超限断电、传感器断线、局扇停风和分站通信中断，再录入 3 条处置记录、下发一次遥控断电与复电（约 15 秒），报警处置、历史与报表、操作记录等页面因此都有当天的数据。处置记录和遥控原因都以“样例”开头。
- `start.cmd` 启动前会检查所用端口是否被 Windows 保留（开启 Hyper-V、WSL 或 Docker 的电脑上，winnat 会动态保留一批端口段，保留段内的端口无法绑定）；有冲突时按提示输入 y，即暂停 winnat、把本项目端口登记为管理排除后再启动（需管理员权限）。
- 需要 Java 21。“Windows 可运行版”压缩包自带 `jre` 目录和编译结果，解压后直接双击即可；源码版首次运行会用 Maven Wrapper 自动编译（需联网）。
- 首次启动会生成演示账号口令，保存在本机的 `runtime/demo-credentials.properties` 中。桌面端演示默认使用调度主任账号 `diaodu`。

## 验收案例

为便于验收，平台把通信可靠性的 4 个关键场景做成一键运行的案例，放在桌面端“验收案例”页（左侧导航“开始”分组的第二项）。点某个案例的“运行”，或右上角“全部运行”（约 8 分钟）。

每个案例先在正常系统上执行测评项，再换成故意打开某个缺陷的同一套系统执行一遍：同一测评项，正常系统应通过，缺陷系统应被查出不通过。页面右侧逐项列出判定准则、两次实测值和是否与预期一致，下方显示执行过程；结果同时保存为 HTML 验收记录（`runtime/cases/<时间>/index.html`）。运行期间被测系统会重启，其他页面短暂显示离线属正常现象，全部结束后自动恢复为正常系统。

| 编号 | 验证什么 | 测评项 | 缺陷系统打开的缺陷 | 约用时 |
|---|---|---|---|---|
| 1 | 通信中断时，井下分站仍能自己断电 | E1、E2 | 分站不做就地控制（noLocalControl） | 1 分钟 |
| 2 | 通信中断期间的数据不丢（断线续传） | E10 | 不支持断线续传（noResume） | 2 分钟 |
| 3 | 报文被拆开、粘连或误码时仍能正确接收 | P1、E15 | 中心站分帧错误、坏帧即断链（naiveFraming、dropOnBadFrame） | 2 分钟 |
| 4 | 工作主机故障后，备用主机在 60 s 内接管 | E13 | 主备切换过慢、历史库不做主备同步（slowFailover、noHistSync） | 3 分钟 |

- 全部 16 个测评项在“测评任务”页执行；闭锁全覆盖测试、知识库检索分别在“闭锁测试台账”“安全监控知识库”页。
- 不开桌面端也能运行：双击 `cases.cmd`（macOS/Linux：`bin/kj-cases.sh`），例如 `cases.cmd 2`、`cases.cmd all`；可加 `--hardware config\hw-dev.json`、`--browser false`、`--mode lab`。命令行版结束后停止被测系统。
- 案例定义在 `eval/…/cases/CaseRunner.java` 的 `CASES` 列表中；桌面端页面为 `ui/…/CasesPage.java`。

## 代码导读

建议按“报文 → 分站 → 中心站 → 故障注入 → 测评”的顺序阅读：

| 想看什么 | 从哪里开始 |
|---|---|
| 平台内部报文（长度前缀 JSON＋二进制载荷）、出站地址绑定、来源地址检查 | `common/…/Packet.java`、`Wire.java`、`Net.java`、`AccessPolicy.java` |
| KJ 帧格式与容错解码（拆包、粘包、误码后重新对齐） | `kj/…/protocol/KjFrame.java`、`KjCodec.java` |
| 分站就地控制（表 19 断电、故障闭锁、风电闭锁）与断线续传 | `kj/…/station/LocalLogic.java`、`Substation.java` |
| 中心站主从轮询（读超时、分站不通判定）、双机热备、接口服务 | `kj/…/center/StationLink.java`、`HaController.java`、`ApiServer.java`、`CenterStation.java` |
| 历史库、主备同步、加密存档 | `kj/…/center/Historian.java`、`HistSync.java`、`SealedArchive.java` |
| 按帧边界注入故障的 TCP 代理 | `proxy/…/FaultProxy.java`；控制接口 `eval/…/link/LinkFaultService.java` |
| 测评引擎与 16 个测评项（每项一个方法 `e1()`～`e15()`、`p1()`） | `eval/…/harness/Harness.java`、`TestItems.java`、`TestContext.java` |
| 闭锁全覆盖测试 | `eval/…/lock/LockMatrix.java` |
| 进程启动（Windows 由它代替 shell 脚本） | `eval/…/SystemCli.java` |
| 桌面端入口与页面 | `ui/…/KjEvalApp.java`（每页一个 `*Page.java`） |

（`…` 为 `src/main/java/cn/edu/cumt/kjeval/<模块>`。单元测试在各模块 `src/test/java` 下，类名以 `Test` 结尾。）

## 功能

| 分组 | 页面或命令 | 说明 |
|---|---|---|
| 监测 | 监控总览、实时监测、智慧大屏 | 井下区域地图、关键测点曲线、事件动态 |
| 监测 | 工作面孪生、网络孪生、巷道三维孪生 | 工作面平面图（测点、风流、采煤机位置、断电范围）；Hardy Cross 风网解算与瓦斯推演；影子分站核验；通信拓扑；巷道三维模型、横截面、故障三维反馈、测评回放与巡检漫游 |
| 运维 | 历史与报表 | 历史曲线（报警/断电/复电门限虚线、游标）、记录查询、日（班）报表导出、手动遥控断电/复电（须再次输入口令）、备份与操作记录 |
| 运维 | 报警处置 | 规程第 533 条处置记录，写入 138 号 YCBJ 第 12～15 字段；按异常类型显示知识库处置指引（附条文原文） |
| 运维 | 安全监控知识库 | 规则库（19 条多条件、多级规则）、条款检索（1331 个条款块）、知识关系图；见“知识库”一节 |
| 运维 | 闭锁测试台账 | 按测点—断电器关联关系自动生成用例，一键执行；按规程第 531 条周期提示到期 |
| 测评 | 链路与故障注入、测评任务、检测报告 | 16 个测评项（E1～E15、P1），自动计时并判定 |
| 测评 | 容量测评 | 1～19 个分站，以太网并行轮询与 RS485 串行轮询对比，实测巡检周期 |
| 数据 | 联网上传 | 138 号文件查看与合规检查；可非侵入式分析在用系统的上传目录 |
| 数据 | 设备接入与管理 | 设备台账（调校到期、对照超差 8h、备件比例、维护记录）；设备模板与连接测试；Modbus 报文测试与接入表 |
| 数据 | 数据来源与规则 | 每个测点的数据出处与判定依据 |

## 构建与运行

只需 JDK 21。仓库带 Maven Wrapper，首次构建自动下载 Maven 3.9.9 和依赖（也可用本机已装的 mvn）。

```bash
./mvnw package                   # 构建并运行单元测试（Windows：mvnw.cmd package；加 -DskipTests 跳过测试）；依赖复制到 eval/target/lib、ui/target/lib
bin/kj-system.sh start dev       # 启动仿真系统：3 个分站、链路故障服务、中心站主机 A/B
bin/kj-ui.sh --config config/mine-dev.json      # 桌面端
bin/kj-eval.sh --config config/mine-dev.json --out runtime/reports/compliant.json   # 命令行测评
bin/kj-lock.sh --config config/mine-dev.json    # 闭锁全覆盖测试，结果写入台账
bin/kj-system.sh stop
bin/kj-capacity.sh --plan standard              # 容量测评（会自行启停被测系统，先 stop）
HARDWARE=config/hw-dev.json bin/kj-system.sh start dev    # 接入硬件（先启动仿真 I/O 站；真实模块改设备地址即可）
bin/kj-kb.sh --data <methane_data.zip 路径>                                  # 知识库规则全量回测（数据集见 Kozielski 等，Data in Brief，2021，doi:10.1016/j.dib.2021.107457）
bin/kj-kbeval.sh runtime/kb/retrieval.json                                  # 条款检索评测（标注集）
bin/kj-kbeval.sh runtime/kb/holdout.json kb/qrels-holdout.yaml              # 条款检索评测（留出集）
bin/kj-kbeval.sh tune runtime/kb/tune.json                                 # 检索参数网格搜索（只用已看过的两组查询）
```

- 缺陷配置：`bin/kj-system.sh start dev all`，或指定其中几项，例如 `noResume,naiveFraming`。可选：noLocalControl、noResume、naiveFraming、noReadTimeout、slowFailover、noTimeSync、dropOnBadFrame、noHistSync。
- Windows：使用对应的 `bin\*.cmd`，例如 `bin\kj-system.cmd start dev`；接入硬件为 `bin\kj-system.cmd start dev none config\hw-dev.json`。`.cmd` 优先使用 `JAVA_HOME` 下的 java。JavaFX 依赖与平台有关，要在 Windows 上重新执行 `mvnw.cmd package`。
- 桌面端以类路径方式加载 JavaFX，启动时 JavaFX 会打印一行 “Unsupported JavaFX configuration: classes were loaded from 'unnamed module'” 提示，不影响运行。
- 无桌面环境截图：`HEADLESS=1 bin/kj-ui.sh --config config/mine-dev.json --shots 目录`。

## 地址规划（lab 模式）

lab 模式只使用 172.22.17～172.22.36。先配置地址（需要管理员权限）：

```bash
sudo bin/lab-alias.sh up                  # macOS / Linux
.\bin\lab-alias.ps1 up                    # Windows，需要以管理员身份运行，并先安装环回适配器
bin/kj-system.sh start lab
```

| 地址 | 角色 |
|---|---|
| 172.22.17.10 / .11 | 中心站主机 A / B（查询接口 7400，心跳 7500） |
| 172.22.17.20 | 测评控制台 |
| 172.22.17.31 | 链路故障服务（控制接口 7300） |
| 172.22.17.33 | Modbus TCP 网关（5502） |
| 172.22.N.10（N=18～36） | 区域 N 的井下分站（数据 5100，测试接口 5101） |
| 172.22.N.2 | 区域 N 链路上的故障注入代理（5100） |

dev 模式全部绑定 127.0.0.1，用端口区分。

## 模块

| 模块 | 内容 |
|---|---|
| common | 平台内部报文（长度前缀 JSON）、地址工具 |
| proxy | 消息感知的 TCP 故障注入代理 |
| datasource | 数据集回放、参数化模拟、Modbus TCP/RTU 接入、模拟网关 |
| kj | 私有帧协议（CRC16/MODBUS）、仿真分站、中心站（双机热备、报警台账、异地断电、138 号联网上传） |
| eval | 测评引擎与测评项、链路故障服务、闭锁全覆盖测试与台账、容量测评、数字孪生模型 |
| ui | JavaFX 桌面端与智慧大屏 |

## 数据与依据

- 测点数据：Kozielski M., Sikora M., Wróbel Ł. *Methane* 数据集，Mendeley Data，DOI 10.17632/yd7vw4c5mk.1，CC BY 4.0；数据论文见 Data in Brief 39 (2021) 107457。数据片段与测点映射见 `datasource/src/main/resources/.../data/README.md`。
- 门限：《煤矿安全规程》（2025 年版）第 536 条表 19。联网上传格式：安监总厅规划〔2016〕138 号附件。
- 一氧化碳、局部通风机开停为参数化模拟值，界面和报告中均已标注。
- 风网参数为演示假设值，孪生页面已注明。

## 第三方组件

| 组件 | 许可证 |
|---|---|
| Jackson | Apache-2.0 |
| j2mod | Apache-2.0 |
| OpenJFX | GPL-2.0 with Classpath Exception |
| AtlantaFX | MIT |
| Ikonli（含 Feather 图标包） | Apache-2.0 |
| JUnit 5 | EPL-2.0 |

## 知识库

位于 `kj/src/main/resources/kb/`，全部是文本文件，可审阅、可版本管理：

| 文件 | 内容 |
|---|---|
| `sources.yaml` | 出处库，包含文件名称、文号、网址与核实级别 |
| `ontology.yaml`、`thesaurus.yaml` | 本体（地点及沿风流关系、角色、级别）与领域同义词 |
| `rules/*.yaml` | 规则：分级条件、开/关延时、抑制、参数取值理由、原因/后果/处置、出处、回归样例 |
| `corpus.yaml`、`corpus/` | 条款库，包含公开规程、细则、通知与表 19，以及 AQ 6201 报批稿与 AQ 1029 的条款索引摘要 |
| `playbooks.yaml` | 处置预案：谁、做什么、依据哪一条 |
| `qrels.yaml`、`qrels-holdout.yaml`、`qrels-holdout2.yaml` | 检索评测的标注查询：前两组用于调参；留出集 2 在改动前编写，只用于最终评测 |

加载时校验规则和预案引用的条款。AQ 6201 报批稿与 AQ 1029 的索引摘要仅用于演示检索，可在出处库中查看文献来源。中心站提供 `KB_ALERTS`、`KB_SEARCH`、`KB_CLAUSE`、`KB_PLAYBOOK` 查询接口。

## 硬件接入与设备管理

配置文件 `config/hw-dev.json`，内容包括：
- **设备模板**：点位所在数据区、地址、数据类型、原始量程到工程量程的换算、断线与超量程判据；
- **设备**：通信地址 `modbus-tcp://…` 或 `modbus-rtu://…`，以及台账字段；
- **绑定**：测点绑定到设备点位；断电器绑定控制输出和馈电输入；
- **仿真 I/O 站**；
- **台账设备**。

各部分的分工：
- 分站加 `--hardware` 后，按配置采集与控制；
- 中心站加 `--hardware` 后，提供台账接口 `DEVICES`、`DEVICE_LOG`、`DEVICE_RECORD`；
- 桌面端加 `--hardware` 后，可做连接测试；
- 新协议实现 `cn.edu.cumt.kjeval.datasource.hw.Driver`，并按 URI 协议名注册。

## 用户、历史库与报表（AQ 6201—2019 第5.5、5.6、5.7节）

- **用户与操作权限**：启动脚本默认启用。单独启动中心站时可用 `--users` 指定账号配置。
  - 口令以 PBKDF2 加盐摘要保存；会话一个班（8h）内有效；连续 5 次口令错误锁定 5 分钟。
  - 角色与可执行的操作：

    | 角色 | 可执行操作 |
    |---|---|
    | 值班员 | 报警处置 |
    | 安全监控工 | 报警处置、设备台账录入 |
    | 调度主任 | 以上操作，以及遥控断电/复电 |
    | 系统管理员 | 以上操作，以及数据备份 |

  - 遥控断电/复电须再次输入口令。所有受保护操作（包括被拒绝的）都写入操作记录。
- **演示账号**仅用于仿真实验。每次安装首次启动时为以下账号分别生成随机口令，保存在 `runtime/demo-credentials.properties`。中心站使用 `runtime/demo-users.json` 中的口令摘要。

  | 账号 | 角色 |
  |---|---|
  | `zhiban` | 值班员 |
  | `jiankong` | 安全监控工 |
  | `diaodu` | 调度主任 |
  | `admin` | 系统管理员 |

  自定义账号可用 `UserStore` 生成配置并保存在仓库外，再用 `KJ_USERS` 指定配置路径。测评使用环境变量 `KJ_USER` 和 `KJ_PASSWORD` 提供登录信息。
- **历史库**：中心站内嵌 H2 数据库（`runtime/hist/center-A`），保存以下内容：
  - 每条采样的原始值，包括断线续传补来的，默认保存 92 天；
  - 5 分钟统计值；
  - 报警、断电、馈电异常、故障记录，以及操作记录，默认保存 730 天。

  `BACKUP` 执行在线备份。
- **主备同步**（AQ 6201—2019 第5.5.9、5.6.6条）：每台主机一个库。
  - 备用主机每 2s 用 `HIST_PULL` 按版本号增量拉取工作主机的原始值、记录和操作记录，写入幂等，拉取位置与数据同一事务提交。
  - 工作主机每 10s 从备用主机补回本机缺少的行（只补入、不覆盖）。
  - `HIST_DIGEST` 按 10 分钟一段比对条数与 SHA-256；备用主机每分钟校验最近 2 小时，并按工作主机补齐、恢复被改动的值。`HIST_VERIFY` 供界面手动校验。
  - 缺陷开关 `noHistSync` 关闭复制，E13 会发现切换前的历史缺失。
- **关键记录加密存档**（AQ 6201—2019 第5.5.4.2、5.6.6条）：超限报警（001）、断电（002）、馈电异常（003）记录在出现、结束、录入处置时各存一份快照。
  - 每份快照用随机 AES-256-GCM 密钥加密，AES 密钥再用 RSA-3072（OAEP，SHA-256）公钥加密；中心站只放公钥，私钥由管理部门离线保管。
  - 条目排成 SHA-256 哈希链；链头每 10 分钟写入操作记录（`SEAL_HEAD`，随操作记录复制到对端），报警、断电、馈电异常日（班）报表打印链头。
  - 启动参数 `--seal-pub runtime/keys/seal-pub.pem`；`bin/kj-system.sh` 首次启动时生成演示密钥对（`runtime/keys/`，不入库）。
  - 核查：`bin/kj-seal.sh status --db 备份.zip`（只校验链，不需要私钥）；`bin/kj-seal.sh audit --db A备份.zip --key seal-priv.pem --peer B备份.zip`（解密后与记录表逐字段比对，并用对端保存的链头核对）。
  - 局限：能拿到公钥并同时改写两台主机的记录表、存档和操作记录时，只能靠纸质报表上的链头发现。
- **接口**：`LOGIN`/`LOGOUT`/`WHOAMI`、`HIST_SERIES`/`HIST_STATS`/`HIST_RECORDS`、`HIST_PULL`/`HIST_DIGEST`/`HIST_ROWS`/`HIST_VERIFY`、`REPORT`（kind=analog|alarm|cut|feed|fault|stats，format=json|csv|html）、`OPLOG`、`REMOTE_CONTROL`、`BACKUP`、`SEAL_STATUS`。
- **课堂演示**：`bin/kj-demo.sh`（Windows：`bin\kj-demo.cmd`），启动完整系统后以调度主任身份打开桌面端。
- **持续集成**：`.github/workflows/ci.yml`，推送到 GitHub 后由 Actions 执行编译、单元测试和冒烟测评。

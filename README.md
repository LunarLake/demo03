# 智慧研讨室预约与门禁管理系统

系统面向学校研讨室，提供网页预约、管理员审批、到场签到、门禁开锁、信用流水和申诉复核。学生申请由规则判断是否转人工，教师和管理员可按权限直接预约。管理员可在排期中安排房间维护。

## 从这里开始

| 你要做的事 | 文档 |
| --- | --- |
| 准备数据库、启动 Web、选择模拟或真实门禁、排查服务故障 | [系统部署说明书](docs/系统部署说明书.md) |
| 预约、签到、查通知、提交申诉，或办理审批、维护与复核 | [系统使用说明书](docs/系统使用说明书.md) |
| 核对角色权限、时段占用、审核、信用与申诉规则 | [角色权限与业务规则](docs/角色权限与业务规则.md) |
| 连接 STM32、ESP8266 和 OLED，核对引脚及上电表现 | [硬件接线与上电自检](docs/硬件接线与上电自检.md) · [CubeMX 配置单](docs/CubeMX配置单.md) |
| 配置 Mosquitto、设备账号和主题 ACL | [MQTT 通道部署说明](docs/MQTT通道部署说明.md) |
| 查阅旧版系统说明书 | [历史文档归档](docs/old/README.md) |

## 第一次启动

1. 准备 JDK 和 MySQL 8.0。按照[系统部署说明书](docs/系统部署说明书.md#2-准备数据库)创建自己的空库，导入 [`sql/schema-v2.sql`](sql/schema-v2.sql)，将 Web 的 `DB_NAME` 设为同一个库名，并配置数据库连接凭据。
2. 在项目根目录运行 `.\mvnw.cmd spring-boot:run`（PowerShell）或 `./mvnw spring-boot:run`（Linux/macOS）。默认使用日志模拟门禁，可以先体验网页业务。
3. 在 Web 所在主机打开 `http://localhost:8080/login`。使用自定义端口时，以启动日志为准。在独立演示环境可用 `student01`、`teacher01` 或 `admin01` 登录，密码为 `demo123`。

## 项目结构

- `src/main/java` 存放 Spring Boot Web 后端、审核规则、定时任务与门禁通道。
- `src/main/resources` 存放 Thymeleaf 模板、静态资源和运行配置。
- `src/test` 存放自动化测试与独立测试库配置。
- `sql` 存放全新建库、现有 v2 库升级、演示复位和测试建库脚本。
- `deploy` 存放 Mosquitto 配置和 Windows 演示启动脚本。
- `docs` 存放使用、部署、业务规则和硬件参考，旧版系统说明书归入 `docs/old`。

Web 使用 Spring Boot、Thymeleaf 和 MySQL。门禁通道可记录模拟日志、运行内置 MQTT 模拟器，或通过 Mosquitto 对接 STM32/ESP8266 终端。真实终端的 `Overall` 固件工程独立维护。软件流程可单独部署和验证。

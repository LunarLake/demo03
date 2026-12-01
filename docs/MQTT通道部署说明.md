# 门禁 MQTT 通道部署说明

Mosquitto 在 Web 和门禁终端之间转发消息。Web 通过它发送预约信息和门禁指令，终端通过它回传心跳和执行结果。数据库和 Web 的安装步骤见[系统部署说明书](系统部署说明书.md)。

| 想做什么 | Web 启动配置 | 需要 Mosquitto 吗 |
| --- | --- | --- |
| 先体验预约、审批、申诉 | `local` | 无需安装。门禁动作写入日志 |
| 没有设备，想看模拟屏幕和回执 | `mqtt-demo` | 无需安装。签到码可在 Web 后端控制台查看 |
| 接入真实终端或检查局域网通信 | `mqtt-broker` | 需要。下面任选一种安装方式 |

## 1. Windows 原生安装

### 安装并找到程序

通过 Eclipse Mosquitto 官方 Windows 安装包安装 Mosquitto 2.x。在本仓库根目录打开 PowerShell。若安装目录没加入 `Path`，运行下面的命令时输入包含 `mosquitto.exe` 的目录。

```powershell
$mosquittoCommand = Get-Command mosquitto.exe -ErrorAction SilentlyContinue
$mosquittoDir = if ($mosquittoCommand) {
    Split-Path -Parent $mosquittoCommand.Source
} else {
    Read-Host 'Mosquitto 安装目录'
}
& (Join-Path $mosquittoDir 'mosquitto.exe') -h
```

### 创建登录账号

仓库的 [ACL 文件](../deploy/mosquitto/acl)给 Web 使用的 `backend` 账号分配项目主题权限，并让 `room-a`、`room-b` 各自访问自己设备的主题。命令会交互式提示输入密码。给三个账号分别设置密码，并在配置 Web 和终端时填入相应账号的密码。

```powershell
$passwdTool = Join-Path $mosquittoDir 'mosquitto_passwd.exe'
$passwdFile = 'deploy/mosquitto/passwd'
if (Test-Path -LiteralPath $passwdFile) {
    & $passwdTool $passwdFile backend
} else {
    & $passwdTool -c $passwdFile backend
}
& $passwdTool $passwdFile room-a
& $passwdTool $passwdFile room-b
```

`-c` 会创建密码文件，也会覆盖同名文件，首次生成时才使用。生成的 `passwd` 含密码哈希，已被 Git 忽略。若要给运行中的 Broker 换密码，改完后重启本项目的 Broker，再重连 Web 和设备。

### 启动并检查

下面的 Windows 配置会从当前工作目录找 `passwd` 和 `acl`，请在仓库根目录运行，并保留窗口查看日志。

```powershell
& (Join-Path $mosquittoDir 'mosquitto.exe') -c deploy/mosquitto/mosquitto-windows.conf -v
```

打开另一个 PowerShell 窗口，运行 `Test-NetConnection 127.0.0.1 -Port 1883`。`TcpTestSucceeded` 为 `True` 表示该端口有服务在监听。若启动时提示端口占用，用 `Get-NetTCPConnection -LocalPort 1883 -State Listen` 查看占用进程的 `OwningProcess`。如果确认安装器注册的 Mosquitto 服务正在占用端口，可在管理员 PowerShell 用 `Get-Service *mosquitto*` 查服务名，再用 `Stop-Service -Name (Read-Host 'Mosquitto 服务名')` 停掉确认可停止的服务。共享 Broker 应由其维护者配置，或给本项目使用另一个端口。

只有本机联调时，可以将 [Windows 配置](../deploy/mosquitto/mosquitto-windows.conf)的监听地址改为 `127.0.0.1`。接真机时需要设备能访问 Broker 所在主机，并在防火墙中只向设备所在的可信网络开放所用端口。完成后可按 `Ctrl+C` 停止前台 Broker。

## 2. 使用 Docker

Docker 可用时可采用和 Windows 原生相同的 ACL。以下命令在仓库根目录的 PowerShell 中执行，默认发布 `1883` 端口。

```powershell
$cfgDir = (Resolve-Path 'deploy/mosquitto').Path
$cfgVolume = "${cfgDir}:/setup"
```

若已经用 Windows 工具准备好了三个账号，可直接启动容器。首次用 Docker 创建密码文件时运行下面的命令。已有 `passwd` 时，第一条命令去掉 `-c`。

```powershell
docker run --rm -it -v $cfgVolume eclipse-mosquitto:2 mosquitto_passwd -c /setup/passwd backend
docker run --rm -it -v $cfgVolume eclipse-mosquitto:2 mosquitto_passwd /setup/passwd room-a
docker run --rm -it -v $cfgVolume eclipse-mosquitto:2 mosquitto_passwd /setup/passwd room-b
```

```powershell
$confVolume = "${cfgDir}/mosquitto.conf:/mosquitto/config/mosquitto.conf:ro"
$aclVolume = "${cfgDir}/acl:/mosquitto/config/acl:ro"
$passwdVolume = "${cfgDir}/passwd:/mosquitto/config/passwd:ro"
docker run -d --name room-mosquitto -p 1883:1883 -v $confVolume -v $aclVolume -v $passwdVolume eclipse-mosquitto:2
docker logs -f room-mosquitto
```

只给同一台主机上的 Web 使用时，将 `-p 1883:1883` 改为 `-p 127.0.0.1:1883:1883`。宿主端口有冲突时，可更改映射左侧的端口，并同步更新 Web 和设备的连接配置。按 `Ctrl+C` 退出日志查看，随后可用 `docker stop room-mosquitto` 停止该容器。复用同名容器可运行 `docker start room-mosquitto`。

## 3. 让 Web 和终端连上 Broker

先按[系统部署说明书](系统部署说明书.md)配置数据库。下例假设 Web 和 Broker 在同一台主机，且使用默认端口。将远程 Broker 的主机名与实际端口写入 `MQTT_BROKER_URL`。

```powershell
$env:MQTT_BROKER_URL = 'tcp://127.0.0.1:1883'
$brokerCredential = Get-Credential -UserName 'backend' -Message '输入 Mosquitto 后端账号的密码'
$env:MQTT_USERNAME = $brokerCredential.UserName
$env:MQTT_PASSWORD = $brokerCredential.GetNetworkCredential().Password
.\mvnw.cmd spring-boot:run '-Dspring-boot.run.profiles=mqtt-broker'
```

| 配置项 | 填什么 |
| --- | --- |
| 终端的 Broker 地址、端口 | 从终端所在网络可访问的 Broker 主机名或 IP。`127.0.0.1` 仅对 Broker 所在主机有效 |
| 终端的 MQTT 用户名、密码 | 为该设备创建的 Broker 账号。默认 ACL 对应 `room-a` → `ROOM-A-01`、`room-b` → `ROOM-B-01` |
| 设备编码 | 固件、`t_device.device_code` 和 ACL 中的主题路径要一致。`t_device.room_id` 决定该设备对应哪间房 |
| 设备签名密钥 | 固件与 `t_device.secret` 使用同一设备密钥。MQTT 登录密码用于连接 Broker，签名密钥用于验证消息 |

先启动 MySQL 和 Broker，再启动 Web，最后给终端上电。有真机时保持 `SIMULATOR_ENABLED=false`。如果只有模拟器，也能用 `SIMULATOR_ENABLED=true` 配合 `mqtt-broker` 验证 Web 到 Broker 的连接，此时 Web 和模拟器共用后端的 MQTT 客户端。

## 4. 确认连接与排查故障

1. 查看 Broker 日志，确认 Web 和终端分别用预期的账号连入。端口检查只验证 TCP，Broker 日志可以确认 MQTT 登录是否成功。
2. 登录 Web 的「设备管理」，核对房间、设备编码、在线状态和最后心跳时间。终端收到有效快照后，空闲屏幕应显示 `FREE`。
3. 使用模拟器时，预约已绑定模拟设备的房间。签到窗口开始后，在启动 Web 的控制台搜索 `[SCREEN]` 或 `签到码=`，核对设备编码和预约编号，再将四位码填入网页的签到表单。完整屏幕输出也可在 `target/simulator/screen.txt` 查看。使用真实终端时，在房间屏幕上读取签到码。签到后可在「设备管理」核对指令与回执。

| 现象 | 怎么查 |
| --- | --- |
| Broker 提示找不到密码或 ACL 文件 | Windows 从仓库根目录启动；Docker 核对三个挂载文件实际存在 |
| 端口通，Web 告警连不上 Broker | 核对 `MQTT_BROKER_URL`、`MQTT_USERNAME`、`MQTT_PASSWORD` 和 Broker 日志。Broker 故障时仍可打开预约页面，设备可能显示离线 |
| Web 已连上，终端一直离线 | 核对终端所在网络、Broker 主机地址、防火墙、设备账号 ACL、设备编码和心跳 |
| 设备在线但签到后指令超时 | 核对终端时间、主题权限、设备签名密钥和回执。以「设备管理」的最近指令及回执为准 |

## 5. 对接固件时核对的主题

`{deviceCode}` 替换为该设备编码。保持 [ACL](../deploy/mosquitto/acl) 中的设备权限限定在该设备的主题，后端负责多个设备。真实部署前用各自的凭据替换演示账号密码与设备签名密钥。

| 主题 | 方向 | 用途 |
| --- | --- | --- |
| `room/{deviceCode}/snapshot` | Web → 终端 | 当前房间状态，QoS 1，保留最新快照供终端重连时读取 |
| `room/{deviceCode}/cmd` | Web → 终端 | 一次性指令，QoS 1，禁止设为保留消息 |
| `room/{deviceCode}/ack` | 终端 → Web | 指令回执，QoS 1，Web 会校验消息签名 |
| `room/{deviceCode}/heartbeat` | 终端 → Web | 设备在线心跳，QoS 0 |
| `room/{deviceCode}/event` | 终端 → Web | 设备事件，ACL 已预留该主题 |

固件的消息字段与签名可对照 [MQTT 消息结构](../src/main/java/com/wyc/demo03/mqtt/MqttEnvelope.java)。接到一次性指令时，依次核对设备编码、签名、有效期、消息编号是否重复，以及预约是否与当前快照一致。签名输入以两端约定为准，`payload` 使用 `k=v;k=v` 字符串。

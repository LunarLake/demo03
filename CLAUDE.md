# CLAUDE.md

本文件给后续维护者（包括 AI）提供**开发约定**。
角色权限、状态机、审核优先级和申诉口径见[角色权限与业务规则](docs/角色权限与业务规则.md)。

## 构建与运行

```bash
./mvnw test                 # 全量测试
./mvnw spring-boot:run      # 默认 profile（门禁为 log 模拟）
./mvnw -o test              # 离线构建（依赖已在本地 m2）
```

Windows PowerShell 用 `.\mvnw.cmd` 执行上述命令。`mqtt-demo` 和 `mqtt-broker` 自动加载 `local`；运行其他 Profile 时核对数据库配置。Web 端口可用 `SERVER_PORT` 设置。改动公开 API 后，可用 `./mvnw clean test` 或 `.\mvnw.cmd clean test` 重新编译并运行测试。

数据库默认名为 `db02`，可用 `DB_NAME` 指定。账号密码用 `DB_USERNAME`、`DB_PASSWORD`，或在本地使用 `application-local.yml.example` 提供的模板。建库步骤见[系统部署说明书](docs/系统部署说明书.md#2-准备数据库)。

## 分层

```
controller → service（接口）→ service/impl → mapper（MyBatis-Plus BaseMapper）→ MySQL
```

- 无 DTO/VO 层，entity 直接进模板（注意：**视图对象不要用 record**，Thymeleaf/SpEL 走 JavaBean
  约定，record 的 `label()` 不是 `getLabel()`，取不到值）。
- 无 XML mapper，自定义 SQL 用 `@Select` 注在接口上。
- 构造器注入：service 用 `@RequiredArgsConstructor`，controller/拦截器用显式构造器。
- entity 用 Lombok `@Data` + `@TableName` / `@TableId`；列名靠驼峰转下划线，不额外标注。
- 时间一律来自注入的 `Clock`，测试用 `support/MutableClock` 拨动；禁止直接 `LocalDateTime.now()`。

## 测试约定

- Service 单测用 Mockito mock 数据层；MyBatis-Plus 的 `insert` / `updateById` 有重载，
  **必须用类型化匹配器** `any(Reservation.class)`，裸 `any()` 会报"引用不明确"。
- `@BeforeEach` 里给部分用例用的桩要 `lenient().when(...)`，否则 strict stubs 会报未使用。
- standalone MockMvc 需要 `InternalResourceViewResolver`（`/WEB-INF/views/` + `.html`）。
  多个 controller 要挂同一个 MockMvc —— 分别 `standaloneSetup` 会各建一个 ServletContext，
  `MockHttpSession` 跨上下文用会报 "Cannot reinitialize with different application context"。
- 真库集成测试（`@SpringBootTest`）跑在**独立测试库 `db02_test`** 上，
  初次用 `sql/schema-v2.sql` 初始化空库，可通过 `DB_TEST_NAME` 指定库名。`sql/init-test-db.sh` 可用于重建独立测试库。
  `src/test/resources/application-test.yml` 只覆盖 `spring.datasource.url`，
  账号密码仍来自 `application-local.yml`（测试同时激活 `local` + `test` 两个 profile）。
  改 schema 后要重跑一次建库脚本。**不要把测试指回 `db02`** —— 开发库里有手工数据，
  测试会因"多了一间房""此刻有一笔进行中的预约"而误报。
- **不要原地修改 mapper 返回的集合**：`List.of(...)` 之类不可变集合会抛
  `UnsupportedOperationException`，先 `new ArrayList<>(...)` 再排序。

## 数据库与并发要点

- 占用仲裁靠 `t_reservation_slot` 的唯一键 `(room_id, slot_date, slot_index)`，
  不是分布式锁。撞键即整条 INSERT 回滚，业务层只需把异常翻译成用户提示。
- 状态迁移一律走 `transit(id, from, to, ...)` 这类**带前置状态的条件更新**，
  用受影响行数判断输赢；禁止 `getById → set → updateById` 三段式。
- 信用分是账本的函数：`score = clamp(100 + SUM(delta))`，缓存列只是派生值。
- 定时任务都在 `task/` 包，全部注入 `Clock`，异常必须吞掉记日志，不能让调度线程死掉。

## Thymeleaf 坑

- 不要嵌套 `${}`，用管道字面量：`th:text="|${r.roomName}（${r.capacity} 人）|"`。
- 复杂 JS 放 `static/js/` 外部文件，内联 `<script>` 容易触发解析问题。
- `th:inline="javascript"` 才能用 `/*[[...]]*/`。
- 自定义 SQL 返回 `List<Map<String,Object>>` 时，Map 的键是**原始列名**（`reservation_status`），
  用 `th:text="${r['reservation_status']}"`；只有 `AS` 起的别名（`roomName`）能点号访问。

## 权限与安全

- 无 Spring Security：`RoleInterceptor`（登录）+ `AdminInterceptor`（角色）+ `CsrfInterceptor`（同步令牌）。
- 所有 POST 必须带 `_csrf`（表单参数或 `X-CSRF-TOKEN` 头），否则被重定向到 `/`。
- 密码 BCrypt；注册强制 `role=STUDENT`；注册入口受 `app.registration.enabled` 控制，默认关闭。
- 设备通道的安全边界在 MQTT 信封（HMAC + 有效期 + msgId 去重 + 预约绑定），
  详见 `docs/MQTT通道部署说明.md`。

## 文档索引

| 文档 | 内容 |
|---|---|
| [项目总览](README.md) | 项目结构和文档导航 |
| [系统部署说明书](docs/系统部署说明书.md) | 数据库、服务启停、门禁联调、测试库 |
| [系统使用说明书](docs/系统使用说明书.md) | 学生、教师、管理员操作 |
| [角色权限与业务规则](docs/角色权限与业务规则.md) | 权限、状态、审核与计分规则 |
| [MQTT 部署说明](docs/MQTT通道部署说明.md) | Broker 配置、主题与设备校验 |
| [历史文档归档](docs/old/README.md) | 旧版系统说明书 |

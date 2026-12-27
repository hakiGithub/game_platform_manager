# plugin-dn API 契约（DN-2 后端 与 DN-3 前端 共同遵守）

> 定稿：2026-12-26 ｜ 前缀 /api/plugin/dn ｜ 统一 Result<T> 包装（code=200 成功）
> 所有路径均以 /api/plugin/dn/instances/{instanceId} 开头（除 /db/test 可用 instanceId 或直接 profile）。

## 1. 连接档案

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /instances/{id}/profile | 取连接档案（dbPassword 不回传，只回 hasPassword） |
| PUT | /instances/{id}/profile | 保存档案（password 留空 = 保留旧值） |
| POST | /instances/{id}/profile/test | 测试连通（返回 boolean + 错误消息） |

## 2. 仪表盘

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /instances/{id}/dashboard | 返回 { connected, dbVersion, accountCount, characterCount, onlineSupported:false, capabilities: [...] } |

## 3. 账号

| 方法 | 路径 | body / query | 说明 |
|---|---|---|---|
| GET | /instances/{id}/accounts | ?keyword=&page=1&size=20 | 分页列表 { records,total,current,size } |
| POST | /instances/{id}/accounts | {accountName, password} | 注册（__NX__CreateAccount，返回 0/1/2/3） |
| POST | /instances/{id}/accounts/{accountName}/reset-password | {password} | 改密（__NX__ModPassword） |
| POST | /instances/{id}/accounts/{accountName}/unlock | 空 | 解封（P_CancelRestraint） |

## 4. 角色

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /instances/{id}/characters | ?accountName= | 按账号查角色（P_GetListCharacterByAccount）；不传则按名称搜索 |
| GET | /instances/{id}/characters/{characterName} | 角色详情 |

## 5. 点券

| 方法 | 路径 | body | 说明 |
|---|---|---|---|
| GET | /instances/{id}/cash/{accountName} | - | 查余额（P_GetCashBalance OUTPUT） |
| POST | /instances/{id}/cash/{accountName} | {balance} | 设置点券（P_ModCashBalance 绝对值） |

## 6. 邮件

| 方法 | 路径 | body | 说明 |
|---|---|---|---|
| POST | /instances/{id}/mail/send | {characterIds:"1,2" 或 [..], coin, items:[{itemId,count}] 最多5组} | P_SendDOLISMail；item count=0 会 103407 |

## 7. 封禁

| 方法 | 路径 | body/query | 说明 |
|---|---|---|---|
| GET | /instances/{id}/restraints | ?targetCode=1&targetName= | 列表 |
| POST | /instances/{id}/restraints | {targetName, targetCode(1账号/2角色), typeCode(1登录/2聊天/3交易), reason, duration?} | P_AddRestraint |
| POST | /instances/{id}/restraints/cancel | {targetName, targetCode, typeCode} | P_CancelRestraint |

## 8. 日志

| 方法 | 路径 | query | 说明 |
|---|---|---|---|
| GET | /instances/{id}/logs | ?date=YYYYMMDD&type=common&keyword=&page=&size= | DNServerLog 按日表 CommonLogs<YYYYMMDD> |

## 9. 未支持（显式占位）

| 方法 | 路径 | 返回 |
|---|---|---|
| GET | /instances/{id}/online | code=50101，message="在线列表通道待实测确认（见调研 R1）" |
| POST | /instances/{id}/kick | code=50101，message="踢下线通道待实测确认"，body {characterName} |

## 10. 命名约定

- 前端页面：DnDashboard / DnAccounts / DnCharacters / DnMail / DnCash / DnRestraints / DnLogs
- 前端 API 文件：src/api/dn.ts
- 菜单 path：/dashboard /accounts /characters /mail /cash /restraints /logs
- 错误码：1xxxx 业务错误；50101 表示该能力未支持

---

## 11. 响应形状（DN-2 实测确定，2026-12-26 补充，DN-3 前端照此实现）

**统一约定**：业务错误 HTTP 200 + `Result.code=1xxxx`（DnExceptionHandler）；未支持能力 = `50101`。

| 接口 | data 形状 |
|---|---|
| GET profile | `{configured, dbHost, dbPort, dbUser, dbDriver, tunnelMode, sshHost, sshPort, sshUser, linkedInstanceId, hasPassword, hasSshPassword, hasSshPrivateKey, version}`（**不返回任何密码**） |
| POST profile/test | `{connected, message}` |
| GET dashboard | `{connected, dbVersion, accountCount, characterCount, onlineSupported:false, capabilities:[...]}` |
| GET accounts / characters | 分页 `{records,total,current,size}` |
| POST accounts | 成功 `{returnCode:0, accountName, message}`；rc=1/2/3 → `Result.code=10101/10102/10103` |
| GET cash/{accountName} | `{accountName, balance}` |
| POST cash/{accountName} | `{accountName, balance, message}` |
| POST mail/send | `{returnCode:0, characterIds, itemGroupCount, coin, message}`；`characterIds` 可为 `"1,2"` 或 `[1,2]`；`items` ≤5 组，count=0 跳过；subject/content/senderName 可选 |
| GET restraints | 数组 `[{typeCode, reasonId, message, startDate, endDate}]` |
| POST restraints | `{restraintId, message}` |
| POST restraints/cancel | `{restraintId, message}` |
| POST accounts/{name}/unlock | `{accountName, cancelled, message}` |
| GET logs | 分页 `{records,total,current,size}`；仅 `type=common`；`date` 缺省今天 |
| GET online / POST kick | `Result.fail(50101, ...)` 恒返回 |

### 11.1 密码语义（**关键纠正**，已核实过程定义）

`__NX__CreateAccount` 与 `__NX__ModPassword` 的 `@NxLoginPwd` 参数是 **6~18 位明文**，过程内部自己算大写 MD5
（`SELECT @NxLoginPwdMD5 = UPPER(substring(sys.fn_VarBinToHexStr(hashbytes('MD5', @NxLoginPwd)),3,32))`）。

**插件绝不能预先把密码 MD5 再传进去**（会双重哈希，玩家永远登不上）。`DnSqlSupport.md5Upper` 只可用于比对/校验，不可用于传参。

证据：`F:\game\dn\50\analysis\gm-audit-20261221\sql-defs\DNMembership.__NX__CreateAccount.sql` 参数注释原文：
`@NxLoginPwd varchar(18)-- 明文，严格限制6~18位，这个要固定varchar，否则后面的MD5就会算错`。

### 11.2 错误码

| code | 含义 |
|---|---|
| 10101 | 账号已存在 |
| 10102 | 用户名/密码位数不正确（6~18） |
| 10103 | 注册其他错误 |
| 50101 | 该能力未支持（在线列表 / 踢下线 待实测确认） |

---

## 12. DN-2 实现后补充（2026-12-26，已实现并 69 UT 通过）

| 项 | 实际行为 |
|---|---|
| POST /restraints `duration` | 单位=**天**；null/不传 → 默认 7 天；**0 → 永久**（EndDate=2079-06-06）；负数 → 10001 |
| GET /restraints 每项 | `{targetCode,targetName,typeCode,typeName,reasonId,message,startDate,endDate}` |
| GET /dashboard capabilities | `[{name, proc, available}]`；另有 `probeFailed` 与可选 `message`；**未配置档案仍返回 200（connected=false）** |
| 未配置档案调业务接口 | `code=10010` |
| tunnelMode=tunnel | `code=10011`（SSH 隧道暂未实现，显式拒绝；前端不提供该选项） |
| 日志 type | 仅 `common`；ping/speedhack 返回 10001 |
| 改密 | `__NX__ModPassword(@AccountName varchar(18), @NxLoginPwd varchar(18))`，明文入参，0 成功 / 1 账号不存在 / 2 未知 |
| 查余额 | 先只读确认账号存在（不存在 → 10606），再调 P_GetCashBalance(accountId, accountName, OUTPUT) |

### 12.1 额外业务码

| code | 含义 |
|---|---|
| 10001 | 参数错误 |
| 10010 | 未配置连接档案 |
| 10011 | SSH 隧道未实现 |
| 10201 / 10202 | 改密账号不存在 / 其他错误 |
| 10301 | 账号或角色不存在 |
| 10401 ~ 10408 | 邮件相关（角色不存在、数量 0 等） |
| 105xx | 封禁相关 |
| 10601 ~ 10606 | 点券相关（10606 查余额时账号不存在） |

### 12.2 错误传播机制（重要实现注记）

业务异常 `DnBusinessException` **继承宿主 `com.gameplatform.common.exception.BusinessException`**。原因：插件子容器的 `@RestControllerAdvice` 不会被主应用 `ExceptionHandlerExceptionResolver` 发现，只有继承宿主 BusinessException 才能被宿主 `GlobalExceptionHandler` 转成 `Result.fail(code,message)`（HTTP 200）。误以为插件 advice 生效会导致全部错误变 500。

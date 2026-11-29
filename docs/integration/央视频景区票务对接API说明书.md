# 央视频景区票务对接 API 说明书

文档版本：1.1<br>
接口版本：v1<br>
编写日期：2026-11-27<br>

字段与流程以央视频提供的 ApiPost 在线接口文档为准；在线文档与锁票参数表 PDF 冲突时，以在线文档为准。唯一例外是锁票 `amount` 的类型，按 PDF 取整数。
>
> **文档状态：联调评审稿。** 错误码、联调地址、锁票有效期等事项尚未与央视频最终确认，相关章节标注「待确认」。标注「待确认」的内容不能作为定稿依据，确认后本文同步更新。

## 1. 概述

### 1.1 双方角色

央视频面向游客售票并接收游客支付；供应链中台（下称「中台」）以景区票务系统身份，向央视频提供景区目录、锁票、释放、支付完成同步出票和订单查询五项能力。

| 事项 | 负责方 |
| --- | --- |
| 游客下单、收款、支付结果 | 央视频 |
| 景区目录、票额锁定与释放、出票、取票凭证 | 中台 |
| 项目标识（`app_id`）、联调环境 | 中台 |
| 核销、退票事实的权威来源 | 待确认（见 9.3） |

### 1.2 业务规则

- **逐张实名**：锁票时每张票对应一份游客信息，条数必须等于购票数量。
- **按票面总价锁票**：锁票金额为整数分，必须等于票档单价 × 数量，不考虑优惠。
- **支付通知驱动出票**：央视频收款后调用支付完成接口，中台在本次请求内完成全单出票。
- **一单一组合**：一张订单只包含一个景区、一款门票、一个场次、一个票档，数量可大于 1。
- **首期票种**：按电子票联调。身份证票、纸质票出票后没有二维码时中台拒绝出票，开放范围待确认（见 9.2）。

### 1.3 接口清单

| 序号 | 接口 | 方法 | 路径 | 用途 |
| --- | --- | --- | --- | --- |
| 1 | 景区目录 | GET | `/open-api/yangshipin/v1/project/list` | 拉取当前项目可售的景区、门票、场次和票档 |
| 2 | 锁票 | POST | `/open-api/yangshipin/v1/ticket/lock` | 按逐张实名信息锁定票额 |
| 3 | 释放 | POST | `/open-api/yangshipin/v1/ticket/unlock` | 游客未支付时释放已锁票额 |
| 4 | 支付完成 | POST | `/open-api/yangshipin/v1/order/complete` | 通知已收款，中台同步出票 |
| 5 | 订单查询 | POST | `/open-api/yangshipin/v1/order/info` | 查询已出票订单及取票凭证 |

完整地址为「环境地址 + 路径」。环境地址随联调环境一并确认（见 9.5）。

### 1.4 调用时序

```mermaid
sequenceDiagram
    participant Y as 票务平台
    participant S as 景区票务系统
    Y->>S: 1. GET /project/list
    S-->>Y: 景区→门票→日期→场次→票档
    Y->>S: 2. POST /ticket/lock（逐张实名、整数分金额）
    S-->>Y: 成功，返回 order_no
    alt 游客未支付
        Y->>S: 3. POST /ticket/unlock
        S-->>Y: 成功（票额已释放）
    else 游客已支付
        Y->>S: 4. POST /order/complete
        S-->>Y: 成功（全单票券和取票码已落库）
        Y->>S: 5. POST /order/info
        S-->>Y: 取票码 + 逐票二维码
    end
```

**关键约束：**

- 支付完成接口返回业务成功后，才调用订单查询接口。
- 支付完成接口返回成功，表示全单票券和取票码已经持久化，不是「受理成功」。
- 支付完成接口未返回成功时，不要调用订单查询接口，按 7.3 的重试规则处理。

## 2. 通用约定

### 2.1 协议与编码

| 项目 | 约定 |
| --- | --- |
| 传输 | HTTPS |
| 请求与响应 | JSON，`Content-Type: application/json`，UTF-8 编码 |
| 字段命名 | snake_case，例如 `pay_order_no` |
| 时间字段 | 秒级 Unix 时间戳（整数），北京时间换算 |
| 金额 | 整数分，不带小数 |
| 响应缓存 | 接口响应不缓存，不要在客户端或代理缓存含票码的响应 |

### 2.2 标识说明

| 标识 | 来源 | 说明 |
| --- | --- | --- |
| `project_id` | 中台 | 景区编码，对应目录接口的 `items[].project_id`。**仅作业务参数，不能用来识别项目** |
| `repertoire_id` | 中台 | 门票编码 |
| `session_id` | 中台 | 场次编码 |
| `price_id` | 中台 | 票档编码 |
| `pay_order_no` | 央视频 | 央视频业务订单号，项目内唯一 |
| `order_no` | 中台 | 中台订单号，锁票成功后返回 |

- 四个 `*_id` 只能使用目录接口返回的值，不要自行拼接或推算。
- 所有编号均按字符串处理，不要转成数字，不要依赖长度或前缀。
- `pay_order_no` 是幂等键。同一 `pay_order_no` 重发锁票请求且业务参数一致时，返回原订单号；参数不一致时返回冲突。

### 2.3 响应结构

```json
{"status":200,"message":"成功","data":{}}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `status` | number | 业务状态，`200` 为成功，其余见第 7 章 |
| `message` | string | 结果说明，仅供排查，不要依赖文案做程序判断 |
| `data` | object / null | 业务数据；失败时或接口无业务数据时无此字段 |

- 成功时 HTTP 状态码为 200，`status=200`。
- 成功且无业务数据的接口（释放、支付完成）只返回 `status` 和 `message`。
- 失败时 HTTP 状态码与 `status` 取值相同，见第 7 章。

### 2.4 环境地址

| 环境 | 地址 | 说明 |
| --- | --- | --- |
| 联调 | 待确认 | 见 9.5 |
| 生产 | 待确认 | 见 9.5 |

## 3. 项目标识

在线接口文档的鉴权配置为「无需认证」，五个接口均不要求签名。央视频调用时只需在请求头携带 `app_id`，中台用它确定这次请求属于哪个采购项目。

> 在线文档与锁票参数表 PDF 在鉴权上不一致：PDF §1.4 描述了 `app_id`、`timestamp`、`signature` 的 MD5 签名，在线文档为无需认证。两者冲突时以在线文档为准，因此**不需要传 `timestamp` 和 `signature`**。

### 3.1 请求头

| Header | 必填 | 说明 |
| --- | --- | --- |
| `app_id` | 是 | 中台分配的项目应用标识，最长 128 字符 |
| `timestamp` | 否 | 不需要传。传了也不校验 |
| `signature` | 否 | 不需要传。传了也不校验 |

每个请求头只传一个值，不能重复声明。

### 3.2 `app_id` 的作用

| 用途 | 说明 |
| --- | --- |
| 确定采购项目 | 目录只返回该项目的可售内容 |
| 确定订单归属 | 锁票创建的订单记在该项目下；释放、支付完成、订单查询只能操作该项目自己的订单 |
| 校验开通能力 | 该项目未开通景区票务能力时，请求被拒绝 |

- `app_id` 由中台按环境分配，联调和生产不要混用。
- `app_id` 不是密钥，但它决定订单归属，请勿公开。
- 请求体里的 `project_id` 是景区编码，只用于指定景区，不能用来识别项目。

### 3.3 请求示例

```http
GET /open-api/yangshipin/v1/project/list HTTP/1.1
Host: <环境地址>
app_id: demo_app_0001
```

```http
POST /open-api/yangshipin/v1/ticket/lock HTTP/1.1
Host: <环境地址>
Content-Type: application/json
app_id: demo_app_0001

<请求体见 4.2>
```


## 4. 接口定义

### 4.1 景区目录

拉取当前项目可售的景区目录。目录按「景区 → 门票 → 日期 → 场次 → 票档」组织，只返回请求头 `app_id` 对应项目有权销售的内容。

**请求**

```http
GET /open-api/yangshipin/v1/project/list
```

无业务请求参数。景区范围由请求头 `app_id` 对应的项目决定，不通过参数指定。

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `total` | number | 景区数量 |
| `items` | array | 景区列表；无可售内容时为空数组 |
| `items[].project_id` | string | 景区编码 |
| `items[].name` | string | 景区名称 |
| `items[].image` | string | 景区主图地址 |
| `items[].city_id` | string | 城市编码 |
| `items[].city_name` | string | 城市名称 |
| `items[].city_address` | string | 景区地址 |
| `items[].project_desc` | string | 景区介绍 |
| `items[].ticket_notice` | array | 购票须知，字符串数组 |
| `items[].price_min` | string | 最低展示价格文案，不用于计价 |
| `items[].price_info` | string | 价格说明文案，不用于计价 |
| `items[].start_time` | number | 销售开始时间 |
| `items[].end_time` | number | 销售结束时间 |
| `items[].repertoire` | array | 门票列表 |
| `items[].repertoire[].repertoire_id` | string | 门票编码 |
| `items[].repertoire[].name` | string | 门票名称 |
| `items[].repertoire[].image` | string | 门票主图地址 |
| `items[].repertoire[].repertoire_desc` | string | 门票介绍 |
| `items[].repertoire[].repertoire_notice` | string | 门票使用须知 |
| `items[].repertoire[].use_mode` | number | 使用方式：`0` 期票，`1` 日历票 |
| `items[].repertoire[].ticket_mode` | number | 票种：`1` 电子票，`2` 身份证票，`3` 纸质票 |
| `items[].repertoire[].start_time` | number | 可售开始时间 |
| `items[].repertoire[].end_time` | number | 可售结束时间 |
| `items[].repertoire[].sessions` | array | 按业务日期分组，每组一个对象 |
| `items[].repertoire[].sessions[].date` | string | 业务日期，格式 `yyyy-MM-dd` |
| `items[].repertoire[].sessions[].items` | array | 该日期下的场次列表 |
| `…sessions[].items[].session_id` | string | 场次编码 |
| `…sessions[].items[].name` | string | 场次名称 |
| `…sessions[].items[].drama_remark` | string | 场次备注 |
| `…sessions[].items[].start_time` | number | 场次开始时间 |
| `…sessions[].items[].end_time` | number | 场次结束时间 |
| `…sessions[].items[].prices` | array | 票档列表 |
| `…items[].prices[].price_id` | string | 票档编码 |
| `…items[].prices[].name` | string | 票档名称 |
| `…items[].prices[].price` | number | 单价，整数分 |
| `…items[].prices[].total` | number | 该票档总票数，**不是剩余库存** |

注意：

- `sessions[]` 是按日期分组的数组，真正带 `session_id` 的场次在 `sessions[].items[]` 里。
- `total` 表示总票数，不能当作可售余量。能否购买以锁票结果为准。
- `price_min`、`price_info` 是展示文案，交易金额只以 `prices[].price` 为准。
- 排序固定为景区编码、门票编码、业务日期、场次编码、票档编码升序。

**响应示例**

```json
{
  "status": 200,
  "message": "成功",
  "data": {
    "total": 1,
    "items": [
      {
        "project_id": "SCENIC-A",
        "name": "示例景区",
        "image": "https://example.com/scenic-a.jpg",
        "city_id": "330100",
        "city_name": "杭州市",
        "city_address": "浙江省杭州市示例路 1 号",
        "project_desc": "示例景区介绍",
        "ticket_notice": ["示例购票须知一", "示例购票须知二"],
        "price_min": "60",
        "price_info": "示例价格说明",
        "start_time": 1767196800,
        "end_time": 1830268799,
        "repertoire": [
          {
            "repertoire_id": "REP-A",
            "name": "示例门票",
            "image": "https://example.com/rep-a.jpg",
            "repertoire_desc": "示例门票介绍",
            "repertoire_notice": "示例使用须知",
            "use_mode": 1,
            "ticket_mode": 1,
            "start_time": 1767196800,
            "end_time": 1830268799,
            "sessions": [
              {
                "date": "2026-12-01",
                "items": [
                  {
                    "session_id": "SESSION-A",
                    "name": "示例场次",
                    "drama_remark": "示例场次备注",
                    "start_time": 1796086800,
                    "end_time": 1796119200,
                    "prices": [
                      {"price_id": "PRICE-A", "name": "成人票", "price": 6000, "total": 100}
                    ]
                  }
                ]
              }
            ]
          }
        ]
      }
    ]
  }
}
```

### 4.2 锁票

按逐张实名信息锁定票额。锁票成功返回中台订单号。

**请求**

```http
POST /open-api/yangshipin/v1/ticket/lock
Content-Type: application/json
```

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `project_id` | string | 是 | 景区编码 |
| `repertoire_id` | string | 是 | 门票编码 |
| `session_id` | string | 是 | 场次编码 |
| `price_id` | string | 是 | 票档编码 |
| `quantity` | integer | 是 | 购票数量，正整数 |
| `amount` | integer | 是 | 本单票款，单位分，整数 |
| `pay_order_no` | string | 是 | 央视频订单号 |
| `visitor_infos` | array | 是 | 游客信息，条数必须等于 `quantity` |
| `visitor_infos[].name` | string | 是 | 游客姓名 |
| `visitor_infos[].mobile` | string | 是 | 游客手机号 |
| `visitor_infos[].credentials` | string | 是 | 证件号码 |
| `visitor_infos[].credentials_type` | string | 是 | 证件类型，见下表 |

`credentials_type` 取值：

| 取值 | 说明 |
| --- | --- |
| `idcard` | 居民身份证 |
| `passport` | 护照 |
| `foreign_resident_idcard` | 外国人永久居留身份证 |
| `hk_macao_tw_rp` | 港澳台居民居住证 |
| `tw_travel_permit` | 台湾居民来往大陆通行证 |

校验规则：

- 四个 `*_id` 的组合必须属于同一景区，且在当前项目的可售范围内。
- `amount` 必须等于 `prices[].price` × `quantity`。带小数（如 `12000.5`）或总额不符均拒绝。
- 在线文档把 `amount` 的类型标为 number，本说明按锁票参数表取 integer。两种写法中台都能解析，但请按整数传。
- `visitor_infos` 条数必须等于 `quantity`。
- 历史订单再次锁票按原锁票价格处理，不受目录后续变价影响。

**请求示例**

```json
{"project_id":"SCENIC-A","repertoire_id":"REP-A","session_id":"SESSION-A","price_id":"PRICE-A","quantity":2,"amount":12000,"pay_order_no":"YSP20261201000001","visitor_infos":[{"name":"张三","mobile":"13800000000","credentials":"DEMO-ID-0001","credentials_type":"idcard"},{"name":"李四","mobile":"13900000000","credentials":"DEMO-ID-0002","credentials_type":"idcard"}]}
```

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `order_no` | string | 中台订单号，后续接口使用 |

```json
{"status":200,"message":"成功","data":{"order_no":"202612011200000100000123"}}
```

**幂等与重试**

| 重发时的订单情况 | 结果 |
| --- | --- |
| 业务参数与原请求一致，已锁票 | 返回原 `order_no` |
| 业务参数与原请求一致，上次锁票结果未明 | 中台先向景区核实原结果；确认成功则返回原 `order_no` |
| 业务参数与原请求不一致（包括换游客） | `409` 冲突 |
| 原请求已被景区明确拒绝 | `409` 库存不足 |

### 4.3 释放

游客未支付时，释放已锁定的票额。

**请求**

```http
POST /open-api/yangshipin/v1/ticket/unlock
Content-Type: application/json
```

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `order_no` | string | 是 | 锁票接口返回的中台订单号 |
| `pay_order_no` | string | 是 | 央视频订单号 |

```json
{"order_no":"202612011200000100000123","pay_order_no":"YSP20261201000001"}
```

**响应**

```json
{"status":200,"message":"成功"}
```

返回成功表示景区已确认票额释放。重复释放返回成功。

| 订单情况 | 结果 |
| --- | --- |
| 已锁票 | 执行释放，成功后返回 `200` |
| 已释放 | 直接返回 `200` |
| 已通知支付、出票中、已出票 | `409` 冲突，不会释放 |
| 释放结果未明 | `503`，按 7.3 沿原订单重试 |

### 4.4 支付完成

央视频收款成功后通知中台。中台在本次请求内完成全单出票，全部票券和取票码保存成功后才返回成功。

**请求**

```http
POST /open-api/yangshipin/v1/order/complete
Content-Type: application/json
```

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `order_no` | string | 是 | 锁票接口返回的中台订单号 |
| `pay_order_no` | string | 是 | 央视频订单号 |

```json
{"order_no":"202612011200000100000123","pay_order_no":"YSP20261201000001"}
```

**响应**

```json
{"status":200,"message":"成功"}
```

**重试规则**

| 订单情况 | 结果 |
| --- | --- |
| 已锁票 | 执行出票，全部票券保存成功后返回 `200` |
| 已出票（重复通知） | 直接返回 `200`，不会重复出票，票 ID 不变 |
| 出票中（上次请求未完成） | 中台先向景区核实原出票结果；确认完整则返回 `200`，否则按失败处理 |
| 出票结果未明（超时、只返回部分票券） | `503`，按 7.3 沿原订单重试，不会返回成功 |
| 景区明确拒绝出票 | `422`，支付事实已记录，按 9.4 的流程处理 |
| 订单已释放后才收到支付通知 | `409`，中台记录迟到支付并转人工处置，不重新锁票、不自动退款 |

### 4.5 订单查询

查询已出票订单的状态和取票凭证。只在支付完成接口返回成功后调用。

**请求**

```http
POST /open-api/yangshipin/v1/order/info
Content-Type: application/json
```

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `order_no` | string | 是 | 锁票接口返回的中台订单号 |
| `pay_order_no` | string | 是 | 央视频订单号 |

```json
{"order_no":"202612011200000100000123","pay_order_no":"YSP20261201000001"}
```

**响应 `data`**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `order_info` | object | 订单信息 |
| `order_info.order_no` | string | 中台订单号 |
| `order_info.electronic_code` | string | 订单级取票码 |
| `order_info.status` | number | 订单状态，整数，取值见下表 |
| `ticket_info` | array | 逐票信息，条数等于购票数量 |
| `ticket_info[].id` | string | 票 ID，重复查询保持不变 |
| `ticket_info[].price_id` | string | 票档编码 |
| `ticket_info[].price` | number | 单票价格，整数分，为锁票时的价格 |
| `ticket_info[].code_image` | string | 逐票二维码 |
| `ticket_info[].ticket_status` | string | 票券状态，**字符串**，取值见下表 |

订单状态 `order_info.status`：

| 取值 | 说明 |
| --- | --- |
| `1` | 待支付 |
| `2` | 出票中 |
| `3` | 已支付未使用 |
| `4` | 已取消 |
| `5` | 已核销 |
| `6` | 已退款 |
| `7` | 部分核销 |
| `8` | 部分退 |

票券状态 `ticket_info[].ticket_status`：

| 取值 | 说明 |
| --- | --- |
| `"1"` | 未使用 |
| `"2"` | 已核销 |
| `"3"` | 已退票 |

**当前实现范围：** 订单查询只返回已出票订单。未出票订单（含待支付、出票中、已取消）调用时返回 `409`。订单状态的 `1`、`2`、`4` 是协议定义值，当前实现不会返回，后续开放范围见 9.6。

**响应示例**

```json
{
  "status": 200,
  "message": "成功",
  "data": {
    "order_info": {
      "order_no": "202612011200000100000123",
      "electronic_code": "DEMO-E-CODE-0001",
      "status": 3
    },
    "ticket_info": [
      {"id":"DEMO-TICKET-0001","price_id":"PRICE-A","price":6000,"code_image":"DEMO-QR-0001","ticket_status":"1"},
      {"id":"DEMO-TICKET-0002","price_id":"PRICE-A","price":6000,"code_image":"DEMO-QR-0002","ticket_status":"1"}
    ]
  }
}
```

## 5. 状态说明

### 5.1 订单流转

```mermaid
stateDiagram-v2
    [*] --> 已锁票: 锁票成功
    已锁票 --> 已取消: 释放成功
    已锁票 --> 出票中: 收到支付通知
    出票中 --> 已出票: 全单票券保存成功
    已出票 --> 已出票: 核销、退票只更新逐票状态
```

| 状态 | 说明 |
| --- | --- |
| 已锁票 | 票额已锁定，等待央视频支付结果 |
| 已取消 | 票额已释放 |
| 出票中 | 已收到支付通知，出票处理中 |
| 已出票 | 全单票券和取票码已生成 |

### 5.2 订单状态与票券状态的对应

已出票订单的 `order_info.status` 由逐票 `ticket_status` 汇总得出：

| 逐票状态组合 | `order_info.status` |
| --- | --- |
| 全部未使用 | `3` |
| 全部已核销 | `5` |
| 全部已退票 | `6` |
| 未使用与已核销并存 | `7` |
| 未使用与已退票并存 | `8` |
| 已核销与已退票并存 | 待确认，见 9.3 |

## 6. 数据安全

- 游客姓名、手机号、证件号码仅用于出票，中台加密保存，不出现在日志中。
- `electronic_code`、`code_image` 属于取票凭证，请按敏感数据保存和展示，不要写入日志。
- 每次订单查询都会记录访问审计。
- 无需签名，没有需要保管的密钥。`app_id` 决定订单归属，请只保存在服务端，不要放入前端页面。

## 7. 错误码（待确认）

> **当前错误码是中台按标准 HTTP 语义给出的建议值，尚未与央视频确认。** 央视频在线接口文档的「状态码说明」为空，只约定了 `status=200` 表示成功、其他都是失败，没有定义失败码。确认后本文同步更新。

### 7.1 错误响应结构

```json
{"status":404,"message":"项目或订单不可访问"}
```

失败时没有 `data` 字段。

### 7.2 错误码表

| HTTP 状态码 | `status` | `message` | 含义 | 处理建议 |
| --- | --- | --- | --- | --- |
| `400` | `400` | 参数错误 | 必填字段缺失、类型不符、金额或游客条数不符 | 修正参数后重发，不要重试相同请求 |
| `401` | `401` | 认证失败 | 请求头缺少 `app_id`、`app_id` 不存在或未启用、项目未开通景区能力 | 核对 `app_id` 与项目开通情况 |
| `404` | `404` | 项目或订单不可访问 | 订单不存在、订单号与央视频订单号不匹配、票档不在本项目可售范围 | 核对编号，不要换号重试 |
| `409` | `409` | 库存不足 | 票额不足或景区明确拒绝锁票 | 提示用户，可换场次或票档 |
| `409` | `409` | 订单状态或请求参数冲突 | 订单当前状态不允许该操作，或同一 `pay_order_no` 参数不一致 | 按第 4 章各接口的状态表处理 |
| `422` | `422` | 出票失败 | 景区明确拒绝出票 | 联系中台处理，见 9.4 |
| `503` | `503` | 结果待核实，请沿原订单重试 | 景区调用超时或返回结果不完整 | 按 7.3 重试 |
| `503` | `503` | 景区供应商尚未接入 | 环境未配置景区供应商 | 联系中台 |

- `409` 的两种情况 `message` 不同，可按 `message` 区分，但不要依赖文案做关键逻辑判断。
- 双订单号不匹配与跨项目访问使用同一响应，不透露订单是否存在。

### 7.3 重试规则

| 接口 | 返回 `503` 时 | 重发是否安全 |
| --- | --- | --- |
| 锁票 | 沿原 `pay_order_no` 和原参数重发 | 安全，不会产生第二笔订单 |
| 释放 | 沿原双订单号重发 | 安全 |
| 支付完成 | 沿原双订单号重发 | 安全，不会重复出票 |
| 订单查询 | 稍后重发 | 安全，只读 |

- 重试间隔和次数上限待确认，见 9.1。
- 不要换 `pay_order_no` 重新锁票或重新出票。
- `422`、`409` 不要自动重试，按对应处理建议操作。

## 8. 联调

### 8.1 联调准备

中台向央视频提供：

| 项目 | 说明 |
| --- | --- |
| 联调环境地址 | 待确认 |
| `app_id` | 按环境分别提供，不要跨环境混用 |
| 测试景区与票档 | 可售的景区、门票、场次、票档及单价 |

### 8.2 联调用例

| 编号 | 场景 | 预期 |
| --- | --- | --- |
| C1 | 拉取目录 | 返回授权范围内的景区和票档 |
| C2 | 单价 6000 分购买 2 张，传 2 份游客信息、`amount=12000` | 锁票成功，返回 `order_no` |
| C3 | 同 C2，只传 1 份游客信息 | `400` |
| C4 | 同 C2，`amount=11999` | `400` |
| C5 | 同 C2，`amount=12000.5` | `400` |
| C6 | 对 C2 的订单重发锁票，参数一致 | 返回原 `order_no` |
| C7 | 对 C2 的订单重发锁票，更换游客 | `409` |
| C8 | 锁票后释放 | `200`；再次释放仍 `200`；之后调用支付完成返回 `409` |
| C9 | 对 C2 的订单调用支付完成，再查询订单 | 支付完成 `200`；查询返回 `status=3`、取票码和 2 条 `ticket_status="1"` 的票 |
| C10 | 对已出票订单重发支付完成，再查询订单 | `200`；票 ID 与 C9 一致 |
| C11 | 使用其他项目的 `app_id` 查询 C2 的订单 | `404` |
| C13 | 请求头不带 `app_id` | `401` |
| C14 | 使用未开通景区能力的项目的 `app_id` | `401` |

## 9. 待确认事项

以下事项需要双方确认后，本文才能作为定稿。

### 9.1 访问控制与错误码

鉴权已确定按在线文档执行，不需要签名。由此带来以下需要双方确认的事项：

| 编号 | 问题 |
| --- | --- |
| 来源限制 | 没有签名，任何拿到 `app_id` 的调用方都能以该项目身份锁票、释放、通知支付。中台入口需要只放行央视频出口 IP，或走专线、mTLS。请提供央视频出口 IP 段，并确认由哪方负责、联调前能否具备 |
| 出票通知的可信度 | 支付完成接口没有签名，中台无法分辨通知是否来自央视频。来源限制落实前，中台不开放公网入口 |
| 错误码 | 第 7 章的 HTTP 状态码和 `status` 取值是否接受；如央视频有自己的码表，请提供 |
| 重试 | `503` 的重试间隔、次数上限和支付完成接口的等待时限 |

### 9.2 票种与目录

| 编号 | 问题 |
| --- | --- |
| 首期票种 | 首期只开放电子票，还是同时开放身份证票、纸质票。后两种票如无二维码，`code_image` 传什么值 |
| 期票 | `use_mode=0` 的期票使用哪个场次标识；首期是否只做日历票 |
| 余量 | 央视频是否需要实时可售余量。当前只提供总票数 `total` |

### 9.3 核销与退票

| 编号 | 问题 |
| --- | --- |
| 核销事实 | 权威核销事实由景区还是央视频提供，通过回调还是中台主动查询更新 |
| 退票 | 退票、退款由谁发起，中台是否需要提供退票接口（当前不提供） |
| 混合状态 | 同一订单既有已核销又有已退票的票时，`order_info.status` 返回 `7` 还是 `8`。当前实现遇到此情况会报错，确认前不要产生这种订单 |

### 9.4 锁期与迟到支付

| 编号 | 问题 |
| --- | --- |
| 锁票有效期 | 锁票有效期多长，以哪方时间为准 |
| 到期释放 | 锁票超时后由谁负责释放：央视频调用释放接口，还是中台自动释放 |
| 迟到支付 | 订单已释放后央视频才收到支付成功时，如何对账和处置（退款由哪方发起） |
| 出票失败 | 支付完成返回 `422` 后，退款由哪方发起，如何对账 |

### 9.5 环境

| 编号 | 问题 |
| --- | --- |
| 联调地址 | 双方的联调网关地址、公网前缀 |
| 生产地址 | 生产网关地址 |
| 项目标识 | 联调与生产的 `app_id` 交付方式 |
| 联调安排 | 可用的测试景区、订单数据和双方验收责任人 |

### 9.6 订单查询范围

| 编号 | 问题 |
| --- | --- |
| 查询范围 | 当前订单查询只返回已出票订单。央视频是否需要在出票前查询待支付、出票中、已取消状态 |
| 已取消订单 | 已取消订单是否需要可查询，用于对账 |

## 10. 当前实现状态

| 项目 | 状态 |
| --- | --- |
| 五个接口的协议、校验和状态流转 | 已实现，本地自动化测试通过 |
| 真实景区供应商适配 | 未接入。未配置供应商时，锁票、释放、支付完成返回 `503` |
| 与央视频实机联调 | 未执行 |
| 网关对外路由 | 已实现，默认关闭，联调时开启 |
| 访问控制 | **与本文不一致，待改造。** 当前代码仍按 PDF 的 MD5 签名校验，不带签名的请求会返回 `401`。需改为只凭 `app_id` 识别项目，改造完成前无法按本文联调。默认关闭 |
| 核销、退票事实更新 | 未实现，待 9.3 确认 |
| 锁票到期自动释放 | 未实现，待 9.4 确认 |

内部设计见 [央视频景区票务接入整体设计](../superpowers/specs/2026-11-25-yangshipin-scenic-ticket-design.md)、[央视频景区票务接入详细设计](../superpowers/specs/2026-11-25-yangshipin-scenic-ticket-detailed-design.md)，本地验证记录见 [集成测试记录](../集成测试.md)。

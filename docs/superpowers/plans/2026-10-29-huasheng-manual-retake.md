# 华昇原单受控取卡实施计划

依据：`docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#14-本轮已批准实施供应商成功但本地缺卡的受控取卡`。用户已批准实施并执行两笔指定原单，操作人为admin。

- [x] 协议/API：先扩展071升级、独立取卡权限和请求契约红灯，再加迁移、marker、常量、handler和Controller（子代理负责，父代理审查）。
- [x] 核心：先补缺卡QUERY/禁止失败及TAKE真实MySQL回归；扩展可核实资格，新建受控TAKE受理/认领/独立结果留证/原生命周期交付和watchdog，不重置旧自动历史。
- [x] 两阶段审阅：设计符合性及代码质量，解决发现后运行全供应链单元/架构及受影响契约/真实MySQL门禁。
- [ ] 记录联调与新增迁移；提交推送后仅发布供应链服务，应用071及必要的system权限SQL。
- [ ] 通过admin正常登录分别执行两笔原单VERIFY→TAKE；无登录凭据不得伪造身份；检查资产完整、订单成功、原预留各只COMMIT一次，Case保留，提交发布/实测记录。

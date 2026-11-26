package com.aifuli.module.supplychain.tradecore.catalog.scenic;

/** 一张票对应的一份完整实名资料；只在协议入口校验一次，内部按不可变对象传递。 */
public record ScenicTicketVisitor(String name, String mobile, String credentials, String credentialsType) {
}

package com.aifuli.module.supplychain.supplieradapter.scenic;

import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketVisitor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 景区履约唯一供应商扩展点；具体供应商协议、地址、鉴权与报文留待接入。
 * 生产容器不注册模拟实现；缺少实现时编排层明确拒绝，不生成本地假票。
 */
public interface ScenicTicketSupplier {
    SupplierResult<LockData> lock(LockRequest request);
    SupplierResult<ReleaseData> release(ReleaseRequest request);
    SupplierResult<IssueData> issue(IssueRequest request);
    SupplierResult<QueryData> query(QueryRequest request);

    enum Outcome { SUCCEEDED, REJECTED, UNKNOWN }
    record SupplierResult<T>(Outcome outcome, T data, String reasonCode) {
        public static <T> SupplierResult<T> success(T data) { return new SupplierResult<>(Outcome.SUCCEEDED, data, null); }
        public static <T> SupplierResult<T> rejected(String reasonCode) { return new SupplierResult<>(Outcome.REJECTED, null, reasonCode); }
        public static <T> SupplierResult<T> unknown(String reasonCode) { return new SupplierResult<>(Outcome.UNKNOWN, null, reasonCode); }
    }
    record TicketRef(int ticketSeq, ScenicTicketVisitor visitor) { }
    record LockRequest(String orderNo, String requestNo, String scenicCode, String repertoireCode,
                       String sessionCode, String priceCode, int quantity, List<TicketRef> tickets) { }
    record LockData(String lockReference, LocalDateTime expiresAt) { }
    record ReleaseRequest(String orderNo, String requestNo, String lockReference) { }
    record ReleaseData(String externalReference) { }
    record IssueRequest(String orderNo, String requestNo, String lockReference, List<Integer> ticketSequences) { }
    record IssuedTicket(int ticketSeq, String ticketId, String codeImage) { }
    record IssueData(String electronicCode, List<IssuedTicket> tickets) { }
    record QueryRequest(String orderNo, String requestNo, String externalReference) { }
    record QueryData(LockData lock, ReleaseData release, IssueData issue) { }
}

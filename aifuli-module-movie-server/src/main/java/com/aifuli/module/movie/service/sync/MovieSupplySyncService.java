package com.aifuli.module.movie.service.sync;

import com.aifuli.module.movie.dal.dataobject.mysql.*;
import com.aifuli.module.movie.dal.mongo.CinemaScheduleRepository;
import com.aifuli.module.movie.enums.MovieChannel;
import com.aifuli.module.movie.framework.supply.MovieSupplyProperties;
import com.aifuli.module.movie.framework.supply.MovieSupplyProperties.Account;
import com.aifuli.module.movie.integration.supplier.MovieSupplyClient;
import com.aifuli.module.movie.integration.supplier.SupplierMovieData.*;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import static com.aifuli.module.movie.enums.MovieDataStatus.ENABLED;

/**
 * 供给采集编排；每条主数据独立事务，每个影院独立快照，故障不扩大删除范围。
 * 对外入口仅是内部服务和条件调度 Bean，不暴露绕过安全链的 HTTP 接口。
 * 设计：docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#5-同步调度与恢复
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MovieSupplySyncService {
    /** JC 文档 §4.7 支持的订单类型，不能接受任意分钟数字。 */
    private static final Set<String> JC_DELIVERY_OPTIONS = Set.of("8", "15", "30");
    /** 分页防护配置，账号不再由此配置绑定。 */
    private final MovieSupplyProperties properties;
    /** 每轮从中台获取所选渠道的账号和凭证快照。 */
    private final MovieSupplierAccountProvider accountProvider;
    /** 已注册的供给端口，按渠道枚举精确选择。 */
    private final List<MovieSupplyClient> clients;
    /** MySQL 主数据事务服务。 */
    private final MovieMasterDataService masterData;
    /** 排期领域转换与 Mongo 持久化各自独立。 */
    private final MovieScheduleConverter documents;
    private final CinemaScheduleRepository schedules;
    /** 跨实例同步互斥锁。 */
    private final MovieSyncLock syncLock;

    /** 启动只校验全局参数；账号在任务开始时读取，不让启动触发跨服务采集。 */
    @PostConstruct
    public void validateConfiguration() {
        if (properties.getMaxPages() < 1 || properties.getMaxPages() > 10000) {
            throw new IllegalArgumentException("movie.supply.max-pages 必须介于 1 和 10000");
        }
        properties.snapshotScheduleExecution();
    }

    /** 每轮校验中台快照，不打印含密钥的账号对象。 */
    private void validateAccounts(List<Account> accounts) {
        Set<String> refs = new HashSet<>();
        for (Account account : accounts) {
            if (account.getAccountRef() == null || !account.getAccountRef().matches("[A-Za-z0-9_-]{1,64}")
                    || !refs.add(account.getAccountRef())) {
                throw new IllegalArgumentException("电影账号引用缺失、重复或包含不允许字符");
            }
            if (!account.isEnabled()) {
                continue;
            }
            if (account.getChannel() == null || account.getConfigVersion() == null || account.getConfigVersion().isBlank()
                    || account.getBaseUrl() == null || account.getBaseUrl().isBlank()
                    || account.getAppId() == null || account.getAppId().isBlank()
                    || account.getAppSecret() == null || account.getAppSecret().isBlank()
                    || account.getConnectTimeout() == null || account.getConnectTimeout().isNegative() || account.getConnectTimeout().isZero()
                    || account.getRequestTimeout() == null || account.getRequestTimeout().isNegative() || account.getRequestTimeout().isZero()
                    || account.getMinRequestInterval() == null || account.getMinRequestInterval().isNegative()
                    || account.getMinRequestInterval().compareTo(java.time.Duration.ofMinutes(1)) > 0
                    || !validDeliveryOptions(account)) {
                throw new IllegalArgumentException("电影启用账号配置不完整或请求间隔不在 0 到 1 分钟范围：" + account.getAccountRef());
            }
            client(account);
        }
    }

    /** 仅 JC 使用 deliverMinutes，要求档位有效且不重复，其它渠道不受该私有参数约束。 */
    private static boolean validDeliveryOptions(Account account) {
        if (account.getChannel() != MovieChannel.JC) {
            return true;
        }
        if (account.getDeliverMinutes() == null) {
            return false;
        }
        List<String> options = List.of(account.getDeliverMinutes().split(",", -1));
        return JC_DELIVERY_OPTIONS.containsAll(options) && new HashSet<>(options).size() == options.size();
    }

    /**
     * 手工全量初始化入口，不注册日常调度；阶段失败或锁忙即中止，完成前置数据后再手工重跑。
     * 各阶段复用独立入口及其锁，避免初始化路径与周期任务形成两套实现。
     */
    public void synchronizeMasterData() {
        log.info("电影主数据手工初始化开始");
        if (enabledAccounts().isEmpty()) {
            throw new IllegalStateException("电影主数据初始化需要至少一个启用的供应商账号");
        }
        synchronizeCities();
        synchronizeSoonFilms();
        synchronizeHotFilms();
        synchronizeCinemas();
        log.info("电影主数据手工初始化完成");
    }

    /** 先同步 JC/LX 提供标准编码的城市，再处理 JY 的唯一同名匹配。 */
    public void synchronizeCities() {
        List<Account> accounts = enabledAccounts();
        log.info("电影城市同步开始 accounts={}", accounts.size());
        if (accounts.isEmpty()) {
            return;
        }
        syncLock.execute(MovieSyncScope.CITY, guard -> {
            SyncSummary summary = new SyncSummary("city");
            for (Account account : accounts) {
                guard.run();
                try {
                    for (City city : client(account).cities(account)) {
                        guard.run();
                        summary.run(account, "city:" + city.supplierId(), () -> masterData.syncCity(account.getChannel(), city));
                    }
                } catch (RuntimeException exception) {
                    summary.failure(account, "cities", exception);
                }
            }
            summary.finish();
        });
    }

    /** 只拉热映影片接口，可独立于待映任务高频执行。 */
    public void synchronizeHotFilms() {
        synchronizeFilms(false);
    }

    /** 只拉待映影片接口，不顺带拉热映、城市或影院。 */
    public void synchronizeSoonFilms() {
        synchronizeFilms(true);
    }

    /** 两类影片分别统计结果，但共享 FILM 锁保护标准影片及 Mapping。 */
    private void synchronizeFilms(boolean presell) {
        List<Account> accounts = enabledAccounts();
        String stage = presell ? "soon-film" : "hot-film";
        log.info("电影影片同步开始 stage={}, accounts={}", stage, accounts.size());
        if (accounts.isEmpty()) {
            return;
        }
        syncLock.execute(MovieSyncScope.FILM, guard -> {
            SyncSummary summary = new SyncSummary(stage);
            for (Account account : accounts) {
                guard.run();
                try {
                    for (Film film : client(account).films(account, presell)) {
                        guard.run();
                        summary.run(account, "film:" + film.supplierId(), () -> masterData.syncFilm(account.getChannel(), film));
                    }
                } catch (RuntimeException exception) {
                    summary.failure(account, stage, exception);
                }
            }
            summary.finish();
        });
    }

    /** 按渠道能力拉取城市或全国影院，入库依赖已有城市映射，不隐式触发城市同步。 */
    public void synchronizeCinemas() {
        List<Account> accounts = enabledAccounts();
        log.info("电影影院同步开始 accounts={}", accounts.size());
        if (accounts.isEmpty()) {
            return;
        }
        syncLock.execute(MovieSyncScope.CINEMA, guard -> {
            SyncSummary summary = new SyncSummary("cinema");
            for (Account account : accounts) {
                guard.run();
                // LX 只有全国影院接口，每账号每轮拉取一次；缺城市映射仍按单影院报告。
                MovieSupplyClient supplyClient = client(account);
                if (supplyClient.supportsAllCinemas()) {
                    try {
                        for (Cinema cinema : supplyClient.allCinemas(account)) {
                            guard.run();
                            summary.run(account, "cinema:" + cinema.supplierId(),
                                    () -> masterData.syncCinema(account.getChannel(), cinema));
                        }
                    } catch (RuntimeException exception) {
                        summary.failure(account, "all-cinemas", exception);
                    }
                    continue;
                }
                List<MovieCityMappingDO> cities = masterData.cities(account.getChannel());
                if (cities.isEmpty()) {
                    summary.failure(account, "cities", new MissingMovieMappingException("影院同步前请先初始化渠道城市映射"));
                }
                for (MovieCityMappingDO city : cities) {
                    guard.run();
                    try {
                        List<Cinema> cinemas = client(account).cinemas(account, city.getSupplierCityId());
                        for (Cinema cinema : cinemas) {
                            if (!city.getSupplierCityId().equals(cinema.supplierCityId())) {
                                throw new IllegalStateException("供应商影院返回了其它城市的数据");
                            }
                            guard.run();
                            summary.run(account, "cinema:" + cinema.supplierId(), () -> masterData.syncCinema(account.getChannel(), cinema));
                        }
                    } catch (RuntimeException exception) {
                        summary.failure(account, "cinemas:" + city.getSupplierCityId(), exception);
                    }
                }
            }
            summary.finish();
        });
    }

    /**
     * 排期按账号游标分页、跨页有界并发；账号全部收割且工作线程退出后才释放整轮类别锁。
     * 设计：docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#77-排期同步减少往返与跨页连续派发2026-11-05
     */
    public void synchronizeSchedules() {
        MovieSupplyProperties.ScheduleExecution execution = properties.snapshotScheduleExecution();
        List<Account> accounts = enabledAccounts();
        log.info("[movieScheduleSync][电影排期同步开始] accounts={}, concurrency={}, queueCapacity={}",
                accounts.size(), execution.concurrency(), execution.queueCapacity());
        if (accounts.isEmpty()) {
            return;
        }
        syncLock.execute(MovieSyncScope.SCHEDULE, guard -> {
            MovieScheduleSyncMetrics metrics = new MovieScheduleSyncMetrics();
            try {
                schedules.verifyStorage();
                SyncSummary summary = new SyncSummary("schedule");
                // 执行器必须在锁内关闭，不能让取消后的在途提交跨越锁生命周期。
                try (MovieScheduleSyncExecutor<ScheduleResult> executor = new MovieScheduleSyncExecutor<>(
                        execution.concurrency(), execution.queueCapacity(), metrics.guard(guard))) {
                    Runnable taskGuard = executor.guard();
                    // 高频本地检查与真实锁探测分开，避免转换每部影片都竞争同一 JDBC 连接。
                    Runnable cancellationCheck = executor.cancellationCheck();
                    for (Account account : accounts) {
                        // 同一账号跨页共用接收器，结果只能由调度线程写入汇总。
                        Consumer<ScheduleResult> receiver = result -> summary.completed(account,
                                "schedule:" + result.supplierCinemaId(), result.failure());
                        long afterId = 0;
                        while (true) {
                            taskGuard.run();
                            List<MovieCinemaMappingDO> page = masterData.cinemas(account.getChannel(), afterId);
                            if (page.isEmpty()) {
                                if (afterId == 0) {
                                    summary.failure(account, "cinemas",
                                            new MissingMovieMappingException("排期同步前请先初始化渠道影院映射"));
                                }
                                break;
                            }
                            executor.submit(page, mapping -> collectCinemaSchedule(
                                    account, mapping, taskGuard, cancellationCheck, metrics), receiver);
                            // 游标仅表示本轮扫描位置；窗口中的在途影院不受页尾慢请求阻塞。
                            afterId = page.getLast().getId();
                        }
                        // 扫描结束不代表同步完成；账号切换前必须收割全部独立影院结果。
                        executor.await(receiver);
                    }
                    summary.finish();
                }
            } finally {
                // try-with-resources 已经等待全部工作线程退出，读取最终累计值不会遗漏在途工作。
                metrics.finish(execution.concurrency(), execution.queueCapacity());
            }
        });
    }

    /** 工作线程只返回普通影院结果；失锁和取消立即传播为整轮终止。 */
    private ScheduleResult collectCinemaSchedule(Account account, MovieCinemaMappingDO mapping, Runnable guard,
                                                 Runnable cancellationCheck, MovieScheduleSyncMetrics metrics) {
        try {
            syncCinemaSchedule(account, mapping, guard, cancellationCheck, metrics);
            return new ScheduleResult(mapping.getSupplierCinemaId(), null);
        } catch (MovieSyncAbortedException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            if (Thread.currentThread().isInterrupted()) {
                throw new MovieSyncAbortedException("电影影院同步被中断", exception);
            }
            return new ScheduleResult(mapping.getSupplierCinemaId(), exception);
        }
    }

    /** 有限工作窗口内的影院结果，不携带供应商响应、签名或完整账号配置。 */
    private record ScheduleResult(String supplierCinemaId, RuntimeException failure) {
    }

    /**
     * 完整解析及映射成功后才提交整院快照；每个工作线程独占转换缓存和 MongoDB 会话。
     * 影片按本影院批量解析，逐场仅检查内存取消；真实锁守卫保留在外呼和仓库事务边界。
     * 阶段计时只记录数值，失败由调度线程统一汇总，不在工作线程重复输出异常。
     * 设计：docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#77-排期同步减少往返与跨页连续派发2026-11-05
     */
    private void syncCinemaSchedule(Account account, MovieCinemaMappingDO mapping, Runnable guard,
                                    Runnable cancellationCheck, MovieScheduleSyncMetrics metrics) {
        CinemaScheduleRepository.Refresh refresh = metrics.measure(MovieScheduleSyncMetrics.Phase.REFRESH,
                () -> schedules.beginRefresh(account, mapping.getSupplierCinemaId(), guard));
        MovieCinemaDO cinema = metrics.measure(MovieScheduleSyncMetrics.Phase.MASTER_DATA, () -> masterData.cinema(mapping));
        MovieCityDO city = metrics.measure(MovieScheduleSyncMetrics.Phase.MASTER_DATA,
                () -> masterData.city(cinema.getStandardCityId()));
        // 禁用不阻止采集，转换为查询阶段使用的供给状态快照。
        boolean cinemaEnabled = Integer.valueOf(ENABLED).equals(mapping.getStatus())
                && Integer.valueOf(ENABLED).equals(cinema.getStatus()) && Integer.valueOf(ENABLED).equals(city.getStatus());
        guard.run();
        List<Schedule> source = metrics.measure(MovieScheduleSyncMetrics.Phase.SUPPLIER,
                () -> client(account).schedules(account, mapping.getSupplierCinemaId(), cinema.getCinemaCode()));
        List<Document> snapshot = new ArrayList<>(source.size());
        metrics.measureAction(MovieScheduleSyncMetrics.Phase.CONVERSION, () -> {
            // 完整快照先检查重复场次，再进行批量映射；失败不提交任何部分有效排期。
            Set<String> showIds = new HashSet<>();
            for (Schedule schedule : source) {
                cancellationCheck.run();
                if (!showIds.add(schedule.showId())) {
                    throw new IllegalStateException("供应商排期响应存在重复 showId");
                }
            }
            cancellationCheck.run();
            // 本影院只读事务批量解析，缓存不跨影院复用，影片与人工状态保持新的读取边界。
            Map<String, MovieFilmDO> films = masterData.resolveFilms(account.getChannel(), source);
            cancellationCheck.run();
            for (Schedule schedule : source) {
                cancellationCheck.run();
                MovieFilmDO film = films.get(schedule.supplierFilmId());
                // 全量接收有效场次；停售仅影响查询输出，不影响入库。
                snapshot.add(documents.create(account, mapping.getSupplierCinemaId(), schedule, city, cinema, film)
                        .append("supplyEnabled", cinemaEnabled && Integer.valueOf(ENABLED).equals(film.getStatus())));
            }
        });
        // 仓库在事务回调入口执行真实锁检查，此处只检查本地取消，避免紧邻的重复 JDBC 查询。
        cancellationCheck.run();
        metrics.measureAction(MovieScheduleSyncMetrics.Phase.MONGO,
                () -> schedules.replace(account, mapping.getSupplierCinemaId(), snapshot, refresh, guard));
    }

    /** 标准码来源先 JC 后 LX，再处理 JY 同名绑定；账号内部顺序稳定。 */
    private List<Account> enabledAccounts() {
        List<Account> accounts = accountProvider.accounts();
        validateAccounts(accounts);
        return accounts.stream().filter(Account::isEnabled)
                .sorted(Comparator.comparingInt((Account account) -> switch (account.getChannel()) {
                    case JC -> 0;
                    case LX -> 1;
                    case JY -> 2;
                })
                        .thenComparing(Account::getAccountRef)).toList();
    }

    /** 每个渠道必须恰好注册一个适配器，不做隐式降级或换路。 */
    private MovieSupplyClient client(Account account) {
        List<MovieSupplyClient> matches = clients.stream().filter(client -> client.channel() == account.getChannel()).toList();
        if (matches.size() != 1) {
            throw new IllegalStateException("电影渠道适配器注册异常：" + account.getChannel());
        }
        return matches.getFirst();
    }

    /**
     * 每轮只输出一次汇总，最多保留十条非敏感错误上下文和首个原因，防止全国影院失败日志风暴。
     * 捕获异常用于继续其它独立数据项，本轮结束仍明确抛出失败，不吞异常或报假成功。
     */
    private static final class SyncSummary {
        /** 失败示例与因果链数量上限。 */
        private static final int MAX_SAMPLES = 10;
        /** 当前同步阶段。 */
        private final String stage;
        /** 单轮耗时用于容量评估，不能以 fixedDelay 代替全国刷新时长。 */
        private final long started = System.nanoTime();
        /** 聚合计数，不保存全国失败报文。 */
        private int success;
        private int failed;
        private int unmapped;
        /** 有界错误示例和第一个异常原因。 */
        private final List<String> samples = new ArrayList<>();
        private RuntimeException firstFailure;

        private SyncSummary(String stage) {
            this.stage = stage;
        }

        /** 执行互相独立的数据项，失败留待本轮结尾统一抛出。 */
        void run(Account account, String scope, Runnable action) {
            try {
                action.run();
                success++;
            } catch (RuntimeException exception) {
                failure(account, scope, exception);
            }
        }

        /** 仅由调度线程归并并发影院结果，工作线程不得直接修改汇总状态。 */
        void completed(Account account, String scope, RuntimeException exception) {
            if (exception == null) {
                success++;
            } else {
                failure(account, scope, exception);
            }
        }

        /** 保存安全上下文，不把 HTTP 签名、响应全文或异常 message 写入高频日志。 */
        void failure(Account account, String scope, RuntimeException exception) {
            if (exception instanceof MovieSyncAbortedException || Thread.currentThread().isInterrupted()) {
                throw exception;
            }
            failed++;
            if (exception instanceof MissingMovieMappingException) {
                unmapped++;
            }
            if (firstFailure == null) {
                firstFailure = exception;
            }
            if (samples.size() < MAX_SAMPLES) {
                String safeScope = scope.replaceAll("[\\r\\n\\t]", "_");
                samples.add(account.getAccountRef() + "/" + safeScope.substring(0, Math.min(safeScope.length(), 128))
                        + "/" + exception.getClass().getSimpleName());
                if (firstFailure != exception) {
                    firstFailure.addSuppressed(exception);
                }
            }
        }

        /** 每轮汇总一次并将失败返回调度器，便于任务监控识别部分失败。 */
        void finish() {
            log.info("[movieSupplySync][电影同步结束] stage={}, success={}, failed={}, unmapped={}, elapsedMs={}, samples={}",
                    stage, success, failed, unmapped, (System.nanoTime() - started) / 1_000_000, samples);
            if (failed > 0) {
                throw new IllegalStateException("电影同步部分失败 stage=" + stage + ", failed=" + failed + ", samples=" + samples, firstFailure);
            }
        }
    }
}

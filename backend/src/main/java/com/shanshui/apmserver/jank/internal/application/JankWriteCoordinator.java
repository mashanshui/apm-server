package com.shanshui.apmserver.jank.internal.application;

import com.shanshui.apmserver.jank.internal.domain.JankStoredSignal;
import com.shanshui.apmserver.jank.internal.port.JankEventRepository;
import com.shanshui.apmserver.telemetry.api.AppendResult;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import com.shanshui.apmserver.jank.internal.port.JankEventRepository.Outcome;

/**
 * Jank 写入唯一协调入口。具体适配器在一次调用内负责原始事件、事实、详情、
 * 重复检测以及缺失事实修复。
 */
@Service
public class JankWriteCoordinator {

    /** 固定锁数量，避免随历史 ID 增长。 */
    private static final ReentrantLock[] LOCKS = java.util.stream.IntStream.range(0, 4096)
            .mapToObj(index -> new ReentrantLock()).toArray(ReentrantLock[]::new);
    /** 仅记录批量摘要。 */
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(JankWriteCoordinator.class);
    /** 当前存储适配器。 */
    private final JankEventRepository repository;

    public JankWriteCoordinator(JankEventRepository repository) {
        this.repository = repository;
    }

    /** 个例与指标共享锁，避免并发读到尚未落库的同 ID。 */
    public AppendResult append(UUID appId, List<JankStoredSignal> events) {
        if (events.stream().allMatch(JankStoredSignal::isJank)) {
            return locked(appId, events, () -> repository.append(appId, List.copyOf(events)));
        }
        // 旧的汇总入口没有逐项错误字段，调用者必须处理冲突。
        var results = appendMetrics(appId, events);
        if (results.contains(Outcome.CONFLICT)) throw new com.shanshui.apmserver.telemetry.api.EventValidationException(
                List.of(new com.shanshui.apmserver.telemetry.api.ValidationIssue("EVENT_ID_CONFLICT", "事件编号冲突")));
        // 只汇总合法结果。
        int accepted = Collections.frequency(results, Outcome.ACCEPTED);
        return new AppendResult(accepted, results.size() - accepted);
    }

    /** 按规范化 ID 分组后分块，输出恢复到原输入顺序。 */
    public List<Outcome> appendMetrics(UUID appId, List<JankStoredSignal> events) {
        // 每组保存所有有效输入的位置。
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int index = 0; index < events.size(); index++) {
            groups.computeIfAbsent(events.get(index).eventId(), ignored -> new ArrayList<>()).add(index);
        }
        // 块边界不能拆开同一 ID。
        var ordered = new ArrayList<>(groups.values());
        // 位置按原请求回填。
        Outcome[] output = new Outcome[events.size()];
        for (int start = 0; start < ordered.size(); start += 100) {
            // 当前块对应的输入位置。
            var positions = ordered.subList(start, Math.min(start + 100, ordered.size())).stream()
                    .flatMap(List::stream).toList();
            // 获取锁后才允许查重。
            var block = positions.stream().map(events::get).toList();
            var results = locked(appId, block, () -> repository.appendMetrics(appId, block));
            for (int i = 0; i < positions.size(); i++) output[positions.get(i)] = results.get(i);
        }
        LOG.debug("指标写入完成，事件数={}，不同编号数={}", events.size(), groups.size());
        return List.of(output);
    }

    /** 升序取锁，整块共享两秒等待上限，失败时逆序释放已取得的锁。 */
    private <T> T locked(UUID appId, List<JankStoredSignal> events, java.util.function.Supplier<T> action) {
        // 哈希碰撞只会增加串行等待。
        int[] stripes = events.stream().mapToInt(event -> Math.floorMod(Objects.hash(appId, event.eventId()), LOCKS.length))
                .distinct().sorted().toArray();
        // 单调时钟截止时间。
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        // 已持锁数量。
        int held = 0;
        try {
            for (int stripe : stripes) {
                if (!LOCKS[stripe].tryLock(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                    throw new EventStoreUnavailableException();
                }
                held++;
            }
            return action.get();
        } catch (com.shanshui.apmserver.jank.api.InvalidStackArtifactException conflict) {
            LOG.warn("卡顿个例写入被拒绝，原因={}，块内事件数={}", conflict.getCode(), events.size());
            throw conflict;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new EventStoreUnavailableException();
        } catch (EventStoreUnavailableException failure) {
            LOG.warn("指标或个例写入暂不可用，块内事件数={}", events.size());
            throw failure;
        } finally {
            while (held > 0) LOCKS[stripes[--held]].unlock();
        }
    }
}

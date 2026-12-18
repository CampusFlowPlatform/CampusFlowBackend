package com.campusflow.recommendation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

@Component
public class StudyPreferenceScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(StudyPreferenceScheduler.class);
    private static final int BATCH_SIZE = 12;
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration RETRY_DELAY = Duration.ofMinutes(30);

    private final StudyPreferenceStore store;
    private final StudyPreferenceModel model;

    public StudyPreferenceScheduler(StudyPreferenceStore store, StudyPreferenceModel model) {
        this.store = store;
        this.model = model;
    }

    @Scheduled(fixedDelayString = "${campusflow.study-profile.refresh-interval}")
    public synchronized void refresh() {
        if (!model.enabled()) return;
        for (var job : store.pending(BATCH_SIZE, model.allowedUsers())) {
            var token = UUID.randomUUID().toString();
            if (!store.claim(job, token, LEASE)) continue;
            try {
                var profile = model.infer(store.history(job.userId()));
                store.complete(job, token, profile);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception failure) {
                // 不记录模型请求、评价文本或原始响应，失败后延迟重试。
                LOG.warn("推荐偏好生成失败，将在下个重试周期处理 ({})", failure.getClass().getSimpleName());
                store.retry(job, token, RETRY_DELAY);
            } finally {
                store.release(job.userId(), token);
            }
        }
    }
}

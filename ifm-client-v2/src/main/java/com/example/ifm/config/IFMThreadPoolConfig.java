package com.example.ifm.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * IFM SOAP thread pool configuration — sized for 150 TPS.
 *
 * Three isolated pools, one per rail:
 *   achIfmExecutor    — ACH payments
 *   wireIfmExecutor   — Wire payments
 *   fedNowIfmExecutor — FedNow (uses FF_WS_evaluateGeneric_V22)
 *
 * Isolation ensures high ACH volume cannot starve FedNow threads.
 *
 * Rejection policy: AbortPolicy
 *   When queue is full, throws RejectedExecutionException immediately.
 *   IFMAsyncClient catches this and treats it as THREAD_POOL_EXHAUSTED
 *   (same as IFM returnCode 10) — schedules offline retry.
 *   This is intentional: at 150 TPS, blocking the caller is worse
 *   than fast-failing and queuing for offline replay.
 */
@Slf4j
@Configuration
public class IFMThreadPoolConfig {

    @Bean("achIfmExecutor")
    public Executor achIfmExecutor(
            @Value("${ifm.thread-pool.ach.core-size:30}")        int core,
            @Value("${ifm.thread-pool.ach.max-size:60}")         int max,
            @Value("${ifm.thread-pool.ach.queue-capacity:300}")  int queue,
            @Value("${ifm.thread-pool.ach.keep-alive-seconds:60}") int keepAlive) {
        return build("ifm-ach", core, max, queue, keepAlive);
    }

    @Bean("wireIfmExecutor")
    public Executor wireIfmExecutor(
            @Value("${ifm.thread-pool.wire.core-size:20}")        int core,
            @Value("${ifm.thread-pool.wire.max-size:40}")         int max,
            @Value("${ifm.thread-pool.wire.queue-capacity:200}")  int queue,
            @Value("${ifm.thread-pool.wire.keep-alive-seconds:60}") int keepAlive) {
        return build("ifm-wire", core, max, queue, keepAlive);
    }

    @Bean("fedNowIfmExecutor")
    public Executor fedNowIfmExecutor(
            @Value("${ifm.thread-pool.fednow.core-size:40}")       int core,
            @Value("${ifm.thread-pool.fednow.max-size:80}")        int max,
            @Value("${ifm.thread-pool.fednow.queue-capacity:150}") int queue,
            @Value("${ifm.thread-pool.fednow.keep-alive-seconds:30}") int keepAlive) {
        return build("ifm-fednow", core, max, queue, keepAlive);
    }

    private Executor build(String namePrefix, int core, int max,
                            int queueCapacity, int keepAliveSeconds) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(core);
        ex.setMaxPoolSize(max);
        ex.setQueueCapacity(queueCapacity);
        ex.setThreadNamePrefix(namePrefix + "-");
        ex.setKeepAliveSeconds(keepAliveSeconds);
        // AbortPolicy — IFMAsyncClient.executeAsync() catches RejectedExecutionException
        ex.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationSeconds(30);
        ex.initialize();
        log.info("IFM pool [{}] ready: core={} max={} queue={}", namePrefix, core, max, queueCapacity);
        return ex;
    }
}

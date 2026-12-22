package com.drwork.agent.common.util;

import io.netty.resolver.NameResolver;
import io.netty.util.concurrent.DefaultPromise;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.util.concurrent.Promise;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;

/**
 * 只放行公网地址的 Netty 域名解析器(DNS 绑定): 解析结果直接喂给建连, 校验与连接用同一个地址,
 * 消灭"校验时解析到公网、连接时解析到内网"的 rebinding 窗口(web_extract 这条路径)。
 * <p>
 * 规则与 {@link OutboundUrlGuard} 同一口径: 主机名的<b>全部</b> A/AAAA 记录必须在公网段,
 * 任一落入环回/私网/链路本地即整批拒绝(fail-closed), 解析失败同样拒绝。
 * <p>
 * 阻塞式 {@code getAllByName} 放到公共 ForkJoinPool 完成再回调 Promise —— 不在事件循环上同步解析,
 * 也不另建线程池(项目约束禁止第二套线程池; commonPool 是 JVM 共享池, 上限由并行度约束)。
 * TLS 的 SNI/证书校验在 Reactor Netty 侧按原始主机名进行, 本类不改变那条路径(本地连通性已实测)。
 */
public final class PublicAddressNameResolver implements NameResolver<InetAddress> {

    @Override
    public Future<InetAddress> resolve(String hostname) {
        return resolve(hostname, new DefaultPromise<>(GlobalEventExecutor.INSTANCE));
    }

    @Override
    public Future<InetAddress> resolve(String hostname, Promise<InetAddress> promise) {
        CompletableFuture.supplyAsync(() -> validatedUnchecked(hostname), ForkJoinPool.commonPool())
                .whenComplete((addresses, error) -> {
                    if (error != null) {
                        promise.tryFailure(error.getCause() != null ? error.getCause() : error);
                    } else {
                        promise.trySuccess(addresses.get(0));
                    }
                });
        return promise;
    }

    @Override
    public Future<List<InetAddress>> resolveAll(String hostname) {
        return resolveAll(hostname, new DefaultPromise<>(GlobalEventExecutor.INSTANCE));
    }

    @Override
    public Future<List<InetAddress>> resolveAll(String hostname, Promise<List<InetAddress>> promise) {
        CompletableFuture.supplyAsync(() -> validatedUnchecked(hostname), ForkJoinPool.commonPool())
                .whenComplete((addresses, error) -> {
                    if (error != null) {
                        promise.tryFailure(error.getCause() != null ? error.getCause() : error);
                    } else {
                        promise.trySuccess(addresses);
                    }
                });
        return promise;
    }

    @Override
    public void close() {
        // 无自有资源(commonPool 是 JVM 共享的, 不关)
    }

    /** Supplier 包装: 把受检的 UnknownHostException 转成 CompletionException 抛出, whenComplete 里解包 */
    private static List<InetAddress> validatedUnchecked(String hostname) {
        try {
            return validate(hostname);
        } catch (UnknownHostException e) {
            throw new java.util.concurrent.CompletionException(e);
        }
    }

    /** 解析 + 全量校验: 任一地址非公网即抛 UnknownHostException(对外表现为域名不可达, 不泄漏内网细节) */
    static List<InetAddress> validate(String hostname) throws UnknownHostException {
        InetAddress[] all = InetAddress.getAllByName(hostname);
        if (all.length == 0) {
            throw new UnknownHostException(hostname);
        }
        List<InetAddress> result = new ArrayList<>(all.length);
        for (InetAddress addr : all) {
            if (!OutboundUrlGuard.isPublicAddress(addr)) {
                throw new UnknownHostException("blocked non-public address for " + hostname);
            }
            result.add(addr);
        }
        return result;
    }
}

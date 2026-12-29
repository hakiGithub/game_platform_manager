package com.gameplatform.listener;

import com.gameplatform.service.GameMetadataScanner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * 游戏元数据初始化监听器
 *
 * <p>在 {@link SmartInitializingSingleton} 阶段（所有单例就绪、Tomcat 绑定端口之前）
 * 扫描并写入游戏元数据。此前的两种时序都会与请求竞争 SQLite 写锁：</p>
 * <ul>
 *   <li>{@code GameMetadataScanner.@PostConstruct}：早于 {@code DatabaseInitializer}
 *       建表，首次扫描全部报 "no such table"；</li>
 *   <li>{@code ApplicationReadyEvent}：端口已可服务后才开始 0.7s 的长事务写库，
 *       E2E 首次登录就在此时命中 {@code SQLITE_BUSY}（SQLITE_BUSY_SNAPSHOT），
 *       登录接口偶发 500。</li>
 * </ul>
 * <p>放在这里后，端口开放时元数据已完整入库，启动期不再有写锁竞争。</p>
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GameMetadataInitListener implements SmartInitializingSingleton {

    private final GameMetadataScanner gameMetadataScanner;

    @Override
    public void afterSingletonsInstantiated() {
        log.info("应用上下文单例就绪，开始执行游戏元数据初始化（端口绑定前）...");

        try {
            // 执行扫描加载
            GameMetadataScanner.ScanResult result = gameMetadataScanner.scanAndLoad();

            // 输出扫描结果
            log.info("========================================");
            log.info("游戏元数据扫描加载完成");
            log.info("========================================");
            log.info("扫描文件总数: {}", result.getTotalFiles());
            log.info("新增游戏数量: {}", result.getSuccessCount());
            log.info("更新游戏数量: {}", result.getUpdateCount());
            log.info("失败数量: {}", result.getErrorCount());

            if (!result.getLoadedGames().isEmpty()) {
                log.info("已加载游戏列表:");
                result.getLoadedGames().forEach(gameCode -> log.info("  - {}", gameCode));
            }

            if (!result.getErrors().isEmpty()) {
                log.warn("加载过程中的错误:");
                result.getErrors().forEach(error -> log.warn("  ! {}", error));
            }

            log.info("========================================");

        } catch (Exception e) {
            log.error("游戏元数据初始化失败", e);
            // 不抛出异常，避免影响应用启动
        }
    }
}

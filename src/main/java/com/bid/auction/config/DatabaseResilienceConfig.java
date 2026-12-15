package com.bid.auction.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Database Resilience Configuration
 * 
 * Enables:
 * - Scheduled monitoring and health checks
 * - Connection pool optimization
 */
@Configuration
@EnableScheduling
public class DatabaseResilienceConfig {
    
    public DatabaseResilienceConfig() {
        // Configuration enables @Scheduled annotations
    }
}


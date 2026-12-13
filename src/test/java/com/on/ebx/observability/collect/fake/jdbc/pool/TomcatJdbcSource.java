package com.on.ebx.observability.collect.fake.jdbc.pool;

import java.util.concurrent.atomic.AtomicInteger;

/** A Tomcat JDBC pool's DataSource: asking it for its counters would start the pool (counted in started). */
public class TomcatJdbcSource implements TomcatJdbcSourceMBean {
    public static final AtomicInteger STARTED = new AtomicInteger();

    @Override
    public int getNumActive() {
        STARTED.incrementAndGet();
        return 0;
    }

    @Override
    public int getMaxActive() {
        return 50;
    }

    @Override
    public int getMaxWait() {
        return -1;
    }

    @Override
    public boolean isTestOnBorrow() {
        return true;
    }

    @Override
    public String getUrl() {
        return "jdbc:postgresql://db/staging";
    }

    @Override
    public String getUsername() {
        return "stg";
    }

    @Override
    public boolean isFairQueue() {
        return true;
    }
}

package com.on.ebx.observability.collect.fake.dbcp;

/** What a DBCP BasicDataSource shows over JMX (test stand-in). */
public interface DbcpSourceMBean {
    int getNumActive();
    int getNumIdle();
    int getMaxTotal();
    long getMaxWaitMillis();
    boolean isTestOnBorrow();
    long getTimeBetweenEvictionRunsMillis();
}

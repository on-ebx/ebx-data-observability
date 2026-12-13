package com.on.ebx.observability.collect.fake.dbcp;

/** A DBCP pool: 3 in use, 2 idle, at most 20; does not test its connections, never closes idle ones. */
public class DbcpSource implements DbcpSourceMBean {
    @Override
    public int getNumActive() {
        return 3;
    }

    @Override
    public int getNumIdle() {
        return 2;
    }

    @Override
    public int getMaxTotal() {
        return 20;
    }

    @Override
    public long getMaxWaitMillis() {
        return 30_000L;
    }

    @Override
    public boolean isTestOnBorrow() {
        return false;
    }

    @Override
    public long getTimeBetweenEvictionRunsMillis() {
        return -1L;
    }
}

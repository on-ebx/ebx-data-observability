package com.on.ebx.observability.collect.fake.jdbc.pool;

/** A running Tomcat JDBC pool: 4 connections in use, 1 idle. */
public class RunningPool implements RunningPoolMBean {
    @Override
    public int getActive() {
        return 4;
    }

    @Override
    public int getIdle() {
        return 1;
    }
}

package com.on.ebx.observability.collect.fake.jdbc.pool;

/** What a Tomcat JDBC pool's DataSource shows over JMX (test stand-in). */
public interface TomcatJdbcSourceMBean {
    int getNumActive();
    int getMaxActive();
    int getMaxWait();
    boolean isTestOnBorrow();
    String getUrl();
    String getUsername();
    boolean isFairQueue();
}

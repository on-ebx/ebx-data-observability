package com.on.ebx.observability.collect.fake.jdbc.pool;

/** The tomcat.jdbc MBean of a running Tomcat JDBC pool (test stand-in). */
public interface RunningPoolMBean {
    int getActive();
    int getIdle();
}

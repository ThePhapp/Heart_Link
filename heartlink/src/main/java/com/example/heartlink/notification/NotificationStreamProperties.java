package com.example.heartlink.notification;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.notification.stream")
public class NotificationStreamProperties {
    private int maximumConnections = 1000;
    private int maximumConnectionsPerUser = 3;
    private int dispatcherThreads = 4;
    private int dispatchQueueCapacity = 512;

    public int getMaximumConnections() { return maximumConnections; }
    public void setMaximumConnections(int maximumConnections) { this.maximumConnections = maximumConnections; }
    public int getMaximumConnectionsPerUser() { return maximumConnectionsPerUser; }
    public void setMaximumConnectionsPerUser(int maximumConnectionsPerUser) {
        this.maximumConnectionsPerUser = maximumConnectionsPerUser;
    }
    public int getDispatcherThreads() { return dispatcherThreads; }
    public void setDispatcherThreads(int dispatcherThreads) { this.dispatcherThreads = dispatcherThreads; }
    public int getDispatchQueueCapacity() { return dispatchQueueCapacity; }
    public void setDispatchQueueCapacity(int dispatchQueueCapacity) {
        this.dispatchQueueCapacity = dispatchQueueCapacity;
    }
}

package com.flashscale.datasource;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "flashscale.datasource")
public class DataSourceProperties {

    private Pool primary;
    private Pool replica;

    public Pool getPrimary() { return primary; }
    public void setPrimary(Pool primary) { this.primary = primary; }
    public Pool getReplica() { return replica; }
    public void setReplica(Pool replica) { this.replica = replica; }

    public static class Pool {
        private String url;
        private String username;
        private String password;
        private int maximumPoolSize = 20;
        private int minimumIdle = 5;
        private boolean readOnly = false;

        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public int getMaximumPoolSize() { return maximumPoolSize; }
        public void setMaximumPoolSize(int maximumPoolSize) { this.maximumPoolSize = maximumPoolSize; }
        public int getMinimumIdle() { return minimumIdle; }
        public void setMinimumIdle(int minimumIdle) { this.minimumIdle = minimumIdle; }
        public boolean isReadOnly() { return readOnly; }
        public void setReadOnly(boolean readOnly) { this.readOnly = readOnly; }
    }
}

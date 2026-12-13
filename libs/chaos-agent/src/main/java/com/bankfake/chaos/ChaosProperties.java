package com.bankfake.chaos;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Propriedades {@code bankfake.chaos.*}. O token vem de CHAOS_TOKEN. */
@ConfigurationProperties(prefix = "bankfake.chaos")
public class ChaosProperties {

    private boolean enabled = true;
    private String token = "";

    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getToken() { return token; }

    public void setToken(String token) { this.token = token; }
}

/*
 * Copyright 2025 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.agentscope.runtime.sandbox.client.floo;

import io.agentscope.runtime.sandbox.manager.client.container.BaseClient;
import io.agentscope.runtime.sandbox.manager.client.container.BaseClientStarter;
import io.agentscope.runtime.sandbox.manager.model.container.ContainerClientType;
import io.agentscope.runtime.sandbox.manager.utils.PortManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Starts a {@link FlooClient}: sandboxes run on Floo (https://getfloo.com), an isolated
 * micro-VM per sandbox with a public HTTPS tunnel to the sandbox tool server's port.
 *
 * <p>Usage:
 *
 * <pre>{@code
 * BaseClientStarter starter = FlooClientStarter.builder()
 *         .apiKey(System.getenv("FLOO_KEY"))
 *         .appName("agentscope-runtime")
 *         .command(List.of("/path/to/sandbox-server"))
 *         .build();
 * }</pre>
 *
 * The API key falls back to the {@code FLOO_KEY} environment variable (then {@code
 * FLOO_API_KEY}, the name Floo's own SDK reads), and the org id to {@code FLOO_ORG_ID}.
 * Sandboxes need a Floo plan that includes them (Pro and up).
 */
public class FlooClientStarter extends BaseClientStarter {
    private static final Logger logger = LoggerFactory.getLogger(FlooClientStarter.class);

    private final String apiKey;
    private final String orgId;
    private final String apiUrl;
    private final String appName;
    private final int timeoutSeconds;
    private final Double cpu;
    private final Integer memoryMb;
    private final List<String> command;

    private FlooClientStarter(Builder builder) {
        super(ContainerClientType.FLOO);
        this.apiKey = firstNonBlank(builder.apiKey, System.getenv("FLOO_KEY"),
                System.getenv("FLOO_API_KEY"));
        this.orgId = firstNonBlank(builder.orgId, System.getenv("FLOO_ORG_ID"));
        this.apiUrl = builder.apiUrl;
        this.appName = builder.appName;
        this.timeoutSeconds = builder.timeoutSeconds;
        this.cpu = builder.cpu;
        this.memoryMb = builder.memoryMb;
        this.command = builder.command;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    public String getApiKey() {
        return apiKey;
    }

    public String getOrgId() {
        return orgId;
    }

    public String getApiUrl() {
        return apiUrl;
    }

    public String getAppName() {
        return appName;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public Double getCpu() {
        return cpu;
    }

    public Integer getMemoryMb() {
        return memoryMb;
    }

    public List<String> getCommand() {
        return command;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public BaseClient startClient(PortManager portManager) {
        if (apiKey == null) {
            throw new IllegalStateException(
                    "No Floo API key: set FLOO_KEY or pass apiKey(...) to the builder");
        }
        FlooClient client = new FlooClient(this);
        client.connect();
        logger.info("Floo client created");
        return client;
    }

    public static class Builder {
        private String apiKey;
        private String orgId;
        private String apiUrl = "https://api.getfloo.com";
        private String appName = "agentscope-runtime";
        private int timeoutSeconds = 3600;
        private Double cpu;
        private Integer memoryMb;
        private List<String> command;

        /** A Floo API key ({@code floo_...}); defaults to the {@code FLOO_KEY} env var. */
        public Builder apiKey(String apiKey) {
            this.apiKey = apiKey;
            return this;
        }

        /** The org to act in, when the key can access several; defaults to {@code FLOO_ORG_ID}. */
        public Builder orgId(String orgId) {
            this.orgId = orgId;
            return this;
        }

        public Builder apiUrl(String apiUrl) {
            this.apiUrl = apiUrl;
            return this;
        }

        /** The Floo app sandboxes belong to; it is created if the org has none by this name. */
        public Builder appName(String appName) {
            this.appName = appName;
            return this;
        }

        /** How long a sandbox lives before Floo ends it, at most 24 hours. */
        public Builder timeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
            return this;
        }

        /** vCPUs per sandbox; rounded up to a Floo size (small/medium/large) with memory. */
        public Builder cpu(double cpu) {
            this.cpu = cpu;
            return this;
        }

        /** Memory per sandbox in MiB; rounded up to a Floo size with cpu. */
        public Builder memoryMb(int memoryMb) {
            this.memoryMb = memoryMb;
            return this;
        }

        /**
         * The command a sandbox runs from the start: the sandbox image's tool server.
         * Floo runs no image entrypoint of its own, so without a command nothing listens
         * on the tunnelled port.
         */
        public Builder command(List<String> command) {
            this.command = command;
            return this;
        }

        public FlooClientStarter build() {
            return new FlooClientStarter(this);
        }
    }
}

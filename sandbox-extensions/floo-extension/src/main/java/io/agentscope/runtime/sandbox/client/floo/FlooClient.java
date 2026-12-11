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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.runtime.sandbox.manager.client.container.BaseClient;
import io.agentscope.runtime.sandbox.manager.client.container.ContainerCreateResult;
import io.agentscope.runtime.sandbox.manager.model.fs.VolumeBinding;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs AgentScope sandboxes on Floo (https://getfloo.com/sandboxes).
 *
 * <p>Floo has no Java SDK, so this speaks the same HTTPS calls its Python SDK ({@code
 * floo-sandbox} on PyPI) makes: a POST to {@code /v1/sandbox/<call>} with the call's
 * arguments as one line of JSON, signed in with a Floo API key and the {@code
 * Floo-Sandbox-Wire} version header. The answer is one line of JSON in the same shape; a
 * refused call answers with an {@code error} object naming what was raised.
 *
 * <p>Each container is one Floo sandbox: its image is built from {@code FROM <imageName>},
 * the configured command runs as the sandbox's own, and each requested port gets a public
 * HTTPS tunnel, returned as the container's host and port the way the FC client returns
 * its trigger URL. Host volume bindings cannot be honoured on a remote sandbox and are
 * ignored with a warning, as with the other remote clients.
 */
public class FlooClient extends BaseClient {
    private static final Logger logger = LoggerFactory.getLogger(FlooClient.class);
    private static final String WIRE_VERSION = "1";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlooClientStarter config;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .build();
    private volatile String appId;
    private volatile boolean connected = false;

    public FlooClient(FlooClientStarter config) {
        this.config = config;
    }

    /** One Floo sandbox call: POST the arguments as a JSON line, read the JSON answer. */
    private Map<String, Object> call(String name, Map<String, Object> args) {
        try {
            String body = MAPPER.writeValueAsString(args) + "\n";
            HttpRequest.Builder request = HttpRequest.newBuilder()
                    .uri(URI.create(config.getApiUrl().replaceAll("/+$", "")
                            + "/v1/sandbox/" + name))
                    .timeout(Duration.ofSeconds(120))
                    .header("Authorization", "Bearer " + config.getApiKey())
                    .header("Content-Type", "application/octet-stream")
                    .header("User-Agent", "agentscope-runtime-floo")
                    .header("Floo-Sandbox-Wire", WIRE_VERSION)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (config.getOrgId() != null) {
                request.header("X-Floo-Org-Id", config.getOrgId());
            }
            HttpResponse<String> response =
                    http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Floo answered " + response.statusCode()
                        + " for " + name + ": " + abbreviate(response.body()));
            }
            String line = response.body().lines().findFirst().orElse("{}");
            Map<String, Object> answer =
                    MAPPER.readValue(line, new TypeReference<Map<String, Object>>() {});
            Object error = answer.get("error");
            if (error instanceof Map<?, ?> raised) {
                throw new IllegalStateException("Floo " + name + " refused: "
                        + raised.get("raised") + ": " + raised.get("message"));
            }
            return answer;
        } catch (IOException e) {
            throw new IllegalStateException("Floo could not be reached for " + name, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted calling Floo " + name, e);
        }
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").strip();
        return oneLine.length() > 300 ? oneLine.substring(0, 300) : oneLine;
    }

    private String appId() {
        String id = appId;
        if (id == null) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("name", config.getAppName());
            args.put("create_if_missing", true);
            id = (String) call("app", args).get("app_id");
            appId = id;
        }
        return id;
    }

    @Override
    public boolean connect() {
        try {
            appId();
            connected = true;
            logger.info("Floo connection test successful: app {}", config.getAppName());
        } catch (RuntimeException e) {
            connected = false;
            logger.warn("Floo connection test failed: {}", e.getMessage());
        }
        return connected;
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public ContainerCreateResult createContainer(String containerName, String imageName,
                                                 List<String> ports,
                                                 List<VolumeBinding> volumeBindings,
                                                 Map<String, String> environment,
                                                 Map<String, Object> runtimeConfig) {
        if (volumeBindings != null && !volumeBindings.isEmpty()) {
            logger.warn("Floo sandboxes are remote: {} host volume binding(s) ignored",
                    volumeBindings.size());
        }
        List<Integer> tunnelPorts = parsePorts(ports);
        String dockerfile = "FROM " + imageName + "\n";

        // The image is built the first time it is asked for, which can take minutes:
        // ask until Floo says it is built, as the Python SDK does.
        Map<String, Object> imageArgs = new LinkedHashMap<>();
        imageArgs.put("dockerfile", dockerfile);
        imageArgs.put("seconds", 20);
        while (!Boolean.TRUE.equals(call("image", imageArgs).get("built"))) {
            logger.info("Floo is building the sandbox image from {}", imageName);
        }

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("app_id", appId());
        args.put("timeout", config.getTimeoutSeconds());
        args.put("dockerfile", dockerfile);
        if (environment != null && !environment.isEmpty()) {
            args.put("env", environment);
        }
        if (!tunnelPorts.isEmpty()) {
            args.put("ports", tunnelPorts);
        }
        if (config.getCommand() != null && !config.getCommand().isEmpty()) {
            args.put("command", config.getCommand());
        } else {
            logger.warn("No Floo sandbox command configured: nothing will listen on the "
                    + "tunnelled port until a command runs in the sandbox");
        }
        if (config.getCpu() != null) {
            args.put("cpu", config.getCpu());
        }
        if (config.getMemoryMb() != null) {
            args.put("memory", config.getMemoryMb());
        }
        if (containerName != null && !containerName.isBlank()) {
            args.put("name", containerName);
        }
        String sandboxId = (String) call("create", args).get("sandbox_id");
        connected = true;
        logger.info("Floo sandbox created: {}", sandboxId);

        if (tunnelPorts.isEmpty()) {
            return new ContainerCreateResult(sandboxId);
        }
        Map<String, Object> tunnels = tunnels(sandboxId);
        Map<?, ?> tunnel = (Map<?, ?>) tunnels.get(String.valueOf(tunnelPorts.get(0)));
        if (tunnel == null) {
            throw new IllegalStateException(
                    "Floo gave sandbox " + sandboxId + " no tunnel for port " + tunnelPorts.get(0));
        }
        String host = String.valueOf(tunnel.get("host"));
        String port = String.valueOf(((Number) tunnel.get("port")).intValue());
        return new ContainerCreateResult(sandboxId, List.of(port), host, "https");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> tunnels(String sandboxId) {
        Object tunnels = call("tunnels", Map.of("sandbox_id", sandboxId)).get("tunnels");
        return tunnels instanceof Map ? (Map<String, Object>) tunnels : Map.of();
    }

    private static List<Integer> parsePorts(List<String> ports) {
        List<Integer> parsed = new ArrayList<>();
        if (ports != null) {
            for (String port : ports) {
                try {
                    parsed.add(Integer.parseInt(port.split("/")[0].strip()));
                } catch (NumberFormatException e) {
                    logger.warn("Ignoring unparseable sandbox port: {}", port);
                }
            }
        }
        return parsed;
    }

    @Override
    public void startContainer(String containerId) {
        // A Floo sandbox runs its command from creation; there is nothing to start.
        logger.debug("Floo sandbox {} already running", containerId);
    }

    @Override
    public void stopContainer(String containerId) {
        removeContainer(containerId);
    }

    @Override
    public void removeContainer(String containerId) {
        try {
            call("terminate", Map.of("sandbox_id", containerId));
            logger.info("Floo sandbox terminated: {}", containerId);
        } catch (RuntimeException e) {
            // Already finished or terminated is the state the caller asked for.
            logger.warn("Floo sandbox {} not terminated: {}", containerId, e.getMessage());
        }
    }

    @Override
    public String getContainerStatus(String containerId) {
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("sandbox_id", containerId);
            args.put("seconds", 0);
            Object exitCode = call("wait", args).get("exit_code");
            return exitCode == null ? "running" : "exited";
        } catch (RuntimeException e) {
            logger.warn("Floo sandbox {} status unknown: {}", containerId, e.getMessage());
            return "not_found";
        }
    }

    @Override
    public boolean imageExists(String imageName) {
        // Floo builds the image from the Dockerfile on create; nothing is pulled locally.
        return true;
    }

    @Override
    public boolean inspectContainer(String containerIdOrName) {
        return !"not_found".equals(getContainerStatus(containerIdOrName));
    }

    @Override
    public boolean pullImage(String imageName) {
        return true;
    }
}

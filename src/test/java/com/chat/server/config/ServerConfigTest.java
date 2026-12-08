package com.chat.server.config;

import com.chat.common.protocol.NetworkConstants;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerConfigTest {

    @Test
    void defaultsUseChapter5LeanProfileAndDynamicConstants() {
        ServerConfig config = ServerConfig.fromArgsAndEnv(new String[]{}, Map.of());

        assertEquals(NetworkConstants.DEFAULT_HOST, config.host());
        assertEquals(NetworkConstants.TCP_SSL_PORT, config.port());
        assertEquals(NetworkConstants.CLIENT_SEND_QUEUE_CAPACITY, config.sendQueueCapacity());
        assertEquals(100, config.sendQueueCapacity());
        assertTrue(config.isEnableUdpDiscovery());
        assertTrue(config.isEnableMulticastAdmin());
        assertFalse(config.isEnableCensorBot());
        assertFalse(config.isEnableHttpFile());
        assertFalse(config.isEnableWebSocket());
        assertFalse(config.isPlainTcp());
    }

    @Test
    void parsesEnvironmentVariablesAndOverridesWithCliArgs() {
        Map<String, String> env = Map.of(
                "CHAT_HOST", "127.0.0.1",
                "CHAT_PORT", "9001",
                "CHAT_PLAIN_TCP", "true",
                "CHAT_ENABLE_UDP_DISCOVERY", "false",
                "CHAT_ENABLE_MULTICAST", "false",
                "CHAT_ENABLE_HTTP_FILE", "true",
                "CHAT_HTTP_PORT", "18080",
                "CHAT_SEND_QUEUE_CAPACITY", "120"
        );

        ServerConfig fromEnvOnly = ServerConfig.fromArgsAndEnv(new String[]{}, env);
        assertEquals("127.0.0.1", fromEnvOnly.host());
        assertEquals(9001, fromEnvOnly.port());
        assertTrue(fromEnvOnly.isPlainTcp());
        assertFalse(fromEnvOnly.isEnableUdpDiscovery());
        assertFalse(fromEnvOnly.isEnableMulticastAdmin());
        assertTrue(fromEnvOnly.isEnableHttpFile());
        assertEquals(18080, fromEnvOnly.httpFilePort());
        assertEquals(120, fromEnvOnly.sendQueueCapacity());

        ServerConfig cliOverride = ServerConfig.fromArgsAndEnv(new String[]{
                "--host", "192.168.1.10",
                "--port", "8888",
                "--ssl",
                "--enable-udp-discovery",
                "--disable-http-file",
                "--send-queue-capacity", "100"
        }, env);

        assertEquals("192.168.1.10", cliOverride.host());
        assertEquals(8888, cliOverride.port());
        assertFalse(cliOverride.isPlainTcp());
        assertTrue(cliOverride.isEnableUdpDiscovery());
        assertFalse(cliOverride.isEnableHttpFile());
        assertEquals(100, cliOverride.sendQueueCapacity());
    }

    @Test
    void serviceProfilesToggleServicesCleanly() {
        ServerConfig all = ServerConfig.fromArgsAndEnv(new String[]{"--all-services"}, Map.of());
        assertTrue(all.isEnableUdpDiscovery());
        assertTrue(all.isEnableMulticastAdmin());
        assertTrue(all.isEnableCensorBot());
        assertTrue(all.isEnableHttpFile());
        assertTrue(all.isEnableWebSocket());

        ServerConfig ch5 = ServerConfig.fromArgsAndEnv(new String[]{"--all-services", "--chapter5-only"}, Map.of());
        assertTrue(ch5.isEnableUdpDiscovery());
        assertTrue(ch5.isEnableMulticastAdmin());
        assertFalse(ch5.isEnableCensorBot());
        assertFalse(ch5.isEnableHttpFile());
        assertFalse(ch5.isEnableWebSocket());

        ServerConfig loadTest = ServerConfig.fromArgsAndEnv(new String[]{"--load-test"}, Map.of());
        assertTrue(loadTest.isLoadTest());
        assertFalse(loadTest.isEnableUdpDiscovery());
        assertFalse(loadTest.isEnableMulticastAdmin());
        assertFalse(loadTest.isEnableCensorBot());
        assertFalse(loadTest.isEnableHttpFile());
        assertFalse(loadTest.isEnableWebSocket());
    }
}

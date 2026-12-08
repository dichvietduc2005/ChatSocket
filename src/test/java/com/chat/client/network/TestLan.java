package com.chat.client.network;

import com.chat.common.protocol.LanMulticast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

final class TestLan {
    private TestLan() {
    }

    record Adapter(Inet4Address address, InetAddress broadcast) {
    }

    static Adapter adapter() throws Exception {
        Inet4Address configured = LanMulticast.configuredAddress();
        for (NetworkInterface adapter : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!adapter.isUp() || !adapter.supportsMulticast()) {
                continue;
            }
            for (var binding : adapter.getInterfaceAddresses()) {
                if (binding.getAddress() instanceof Inet4Address address && !address.isLoopbackAddress()
                        && binding.getBroadcast() != null && (configured == null || configured.equals(address))) {
                    return new Adapter(address, binding.getBroadcast());
                }
            }
        }
        throw new AssertionError("An active IPv4 multicast interface with a broadcast address is required");
    }
}
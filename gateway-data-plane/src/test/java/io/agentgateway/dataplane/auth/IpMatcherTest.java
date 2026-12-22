package io.agentgateway.dataplane.auth;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IpMatcherTest {

    @Test
    void matchesExactAndCidrEntries() {
        assertThat(IpMatcher.matches("10.1.2.3", List.of())).isTrue();
        assertThat(IpMatcher.matches("10.1.2.3", List.of("10.1.2.3"))).isTrue();
        assertThat(IpMatcher.matches("10.1.2.4", List.of("10.1.2.3"))).isFalse();
        assertThat(IpMatcher.matches("10.1.200.9", List.of("10.1.0.0/16"))).isTrue();
        assertThat(IpMatcher.matches("10.2.200.9", List.of("10.1.0.0/16"))).isFalse();
        assertThat(IpMatcher.matches("2001:db8::1", List.of("2001:db8::/32"))).isTrue();
        assertThat(IpMatcher.matches("2001:db9::1", List.of("2001:db8::/32"))).isFalse();
        assertThat(IpMatcher.matches("::ffff:192.168.1.9", List.of("192.168.1.0/24"))).isTrue();
        assertThat(IpMatcher.matches("unknown", List.of("10.0.0.0/8"))).isFalse();
        assertThat(IpMatcher.matches("10.0.0.1", List.of("not-an-ip"))).isFalse();
    }
}

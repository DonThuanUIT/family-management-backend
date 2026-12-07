package com.familyfund.core.security;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
@Tag("unit")
class JwtPrincipalTest {
    @Test void legacyHasNoTrustedClan() {
        var jwt = new JwtPrincipal("ACCOUNT", "MEMBER");
        assertThat(jwt.clanId()).isNull();
        assertThat(jwt.getName()).isEqualTo("ACCOUNT");
        assertThat(jwt.getMemberId()).isEqualTo("MEMBER");
    }
    @Test void claimsRemainDistinctFromTenantContext() {
        var jwt = new JwtPrincipal("ACCOUNT", "MEMBER", "CLAN_A");
        com.familyfund.core.tenant.TenantContext.setClanId("CLAN_B");
        try { assertThat(jwt.clanId()).isEqualTo("CLAN_A"); }
        finally { com.familyfund.core.tenant.TenantContext.clear(); }
    }
}

package org.openfitnessframework.off.engine.keys;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import java.security.interfaces.ECPublicKey;
import org.junit.jupiter.api.Test;

class ThumbprintsTest {

  @Test
  void matchesRfc7638AsComputedByNimbus() throws Exception {
    TestKeys keys = TestKeys.p256();
    ECKey nimbus = new ECKey.Builder(Curve.P_256, (ECPublicKey) keys.pair.getPublic()).build();
    assertThat(Thumbprints.of(keys.publicKey))
        .isEqualTo(nimbus.computeThumbprint("SHA-256").toString());
  }
}

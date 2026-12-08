package org.openfitnessframework.off.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;

/** PROJ-21 AC-1, EC-1: the entries of the plug-in allowlist. */
class PluginAllowlistTest {

  private static final String HEX = "0123456789abcdef".repeat(4);

  @Test
  void anEntryIsSha256AndExactly64LowercaseHexDigits() {
    Checked<PluginAllowlist> ok = PluginAllowlist.of(List.of("sha-256:" + HEX), "test");
    assertThat(ok.problems()).isEmpty();
    assertThat(ok.value().allows(new Digest("sha-256", HEX))).isTrue();
    assertThat(ok.value().allows(new Digest("sha-256", "f".repeat(64)))).isFalse();
    assertThat(PluginAllowlist.entry(new Digest("sha-256", HEX))).isEqualTo("sha-256:" + HEX);
  }

  @Test
  void everyOtherEntryIsInvalidAndNamed() {
    List<String> invalid =
        List.of(
            "sha-256:" + HEX.toUpperCase(java.util.Locale.ROOT),
            "sha-512:" + HEX + HEX,
            "sha-256:" + HEX.substring(1),
            "sha-256:" + HEX + "0",
            HEX,
            "sha256:" + HEX,
            "SHA-256:" + HEX,
            "sha-256:" + HEX.substring(1) + "g");
    Checked<PluginAllowlist> checked = PluginAllowlist.of(invalid, "option --plugin-allow");
    assertThat(checked.problems()).hasSize(invalid.size());
    assertThat(checked.problems()).extracting(Problem::code).containsOnly(OfeCode.INVALID_CONFIG);
    for (int i = 0; i < invalid.size(); i++) {
      assertThat(checked.problems().get(i).message()).contains("\"" + invalid.get(i) + "\"");
      assertThat(checked.problems().get(i).source()).isEqualTo("option --plugin-allow");
    }
  }

  @Test
  void theSameEntryCountsOnceAndUnusedEntriesKeepTheirOrder() {
    String a = "sha-256:" + "a".repeat(64);
    String b = "sha-256:" + "b".repeat(64);
    PluginAllowlist allowlist = PluginAllowlist.of(List.of(b, a, b, " " + a + " "), "t").value();
    assertThat(allowlist.size()).isEqualTo(2);
    assertThat(allowlist.entries()).containsExactly(b, a);
    assertThat(allowlist.unused(List.of(new Digest("sha-256", "a".repeat(64))))).containsExactly(b);
  }

  @Test
  void anAllowlistWithoutEntriesIsInvalid() {
    assertThat(PluginAllowlist.of(List.of(), "t").problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.INVALID_CONFIG);
  }
}

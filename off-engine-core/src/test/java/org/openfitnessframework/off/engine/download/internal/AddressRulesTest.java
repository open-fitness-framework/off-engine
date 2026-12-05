package org.openfitnessframework.off.engine.download.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.engine.OfeCode;

/** Blocked ranges (AC-7), numeric host forms (EC-5) and URL parsing (AC-23). */
class AddressRulesTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "0.0.0.0",
        "0.1.2.3",
        "10.0.0.1",
        "100.64.0.1",
        "100.127.255.255",
        "127.0.0.1",
        "127.255.255.254",
        "169.254.169.254",
        "172.16.0.1",
        "172.31.255.255",
        "192.168.0.1",
        "224.0.0.1",
        "239.255.255.255",
        "240.0.0.1",
        "255.255.255.255",
        "::",
        "::1",
        "fe80::1",
        "febf::1",
        "fec0::1",
        "fc00::1",
        "fd12:3456::1",
        "ff02::1",
        "::ffff:10.0.0.1",
        "::ffff:169.254.169.254",
        "::127.0.0.1",
        "64:ff9b::a00:1",
        "2002:7f00:1::1",
        "2002:c0a8:101::1"
      })
  void blocksTheListedRanges(String text) throws UnknownHostException {
    assertThat(AddressPolicy.isBlocked(InetAddress.getAllByName(text)[0])).as(text).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "8.8.8.8",
        "1.1.1.1",
        "100.63.255.255",
        "100.128.0.0",
        "172.15.255.255",
        "172.32.0.0",
        "192.167.255.255",
        "192.169.0.0",
        "169.253.255.255",
        "223.255.255.255",
        "11.0.0.0",
        "2001:db8::1",
        "2a00:1450:4001::1",
        "::ffff:8.8.8.8",
        "64:ff9b::808:808",
        "2002:808:808::1",
        "fe7f::1",
        "fbff::1"
      })
  void letsPublicAddressesThrough(String text) throws UnknownHostException {
    assertThat(AddressPolicy.isBlocked(InetAddress.getAllByName(text)[0])).as(text).isFalse();
  }

  @ParameterizedTest
  @CsvSource({
    "2130706433, 127.0.0.1",
    "0x7f.1, 127.0.0.1",
    "0177.0.0.1, 127.0.0.1",
    "127.1, 127.0.0.1",
    "10.1.258, 10.1.1.2",
    "0x0a000001, 10.0.0.1",
    "0x.0.0.0, 0.0.0.0",
    "8.8.8.8, 8.8.8.8",
    "[::1], [::1]",
    "[::ffff:127.0.0.1], 127.0.0.1"
  })
  void normalisesNumericHosts(String host, String expected) {
    InetAddress address = java.util.Objects.requireNonNull(IpAddresses.urlHost(host));
    assertThat(IpAddresses.display(address))
        .isEqualTo(expected.equals("[::1]") ? "[0:0:0:0:0:0:0:1]" : expected);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "example.org",
        "1.2.3.4.5",
        "256.1.1.1",
        "1.2.65536",
        "4294967296",
        "08.1.1.1",
        "0xZZ",
        "",
        "1..1",
        "[::1",
        "[fe80::1%eth0]",
        "[]",
        "[1.2.3.4]",
        "[zz::1]",
        "1234567890123"
      })
  void namesAndInvalidFormsAreNoAddresses(String host) {
    assertThat(IpAddresses.urlHost(host)).isNull();
  }

  @Test
  void strictLiteralsAreDottedQuadsOrIpv6() {
    assertThat(IpAddresses.strictLiteral("10.0.0.1")).isNotNull();
    assertThat(IpAddresses.strictLiteral("fd00::1")).isNotNull();
    assertThat(IpAddresses.strictLiteral("010.0.0.1")).isNull();
    assertThat(IpAddresses.strictLiteral("10.0.1")).isNull();
    assertThat(IpAddresses.strictLiteral("10.0.0.256")).isNull();
    assertThat(IpAddresses.strictLiteral("10.0.0.a")).isNull();
    assertThat(IpAddresses.strictLiteral("10.0.0.1000")).isNull();
    assertThat(IpAddresses.strictLiteral("10.0..1")).isNull();
  }

  @Test
  void checksHostNames() {
    assertThat(IpAddresses.hostName("Data.Example.ORG.")).isEqualTo("data.example.org");
    assertThat(IpAddresses.hostName("my_host-1.test")).isEqualTo("my_host-1.test");
    assertThat(IpAddresses.hostName("bad host")).isNull();
    assertThat(IpAddresses.hostName("ex%41mple.org")).isNull();
    assertThat(IpAddresses.hostName("a..b")).isNull();
    assertThat(IpAddresses.hostName(".")).isNull();
    assertThat(IpAddresses.hostName("a".repeat(64) + ".org")).isNull();
    assertThat(IpAddresses.hostName(("a".repeat(60) + ".").repeat(5))).isNull();
    assertThat(IpAddresses.hostName("bücher.example")).isNull();
  }

  @Test
  void parsesUrlsAndDescribesThemWithoutSecrets() throws DownloadException {
    TargetUrl url =
        TargetUrl.parse(
            "HTTPS://user:pw@Data.Example.ORG:8443/a/b%20c.csv?token=1#frag",
            OfeCode.DOWNLOAD_BLOCKED);
    assertThat(url.scheme()).isEqualTo("https");
    assertThat(url.host()).isEqualTo("data.example.org");
    assertThat(url.port()).isEqualTo(8443);
    assertThat(url.userInfo()).isTrue();
    assertThat(url.address()).isNull();
    assertThat(url.requestTarget()).isEqualTo("/a/b%20c.csv?token=1");
    assertThat(url.hostHeader()).isEqualTo("data.example.org:8443");
    assertThat(url.describe()).isEqualTo("https://data.example.org/a/b%20c.csv");
    assertThat(url.lastSegment()).isEqualTo("b c.csv");

    TargetUrl plain = TargetUrl.parse("https://example.org", OfeCode.DOWNLOAD_BLOCKED);
    assertThat(plain.port()).isEqualTo(443);
    assertThat(plain.requestTarget()).isEqualTo("/");
    assertThat(plain.hostHeader()).isEqualTo("example.org");
    assertThat(plain.lastSegment()).isNull();
    assertThat(TargetUrl.parse("https://example.org:/x", OfeCode.DOWNLOAD_BLOCKED).port())
        .isEqualTo(443);

    TargetUrl v6 = TargetUrl.parse("https://[2001:db8::1]:8443/x", OfeCode.DOWNLOAD_BLOCKED);
    assertThat(v6.address()).isNotNull();
    assertThat(v6.hostHeader()).isEqualTo("[2001:db8:0:0:0:0:0:1]:8443");

    TargetUrl longPath =
        TargetUrl.parse("https://example.org/" + "p".repeat(300), OfeCode.DOWNLOAD_BLOCKED);
    assertThat(longPath.describe()).hasSize("https://example.org/".length() + 199 + 1);

    TargetUrl redirected = url.resolve("../other?x=1");
    assertThat(redirected.describe()).isEqualTo("https://data.example.org/other");
    assertThatThrownBy(() -> url.resolve("https://[broken")).isInstanceOf(DownloadException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "no scheme",
        "mailto:a@example.org",
        "https:///path",
        "https://example.org:99999/",
        "https://example.org:0/",
        "https://example.org:8a/",
        "https://[::1]x/",
        "https://[::1/",
        "https://exa mple.org/",
        "https://[example]/",
        "https://bad_%41.org/"
      })
  void refusesUrlsWithoutAValidHostOrPort(String text) {
    assertThatThrownBy(() -> TargetUrl.parse(text, OfeCode.DOWNLOAD_BLOCKED))
        .isInstanceOfSatisfying(
            DownloadException.class, e -> assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_BLOCKED));
  }

  @Test
  void contentFilesAreNamedAfterTheLastSegment() throws DownloadException {
    assertThat(
            SnapshotDownloader.contentName(
                TargetUrl.parse("https://e.org/d/buildings.gpkg?x", OfeCode.DOWNLOAD_BLOCKED)))
        .isEqualTo("buildings.gpkg");
    assertThat(
            SnapshotDownloader.contentName(
                TargetUrl.parse("https://e.org/d/", OfeCode.DOWNLOAD_BLOCKED)))
        .isEqualTo("snapshot");
    assertThat(
            SnapshotDownloader.contentName(
                TargetUrl.parse("https://e.org/d/..", OfeCode.DOWNLOAD_BLOCKED)))
        .isEqualTo("snapshot");
    assertThat(
            SnapshotDownloader.contentName(
                TargetUrl.parse("https://e.org/a%5Cb", OfeCode.DOWNLOAD_BLOCKED)))
        .isEqualTo("snapshot");
    assertThat(
            SnapshotDownloader.contentName(
                TargetUrl.parse("https://e.org/a%0Ab", OfeCode.DOWNLOAD_BLOCKED)))
        .isEqualTo("snapshot");
    assertThat(
            SnapshotDownloader.contentName(
                TargetUrl.parse("https://e.org/" + "n".repeat(300), OfeCode.DOWNLOAD_BLOCKED)))
        .isEqualTo("snapshot");
  }
}

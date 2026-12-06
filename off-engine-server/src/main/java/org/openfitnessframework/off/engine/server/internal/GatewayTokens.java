package org.openfitnessframework.off.engine.server.internal;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.server.ServiceSettings;

/**
 * Checks the gateway's bearer tokens (PROJ-13 AC-1 to AC-5): a compact JWS with {@code alg} ES256
 * or RS256, signed by a key of the gateway's JWKS, with valid {@code iss}, {@code aud}, {@code exp}
 * (required) and {@code nbf} (when present), each with {@link #LEEWAY_SECONDS} seconds of
 * tolerance, and a non-empty {@code sub}. The signature is checked before any claim is looked at;
 * the claims read are exactly these and the configured role claim. Every failure is the same {@code
 * 401 UNAUTHORIZED}; the reason goes only to the log.
 */
public final class GatewayTokens {

  /** Clock tolerance for {@code exp} and {@code nbf}, in seconds. */
  public static final long LEEWAY_SECONDS = 60;

  /** The largest token accepted, in characters. */
  public static final int MAX_TOKEN_CHARS = 8192;

  private static final String BEARER = "bearer ";
  private static final List<String> FORBIDDEN_HEADER_MEMBERS =
      List.of("crit", "jku", "jwk", "x5u", "x5c");

  private final ServiceSettings.Gateway gateway;
  private final GatewayJwks jwks;
  private final Clock clock;

  /** Why a token was refused, as a fixed reason code; logged only ({@code auth.rejected}). */
  private static final class Refused extends Exception {
    private static final long serialVersionUID = 1L;

    Refused(String code) {
      super(code, null, false, false);
    }
  }

  /** The reason code of a caller without the submit role ({@code 403}). */
  public static final String ROLE_MISSING = "ROLE_MISSING";

  /** The longest {@code X-Forwarded-For} value logged. */
  static final int MAX_FORWARDED_FOR = 256;

  private static final java.util.regex.Pattern FORWARDED_FOR =
      java.util.regex.Pattern.compile("[0-9A-Fa-f.:, \\[\\]]{1," + MAX_FORWARDED_FOR + "}");

  /**
   * Writes {@code auth.rejected} (PROJ-15 AC-7): the reason code and the client address from {@code
   * X-Forwarded-For}, never the token or a claim.
   *
   * @param reason the reason code
   * @param forwardedFor the {@code X-Forwarded-For} header, or {@code null}
   */
  public static void rejected(String reason, @Nullable String forwardedFor) {
    OfeEvent.AUTH_REJECTED
        .line()
        .with("reason", reason)
        .with("forwardedFor", forwardedFor(forwardedFor))
        .log();
  }

  /**
   * The {@code X-Forwarded-For} value as logged: only addresses (digits, hex letters, {@code .},
   * {@code :}, {@code ,}, brackets and spaces), at most {@value #MAX_FORWARDED_FOR} characters;
   * anything else is {@code invalid}.
   *
   * @param header the header, or {@code null}
   * @return the value, or {@code null} without a header
   */
  static @Nullable String forwardedFor(@Nullable String header) {
    if (header == null || header.isBlank()) {
      return null;
    }
    String value = header.strip();
    return FORWARDED_FOR.matcher(value).matches() ? value : "invalid";
  }

  /**
   * Creates the verifier.
   *
   * @param gateway the gateway settings
   * @param jwks the gateway's JWKS
   * @param clock the clock
   */
  public GatewayTokens(ServiceSettings.Gateway gateway, GatewayJwks jwks, Clock clock) {
    this.gateway = Objects.requireNonNull(gateway, "gateway");
    this.jwks = Objects.requireNonNull(jwks, "jwks");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * Authenticates a request.
   *
   * @param authorization the {@code Authorization} header, or {@code null}
   * @param forwardedFor the {@code X-Forwarded-For} header for {@code auth.rejected}, or {@code
   *     null}
   * @return the caller
   * @throws ApiException {@code 503 GATEWAY_JWKS_UNAVAILABLE} while the JWKS has never been
   *     fetched, {@code 401 UNAUTHORIZED} for a missing or invalid token
   */
  public Caller authenticate(@Nullable String authorization, @Nullable String forwardedFor) {
    GatewayJwks.Snapshot keys = jwks.keys();
    if (keys == null) {
      throw new ApiException(
          ServiceCode.GATEWAY_JWKS_UNAVAILABLE,
          "the gateway's keys are not available yet; try again later",
          List.of(),
          Map.of("Retry-After", Long.toString(GatewayJwks.RETRY_INTERVAL.toSeconds())));
    }
    try {
      return verify(authorization, keys);
    } catch (Refused e) {
      rejected(String.valueOf(e.getMessage()), forwardedFor);
      throw new ApiException(
          ServiceCode.UNAUTHORIZED,
          "a valid bearer token of the gateway is required",
          List.of(),
          Map.of("WWW-Authenticate", "Bearer"));
    }
  }

  private Caller verify(@Nullable String authorization, GatewayJwks.Snapshot keys) throws Refused {
    if (authorization == null) {
      throw new Refused("NO_TOKEN");
    }
    if (authorization.length() <= BEARER.length()
        || !authorization.substring(0, BEARER.length()).toLowerCase(Locale.ROOT).equals(BEARER)) {
      throw new Refused("NOT_BEARER");
    }
    String token = authorization.substring(BEARER.length()).strip();
    if (token.length() > MAX_TOKEN_CHARS) {
      throw new Refused("TOKEN_TOO_LONG");
    }
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3) {
      throw new Refused("MALFORMED");
    }
    JsonObject header = object(parts[0]);
    String alg = header.get("alg").orElse(null) instanceof JsonString s ? s.value() : "(none)";
    if (!alg.equals("ES256") && !alg.equals("RS256")) {
      throw new Refused("ALGORITHM");
    }
    for (String member : FORBIDDEN_HEADER_MEMBERS) {
      if (header.get(member).isPresent()) {
        throw new Refused("HEADER_MEMBER");
      }
    }
    JsonValue kidValue = header.get("kid").orElse(null);
    if (kidValue != null && !(kidValue instanceof JsonString)) {
      throw new Refused("MALFORMED");
    }
    String kid = kidValue == null ? null : ((JsonString) kidValue).value();
    byte[] signature = GatewayJwks.base64url(parts[2]);
    if (signature == null) {
      throw new Refused("MALFORMED");
    }
    byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
    List<GatewayJwks.Key> candidates = keys.candidates(kid, alg);
    if (candidates.isEmpty() && kid != null && jwks.refreshForUnknownKid()) {
      GatewayJwks.Snapshot refreshed = jwks.keys();
      candidates = refreshed == null ? List.of() : refreshed.candidates(kid, alg);
    }
    if (candidates.isEmpty()) {
      throw new Refused("UNKNOWN_KEY");
    }
    boolean verified = false;
    for (GatewayJwks.Key key : candidates) {
      if (verifies(key, alg, signingInput, signature)) {
        verified = true;
        break;
      }
    }
    if (!verified) {
      throw new Refused("SIGNATURE");
    }
    return claims(object(parts[1]));
  }

  private Caller claims(JsonObject payload) throws Refused {
    if (!(payload.get("iss").orElse(null) instanceof JsonString iss)
        || !iss.value().equals(gateway.issuer())) {
      throw new Refused("ISSUER");
    }
    if (!audienceMatches(payload.get("aud").orElse(null))) {
      throw new Refused("AUDIENCE");
    }
    BigDecimal now = BigDecimal.valueOf(clock.millis()).movePointLeft(3);
    BigDecimal leeway = BigDecimal.valueOf(LEEWAY_SECONDS);
    if (!(payload.get("exp").orElse(null) instanceof JsonNumber exp)
        || now.compareTo(exp.bigDecimalValue().add(leeway)) >= 0) {
      throw new Refused("EXPIRED");
    }
    JsonValue nbf = payload.get("nbf").orElse(null);
    if (nbf != null
        && (!(nbf instanceof JsonNumber n)
            || now.compareTo(n.bigDecimalValue().subtract(leeway)) < 0)) {
      throw new Refused("NOT_YET_VALID");
    }
    if (!(payload.get("sub").orElse(null) instanceof JsonString sub) || sub.value().isBlank()) {
      throw new Refused("SUBJECT");
    }
    return new Caller(sub.value(), hasRole(payload.get(gateway.roleClaim()).orElse(null)));
  }

  private boolean audienceMatches(@Nullable JsonValue aud) {
    if (aud instanceof JsonString s) {
      return s.value().equals(gateway.audience());
    }
    if (aud instanceof JsonArray array) {
      return array.elements().stream()
          .anyMatch(e -> e instanceof JsonString s && s.value().equals(gateway.audience()));
    }
    return false;
  }

  private boolean hasRole(@Nullable JsonValue claim) {
    if (claim instanceof JsonArray array) {
      return array.elements().stream()
          .anyMatch(e -> e instanceof JsonString s && s.value().equals(gateway.roleValue()));
    }
    if (claim instanceof JsonString s) {
      return List.of(s.value().split(" ")).contains(gateway.roleValue());
    }
    return false;
  }

  private static JsonObject object(String part) throws Refused {
    byte[] bytes = GatewayJwks.base64url(part);
    if (bytes == null) {
      throw new Refused("MALFORMED");
    }
    Validation<JsonValue> json = OffJson.parse(bytes);
    if (!json.isValid() || !(json.value() instanceof JsonObject object)) {
      throw new Refused("MALFORMED");
    }
    return object;
  }

  private static boolean verifies(
      GatewayJwks.Key key, String alg, byte[] signingInput, byte[] signature) {
    try {
      Signature verifier;
      if (alg.equals("ES256")) {
        if (signature.length != 64) {
          return false;
        }
        verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
      } else {
        verifier = Signature.getInstance("SHA256withRSA");
      }
      verifier.initVerify(key.key());
      verifier.update(signingInput);
      return verifier.verify(signature);
    } catch (GeneralSecurityException | RuntimeException e) {
      return false;
    }
  }

  /**
   * The authenticated caller.
   *
   * @param subject the subject ({@code sub}, or {@value ServiceSettings#LOCAL_SUBJECT})
   * @param maySubmit whether the caller may submit jobs
   */
  public record Caller(String subject, boolean maySubmit) {

    /** The caller of a service without a gateway. */
    public static final Caller LOCAL = new Caller(ServiceSettings.LOCAL_SUBJECT, true);

    /** Checks the subject. */
    public Caller {
      Objects.requireNonNull(subject, "subject");
    }
  }
}

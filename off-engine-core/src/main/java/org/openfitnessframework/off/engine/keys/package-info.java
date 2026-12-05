/**
 * Software signing keys of the issuer: loading the private JWK with strict startup checks, the
 * history of previous public keys, generation, PKCS#8 import, rotation, RFC 7638 thumbprints and
 * the JWKS.
 *
 * <p>The private member {@code d} never leaves the key file: no type of this package keeps it as
 * text, and no {@code toString}, message or output contains it.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.1, §8.1</a>
 */
@NullMarked
package org.openfitnessframework.off.engine.keys;

import org.jspecify.annotations.NullMarked;

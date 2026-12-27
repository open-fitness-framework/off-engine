# syntax=docker/dockerfile:1
# Image of the OFF Engine (OFE): one image for `ofe serve` (default), `ofe runner` and every CLI command.
# `ofe runner` runs as the user ofe-runner (10002:10001), see deploy/compose.test.yml.

# --- Stage 1: build the runnable JAR (off-engine-cli/target/ofe.jar) from source ---
# Runs on the build machine's platform (BUILDPLATFORM): the JAR does not depend on the CPU, so a
# multi-platform build (release, PROJ-16: amd64 + arm64) puts the same JAR into every image and
# does not run Maven under emulation.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble@sha256:94b1944cddd1829ecf6adec6f7b0dd9eb8727320d91309cf053ee9429baf5630 AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml LICENSE .java-version ./
COPY off-engine-spi/ off-engine-spi/
COPY off-engine-core/ off-engine-core/
COPY off-engine-checks/ off-engine-checks/
COPY off-engine-server/ off-engine-server/
COPY off-engine-cli/ off-engine-cli/
COPY off-engine-e2e/pom.xml off-engine-e2e/pom.xml
# Tests and quality gates run in CI (ci.yml, the delivery checks); here only the JAR is built.
# The loop only installs Maven: Maven Central rate-limits busy shared CI addresses (HTTP 429), and the
# wrapper gives up after 3 tries in about 3 seconds. 8 rounds with growing pauses last about 3 minutes.
RUN --mount=type=cache,target=/root/.m2 \
    n=1; \
    until ./mvnw --version; do \
      [ "$n" -lt 8 ] || exit 1; \
      echo "Maven could not be installed (round $n of 8), next try in $((n * 6)) s" >&2; \
      sleep "$((n * 6))"; \
      n=$((n + 1)); \
    done; \
    ./mvnw -B -q -pl off-engine-cli -am -DskipTests package

# --- Stage 2: runtime: Temurin 21 JRE + Python 3 (external checks), non-root ---
FROM eclipse-temurin:21-jre-noble@sha256:24993b031606539deb2743c4623a63285995177fcabbf8f99378a241dddab5f7

ARG GIT_COMMIT=unknown
ARG APP_VERSION=0.0.0

LABEL org.opencontainers.image.title="off-engine" \
      org.opencontainers.image.description="OFF Engine (OFE): snapshot binding, fitness checks and signed fitness reports" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.source="https://github.com/open-fitness-framework/off-engine" \
      org.opencontainers.image.revision="${GIT_COMMIT}" \
      org.opencontainers.image.version="${APP_VERSION}"

# python3 runs external checks (reference check: Python >= 3.12, the noble package is 3.12);
# setsid and prlimit (util-linux, part of the base image) apply their process controls.
# Not pinned to a package version: Ubuntu removes superseded versions, which would break the build;
# the base image tag is kept current by Dependabot and the image is scanned in CI.
# hadolint ignore=DL3008
RUN apt-get update \
    && apt-get install -y --no-install-recommends python3 \
    && rm -rf /var/lib/apt/lists/*

# Two fixed users (PROJ-14): `ofe` (10001) runs `ofe serve`, `ofe-runner` (10002) runs `ofe runner`
# and with it every check. Both have the primary group `ofe` (10001), so the OFE can open a job's
# directory to the runner and read and delete its outputs without any capability. The job volume
# is owned by `ofe` and only traversable for the group (0710); `run/` holds the runner's socket.
RUN groupadd --system --gid 10001 ofe \
    && useradd --system --uid 10001 --gid ofe --home-dir /var/lib/ofe --shell /usr/sbin/nologin ofe \
    && useradd --system --uid 10002 --gid ofe --no-create-home --home-dir /nonexistent \
       --shell /usr/sbin/nologin ofe-runner \
    && mkdir -p /opt/ofe /var/lib/ofe/data /var/lib/ofe/jobs/run \
    && chown -R ofe:ofe /var/lib/ofe \
    && chown ofe-runner:ofe /var/lib/ofe/jobs/run \
    && chmod 0750 /var/lib/ofe/data \
    && chmod 0710 /var/lib/ofe/jobs \
    && chmod 0750 /var/lib/ofe/jobs/run

COPY --from=build /src/off-engine-cli/target/ofe.jar /opt/ofe/ofe.jar

# Reference external check (PROJ-11): shipped, but not registered by default. Enable it with
# OFE_EXTERNAL_CHECKS_DIR=/opt/ofe/checks and the Java check in OFE_CHECKS_DISABLE.
COPY checks/python-attribute-completeness/check.json /opt/ofe/checks/python-attribute-completeness/check.json
COPY checks/python-attribute-completeness/definitions/ /opt/ofe/checks/python-attribute-completeness/definitions/
COPY --chmod=0755 checks/python-attribute-completeness/check.py /opt/ofe/checks/python-attribute-completeness/check.py
COPY --chmod=0755 <<'SCRIPT' /usr/local/bin/ofe
#!/bin/sh
# shellcheck disable=SC2086
exec java ${JAVA_OPTS:-} -jar /opt/ofe/ofe.jar "$@"
SCRIPT

ENV GIT_COMMIT=${GIT_COMMIT} \
    APP_VERSION=${APP_VERSION} \
    PORT=8080 \
    OFE_DATA_DIR=/var/lib/ofe/data \
    OFE_JOB_DIR=/var/lib/ofe/jobs \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

USER 10001:10001
WORKDIR /var/lib/ofe
EXPOSE 8080
CMD ["ofe", "serve"]

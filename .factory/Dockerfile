FROM software-factory-job:latest
USER root
# off-engine is built with Java: the factory builds and tests with JDK 21 (minimum version). CI also tests on 25.
# Python with uv (reference external check) is already part of the job image.
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-21-jdk-headless && rm -rf /var/lib/apt/lists/*
USER pwuser

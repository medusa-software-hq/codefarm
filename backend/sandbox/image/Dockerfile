# The base Codefarm image, which every task's sandbox runs: a template extends it with the
# toolchains a codebase needs. Built from `gradle :backend:sandbox:image:installDist`'s output.

# Pinned by digest, as the service's and the worker's images are
FROM eclipse-temurin:25-jre@sha256:fcd7fd7b387f94bb2ac461478a7436ad8e349924c374ea8313919624dceae636

# What agents work with in any codebase
RUN apt-get update \
  && apt-get install --yes --no-install-recommends ca-certificates curl git jq less ripgrep unzip \
  && rm -rf /var/lib/apt/lists/*

COPY build/install/image/lib/ /opt/codefarm/lib/

WORKDIR /workspace

ENTRYPOINT ["java", "-Dlogback.configurationFile=logback-json.xml", "-cp", "/opt/codefarm/lib/*", \
  "software.medusa.codefarm.backend.sandbox.image.MainKt"]

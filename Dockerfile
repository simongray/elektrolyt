# Elektrolyt's server with a release of the app, as an image. Build it from
# the root of the repository:
#
#     docker build -t elektrolyt .
#
# Nothing in it is built for one kind of machine, so the image builds for
# the machine that builds it, e.g. arm64 on a Raspberry Pi.

# the npm packages that the release bundles
FROM node:24-slim AS npm
WORKDIR /build
COPY package.json package-lock.json ./
RUN npm ci --omit=dev

# the release of the app, as user/release! builds it
FROM clojure:temurin-25-tools-deps AS release
WORKDIR /build
COPY deps.edn ./
RUN clojure -P -M:cljs
COPY --from=npm /build/node_modules node_modules
COPY package.json shadow-cljs.edn ./
COPY src src
COPY dev dev
COPY public public
RUN clojure -M:cljs clj-run user/release!

# The server, which listens beyond localhost, since only the container's
# network reaches it until its port is published. It runs as the user 1000,
# the first user of most machines, who then owns what it writes to a folder
# mounted at /app/.cache: the sync folder and the thumbnails of artwork.
FROM clojure:temurin-25-tools-deps
RUN useradd --create-home --uid 1000 elektrolyt \
    && mkdir -p /app/.cache \
    && chown -R elektrolyt /app
USER elektrolyt
WORKDIR /app
COPY --chown=elektrolyt deps.edn ./
RUN clojure -P -M:server
COPY --chown=elektrolyt src src
COPY --chown=elektrolyt --from=release /build/target/release target/release
ENV ELEKTROLYT_HOST=0.0.0.0 \
    JDK_JAVA_OPTIONS=-Xmx320m
VOLUME /app/.cache
EXPOSE 8400
CMD ["clojure", "-M:server", "-m", "dk.simongray.elektrolyt.server"]

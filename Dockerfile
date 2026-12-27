# Elektrolyt's server with a release of the app, as an image. Build it from
# the root of the repository:
#
#     docker build -t elektrolyt .
#
# Nothing in it is specific to one architecture, so the image builds for
# whichever machine builds it, e.g. arm64 on a Raspberry Pi.

# the npm packages that the release bundles
FROM node:24-slim AS npm
WORKDIR /build
COPY package.json package-lock.json ./
RUN npm ci --omit=dev

# the release of the app, built by user/release!
FROM clojure:temurin-25-tools-deps AS release
WORKDIR /build
COPY deps.edn ./
RUN clojure -P -M:cljs
COPY --from=npm /build/node_modules node_modules
COPY package.json shadow-cljs.edn ./
COPY src src
COPY dev dev
COPY public public
# the commit that the image is built from, which the app's About shows.
# The build has no repository to ask, so pass it:
#     docker build --build-arg COMMIT=$(git rev-parse HEAD) -t elektrolyt .
ARG COMMIT
RUN ELEKTROLYT_COMMIT=$COMMIT clojure -M:cljs clj-run user/release!

# the server as one jar, compiled ahead of time so that it starts fast
FROM clojure:temurin-25-tools-deps AS server
WORKDIR /build
COPY deps.edn build.clj ./
RUN clojure -P -M:server && clojure -P -T:build
COPY src src
RUN clojure -T:build server

# The server listens beyond localhost here, since only the container's
# network reaches it until its port is published. It runs as user 1000, the
# first user on most machines, who then owns what it writes to a folder
# mounted at /app/.cache: the sync folder and the thumbnails of artwork.
FROM eclipse-temurin:25-jre
RUN mkdir -p /app/.cache && chown -R 1000:1000 /app
USER 1000
WORKDIR /app
COPY --chown=1000 --from=server /build/target/elektrolyt.jar ./
COPY --chown=1000 --from=release /build/target/release target/release
ENV ELEKTROLYT_HOST=0.0.0.0 \
    JDK_JAVA_OPTIONS=-Xmx320m

# The JVM caches the classes that the server loads, so that it starts
# faster still. It writes the cache at the end of a training run, in which
# the server starts, answers two requests and stops.
# https://openjdk.org/jeps/483
# https://openjdk.org/jeps/514
RUN java -XX:AOTCacheOutput=server.aot -jar elektrolyt.jar -e "\
    (require '[dk.simongray.elektrolyt.server :as server]) \
    (server/-main) \
    (slurp \"http://localhost:8400/\") \
    (slurp \"http://localhost:8400/api/server\") \
    (server/stop!) \
    (System/exit 0)"

VOLUME /app/.cache
EXPOSE 8400
CMD ["java", "-XX:AOTCache=server.aot", "-jar", "elektrolyt.jar", "-m", "dk.simongray.elektrolyt.server"]
